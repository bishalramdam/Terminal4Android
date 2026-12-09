package com.terminal4android.terminal

import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.terminal4android.distro.DistroType
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class TerminalSession(
    val id: String,
    initialTitle: String = "sh",
    private val command: String,
    private val args: Array<String>,
    val cwd: String,
    private val envVars: Array<String>,
    val historyStore: CommandHistoryStore? = null,
    val hostCwd: String = cwd,
    val distro: DistroType = DistroType.ALPINE
) {
    val buffer = TerminalBuffer(24, 80)

    private val _title = MutableStateFlow(initialTitle)
    val title: StateFlow<String> = _title.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _frameVersion = MutableStateFlow(0L)
    val frameVersion: StateFlow<Long> = _frameVersion.asStateFlow()

    var onSessionExit: ((TerminalSession, Int) -> Unit)? = null

    private var pfd: ParcelFileDescriptor? = null
    private var outStream: FileOutputStream? = null
    private var childPid: Int = -1
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val writeExecutor = Executors.newSingleThreadExecutor()

    private val parser = AnsiParser(
        buffer = buffer,
        onTitleChanged = { newTitle ->
            if (newTitle.isNotBlank()) _title.value = newTitle
        },
        onWriteBack = { bytes -> write(bytes) }
    )

    fun start(rows: Int = 24, cols: Int = 80) {
        if (!started.compareAndSet(false, true)) return
        buffer.resize(rows, cols)

        val result = PtyBridge.createSubprocess(command, cwd, args, envVars, rows, cols)
        if (result == null || result.size < 2) {
            val err = "\r\n[Failed to start shell: $command]\r\n".toByteArray()
            parser.process(err)
            _frameVersion.value++
            return
        }

        val masterFd = result[0]
        childPid = result[1]
        val descriptor = ParcelFileDescriptor.adoptFd(masterFd)
        pfd = descriptor
        outStream = FileOutputStream(descriptor.fileDescriptor)
        _isRunning.value = true

        Thread({
            val buf = ByteArray(8192)
            try {
                FileInputStream(descriptor.fileDescriptor).use { input ->
                    while (!closed.get()) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        parser.process(buf, n)
                        _frameVersion.value++
                    }
                }
            } catch (_: IOException) {
                // PTY closed on exit
            } finally {
                val exitCode = if (childPid > 0) PtyBridge.waitFor(childPid) else 0
                _isRunning.value = false
                if (!closed.get()) {
                    onSessionExit?.invoke(this@TerminalSession, exitCode)
                }
            }
        }, "pty-reader-$id").start()
    }

    fun resize(rows: Int, cols: Int) {
        if (rows <= 0 || cols <= 0) return
        buffer.resize(rows, cols)
        pfd?.let { descriptor ->
            if (!closed.get()) {
                PtyBridge.setPtyWindowSize(descriptor.fd, rows, cols)
            }
        }
        _frameVersion.value++
    }

    fun write(bytes: ByteArray) {
        if (closed.get() || bytes.isEmpty()) return
        if (historyStore != null && bytes.any { it == '\r'.code.toByte() || it == '\n'.code.toByte() }) {
            val prompt = buffer.readPromptState()
            if (prompt != null && prompt.input.isNotBlank()) {
                historyStore.recordCommand(prompt.input)
            }
        }
        writeExecutor.execute {
            try {
                outStream?.write(bytes)
                outStream?.flush()
            } catch (_: IOException) {
            }
        }
    }

    fun currentPromptState(): TerminalBuffer.PromptState? = buffer.readPromptState()

    fun writeText(text: String) {
        if (text.isNotEmpty()) {
            write(text.toByteArray(Charsets.UTF_8))
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (childPid > 0) {
            PtyBridge.hangupProcess(childPid)
        }
        try {
            pfd?.close()
        } catch (_: IOException) {
        }
        pfd = null
        outStream = null
        writeExecutor.shutdownNow()
        _isRunning.value = false
    }
}
