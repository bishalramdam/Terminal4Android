#define _XOPEN_SOURCE 600
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>
#include <android/log.h>

#define LOG_TAG "PtyBridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static char **jstringArrayToC(JNIEnv *env, jobjectArray array, const char *firstArg) {
    jsize len = array ? (*env)->GetArrayLength(env, array) : 0;
    jsize offset = firstArg ? 1 : 0;
    char **result = (char **)calloc((size_t)(len + offset + 1), sizeof(char *));
    if (!result) return NULL;
    if (firstArg) {
        result[0] = strdup(firstArg);
    }
    for (jsize i = 0; i < len; i++) {
        jstring jstr = (jstring)(*env)->GetObjectArrayElement(env, array, i);
        if (jstr) {
            const char *utf = (*env)->GetStringUTFChars(env, jstr, NULL);
            result[i + offset] = utf ? strdup(utf) : strdup("");
            if (utf) (*env)->ReleaseStringUTFChars(env, jstr, utf);
            (*env)->DeleteLocalRef(env, jstr);
        } else {
            result[i + offset] = strdup("");
        }
    }
    result[len + offset] = NULL;
    return result;
}

static void freeCArray(char **arr) {
    if (!arr) return;
    for (int i = 0; arr[i] != NULL; i++) {
        free(arr[i]);
    }
    free(arr);
}

static void closeInheritedFds(int keepFd) {
    DIR *dir = opendir("/proc/self/fd");
    if (dir) {
        int dirFd = dirfd(dir);
        struct dirent *entry;
        while ((entry = readdir(dir)) != NULL) {
            char *endPtr = NULL;
            long fd = strtol(entry->d_name, &endPtr, 10);
            if (endPtr != entry->d_name && *endPtr == '\0' && fd > 2 && fd != dirFd && fd != keepFd) {
                close((int)fd);
            }
        }
        closedir(dir);
    } else {
        for (int fd = 3; fd < 1024; fd++) {
            if (fd != keepFd) close(fd);
        }
    }
}

