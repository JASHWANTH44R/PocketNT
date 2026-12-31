#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static void set_winsize(int fd, int rows, int cols) {
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ioctl(fd, TIOCSWINSZ, &ws);
}

static char **jarray_to_cargv(JNIEnv *env, jobjectArray arr) {
    if (!arr) return NULL;
    jsize n = (*env)->GetArrayLength(env, arr);
    char **out = calloc((size_t)n + 1, sizeof(char *));
    if (!out) return NULL;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, arr, i);
        if (!s) continue;
        const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
        if (utf) {
            out[i] = strdup(utf);
            (*env)->ReleaseStringUTFChars(env, s, utf);
        }
        (*env)->DeleteLocalRef(env, s);
    }
    return out;
}

static void free_cargv(char **argv) {
    if (!argv) return;
    for (size_t i = 0; argv[i]; i++) free(argv[i]);
    free(argv);
}

static int wait_child(pid_t pid) {
    int status = 0;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno == EINTR) continue;
        return -1;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

/* Returns int[2] = { masterFd, childPid }, or null on error. */
JNIEXPORT jintArray JNICALL
Java_io_github_jashwanth44r_kalibox_Pty_createSubprocess(
    JNIEnv *env, jclass cls,
    jstring jcmd, jobjectArray jargs, jobjectArray jenv,
    jstring jcwd, jint rows, jint cols) {
    (void)cls;
    const char *cmd = (*env)->GetStringUTFChars(env, jcmd, NULL);
    const char *cwd = jcwd ? (*env)->GetStringUTFChars(env, jcwd, NULL) : NULL;
    char **argv = jarray_to_cargv(env, jargs);
    char **envp = jarray_to_cargv(env, jenv);

    int master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0 || grantpt(master) < 0 || unlockpt(master) < 0) {
        if (master >= 0) close(master);
        free_cargv(argv);
        free_cargv(envp);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        return NULL;
    }

    char slave_name[128];
    if (ptsname_r(master, slave_name, sizeof(slave_name)) != 0) {
        close(master);
        free_cargv(argv);
        free_cargv(envp);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        return NULL;
    }

    set_winsize(master, rows, cols);

    pid_t pid = fork();
    if (pid < 0) {
        close(master);
        free_cargv(argv);
        free_cargv(envp);
        (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        return NULL;
    }

    if (pid == 0) {
        /* Child process */
        sigset_t set;
        sigemptyset(&set);
        sigprocmask(SIG_SETMASK, &set, NULL);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGTERM, SIG_DFL);

        close(master);
        setsid();

        int slave = open(slave_name, O_RDWR);
        if (slave < 0) _exit(126);
        ioctl(slave, TIOCSCTTY, 0);

        struct termios tio;
        if (tcgetattr(slave, &tio) == 0) {
            tio.c_iflag |= IUTF8;
            tio.c_lflag |= ISIG | ICANON | ECHO | ECHOE | ECHOK | IEXTEN;
            tcsetattr(slave, TCSANOW, &tio);
        }
        set_winsize(slave, rows, cols);

        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);

        /* Close inherited high fds (except 0,1,2) so PRoot/child stays clean. */
        int maxfd = (int)sysconf(_SC_OPEN_MAX);
        if (maxfd < 0 || maxfd > 1024) maxfd = 1024;
        for (int fd = 3; fd < maxfd; fd++) close(fd);

        if (cwd && cwd[0]) {
            if (chdir(cwd) != 0) {
                /* keep current directory if requested cwd is missing */
            }
        }

        if (envp) {
            clearenv();
            for (size_t i = 0; envp[i]; i++) putenv(envp[i]);
        }

        execv(cmd, argv);
        _exit(127);
    }

    free_cargv(argv);
    free_cargv(envp);
    (*env)->ReleaseStringUTFChars(env, jcmd, cmd);
    if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);

    jintArray res = (*env)->NewIntArray(env, 2);
    if (!res) {
        close(master);
        kill(pid, SIGHUP);
        return NULL;
    }
    jint vals[2] = { master, (jint)pid };
    (*env)->SetIntArrayRegion(env, res, 0, 2, vals);
    return res;
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_Pty_setPtyWindowSize(
    JNIEnv *env, jclass cls, jint fd, jint rows, jint cols) {
    (void)env;
    (void)cls;
    if (fd >= 0) set_winsize(fd, rows, cols);
}

JNIEXPORT jint JNICALL
Java_io_github_jashwanth44r_kalibox_Pty_waitFor(
    JNIEnv *env, jclass cls, jint pid) {
    (void)env;
    (void)cls;
    return pid > 0 ? (jint)wait_child((pid_t)pid) : -1;
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_Pty_hangupProcessGroup(
    JNIEnv *env, jclass cls, jint pid) {
    (void)env;
    (void)cls;
    if (pid > 0) {
        kill(-pid, SIGHUP);
        kill(pid, SIGHUP);
    }
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_Pty_killProcessGroup(
    JNIEnv *env, jclass cls, jint pid, jint sig) {
    (void)env;
    (void)cls;
    if (pid > 0) {
        kill(-pid, sig);
        kill(pid, sig);
    }
}

JNIEXPORT void JNICALL
Java_io_github_jashwanth44r_kalibox_Pty_closeFd(
    JNIEnv *env, jclass cls, jint fd) {
    (void)env;
    (void)cls;
    if (fd >= 0) close(fd);
}
