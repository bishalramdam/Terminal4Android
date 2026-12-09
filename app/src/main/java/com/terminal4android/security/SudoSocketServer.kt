package com.terminal4android.security

import android.os.ParcelFileDescriptor
import com.terminal4android.distro.DistroType
import com.terminal4android.env.RootfsManager
import com.terminal4android.terminal.PtyBridge
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SudoSocketServer(
    private val authManager: SudoAuthManager,
    private val rootfsManager: RootfsManager
) {
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()
    private var serverFd: Int = -1
    private var acceptThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val sockFile = rootfsManager.sudoSocketFile
        sockFile.parentFile?.mkdirs()

        val fd = PtyBridge.createUnixServer(sockFile.absolutePath)
        if (fd < 0) {
            running.set(false)
            return
        }
        serverFd = fd

        acceptThread = Thread({
            while (running.get()) {
                val clientFd = PtyBridge.acceptClient(fd)
                if (clientFd < 0) {
                    if (!running.get()) break
                    continue
                }
                executor.execute { handleClient(clientFd) }
            }
        }, "t4a-sudo-server").apply { start() }
    }

    private fun handleClient(clientFd: Int) {
        val pfd = ParcelFileDescriptor.adoptFd(clientFd)
        try {
            // Unbuffered stream so SCM_RIGHTS dummy byte is never pre-fetched before recvmsg()
            val input = FileInputStream(pfd.fileDescriptor)
            val output = FileOutputStream(pfd.fileDescriptor)
            val header = readLine(input) ?: return
            val parts = header.split('\t')
            if (parts.size < 2) return

            val cmd = parts[0]
            val token = parts[1]
            if (token != authManager.sessionToken) {
                output.write("DENIED\tinvalid session token\n".toByteArray())
                output.flush()
                return
            }

            when (cmd) {
                "CHECK" -> {
                    val reply = if (authManager.isCacheValid()) "OK\n" else "CACHE_MISS\n"
                    output.write(reply.toByteArray())
                    output.flush()
                }
                "RESET" -> {
                    authManager.invalidateCache()
                    output.write("OK\n".toByteArray())
                    output.flush()
                }
                "VERIFY" -> {
                    val password = if (parts.size >= 3) parts[2] else ""
                    val verifyDistro = parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { DistroType.fromId(it) }
                    val reply = when (val res = authManager.verifyPassword(password, verifyDistro)) {
                        SudoVerifyResult.Success -> "OK\n"
                        SudoVerifyResult.InvalidPassword -> "DENIED\tinvalid password\n"
                        is SudoVerifyResult.LockedOut -> "LOCKED\ttoo many attempts; retry in ${res.remainingSeconds}s\n"
                    }
                    output.write(reply.toByteArray())
                    output.flush()
                }
                "EXEC" -> {
                    if (!authManager.isCacheValid()) {
                        output.write("ERR\tauthentication expired\n".toByteArray())
                        output.flush()
                        return
                    }
                    if (parts.size < 5) {
                        output.write("ERR\tmalformed exec header\n".toByteArray())
                        output.flush()
                        return
                    }
                    val cwd = parts[2]
                    val term = parts[3]
                    val argc = parts[4].toIntOrNull()?.coerceIn(1, 256) ?: 1
                    val headerDistro = parts.getOrNull(5)?.takeIf { it.isNotBlank() }?.let { DistroType.fromId(it) }
                    val targetArgs = ArrayList<String>(argc)
                    for (i in 0 until argc) {
                        val lenLine = readLine(input) ?: return
                        val len = lenLine.toIntOrNull()?.coerceIn(0, 65536) ?: return
                        val bytes = ByteArray(len)
                        if (!readExact(input, bytes)) return
                        readLine(input) // consume trailing newline
                        targetArgs.add(String(bytes, Charsets.UTF_8))
                    }

                    val fds = PtyBridge.recvExecutionFds(pfd.fd)
                    if (fds == null || fds.size < 3) {
                        output.write("ERR\tfailed to receive stdio fds\n".toByteArray())
                        output.flush()
                        return
                    }

                    val inFd = fds[0]
                    val outFd = fds[1]
                    val errFd = fds[2]
                    var childPid = -1
                    val targetDistro = headerDistro ?: rootfsManager.activeDistro
                    val distroUser = authManager.getUsername(targetDistro)
                    try {
                        val spec = rootfsManager.buildProotLaunchSpec(
                            asRoot = true,
                            username = distroUser,
                            cwd = cwd,
                            cmdArgs = targetArgs,
                            sudoToken = authManager.sessionToken,
                            term = term,
                            distro = targetDistro
                        )
                        childPid = PtyBridge.spawnWithFds(
                            cmd = spec.command,
                            cwd = spec.hostCwd,
                            args = spec.args,
                            envVars = spec.env,
                            inFd = inFd,
                            outFd = outFd,
                            errFd = errFd
                        )
                    } finally {
                        PtyBridge.closeFd(inFd)
                        PtyBridge.closeFd(outFd)
                        PtyBridge.closeFd(errFd)
                    }

                    if (childPid <= 0) {
                        output.write("ERR\tfailed to spawn root process\n".toByteArray())
                        output.flush()
                        return
                    }

                    val signalWatcher = Thread({
                        try {
                            while (true) {
                                val line = readLine(input) ?: break
                                if (line == "SIG") {
                                    PtyBridge.signalProcess(childPid, 2) // SIGINT
                                }
                            }
                        } catch (_: IOException) {
                        }
                    }, "t4a-sudo-sig").apply { start() }

                    val exitCode = PtyBridge.waitFor(childPid)
                    signalWatcher.interrupt()
                    output.write("EXIT\t$exitCode\n".toByteArray())
                    output.flush()
                }
            }
        } catch (_: IOException) {
        } finally {
            try {
                pfd.close()
            } catch (_: IOException) {
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        if (serverFd >= 0) {
            PtyBridge.closeFd(serverFd)
            serverFd = -1
        }
        rootfsManager.sudoSocketFile.delete()
        executor.shutdownNow()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            if (b != '\r'.code) sb.append(b.toChar())
        }
    }

    private fun readExact(input: InputStream, dest: ByteArray): Boolean {
        var off = 0
        while (off < dest.size) {
            val n = input.read(dest, off, dest.size - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }
}