JNIEXPORT jintArray JNICALL
Java_com_terminal4android_terminal_PtyBridge_createSubprocess(
    JNIEnv *env,
    jclass clazz,
    jstring cmdJ,
    jstring cwdJ,
    jobjectArray argsJ,
    jobjectArray envVarsJ,
    jint rows,
    jint cols
) {
    (void)clazz;
    const char *cmd = (*env)->GetStringUTFChars(env, cmdJ, NULL);
    const char *cwd = (*env)->GetStringUTFChars(env, cwdJ, NULL);
    char **argv = jstringArrayToC(env, argsJ, cmd);
    char **envp = jstringArrayToC(env, envVarsJ, NULL);

    int ptm = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (ptm < 0) {
        LOGE("posix_openpt failed: %s", strerror(errno));
        goto fail;
    }

    if (grantpt(ptm) != 0 || unlockpt(ptm) != 0) {
        LOGE("grantpt/unlockpt failed: %s", strerror(errno));
        close(ptm);
        goto fail;
    }

    char ptsName[128];
    if (ptsname_r(ptm, ptsName, sizeof(ptsName)) != 0) {
        LOGE("ptsname_r failed: %s", strerror(errno));
        close(ptm);
        goto fail;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ioctl(ptm, TIOCSWINSZ, &ws);

    struct termios tios;
    if (tcgetattr(ptm, &tios) == 0) {
        tios.c_iflag |= IUTF8;
        tcsetattr(ptm, TCSANOW, &tios);
    }

    pid_t pid = fork();
    if (pid < 0) {
        LOGE("fork failed: %s", strerror(errno));
        close(ptm);
        goto fail;
    }

    if (pid == 0) {
        sigset_t signals;
        sigemptyset(&signals);
        sigprocmask(SIG_SETMASK, &signals, NULL);

        signal(SIGCHLD, SIG_DFL);
        signal(SIGHUP, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGALRM, SIG_DFL);
        signal(SIGTERM, SIG_DFL);

        close(ptm);

        if (setsid() < 0) _exit(126);

        int pts = open(ptsName, O_RDWR);
        if (pts < 0) _exit(126);

        ioctl(pts, TIOCSCTTY, 0);
        ioctl(pts, TIOCSWINSZ, &ws);

        dup2(pts, STDIN_FILENO);
        dup2(pts, STDOUT_FILENO);
        dup2(pts, STDERR_FILENO);
        if (pts > STDERR_FILENO) close(pts);

        closeInheritedFds(-1);

        if (cwd && cwd[0] != '\0') {
            if (chdir(cwd) != 0) {
                chdir("/");
            }
        }

        execve(cmd, argv, envp);
        dprintf(STDERR_FILENO, "Failed to execute %s: %s\n", cmd, strerror(errno));
        _exit(127);
    }

    (*env)->ReleaseStringUTFChars(env, cmdJ, cmd);
    (*env)->ReleaseStringUTFChars(env, cwdJ, cwd);
    freeCArray(argv);
    freeCArray(envp);

    jint res[2] = { (jint)ptm, (jint)pid };
    jintArray out = (*env)->NewIntArray(env, 2);
    if (out) (*env)->SetIntArrayRegion(env, out, 0, 2, res);
    return out;

fail:
    (*env)->ReleaseStringUTFChars(env, cmdJ, cmd);
    (*env)->ReleaseStringUTFChars(env, cwdJ, cwd);
    freeCArray(argv);
    freeCArray(envp);
    return NULL;
}

JNIEXPORT void JNICALL
Java_com_terminal4android_terminal_PtyBridge_setPtyWindowSize(
    JNIEnv *env,
    jclass clazz,
    jint fd,
    jint rows,
    jint cols
) {
    (void)env;
    (void)clazz;
    if (fd < 0) return;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ioctl(fd, TIOCSWINSZ, &ws);
}

JNIEXPORT jint JNICALL
Java_com_terminal4android_terminal_PtyBridge_waitFor(
    JNIEnv *env,
    jclass clazz,
    jint pid
) {
    (void)env;
    (void)clazz;
    int status = 0;
    pid_t r;
    do {
        r = waitpid((pid_t)pid, &status, 0);
    } while (r == -1 && errno == EINTR);

    if (r == -1) return -1;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_terminal4android_terminal_PtyBridge_hangupProcess(
    JNIEnv *env,
    jclass clazz,
    jint pid
) {
    (void)env;
    (void)clazz;
    if (pid <= 0) return;
    kill(-(pid_t)pid, SIGHUP);
    kill((pid_t)pid, SIGHUP);
}

JNIEXPORT void JNICALL
Java_com_terminal4android_terminal_PtyBridge_closeFd(
    JNIEnv *env,
    jclass clazz,
    jint fd
) {
    (void)env;
    (void)clazz;
    if (fd >= 0) close(fd);
}

JNIEXPORT jint JNICALL
Java_com_terminal4android_terminal_PtyBridge_createUnixServer(
    JNIEnv *env,
    jclass clazz,
    jstring pathJ
) {
    (void)clazz;
    const char *path = (*env)->GetStringUTFChars(env, pathJ, NULL);
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        LOGE("createUnixServer socket failed: %s", strerror(errno));
        (*env)->ReleaseStringUTFChars(env, pathJ, path);
        return -1;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    if (strlen(path) >= sizeof(addr.sun_path)) {
        close(fd);
        (*env)->ReleaseStringUTFChars(env, pathJ, path);
        return -1;
    }
    strncpy(addr.sun_path, path, sizeof(addr.sun_path) - 1);
    unlink(path);

    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(fd, 16) < 0) {
        LOGE("createUnixServer bind/listen failed: %s", strerror(errno));
        close(fd);
        (*env)->ReleaseStringUTFChars(env, pathJ, path);
        return -1;
    }

    (*env)->ReleaseStringUTFChars(env, pathJ, path);
    return (jint)fd;
}

JNIEXPORT jint JNICALL
Java_com_terminal4android_terminal_PtyBridge_acceptClient(
    JNIEnv *env,
    jclass clazz,
    jint serverFd
) {
    (void)env;
    (void)clazz;
    int client;
    do {
        client = accept(serverFd, NULL, NULL);
    } while (client < 0 && errno == EINTR);
    return (jint)client;
}

JNIEXPORT jintArray JNICALL
Java_com_terminal4android_terminal_PtyBridge_recvExecutionFds(
    JNIEnv *env,
    jclass clazz,
    jint clientFd
) {
    (void)clazz;
    char dummy = 0;
    struct iovec iov = { .iov_base = &dummy, .iov_len = 1 };
    char cmsg_buf[CMSG_SPACE(sizeof(int) * 3)];
    memset(cmsg_buf, 0, sizeof(cmsg_buf));

    struct msghdr msg;
    memset(&msg, 0, sizeof(msg));
    msg.msg_iov = &iov;
    msg.msg_iovlen = 1;
    msg.msg_control = cmsg_buf;
    msg.msg_controllen = sizeof(cmsg_buf);

    ssize_t n;
    do {
        n = recvmsg(clientFd, &msg, 0);
    } while (n < 0 && errno == EINTR);

    if (n <= 0) return NULL;

    struct cmsghdr *cmsg = CMSG_FIRSTHDR(&msg);
    if (!cmsg || cmsg->cmsg_level != SOL_SOCKET || cmsg->cmsg_type != SCM_RIGHTS ||
        cmsg->cmsg_len < CMSG_LEN(sizeof(int) * 3)) {
        return NULL;
    }

    int fds[3];
    memcpy(fds, CMSG_DATA(cmsg), sizeof(fds));
    jint res[3] = { fds[0], fds[1], fds[2] };
    jintArray out = (*env)->NewIntArray(env, 3);
    if (out) (*env)->SetIntArrayRegion(env, out, 0, 3, res);
    return out;
}

JNIEXPORT jint JNICALL
Java_com_terminal4android_terminal_PtyBridge_spawnWithFds(
    JNIEnv *env,
    jclass clazz,
    jstring cmdJ,
    jstring cwdJ,
    jobjectArray argsJ,
    jobjectArray envVarsJ,
    jint inFd,
    jint outFd,
    jint errFd
) {
    (void)clazz;
    const char *cmd = (*env)->GetStringUTFChars(env, cmdJ, NULL);
    const char *cwd = (*env)->GetStringUTFChars(env, cwdJ, NULL);
    char **argv = jstringArrayToC(env, argsJ, cmd);
    char **envp = jstringArrayToC(env, envVarsJ, NULL);

    pid_t pid = fork();
    if (pid < 0) {
        (*env)->ReleaseStringUTFChars(env, cmdJ, cmd);
        (*env)->ReleaseStringUTFChars(env, cwdJ, cwd);
        freeCArray(argv);
        freeCArray(envp);
        return -1;
    }

    if (pid == 0) {
        sigset_t signals;
        sigemptyset(&signals);
        sigprocmask(SIG_SETMASK, &signals, NULL);

        signal(SIGCHLD, SIG_DFL);
        signal(SIGHUP, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGTERM, SIG_DFL);

        int d0 = dup(inFd);
        int d1 = dup(outFd);
        int d2 = dup(errFd);
        if (d0 >= 0) dup2(d0, STDIN_FILENO);
        if (d1 >= 0) dup2(d1, STDOUT_FILENO);
        if (d2 >= 0) dup2(d2, STDERR_FILENO);

        closeInheritedFds(-1);

        if (cwd && cwd[0] != '\0') {
            if (chdir(cwd) != 0) chdir("/");
        }

        execve(cmd, argv, envp);
        dprintf(STDERR_FILENO, "sudo: failed to exec %s: %s\n", cmd, strerror(errno));
        _exit(127);
    }

    (*env)->ReleaseStringUTFChars(env, cmdJ, cmd);
    (*env)->ReleaseStringUTFChars(env, cwdJ, cwd);
    freeCArray(argv);
    freeCArray(envp);
    return (jint)pid;
}

JNIEXPORT void JNICALL
Java_com_terminal4android_terminal_PtyBridge_signalProcess(
    JNIEnv *env,
    jclass clazz,
    jint pid,
    jint sig
) {
    (void)env;
    (void)clazz;
    if (pid > 0) {
        kill((pid_t)pid, sig);
    }
}
