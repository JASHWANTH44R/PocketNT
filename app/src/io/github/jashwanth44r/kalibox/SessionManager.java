package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** Process-wide registry of active KaliBox terminal tabs. */
final class SessionManager {
    private static SessionManager instance;

    private final List<TerminalSession> sessions = new ArrayList<>();
    private Process desktopProcess;
    private int nextId = 1;
    private int activeIndex = 0;

    static synchronized SessionManager get() {
        if (instance == null) instance = new SessionManager();
        return instance;
    }

    private SessionManager() { }

    synchronized List<TerminalSession> list() {
        return new ArrayList<>(sessions);
    }

    synchronized int count() {
        return sessions.size();
    }

    synchronized TerminalSession active() {
        if (sessions.isEmpty()) return null;
        if (activeIndex < 0 || activeIndex >= sessions.size()) activeIndex = 0;
        return sessions.get(activeIndex);
    }

    synchronized int activeIndex() {
        return activeIndex;
    }

    synchronized void setActive(TerminalSession s) {
        int i = sessions.indexOf(s);
        if (i >= 0) activeIndex = i;
    }

    synchronized void setDesktopProcess(Process p) {
        if (desktopProcess != null && desktopProcess != p) desktopProcess.destroyForcibly();
        desktopProcess = p;
    }

    synchronized boolean hasDesktopProcess() {
        return desktopProcess != null && desktopProcess.isAlive();
    }

    synchronized void stopDesktopProcess() {
        if (desktopProcess != null) {
            desktopProcess.destroy();
            desktopProcess.destroyForcibly();
            desktopProcess = null;
        }
    }

    synchronized TerminalSession ensureDefault(Context ctx) {
        if (!sessions.isEmpty()) return active();
        return create(ctx, "Kali", null);
    }

    synchronized TerminalSession create(Context ctx, String title, String command) {
        int id = nextId++;
        TerminalSession s = new TerminalSession(ctx, id, title != null ? title : "Kali " + id, command);
        sessions.add(s);
        activeIndex = sessions.size() - 1;
        startService(ctx);
        return s;
    }

    synchronized void close(Context ctx, TerminalSession s) {
        int idx = sessions.indexOf(s);
        if (idx < 0) return;
        s.destroy();
        sessions.remove(idx);
        if (activeIndex >= sessions.size()) activeIndex = Math.max(0, sessions.size() - 1);
        if (sessions.isEmpty() && !hasDesktopProcess()) stopService(ctx);
        else startService(ctx);
    }

    synchronized void stopAll(Context ctx) {
        stopDesktopProcess();
        for (TerminalSession s : sessions) s.destroy();
        sessions.clear();
        activeIndex = 0;
        stopService(ctx);
    }

    static void startService(Context ctx) {
        Intent i = new Intent(ctx, SessionService.class).setAction(SessionService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) { }
    }

    static void stopService(Context ctx) {
        Intent i = new Intent(ctx, SessionService.class).setAction(SessionService.ACTION_STOP);
        try {
            ctx.startService(i);
        } catch (Throwable ignored) { }
    }
}
