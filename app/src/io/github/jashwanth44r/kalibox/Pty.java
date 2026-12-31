package io.github.jashwanth44r.kalibox;

/** Native JNI bridge to libkalibox_pty.so for real POSIX pseudo-terminals. */
final class Pty {
    static {
        System.loadLibrary("kalibox_pty");
    }

    private Pty() { }

    /** Returns {masterFd, childPid}, or null on failure. */
    static native int[] createSubprocess(String cmd, String[] args, String[] env, String cwd, int rows, int cols);

    static native void setPtyWindowSize(int fd, int rows, int cols);

    static native int waitFor(int pid);

    static native void hangupProcessGroup(int pid);

    static native void killProcessGroup(int pid, int sig);

    static native void closeFd(int fd);
}
