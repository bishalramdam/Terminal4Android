#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <termios.h>
#include <unistd.h>

static volatile sig_atomic_t g_got_sig = 0;

static void on_signal(int sig) {
    g_got_sig = sig;
}

static int connect_sudo_socket(const char *sock_path) {
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    if (strlen(sock_path) >= sizeof(addr.sun_path)) {
        close(fd);
        errno = ENAMETOOLONG;
        return -1;
    }
    strncpy(addr.sun_path, sock_path, sizeof(addr.sun_path) - 1);

    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        int saved = errno;
        close(fd);
        errno = saved;
        return -1;
    }
    return fd;
}

static int write_all(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    size_t off = 0;
    while (off < len) {
        ssize_t n = write(fd, p + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        off += (size_t)n;
    }
    return 0;
}

static ssize_t read_line(int fd, char *buf, size_t cap) {
    size_t pos = 0;
    while (pos + 1 < cap) {
        char c = 0;
        ssize_t n = read(fd, &c, 1);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) break;
        if (c == '\n') break;
        if (c != '\r') buf[pos++] = c;
    }
    buf[pos] = '\0';
    return (ssize_t)pos;
}

static int prompt_password(const char *user, char *out, size_t cap) {
    int tty_fd = open("/dev/tty", O_RDWR);
    int close_tty = 1;
    if (tty_fd < 0) {
        tty_fd = STDIN_FILENO;
        close_tty = 0;
    }

    struct termios old_tios, new_tios;
    int has_tios = (tcgetattr(tty_fd, &old_tios) == 0);
    if (has_tios) {
        new_tios = old_tios;
        new_tios.c_lflag &= ~(ECHO);
        tcsetattr(tty_fd, TCSANOW, &new_tios);
    }

    char prompt[128];
    snprintf(prompt, sizeof(prompt), "[sudo] password for %s: ", user);
    write_all(tty_fd, prompt, strlen(prompt));

    size_t pos = 0;
    while (pos + 1 < cap) {
        char c = 0;
        ssize_t n = read(tty_fd, &c, 1);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) {
                if (g_got_sig) break;
                continue;
            }
            break;
        }
        if (c == '\n' || c == '\r') break;
        out[pos++] = c;
    }
    out[pos] = '\0';

    write_all(tty_fd, "\n", 1);
    if (has_tios) {
        tcsetattr(tty_fd, TCSANOW, &old_tios);
    }
    if (close_tty) close(tty_fd);

    if (g_got_sig) return -1;
    return 0;
}

static int send_request_and_read(
    const char *sock_path,
    const char *line,
    char *reply,
    size_t reply_cap
) {
    int fd = connect_sudo_socket(sock_path);
    if (fd < 0) return -1;
    if (write_all(fd, line, strlen(line)) < 0) {
        close(fd);
        return -1;
    }
    ssize_t n = read_line(fd, reply, reply_cap);
    close(fd);
    return n >= 0 ? 0 : -1;
}

static int send_fds(int sock_fd, int fd0, int fd1, int fd2) {
    char dummy = 'F';
    struct iovec iov = { .iov_base = &dummy, .iov_len = 1 };
    char cmsg_buf[CMSG_SPACE(sizeof(int) * 3)];
    memset(cmsg_buf, 0, sizeof(cmsg_buf));

    struct msghdr msg;
    memset(&msg, 0, sizeof(msg));
    msg.msg_iov = &iov;
    msg.msg_iovlen = 1;
    msg.msg_control = cmsg_buf;
    msg.msg_controllen = sizeof(cmsg_buf);

    struct cmsghdr *cmsg = CMSG_FIRSTHDR(&msg);
    cmsg->cmsg_level = SOL_SOCKET;
    cmsg->cmsg_type = SCM_RIGHTS;
    cmsg->cmsg_len = CMSG_LEN(sizeof(int) * 3);
    int fds[3] = { fd0, fd1, fd2 };
    memcpy(CMSG_DATA(cmsg), fds, sizeof(fds));

    ssize_t sent;
    do {
        sent = sendmsg(sock_fd, &msg, 0);
    } while (sent < 0 && errno == EINTR);
    return sent > 0 ? 0 : -1;
}

