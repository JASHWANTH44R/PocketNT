package io.github.jashwanth44r.kalibox;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Pure-Java RFB 3.8 (VNC) client supporting Raw, CopyRect, Hextile, and Zlib encodings
 * over loopback connections (no external libraries required).
 */
final class VncClient {
    static final int ENC_RAW = 0;
    static final int ENC_COPYRECT = 1;
    static final int ENC_HEXTILE = 5;
    static final int ENC_ZLIB = 6;
    static final int ENC_DESKTOP_SIZE = -223;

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

    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private volatile boolean running;

    private int width, height;
    private int[] pixels;
    private final Object fbLock = new Object();
    private final Inflater zlib = new Inflater();

    VncClient(String host, int port, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    void start() {
        if (running) return;
        running = true;
        Thread t = new Thread(this::run, "kalibox-vnc");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) { }
    }

    int getWidth() { synchronized (fbLock) { return width; } }
    int getHeight() { synchronized (fbLock) { return height; } }

    void copyPixelsInto(int[] dst) {
        synchronized (fbLock) {
            if (pixels != null && dst.length >= pixels.length) {
                System.arraycopy(pixels, 0, dst, 0, pixels.length);
            }
        }
    }

    synchronized void sendPointerEvent(int x, int y, int buttonMask) {
        if (!running || out == null) return;
        try {
            out.writeByte(5);
            out.writeByte(buttonMask);
            out.writeShort(Math.max(0, Math.min(width - 1, x)));
            out.writeShort(Math.max(0, Math.min(height - 1, y)));
            out.flush();
        } catch (IOException ignored) { }
    }

    synchronized void sendKeyEvent(int keysym, boolean down) {
        if (!running || out == null) return;
        try {
            out.writeByte(4);
            out.writeByte(down ? 1 : 0);
            out.writeShort(0);
            out.writeInt(keysym);
            out.flush();
        } catch (IOException ignored) { }
    }

    synchronized void sendClipboard(String text) {
        if (!running || out == null || text == null) return;
        try {
            byte[] b = text.getBytes(StandardCharsets.ISO_8859_1);
            out.writeByte(6);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
            out.writeInt(b.length);
            out.write(b);
            out.flush();
        } catch (IOException ignored) { }
    }

    private synchronized void requestUpdate(boolean incremental) throws IOException {
        out.writeByte(3);
        out.writeByte(incremental ? 1 : 0);
        out.writeShort(0);
        out.writeShort(0);
        out.writeShort(width);
        out.writeShort(height);
        out.flush();
    }

