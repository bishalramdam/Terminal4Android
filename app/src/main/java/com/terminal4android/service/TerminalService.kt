package com.terminal4android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.terminal4android.MainActivity
import com.terminal4android.R
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager
import com.terminal4android.security.SharedPrefsAuthStorage
import com.terminal4android.security.SudoAuthManager
import com.terminal4android.security.SudoSocketServer
import com.terminal4android.terminal.CommandHistoryStore
import com.terminal4android.terminal.TerminalSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TerminalService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): TerminalService = this@TerminalService
    }

    private val binder = LocalBinder()

    lateinit var rootfsManager: RootfsManager
        private set
    lateinit var authManager: SudoAuthManager
        private set
    private lateinit var sudoSocketServer: SudoSocketServer

    private val _isSetupComplete = MutableStateFlow(false)
    val isSetupComplete: StateFlow<Boolean> = _isSetupComplete.asStateFlow()

    private val _exitRequested = MutableStateFlow(false)
    val exitRequested: StateFlow<Boolean> = _exitRequested.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    private val historyStores = ConcurrentHashMap<DistroType, CommandHistoryStore>()

    fun getHistoryStore(distro: DistroType = rootfsManager.activeDistro): CommandHistoryStore {
        return historyStores.getOrPut(distro) {
            val dir = rootfsManager.hostUserHome(authManager.getUsername(distro), distro).apply { mkdirs() }
            CommandHistoryStore(dir, distro)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        rootfsManager = RootfsManager(this)
        authManager = SudoAuthManager(SharedPrefsAuthStorage(this))
        sudoSocketServer = SudoSocketServer(authManager, rootfsManager)

        val ready = rootfsManager.isInstalled() && authManager.isConfigured()
        _isSetupComplete.value = ready
        if (ready) {
            val installed = rootfsManager.getInstalledDistros()
            for (dist in installed) {
                rootfsManager.configureRootfs(authManager.getUsername(dist), dist)
            }
            sudoSocketServer.start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALL) {
            exitApp()
            return START_NOT_STICKY
        }
        startForegroundWithNotification()
        return START_STICKY
    }

    fun completeSetup(
        username: String,
        password: String,
        distro: DistroType = DistroType.ALPINE,
        onProgress: (progress: Float, message: String) -> Unit
    ) {
        authManager.configure(username, password, distro)
        authManager.setActiveDistro(distro)
        rootfsManager.activeDistro = distro
        val cleanUser = authManager.getUsername(distro)
        rootfsManager.installDistro(distro, cleanUser, password, onProgress)
        historyStores[distro] = CommandHistoryStore(rootfsManager.hostUserHome(cleanUser, distro), distro)
        sudoSocketServer.start()
        _isSetupComplete.value = true
    }

    fun installAdditionalDistro(
        distro: DistroType,
        username: String,
        password: String,
        onProgress: (progress: Float, message: String) -> Unit
    ) {
        authManager.configure(username, password, distro)
        authManager.setActiveDistro(distro)
        val cleanUser = authManager.getUsername(distro)
        rootfsManager.installDistro(distro, cleanUser, password, onProgress)
        historyStores[distro] = CommandHistoryStore(rootfsManager.hostUserHome(cleanUser, distro), distro)
    }

    fun resetEnvironment() {
        closeAllSessions()
        sudoSocketServer.stop()
        DistroType.entries.forEach { rootfsManager.resetDistro(it) }
        authManager.resetAll()
        historyStores.clear()
        _isSetupComplete.value = false
    }

    fun ensureInitialSession(rows: Int, cols: Int): TerminalSession? {
        if (!_isSetupComplete.value) return null
        val existing = _sessions.value.firstOrNull()
        if (existing != null) return existing
        return createSession(rows, cols)
    }

    fun createSession(
        rows: Int = 24,
        cols: Int = 44,
        distro: DistroType? = null
    ): TerminalSession {
        val targetDistro = distro ?: rootfsManager.activeDistro
        val username = authManager.getUsername(targetDistro)
        rootfsManager.ensureUserShellConfig(username, targetDistro)
        val insideHome = rootfsManager.userHomeInsideRootfs(username)
        val hostHome = rootfsManager.hostUserHome(username, targetDistro).apply { mkdirs() }
        val spec = rootfsManager.buildProotLaunchSpec(
            asRoot = false,
            username = username,
            cwd = insideHome,
            cmdArgs = listOf(targetDistro.defaultShell, "-l"),
            sudoToken = authManager.sessionToken,
            distro = targetDistro
        )

        val id = UUID.randomUUID().toString().take(8)
        val session = TerminalSession(
            id = id,
            initialTitle = "${targetDistro.id.take(3)}:$username",
            command = spec.command,
            args = spec.args,
            cwd = spec.hostCwd,
            envVars = spec.env,
            historyStore = getHistoryStore(targetDistro),
            hostCwd = hostHome.absolutePath,
            distro = targetDistro
        )
        session.onSessionExit = { s, _ ->
            mainHandler.post {
                handleSessionTerminated(s)
            }
        }
        session.start(rows, cols)

        _sessions.value = _sessions.value + session
        _activeSessionId.value = session.id
        rootfsManager.activeDistro = targetDistro
        authManager.setActiveDistro(targetDistro)
        startForegroundWithNotification()
        return session
    }

    fun selectSession(id: String) {
        val session = _sessions.value.find { it.id == id }
        if (session != null) {
            _activeSessionId.value = id
            rootfsManager.activeDistro = session.distro
            authManager.setActiveDistro(session.distro)
        }
    }

    fun selectNextSession() {
        val list = _sessions.value
        if (list.size <= 1) return
        val currentIndex = list.indexOfFirst { it.id == _activeSessionId.value }
        val nextIndex = if (currentIndex == -1 || currentIndex >= list.size - 1) 0 else currentIndex + 1
        val target = list[nextIndex]
        _activeSessionId.value = target.id
        rootfsManager.activeDistro = target.distro
        authManager.setActiveDistro(target.distro)
    }

    fun selectPreviousSession() {
        val list = _sessions.value
        if (list.size <= 1) return
        val currentIndex = list.indexOfFirst { it.id == _activeSessionId.value }
        val prevIndex = if (currentIndex <= 0) list.size - 1 else currentIndex - 1
        val target = list[prevIndex]
        _activeSessionId.value = target.id
        rootfsManager.activeDistro = target.distro
        authManager.setActiveDistro(target.distro)
    }

    fun closeSession(id: String) {
        val target = _sessions.value.find { it.id == id } ?: return
        handleSessionTerminated(target)
    }

    private fun handleSessionTerminated(session: TerminalSession) {
        session.close()
        val remaining = _sessions.value.filterNot { it.id == session.id }
        _sessions.value = remaining
        if (remaining.isNotEmpty()) {
            if (_activeSessionId.value == session.id) {
                val fallback = remaining.last()
                _activeSessionId.value = fallback.id
                rootfsManager.activeDistro = fallback.distro
                authManager.setActiveDistro(fallback.distro)
            }
            startForegroundWithNotification()
        } else {
            _activeSessionId.value = null
            exitApp()
        }
    }

    fun exitApp() {
        _exitRequested.value = true
        closeAllSessions()
        if (::sudoSocketServer.isInitialized) {
            sudoSocketServer.stop()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm?.cancel(NOTIFICATION_ID)
        stopSelf()

        val exitIntent = Intent(ACTION_APP_EXIT).apply {
            setPackage(packageName)
        }
        sendBroadcast(exitIntent)
    }

    private fun closeAllSessions() {
        _sessions.value.forEach { it.close() }
        _sessions.value = emptyList()
        _activeSessionId.value = null
    }

    override fun onDestroy() {
        closeAllSessions()
        if (::sudoSocketServer.isInitialized) {
            sudoSocketServer.stop()
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Terminal Sessions",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps active Linux terminal sessions alive"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun startForegroundWithNotification() {
        val count = _sessions.value.size.coerceAtLeast(1)
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TerminalService::class.java).apply { action = ACTION_STOP_ALL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Terminal4Android")
            .setContentText(
                if (_isSetupComplete.value) {
                    "$count active Linux session${if (count == 1) "" else "s"}"
                } else {
                    "First-time setup ready"
                }
            )
            .setSmallIcon(R.drawable.ic_terminal_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "terminal_sessions"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP_ALL = "com.terminal4android.STOP_ALL"
        const val ACTION_APP_EXIT = "com.terminal4android.APP_EXIT"
    }
}
