#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static char **to_c_string_array(JNIEnv *env, jobjectArray array) {
    if (!array) return NULL;
    jsize len = (*env)->GetArrayLength(env, array);
    char **out = calloc((size_t)len + 1, sizeof(char *));
    if (!out) return NULL;
    for (jsize i = 0; i < len; ++i) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, array, i);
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

static void free_c_string_array(char **arr) {
    if (!arr) return;
    for (size_t i = 0; arr[i] != NULL; ++i) {
        free(arr[i]);
    }
    free(arr);
}

JNIEXPORT jintArray JNICALL
Java_id_narutama_devkit_core_runtimetermux_standalone_NativePty_spawnPty(
    JNIEnv *env,
    jclass clazz,
    jstring jExecutable,
    jobjectArray jArgv,
    jobjectArray jEnvp,
    jstring jCwd,
    jint cols,
    jint rows
) {
    (void)clazz;
    const char *executable = (*env)->GetStringUTFChars(env, jExecutable, NULL);
    const char *cwd = (*env)->GetStringUTFChars(env, jCwd, NULL);
    char **argv = to_c_string_array(env, jArgv);
    char **envp = to_c_string_array(env, jEnvp);

    int master_fd = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
    if (master_fd < 0) {
        goto fail;
    }
    if (grantpt(master_fd) != 0 || unlockpt(master_fd) != 0) {
        close(master_fd);
        goto fail;
    }
    char slave_name[128];
    if (ptsname_r(master_fd, slave_name, sizeof(slave_name)) != 0) {
        close(master_fd);
        goto fail;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ioctl(master_fd, TIOCSWINSZ, &ws);

    pid_t pid = fork();
    if (pid < 0) {
        close(master_fd);
        goto fail;
    }
    if (pid == 0) {
        /* Child process */
        close(master_fd);
        setsid();
        int slave_fd = open(slave_name, O_RDWR);
        if (slave_fd < 0) _exit(126);
        ioctl(slave_fd, TIOCSCTTY, 0);
        ioctl(slave_fd, TIOCSWINSZ, &ws);

        dup2(slave_fd, STDIN_FILENO);
        dup2(slave_fd, STDOUT_FILENO);
        dup2(slave_fd, STDERR_FILENO);
        if (slave_fd > STDERR_FILENO) close(slave_fd);

        if (cwd && cwd[0] != '\0') {
            if (chdir(cwd) != 0) _exit(126);
        }
        /* Reset signals to default */
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGTERM, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);

        execve(executable, argv, envp);
        _exit(127);
    }

    free_c_string_array(argv);
    free_c_string_array(envp);
    (*env)->ReleaseStringUTFChars(env, jExecutable, executable);
    (*env)->ReleaseStringUTFChars(env, jCwd, cwd);

    jintArray result = (*env)->NewIntArray(env, 2);
    if (result) {
        jint pair[2] = {master_fd, (jint)pid};
        (*env)->SetIntArrayRegion(env, result, 0, 2, pair);
    } else {
        close(master_fd);
        kill(-pid, SIGKILL);
        waitpid(pid, NULL, 0);
    }
    return result;

fail:
    free_c_string_array(argv);
    free_c_string_array(envp);
    if (executable) (*env)->ReleaseStringUTFChars(env, jExecutable, executable);
    if (cwd) (*env)->ReleaseStringUTFChars(env, jCwd, cwd);
    return NULL;
}

JNIEXPORT jint JNICALL
Java_id_narutama_devkit_core_runtimetermux_standalone_NativePty_resizePty(
    JNIEnv *env, jclass clazz, jint fd, jint pid, jint cols, jint rows
) {
    (void)env;
    (void)clazz;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    int rc = ioctl(fd, TIOCSWINSZ, &ws);
    if (pid > 0) {
        kill(-pid, SIGWINCH);
    }
    return rc;
}

JNIEXPORT jint JNICALL
Java_id_narutama_devkit_core_runtimetermux_standalone_NativePty_killProcessGroup(
    JNIEnv *env, jclass clazz, jint pid, jint sig
) {
    (void)env;
    (void)clazz;
    if (pid <= 0) return -1;
    return kill(-pid, sig);
}

JNIEXPORT jint JNICALL
Java_id_narutama_devkit_core_runtimetermux_standalone_NativePty_waitPid(
    JNIEnv *env, jclass clazz, jint pid, jboolean blocking
) {
    (void)env;
    (void)clazz;
    if (pid <= 0) return -1;
    int status = 0;
    pid_t res = waitpid((pid_t)pid, &status, blocking ? 0 : WNOHANG);
    if (res <= 0) return -1;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 0;
}

JNIEXPORT jint JNICALL
Java_id_narutama_devkit_core_runtimetermux_standalone_NativePty_closeFd(
    JNIEnv *env, jclass clazz, jint fd
) {
    (void)env;
    (void)clazz;
    return fd >= 0 ? close(fd) : 0;
}
