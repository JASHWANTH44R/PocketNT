package io.github.jashwanth44r.kalibox;

import java.nio.charset.StandardCharsets;

/**
 * Thin JNI wrapper around libkalibox_term.so (thread-safe C++20 VT100/ANSI/xterm-256color
 * and 24-bit truecolor terminal engine with O(1) std::deque scrollback).
 */
final class TerminalBuffer {
    static {
        System.loadLibrary("kalibox_term");
    }

    static final int ATTR_BOLD = 1;
    static final int ATTR_DIM = 2;
    static final int ATTR_ITALIC = 4;
    static final int ATTR_UNDERLINE = 8;
    static final int ATTR_INVERSE = 16;
    static final int ATTR_STRIKE = 32;

    static final int DEFAULT_FG = 0xFFE2E8F0;
    static final int DEFAULT_BG = 0xFF0B1220;

    interface ReplySink {
        void send(byte[] bytes);
        default void onTitle(String title) { }
    }

    private long handle;
    private volatile ReplySink replySink;

    TerminalBuffer(int rows, int cols, int maxScrollback) {
        this.handle = nativeCreate(rows, cols, maxScrollback);
    }

    void setReplySink(ReplySink sink) {
        this.replySink = sink;
    }

    synchronized void close() {
        if (handle != 0) {
            nativeDestroy(handle);
            handle = 0;
        }
    }

    synchronized int getRows() { return handle == 0 ? 0 : nativeRows(handle); }
    synchronized int getCols() { return handle == 0 ? 0 : nativeCols(handle); }
    synchronized int getCursorRow() { return handle == 0 ? 0 : nativeCursorRow(handle); }
    synchronized int getCursorCol() { return handle == 0 ? 0 : nativeCursorCol(handle); }
    synchronized boolean isCursorVisible() { return handle != 0 && nativeCursorVisible(handle); }
    synchronized boolean isAppCursorKeys() { return handle != 0 && nativeAppCursorKeys(handle); }
    synchronized boolean isBracketedPaste() { return handle != 0 && nativeBracketedPaste(handle); }
    synchronized int scrollbackSize() { return handle == 0 ? 0 : nativeScrollbackSize(handle); }
    synchronized String getTitle() { return handle == 0 ? "Kali" : nativeTitle(handle); }

    synchronized void resize(int newRows, int newCols) {
        if (handle != 0) nativeResize(handle, newRows, newCols);
    }

    synchronized void reset() {
        if (handle != 0) nativeReset(handle);
    }

    synchronized void clearScreenKeepCursor() {
        if (handle != 0) nativeClearKeepCursor(handle);
    }

    void appendBytes(byte[] data, int offset, int length) {
        long h;
        synchronized (this) {
            h = handle;
            if (h == 0) return;
            // Native engine releases its own mutex before invoking dispatchReply/dispatchTitle.
            nativeAppendBytes(h, data, offset, length);
        }
    }

    void appendString(String s) {
        if (s == null || s.isEmpty()) return;
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        appendBytes(b, 0, b.length);
    }

    synchronized int readLine(int scrollOffsetFromBottom, int screenRow,
                              char[] outCh, int[] outFg, int[] outBg, byte[] outAttr) {
        if (handle == 0) return 0;
        return nativeReadLine(handle, scrollOffsetFromBottom, screenRow, outCh, outFg, outBg, outAttr);
    }

    synchronized String getVisibleText() { return handle == 0 ? "" : nativeVisibleText(handle); }
    synchronized String getAllText() { return handle == 0 ? "" : nativeAllText(handle); }

    @SuppressWarnings("unused") // Invoked from native/kalibox_term_jni.cpp
    private void dispatchReply(byte[] bytes) {
        ReplySink sink = replySink;
        if (sink != null) sink.send(bytes);
    }

    @SuppressWarnings("unused")
    private void dispatchTitle(String title) {
        ReplySink sink = replySink;
        if (sink != null) sink.onTitle(title);
    }

    private static native long nativeCreate(int rows, int cols, int maxScrollback);
    private static native void nativeDestroy(long handle);
    private static native int nativeRows(long handle);
    private static native int nativeCols(long handle);
    private static native int nativeCursorRow(long handle);
    private static native int nativeCursorCol(long handle);
    private static native boolean nativeCursorVisible(long handle);
    private static native boolean nativeAppCursorKeys(long handle);
    private static native boolean nativeBracketedPaste(long handle);
    private static native int nativeScrollbackSize(long handle);
    private static native String nativeTitle(long handle);
    private static native void nativeResize(long handle, int rows, int cols);
    private static native void nativeReset(long handle);
    private static native void nativeClearKeepCursor(long handle);
    private native void nativeAppendBytes(long handle, byte[] data, int offset, int length);
    private static native int nativeReadLine(long handle, int scrollOffset, int screenRow,
                                             char[] ch, int[] fg, int[] bg, byte[] attr);
    private static native String nativeVisibleText(long handle);
    private static native String nativeAllText(long handle);
}