static void print_usage(void) {
    fprintf(stderr,
        "usage: sudo [-h | -k | -v] [-n] [-i | -s] [command [arg ...]]\n"
        "  -h  show this help message\n"
        "  -k  invalidate cached sudo timestamp\n"
        "  -v  validate and extend sudo timestamp\n"
        "  -n  non-interactive mode; fail if password is required\n"
        "  -s  run root shell\n"
        "  -i  run root login shell\n"
    );
}

int main(int argc, char **argv) {
    const char *sock_path = getenv("T4A_SUDO_SOCK");
    const char *token = getenv("T4A_SUDO_TOKEN");
    const char *user = getenv("T4A_SUDO_USER");
    const char *distro = getenv("T4A_DISTRO");
    const char *shell_env = getenv("SHELL");
    if (!user || !user[0]) user = "user";
    if (!distro || !distro[0]) distro = "alpine";
    const char *root_shell = (shell_env && shell_env[0]) ? shell_env : "/bin/sh";

    int flag_k = 0, flag_v = 0, flag_n = 0, flag_s = 0, flag_i = 0;
    int cmd_idx = 1;

    while (cmd_idx < argc && argv[cmd_idx][0] == '-' && argv[cmd_idx][1] != '\0') {
        const char *arg = argv[cmd_idx];
        if (strcmp(arg, "--") == 0) {
            cmd_idx++;
            break;
        }
        if (strcmp(arg, "-h") == 0 || strcmp(arg, "--help") == 0) {
            print_usage();
            return 0;
        } else if (strcmp(arg, "-k") == 0 || strcmp(arg, "--reset-timestamp") == 0) {
            flag_k = 1;
        } else if (strcmp(arg, "-v") == 0 || strcmp(arg, "--validate") == 0) {
            flag_v = 1;
        } else if (strcmp(arg, "-n") == 0 || strcmp(arg, "--non-interactive") == 0) {
            flag_n = 1;
        } else if (strcmp(arg, "-s") == 0 || strcmp(arg, "--shell") == 0) {
            flag_s = 1;
        } else if (strcmp(arg, "-i") == 0 || strcmp(arg, "--login") == 0) {
            flag_i = 1;
        } else {
            fprintf(stderr, "sudo: unknown option '%s'\n", arg);
            print_usage();
            return 1;
        }
        cmd_idx++;
    }

    if (!sock_path || !token) {
        fprintf(stderr, "sudo: authentication service unavailable\n");
        return 1;
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = on_signal;
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGTERM, &sa, NULL);

    char req[1536];
    char reply[512];

    if (flag_k) {
        snprintf(req, sizeof(req), "RESET\t%s\n", token);
        send_request_and_read(sock_path, req, reply, sizeof(reply));
        if (cmd_idx >= argc && !flag_v && !flag_s && !flag_i) {
            return 0;
        }
    }

    if (!flag_v && !flag_s && !flag_i && cmd_idx >= argc) {
        print_usage();
        return 1;
    }

    snprintf(req, sizeof(req), "CHECK\t%s\n", token);
    if (send_request_and_read(sock_path, req, reply, sizeof(reply)) < 0) {
        fprintf(stderr, "sudo: unable to reach authentication service\n");
        return 1;
    }

    if (strncmp(reply, "OK", 2) != 0) {
        if (flag_n) {
            fprintf(stderr, "sudo: a password is required\n");
            return 1;
        }

        int authed = 0;
        for (int attempt = 0; attempt < 3; attempt++) {
            char password[256];
            memset(password, 0, sizeof(password));
            if (prompt_password(user, password, sizeof(password)) < 0) {
                memset(password, 0, sizeof(password));
                return 1;
            }
            snprintf(req, sizeof(req), "VERIFY\t%s\t%s\t%s\n", token, password, distro);
            memset(password, 0, sizeof(password));

            if (send_request_and_read(sock_path, req, reply, sizeof(reply)) < 0) {
                fprintf(stderr, "sudo: authentication service error\n");
                return 1;
            }
            if (strncmp(reply, "OK", 2) == 0) {
                authed = 1;
                break;
            }
            if (strncmp(reply, "LOCKED\t", 7) == 0) {
                fprintf(stderr, "sudo: %s\n", reply + 7);
                return 1;
            }
            fprintf(stderr, "Sorry, try again.\n");
        }
        if (!authed) {
            fprintf(stderr, "sudo: 3 incorrect password attempts\n");
            return 1;
        }
    }

    if (flag_v && !flag_s && !flag_i && cmd_idx >= argc) {
        return 0;
    }

    // Build command argv to run under proot -0
    char cwd[1024];
    if (flag_i) {
        snprintf(cwd, sizeof(cwd), "/root");
    } else if (!getcwd(cwd, sizeof(cwd))) {
        snprintf(cwd, sizeof(cwd), "/");
    }

    int exec_fd = connect_sudo_socket(sock_path);
    if (exec_fd < 0) {
        fprintf(stderr, "sudo: failed to open execution channel\n");
        return 1;
    }

    char *default_shell_args[3];
    int target_argc = 0;
    char **target_argv = NULL;

    if (flag_i) {
        default_shell_args[0] = (char *)root_shell;
        default_shell_args[1] = "-l";
        default_shell_args[2] = NULL;
        target_argc = 2;
        target_argv = default_shell_args;
    } else if (flag_s && cmd_idx >= argc) {
        default_shell_args[0] = (char *)root_shell;
        default_shell_args[1] = NULL;
        target_argc = 1;
        target_argv = default_shell_args;
    } else if (flag_s) {
        // sudo -s <cmd>
        int remain = argc - cmd_idx;
        target_argv = (char **)calloc((size_t)(remain + 3), sizeof(char *));
        target_argv[0] = (char *)root_shell;
        target_argv[1] = "-c";
        // Join command string
        size_t total = 1;
        for (int i = cmd_idx; i < argc; i++) total += strlen(argv[i]) + 1;
        char *joined = (char *)calloc(total, 1);
        for (int i = cmd_idx; i < argc; i++) {
            if (i > cmd_idx) strcat(joined, " ");
            strcat(joined, argv[i]);
        }
        target_argv[2] = joined;
        target_argc = 3;
    } else {
        target_argc = argc - cmd_idx;
        target_argv = &argv[cmd_idx];
    }

    const char *term = getenv("TERM");
    if (!term || !term[0]) term = "xterm-256color";

    // Header: EXEC\t<token>\t<cwd>\t<term>\t<argc>\t<distro>\n followed by <len>\n<arg>\n for each arg
    snprintf(req, sizeof(req), "EXEC\t%s\t%s\t%s\t%d\t%s\n", token, cwd, term, target_argc, distro);
    if (write_all(exec_fd, req, strlen(req)) < 0) {
        close(exec_fd);
        return 1;
    }
    for (int i = 0; i < target_argc; i++) {
        char line_hdr[32];
        size_t alen = strlen(target_argv[i]);
        snprintf(line_hdr, sizeof(line_hdr), "%zu\n", alen);
        if (write_all(exec_fd, line_hdr, strlen(line_hdr)) < 0 ||
            write_all(exec_fd, target_argv[i], alen) < 0 ||
            write_all(exec_fd, "\n", 1) < 0) {
            close(exec_fd);
            return 1;
        }
    }

    // Transfer stdin/stdout/stderr fds via SCM_RIGHTS
    if (send_fds(exec_fd, STDIN_FILENO, STDOUT_FILENO, STDERR_FILENO) < 0) {
        fprintf(stderr, "sudo: failed to pass terminal descriptors (%s)\n", strerror(errno));
        close(exec_fd);
        return 1;
    }

    // Wait for EXIT\t<code> while forwarding SIGINT/SIGTERM
    struct pollfd pfd = { .fd = exec_fd, .events = POLLIN, .revents = 0 };
    while (1) {
        int pr = poll(&pfd, 1, 200);
        if (g_got_sig) {
            write_all(exec_fd, "SIG\n", 4);
            g_got_sig = 0;
        }
        if (pr > 0) {
            if (read_line(exec_fd, reply, sizeof(reply)) < 0) {
                close(exec_fd);
                return 1;
            }
            if (strncmp(reply, "EXIT\t", 5) == 0) {
                int code = atoi(reply + 5);
                close(exec_fd);
                return code;
            }
            if (strncmp(reply, "ERR\t", 4) == 0) {
                fprintf(stderr, "sudo: %s\n", reply + 4);
                close(exec_fd);
                return 1;
            }
        }
    }
}
