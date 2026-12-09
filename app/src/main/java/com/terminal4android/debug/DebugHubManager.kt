package com.terminal4android.debug

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Executors

object DebugHubManager {

    private val executor = Executors.newSingleThreadExecutor()

    private val _wifiIp = MutableStateFlow<String?>(null)
    val wifiIp: StateFlow<String?> = _wifiIp.asStateFlow()

    private val _wirelessAdbPort = MutableStateFlow<Int?>(null)
    val wirelessAdbPort: StateFlow<Int?> = _wirelessAdbPort.asStateFlow()

    private val _isSshRunning = MutableStateFlow(false)
    val isSshRunning: StateFlow<Boolean> = _isSshRunning.asStateFlow()

    private val _isAlpineSshRunning = MutableStateFlow(false)
    val isAlpineSshRunning: StateFlow<Boolean> = _isAlpineSshRunning.asStateFlow()

    private val _isDebianSshRunning = MutableStateFlow(false)
    val isDebianSshRunning: StateFlow<Boolean> = _isDebianSshRunning.asStateFlow()

    private var scanner: AdbMdnsScanner? = null

    fun refreshState(context: Context) {
        executor.execute {
            _wifiIp.value = getLocalIpAddress()
            val alp = isPortOpen(DistroType.ALPINE.defaultPort)
            val deb = isPortOpen(DistroType.DEBIAN.defaultPort)
            _isAlpineSshRunning.value = alp
            _isDebianSshRunning.value = deb
            _isSshRunning.value = alp || deb
        }
        startMdnsScan(context)
    }

    fun startMdnsScan(context: Context) {
        if (scanner == null) {
            scanner = AdbMdnsScanner(context) { port ->
                _wirelessAdbPort.value = port
            }
        }
        scanner?.start()
    }

    fun stopMdnsScan() {
        scanner?.stop()
    }