    private void run() {
        String reason = "closed";
        try {
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(host, port), 5000);
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 14));

            // ProtocolVersion
            byte[] ver = new byte[12];
            in.readFully(ver);
            String serverVer = new String(ver, StandardCharsets.US_ASCII);
            if (!serverVer.startsWith("RFB ")) throw new IOException("Not a VNC server: " + serverVer.trim());
            out.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();

            // Security handshake
            boolean is33 = serverVer.startsWith("RFB 003.003");
            if (is33) {
                int sec = in.readInt();
                if (sec == 2) { listener.onAuthRequired(); return; }
                if (sec != 1) throw new IOException("Unsupported VNC security type " + sec);
            } else {
                int nTypes = in.readUnsignedByte();
                if (nTypes == 0) {
                    int len = in.readInt();
                    byte[] msg = new byte[Math.min(len, 1024)];
                    in.readFully(msg);
                    throw new IOException(new String(msg, StandardCharsets.UTF_8));
                }
                boolean hasNone = false;
                boolean hasVncAuth = false;
                for (int i = 0; i < nTypes; i++) {
                    int t = in.readUnsignedByte();
                    if (t == 1) hasNone = true;
                    if (t == 2) hasVncAuth = true;
                }
                if (!hasNone) {
                    if (hasVncAuth) { listener.onAuthRequired(); return; }
                    throw new IOException("No supported VNC auth type");
                }
                out.writeByte(1); // None
                out.flush();
                int result = in.readInt();
                if (result != 0) throw new IOException("VNC handshake rejected (" + result + ")");
            }

            // ClientInit (shared = 1)
            out.writeByte(1);
            out.flush();

            // ServerInit
            int w = in.readUnsignedShort();
            int h = in.readUnsignedShort();
            byte[] pf = new byte[16];
            in.readFully(pf);
            int nameLen = in.readInt();
            byte[] nameBytes = new byte[Math.max(0, Math.min(nameLen, 4096))];
            in.readFully(nameBytes);
            String name = new String(nameBytes, StandardCharsets.UTF_8);

            synchronized (fbLock) {
                width = w;
                height = h;
                pixels = new int[w * h];
            }

            // SetPixelFormat: 32bpp, 24-depth, little-endian, truecolor, R@16 G@8 B@0
            synchronized (this) {
                out.writeByte(0);
                out.writeByte(0); out.writeByte(0); out.writeByte(0);
                out.writeByte(32); // bpp
                out.writeByte(24); // depth
                out.writeByte(0);  // big-endian = false
                out.writeByte(1);  // truecolor = true
                out.writeShort(255); out.writeShort(255); out.writeShort(255);
                out.writeByte(16); out.writeByte(8); out.writeByte(0);
                out.writeByte(0); out.writeByte(0); out.writeByte(0);

                // SetEncodings
                int[] encs = {ENC_ZLIB, ENC_HEXTILE, ENC_COPYRECT, ENC_RAW, ENC_DESKTOP_SIZE};
                out.writeByte(2);
                out.writeByte(0);
                out.writeShort(encs.length);
                for (int e : encs) out.writeInt(e);
                out.flush();
            }

            listener.onConnected(w, h, name);
            requestUpdate(false);

            while (running) {
                int msgType = in.readUnsignedByte();
                if (msgType == 0) {
                    handleFramebufferUpdate();
                    requestUpdate(true);
                } else if (msgType == 1) {
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                    int nColors = in.readUnsignedShort();
                    in.skipBytes(nColors * 6);
                } else if (msgType == 2) {
                    // Bell
                } else if (msgType == 3) {
                    in.skipBytes(3);
                    int len = in.readInt();
                    byte[] text = new byte[Math.max(0, Math.min(len, 1 << 20))];
                    in.readFully(text);
                    if (len > text.length) in.skipBytes(len - text.length);
                    listener.onServerClipboard(new String(text, StandardCharsets.ISO_8859_1));
                } else {
                    throw new IOException("Unknown RFB message type " + msgType);
                }
            }
        } catch (IOException | DataFormatException e) {
            reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
            running = false;
            zlib.end();
            try { if (socket != null) socket.close(); } catch (IOException ignored) { }
            listener.onDisconnected(reason);
        }
    }

    private void handleFramebufferUpdate() throws IOException, DataFormatException {
        in.readUnsignedByte(); // padding
        int rects = in.readUnsignedShort();
        byte[] rawBuf = null;
        for (int i = 0; i < rects; i++) {
            int rx = in.readUnsignedShort();
            int ry = in.readUnsignedShort();
            int rw = in.readUnsignedShort();
            int rh = in.readUnsignedShort();
            int enc = in.readInt();

            if (enc == ENC_DESKTOP_SIZE) {
                synchronized (fbLock) {
                    width = rw;
                    height = rh;
                    pixels = new int[rw * rh];
                }
                listener.onConnected(rw, rh, "Kali Desktop");
                continue;
            }
            if (enc == ENC_RAW) {
                int bytes = rw * rh * 4;
                if (rawBuf == null || rawBuf.length < bytes) rawBuf = new byte[bytes];
                in.readFully(rawBuf, 0, bytes);
                blitRaw(rawBuf, rx, ry, rw, rh);
            } else if (enc == ENC_COPYRECT) {
                int sx = in.readUnsignedShort();
                int sy = in.readUnsignedShort();
                copyRect(sx, sy, rx, ry, rw, rh);
            } else if (enc == ENC_HEXTILE) {
                decodeHextile(rx, ry, rw, rh);
            } else if (enc == ENC_ZLIB) {
                int zlen = in.readInt();
                byte[] comp = new byte[zlen];
                in.readFully(comp);
                int bytes = rw * rh * 4;
                if (rawBuf == null || rawBuf.length < bytes) rawBuf = new byte[bytes];
                zlib.setInput(comp);
                int off = 0;
                while (off < bytes && !zlib.needsInput()) {
                    int n = zlib.inflate(rawBuf, off, bytes - off);
                    if (n == 0) break;
                    off += n;
                }
                blitRaw(rawBuf, rx, ry, rw, rh);
            } else {
                throw new IOException("Unsupported VNC encoding: " + enc);
            }
        }
        listener.onFramebufferUpdated();
    }

    private void blitRaw(byte[] buf, int rx, int ry, int rw, int rh) {
        synchronized (fbLock) {
            if (pixels == null) return;
            int src = 0;
            for (int y = 0; y < rh; y++) {
                int dy = ry + y;
                if (dy < 0 || dy >= height) { src += rw * 4; continue; }
                int rowOff = dy * width;
                for (int x = 0; x < rw; x++) {
                    int dx = rx + x;
                    int b = buf[src] & 0xFF;
                    int g = buf[src + 1] & 0xFF;
                    int r = buf[src + 2] & 0xFF;
                    src += 4;
                    if (dx >= 0 && dx < width) {
                        pixels[rowOff + dx] = 0xFF000000 | (r << 16) | (g << 8) | b;
                    }
                }
            }
        }
    }

    private void fillRect(int rx, int ry, int rw, int rh, int color) {
        synchronized (fbLock) {
            if (pixels == null) return;
            int y0 = Math.max(0, ry), y1 = Math.min(height, ry + rh);
            int x0 = Math.max(0, rx), x1 = Math.min(width, rx + rw);
            for (int y = y0; y < y1; y++) {
                int off = y * width;
                for (int x = x0; x < x1; x++) pixels[off + x] = color;
            }
        }
    }

    private void copyRect(int sx, int sy, int dx, int dy, int rw, int rh) {
        synchronized (fbLock) {
            if (pixels == null) return;
            int[] tmp = new int[rw * rh];
            for (int y = 0; y < rh; y++) {
                int srcY = sy + y;
                if (srcY < 0 || srcY >= height) continue;
                for (int x = 0; x < rw; x++) {
                    int srcX = sx + x;
                    if (srcX >= 0 && srcX < width) tmp[y * rw + x] = pixels[srcY * width + srcX];
                }
            }
            for (int y = 0; y < rh; y++) {
                int dstY = dy + y;
                if (dstY < 0 || dstY >= height) continue;
                for (int x = 0; x < rw; x++) {
                    int dstX = dx + x;
                    if (dstX >= 0 && dstX < width) pixels[dstY * width + dstX] = tmp[y * rw + x];
                }
            }
        }
    }

    private int readPixel() throws IOException {
        int b = in.readUnsignedByte();
        int g = in.readUnsignedByte();
        int r = in.readUnsignedByte();
        in.readUnsignedByte();
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void decodeHextile(int rx, int ry, int rw, int rh) throws IOException {
        int bg = 0xFF000000, fg = 0xFFFFFFFF;
        byte[] rawBuf = new byte[16 * 16 * 4];
        for (int ty = ry; ty < ry + rh; ty += 16) {
            int th = Math.min(16, ry + rh - ty);
            for (int tx = rx; tx < rx + rw; tx += 16) {
                int tw = Math.min(16, rx + rw - tx);
                int sub = in.readUnsignedByte();
                if ((sub & 1) != 0) {
                    int bytes = tw * th * 4;
                    in.readFully(rawBuf, 0, bytes);
                    blitRaw(rawBuf, tx, ty, tw, th);
                    continue;
                }
                if ((sub & 2) != 0) bg = readPixel();
                fillRect(tx, ty, tw, th, bg);
                if ((sub & 4) != 0) fg = readPixel();
                if ((sub & 8) == 0) continue;
                int nSub = in.readUnsignedByte();
                boolean colored = (sub & 16) != 0;
                for (int s = 0; s < nSub; s++) {
                    int c = colored ? readPixel() : fg;
                    int xy = in.readUnsignedByte();
                    int wh = in.readUnsignedByte();
                    fillRect(tx + (xy >> 4), ty + (xy & 0xF), (wh >> 4) + 1, (wh & 0xF) + 1, c);
                }
            }
        }
    }
}
