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

    private var historyStoreInstance: CommandHistoryStore? = null

    fun getHistoryStore(): CommandHistoryStore {
        val existing = historyStoreInstance
        if (existing != null) return existing
        val dir = rootfsManager.hostUserHome(authManager.getUsername()).apply { mkdirs() }
        return CommandHistoryStore(dir).also { historyStoreInstance = it }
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
            rootfsManager.configureRootfs(authManager.getUsername())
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
        onProgress: (progress: Float, message: String) -> Unit
    ) {
        authManager.configure(username, password)
        val cleanUser = authManager.getUsername()
        rootfsManager.installIfNeeded(cleanUser, onProgress)
        historyStoreInstance = CommandHistoryStore(rootfsManager.hostUserHome(cleanUser))
        sudoSocketServer.start()
        _isSetupComplete.value = true
    }

    fun resetEnvironment() {
        closeAllSessions()
        sudoSocketServer.stop()
        rootfsManager.resetRootfs()
        authManager.resetAll()
        historyStoreInstance = null
        _isSetupComplete.value = false
    }

    fun ensureInitialSession(rows: Int, cols: Int): TerminalSession? {
        if (!_isSetupComplete.value) return null
        val existing = _sessions.value.firstOrNull()
        if (existing != null) return existing
        return createSession(rows, cols)
    }

    fun createSession(rows: Int = 24, cols: Int = 44): TerminalSession {
        val username = authManager.getUsername()
        rootfsManager.ensureUserShellConfig(username)
        val insideHome = rootfsManager.userHomeInsideRootfs(username)
        val hostHome = rootfsManager.hostUserHome(username).apply { mkdirs() }
        val spec = rootfsManager.buildProotLaunchSpec(
            asRoot = false,
            username = username,
            cwd = insideHome,
            cmdArgs = listOf("/bin/sh", "-l"),
            sudoToken = authManager.sessionToken
        )

        val id = UUID.randomUUID().toString().take(8)
        val session = TerminalSession(
            id = id,
            initialTitle = username,
            command = spec.command,
            args = spec.args,
            cwd = spec.hostCwd,
            envVars = spec.env,
            historyStore = getHistoryStore(),
            hostCwd = hostHome.absolutePath
        )
        session.onSessionExit = { s, _ ->
            mainHandler.post {
                handleSessionTerminated(s)
            }
        }
        session.start(rows, cols)

        _sessions.value = _sessions.value + session
        _activeSessionId.value = session.id
        startForegroundWithNotification()
        return session
    }

    fun selectSession(id: String) {
        if (_sessions.value.any { it.id == id }) {
            _activeSessionId.value = id
        }
    }

    fun selectNextSession() {
        val list = _sessions.value
        if (list.size <= 1) return
        val currentIndex = list.indexOfFirst { it.id == _activeSessionId.value }
        val nextIndex = if (currentIndex == -1 || currentIndex >= list.size - 1) 0 else currentIndex + 1
        _activeSessionId.value = list[nextIndex].id
    }

    fun selectPreviousSession() {
        val list = _sessions.value
        if (list.size <= 1) return
        val currentIndex = list.indexOfFirst { it.id == _activeSessionId.value }
        val prevIndex = if (currentIndex <= 0) list.size - 1 else currentIndex - 1
        _activeSessionId.value = list[prevIndex].id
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
                _activeSessionId.value = remaining.last().id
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