    fun getLocalIpAddress(): String? {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            var candidate: String? = null
            for (intf in interfaces) {
                if (intf.isLoopback || !intf.isUp) continue
                val name = intf.name.lowercase()
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val host = addr.hostAddress ?: continue
                        if (host == "127.0.0.1") continue
                        if (name.contains("wlan") || name.contains("eth") || name.contains("ap")) {
                            return host
                        }
                        if (candidate == null) candidate = host
                    }
                }
            }
            candidate
        } catch (_: Exception) {
            null
        }
    }

    fun isPortOpen(port: Int = 8022): Boolean {
        return try {
            Socket("127.0.0.1", port).use { true }
        } catch (_: Exception) {
            false
        }
    }

    fun toggleSshServer(
        context: Context,
        rootfsManager: RootfsManager,
        distro: DistroType = rootfsManager.activeDistro,
        onResult: (Boolean) -> Unit
    ) {
        executor.execute {
            val port = distro.defaultPort
            val running = isPortOpen(port)
            if (running) {
                stopSshServer(context, rootfsManager, distro)
            } else {
                startSshServer(context, rootfsManager, distro, port)
            }
            // Small pause for daemon socket to bind or close
            Thread.sleep(400)
            val newStatus = isPortOpen(port)
            if (distro == DistroType.DEBIAN) {
                _isDebianSshRunning.value = newStatus
            } else {
                _isAlpineSshRunning.value = newStatus
            }
            _isSshRunning.value = _isAlpineSshRunning.value || _isDebianSshRunning.value
            onResult(newStatus)
        }
    }

    fun startSshServer(
        context: Context,
        rootfsManager: RootfsManager,
        distro: DistroType = rootfsManager.activeDistro,
        port: Int = distro.defaultPort
    ): Boolean {
        return try {
            val rootfsDir = rootfsManager.getRootfsDir(distro)
            val dropbearDir = File(rootfsDir, "etc/dropbear")
            dropbearDir.mkdirs()
            File(rootfsDir, "etc/ssh").mkdirs()
            File(rootfsDir, "run/sshd").mkdirs()
            File(rootfsDir, "dev/pts").mkdirs()
            File(rootfsDir, "dev/shm").mkdirs()

            val nativeDir = context.applicationInfo.nativeLibraryDir
            val prootBin = File(nativeDir, "libproot.so").absolutePath
            val loaderBin = File(nativeDir, "libproot-loader.so").absolutePath
            val loader32Bin = File(nativeDir, "libproot-loader32.so").absolutePath

            val hasSshd = File(rootfsDir, "usr/sbin/sshd").exists()
            val serverArgs = if (hasSshd) {
                arrayOf("/usr/sbin/sshd", "-D", "-e")
            } else {
                arrayOf("/usr/sbin/dropbear", "-R", "-p", port.toString(), "-B", "-e", "-E")
            }

            val username = File(rootfsDir, "home").listFiles()?.firstOrNull { it.isDirectory }?.name ?: "user"

            val storageBindings = com.terminal4android.storage.StorageMountManager.getProotBindings(
                context = context,
                rootfsDir = rootfsDir,
                username = username,
                asRoot = false
            )

            val cmd = arrayOf(
                prootBin,
                "--link2symlink",
                "-r", rootfsDir.absolutePath,
                "-0",
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys"
            ) + storageBindings + serverArgs

            val env = arrayOf(
                "PROOT_LOADER=$loaderBin",
                "PROOT_LOADER_32=$loader32Bin",
                "PROOT_TMP_DIR=${context.cacheDir.absolutePath}",
                "T4A_DISTRO=${distro.id}",
                "T4A_SUDO_USER=$username",
                "SHELL=${distro.defaultShell}",
                "PATH=/home/$username/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            )

            Runtime.getRuntime().exec(cmd, env, rootfsDir)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopSshServer(
        context: Context,
        rootfsManager: RootfsManager,
        distro: DistroType = rootfsManager.activeDistro
    ) {
        try {
            val rootfsDir = rootfsManager.getRootfsDir(distro)
            val nativeDir = context.applicationInfo.nativeLibraryDir
            val prootBin = File(nativeDir, "libproot.so").absolutePath
            val loaderBin = File(nativeDir, "libproot-loader.so").absolutePath
            val loader32Bin = File(nativeDir, "libproot-loader32.so").absolutePath

            val cmd = arrayOf(
                prootBin,
                "--link2symlink",
                "-r", rootfsDir.absolutePath,
                "-0",
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys",
                "/bin/sh", "-c", "killall sshd 2>/dev/null || pkill sshd 2>/dev/null; killall dropbear 2>/dev/null || pkill dropbear 2>/dev/null"
            )
            val env = arrayOf(
                "PROOT_LOADER=$loaderBin",
                "PROOT_LOADER_32=$loader32Bin",
                "PROOT_TMP_DIR=${context.cacheDir.absolutePath}",
                "PATH=/usr/sbin:/usr/bin:/sbin:/bin"
            )
            Runtime.getRuntime().exec(cmd, env, rootfsDir).waitFor()
        } catch (_: Exception) {}
    }

    fun getRecentLogcat(maxLines: Int = 120): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", maxLines.toString()))
            val text = process.inputStream.bufferedReader().readText()
            if (text.isNotBlank()) text.trim() else "No recent logs found."
        } catch (e: Exception) {
            "Unable to read logcat: ${e.message}"
        }
    }

    fun getDeviceInfo(): String {
        return "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.firstOrNull() ?: "aarch64"}"
    }

    private class AdbMdnsScanner(
        context: Context,
        private val onPortFound: (Int) -> Unit
    ) {
        private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        private var isScanning = false

        private val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                try {
                    nsdManager?.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                            val port = resolvedInfo.port
                            if (port > 0) {
                                onPortFound(port)
                            }
                        }
                    })
                } catch (_: Exception) {}
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { isScanning = false }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { isScanning = false }
        }

        fun start() {
            if (isScanning || nsdManager == null) return
            try {
                nsdManager.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
                isScanning = true
            } catch (_: Exception) {}
        }

        fun stop() {
            if (!isScanning || nsdManager == null) return
            try {
                nsdManager.stopServiceDiscovery(discoveryListener)
            } catch (_: Exception) {}
            isScanning = false
        }
    }
}
