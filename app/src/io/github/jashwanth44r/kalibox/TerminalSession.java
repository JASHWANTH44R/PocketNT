package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Holds a single live PRoot Kali shell connected over a native POSIX PTY. */
final class TerminalSession {
    interface Listener {
        void onOutput();
        void onTitleChanged(String title);
        void onExited(int code);
    }

    final int id;
    final TerminalBuffer buffer;
    private final Context appCtx;
    private final String initialCommand;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService writer;

    private String tabTitle;
    private volatile Listener listener;
    private volatile int masterFd = -1;
    private volatile int childPid = -1;
    private volatile boolean alive;
    private volatile int exitCode;
    private FileOutputStream ptyOut;
    private ParcelFileDescriptor pfd;

    TerminalSession(Context ctx, int id, String tabTitle, String initialCommand) {
        this.appCtx = ctx.getApplicationContext();
        this.id = id;
        this.tabTitle = tabTitle != null ? tabTitle : "Kali " + id;
        this.initialCommand = initialCommand;
        this.buffer = new TerminalBuffer(28, 80, 5000);
        this.buffer.setReplySink(new TerminalBuffer.ReplySink() {
            @Override public void send(byte[] bytes) { write(bytes); }
            @Override public void onTitle(String title) {
                TerminalSession.this.tabTitle = title;
                main.post(() -> {
                    Listener l = listener;
                    if (l != null) l.onTitleChanged(title);
                });
            }
        });
    }

    String getTitle() { return tabTitle; }
    boolean isAlive() { return alive; }
    int getExitCode() { return exitCode; }

    void setListener(Listener l) {
        this.listener = l;
    }

    void start(int rows, int cols) {
        if (alive) return;
        buffer.resize(rows, cols);
        String[] args = KaliEnv.buildProotArgs(appCtx, initialCommand);
        String[] env = KaliEnv.buildProotEnv(appCtx);
        String cwd = appCtx.getFilesDir().getAbsolutePath();

        int[] res = Pty.createSubprocess(args[0], args, env, cwd, rows, cols);
        if (res == null || res.length < 2) {
            buffer.appendString("\r\n[KaliBox] Failed to start PRoot (" + args[0] + ")\r\n");
            exitCode = -1;
            alive = false;
            notifyExit(-1);
            return;
        }
        masterFd = res[0];
        childPid = res[1];
        alive = true;
        writer = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "kalibox-pty-w-" + id);
            t.setDaemon(true);
            return t;
        });
        pfd = ParcelFileDescriptor.adoptFd(masterFd);
        ptyOut = new FileOutputStream(pfd.getFileDescriptor());

        FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
        Thread reader = new Thread(() -> readLoop(in), "kalibox-pty-read-" + id);
        reader.setDaemon(true);
        reader.start();

        int pid = childPid;
        Thread waiter = new Thread(() -> {
            int code = Pty.waitFor(pid);
            alive = false;
            exitCode = code;
            closeQuietly();
            buffer.appendString("\r\n" + appCtx.getString(R.string.term_exited, code) + "\r\n");
            notifyOutput();
            notifyExit(code);
        }, "kalibox-pty-wait-" + id);
        waiter.setDaemon(true);
        waiter.start();
    }

    void restart() {
        stop();
        buffer.reset();
        start(buffer.getRows(), buffer.getCols());
    }

    void resize(int rows, int cols) {
        buffer.resize(rows, cols);
        int fd = masterFd;
        if (alive && fd >= 0) {
            try {
                Pty.setPtyWindowSize(fd, rows, cols);
            } catch (Throwable ignored) { }
        }
    }

    void write(String s) {
        write(s.getBytes(StandardCharsets.UTF_8));
    }

    void write(byte[] bytes) {
        ExecutorService w = writer;
        if (!alive || w == null || w.isShutdown() || bytes == null || bytes.length == 0) return;
        byte[] copy = bytes.clone();
        try {
            w.execute(() -> {
                try {
                    synchronized (TerminalSession.this) {
                        if (ptyOut != null) {
                            ptyOut.write(copy);
                            ptyOut.flush();
                        }
                    }
                } catch (IOException e) {
                    Log.d(KaliEnv.TAG, "pty write: " + e);
                }
            });
        } catch (Throwable ignored) { }
    }

    void stop() {
        int pid = childPid;
        alive = false;
        childPid = -1;
        if (pid > 0) {
            Pty.hangupProcessGroup(pid);
            Pty.killProcessGroup(pid, 9);
        }
        closeQuietly();
    }

    void destroy() {
        stop();
        buffer.close();
    }

    private void readLoop(FileInputStream in) {
        byte[] buf = new byte[16384];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                buffer.appendBytes(buf, 0, n);
                notifyOutput();
            }
        } catch (IOException ignored) {
        }
    }

    private synchronized void closeQuietly() {
        masterFd = -1;
        ptyOut = null;
        if (writer != null) {
            writer.shutdownNow();
            writer = null;
        }
        if (pfd != null) {
            try {
                pfd.close();
            } catch (IOException ignored) { }
            pfd = null;
        }
    }

    private void notifyOutput() {
        main.post(() -> {
            Listener l = listener;
            if (l != null) l.onOutput();
        });
    }

    private void notifyExit(int code) {
        main.post(() -> {
            Listener l = listener;
            if (l != null) l.onExited(code);
        });
    }
}
