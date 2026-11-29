package com.terminal4android.terminal

object PtyBridge {
    init {
        System.loadLibrary("ptybridge")
    }

    /**
     * Spawns a child process attached to a new PTY.
     * @return intArrayOf(masterFd, childPid) or null on error.
     */
    @JvmStatic
    external fun createSubprocess(
        cmd: String,
        cwd: String,
        args: Array<String>,
        envVars: Array<String>,
        rows: Int,
        cols: Int
    ): IntArray?

    @JvmStatic
    external fun setPtyWindowSize(fd: Int, rows: Int, cols: Int)

    @JvmStatic
    external fun waitFor(pid: Int): Int

    @JvmStatic
    external fun hangupProcess(pid: Int)

    @JvmStatic
    external fun closeFd(fd: Int)

    @JvmStatic
    external fun createUnixServer(path: String): Int

    @JvmStatic
    external fun acceptClient(serverFd: Int): Int

    @JvmStatic
    external fun recvExecutionFds(clientFd: Int): IntArray?

    @JvmStatic
    external fun spawnWithFds(
        cmd: String,
        cwd: String,
        args: Array<String>,
        envVars: Array<String>,
        inFd: Int,
        outFd: Int,
        errFd: Int
    ): Int

    @JvmStatic
    external fun signalProcess(pid: Int, signal: Int)
}
