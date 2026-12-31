package io.github.jashwanth44r.kalibox;

/**
 * Thin JNI wrapper around libkalibox_vnc.so (Rust RFB 3.8 client engine + C JNI bridge).
 * Supports Raw, CopyRect, Hextile, Zlib, and DesktopSize pseudo-encoding over loopback.
 */
final class VncClient {
    static {
        System.loadLibrary("kalibox_vnc");
    }

    interface Listener {
        void onConnected(int width, int height, String desktopName);
        void onFramebufferUpdated();
        void onServerClipboard(String text);
        void onAuthRequired();
        void onDisconnected(String reason);
    }

    private final String host;
    private final int port;
    private final Listener listener;
    private final int[] dimBuf = new int[2];
    private long handle;
    private boolean started;

    VncClient(String host, int port, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    synchronized void start() {
        if (started) return;
        handle = nativeCreate(host, port);
        if (handle == 0) {
            listener.onDisconnected("failed to initialize native VNC client");
            return;
        }
        started = true;
        if (nativeStart(handle) != 0) {
            long h = handle;
            handle = 0;
            started = false;
            nativeDestroy(h);
            listener.onDisconnected("failed to spawn VNC worker thread");
        }
    }

    void stop() {
        long h;
        synchronized (this) {
            h = handle;
            handle = 0;
            started = false;
        }
        if (h != 0) {
            nativeStop(h);
            nativeDestroy(h);
        }
    }

    synchronized int getWidth() {
        if (handle == 0) return 0;
        nativeDimensions(handle, dimBuf);
        return dimBuf[0];
    }

    synchronized int getHeight() {
        if (handle == 0) return 0;
        nativeDimensions(handle, dimBuf);
        return dimBuf[1];
    }

    synchronized void copyPixelsInto(int[] dst) {
        if (handle == 0 || dst == null) return;
        nativeCopyPixels(handle, dst);
    }

    synchronized void sendPointerEvent(int x, int y, int buttonMask) {
        if (handle != 0) nativeSendPointer(handle, x, y, buttonMask);
    }

    synchronized void sendKeyEvent(int keysym, boolean down) {
        if (handle != 0) nativeSendKey(handle, keysym, down);
    }

    synchronized void sendClipboard(String text) {
        if (handle != 0 && text != null) nativeSendClipboard(handle, text);
    }

    @SuppressWarnings("unused") // Invoked from native/kalibox_vnc_jni.c
    private void dispatchConnected(int width, int height, String desktopName) {
        listener.onConnected(width, height, desktopName);
    }

    @SuppressWarnings("unused")
    private void dispatchUpdated() {
        listener.onFramebufferUpdated();
    }

    @SuppressWarnings("unused")
    private void dispatchClipboard(String text) {
        listener.onServerClipboard(text);
    }

    @SuppressWarnings("unused")
    private void dispatchAuthRequired() {
        listener.onAuthRequired();
    }

    @SuppressWarnings("unused")
    private void dispatchDisconnected(String reason) {
        listener.onDisconnected(reason);
    }

    private native long nativeCreate(String host, int port);
    private static native int nativeStart(long handle);
    private static native void nativeStop(long handle);
    private static native void nativeDestroy(long handle);
    private static native void nativeDimensions(long handle, int[] outWH);
    private static native int nativeCopyPixels(long handle, int[] dst);
    private static native void nativeSendPointer(long handle, int x, int y, int buttonMask);
    private static native void nativeSendKey(long handle, int keysym, boolean down);
    private static native void nativeSendClipboard(long handle, String text);
}
