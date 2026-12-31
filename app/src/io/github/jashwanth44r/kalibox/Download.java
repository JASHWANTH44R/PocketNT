package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Resumable HTTP downloader that keeps .part on pause and verifies SHA-256 before committing. */
final class Download {
    interface Progress {
        boolean at(long done, long all);
    }

    static final class Cancelled extends IOException {
        final boolean paused;
        Cancelled(boolean paused) {
            super(paused ? "paused" : "cancelled");
            this.paused = paused;
        }
    }

    static final class ChecksumMismatch extends IOException {
        ChecksumMismatch(String expected, String actual) {
            super("SHA-256 mismatch: expected " + expected + ", got " + actual);
        }
    }

    private static final class Refused extends IOException {
        Refused(String why) {
            super(why);
        }
    }

    private static final int TRIES = 10, FIRST = 3;

    private Download() { }

    static void get(Context ctx, String address, String sha256, File to, Flow flow, Progress progress) throws IOException {
        File part = new File(to.getPath() + ".part");
        File tagFile = new File(to.getPath() + ".etag");
        long existing = part.isFile() ? part.length() : 0;
        String savedTag = readSmall(tagFile);
        if (existing > 0 && savedTag == null) {
            part.delete();
            existing = 0;
        }

        long[] at = {existing, 0};
        String[] which = {savedTag};
        boolean deletePart = false;

        try {
            int offline = 0;
            for (int tries = 0; ; tries++) {
                if (flow != null && flow.cancelled) {
                    deletePart = !flow.pauseOnly;
                    throw new Cancelled(flow.pauseOnly);
                }
                long before = at[0];
                try {
                    boolean restarted = more(address, part, tagFile, at, which, flow, progress);
                    if (restarted) tries = offline = 0;
                    if (at[1] == 0 || at[0] == at[1]) break;
                    throw new IOException(ctx.getString(R.string.program_broken));
                } catch (Cancelled e) {
                    deletePart = !e.paused;
                    throw e;
                } catch (Refused e) {
                    if (e.getMessage() != null && e.getMessage().contains("416")) {
                        // Range invalid (file changed upstream): restart cleanly.
                        part.delete();
                        tagFile.delete();
                        at[0] = 0;
                        at[1] = 0;
                        which[0] = null;
                        continue;
                    }
                    throw e;
                } catch (IOException e) {
                    Log.i(KaliEnv.TAG, "download: " + e);
                    if (at[0] > before) tries = offline = 0;
                    if (!Flow.online(ctx) && offline++ < 200) tries--;
                    if (tries >= (at[0] == 0 ? FIRST : TRIES)) {
                        throw new IOException(ctx.getString(R.string.program_broken) + " (" + e.getMessage() + ")", e);
                    }
                    for (int i = 0; i < 6; i++) {
                        Thread.sleep(500);
                        if (flow != null && flow.cancelled) {
                            deletePart = !flow.pauseOnly;
                            throw new Cancelled(flow.pauseOnly);
                        }
                        if (!progress.at(at[0], at[1])) {
                            deletePart = true;
                            throw new Cancelled(false);
                        }
                    }
                }
            }
            if (sha256 != null && !sha256.isEmpty()) {
                String got = sha256Of(part);
                if (!sha256.equalsIgnoreCase(got)) {
                    deletePart = true;
                    throw new ChecksumMismatch(sha256, got);
                }
            }
            if (to.exists()) to.delete();
            if (!part.renameTo(to)) throw new IOException("rename " + part + " -> " + to);
            tagFile.delete();
        } catch (InterruptedException e) {
            throw new Cancelled(true);
        } finally {
            if (deletePart) {
                part.delete();
                tagFile.delete();
            }
        }
    }

    private static boolean more(String address, File part, File tagFile, long[] at, String[] which, Flow flow, Progress progress) throws IOException {
        boolean restarted = false;
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "KaliBox/0.1.0");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (at[0] > 0 && which[0] != null) {
                c.setRequestProperty("Range", "bytes=" + at[0] + "-");
                c.setRequestProperty("If-Range", which[0]);
            }
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            int code = c.getResponseCode();
            boolean append = false;
            if (at[0] > 0 && code == HttpURLConnection.HTTP_PARTIAL) {
                append = true;
                String cr = c.getHeaderField("Content-Range");
                if (cr != null && cr.contains("/")) {
                    try {
                        at[1] = Long.parseLong(cr.substring(cr.lastIndexOf('/') + 1).trim());
                    } catch (NumberFormatException ignored) { }
                }
            } else if (code == HttpURLConnection.HTTP_OK) {
                if (at[0] > 0) restarted = true;
                at[0] = 0;
                at[1] = Math.max(c.getContentLengthLong(), 0);
                String tag = c.getHeaderField("ETag");
                which[0] = (tag != null && !tag.startsWith("W/")) ? tag : c.getHeaderField("Last-Modified");
                if (which[0] != null) writeSmall(tagFile, which[0]);
            } else {
                String why = new URL(address).getHost() + ": HTTP " + code;
                throw code >= 500 ? new IOException(why) : new Refused(why);
            }
            try (InputStream in = c.getInputStream();
                 OutputStream out = new FileOutputStream(part, append)) {
                byte[] b = new byte[1 << 16];
                for (int n; (n = in.read(b)) > 0; ) {
                    if (flow != null && flow.cancelled) throw new Cancelled(flow.pauseOnly);
                    out.write(b, 0, n);
                    at[0] += n;
                    if (!progress.at(at[0], at[1])) {
                        throw new Cancelled(flow != null && flow.pauseOnly);
                    }
                }
            }
            return restarted;
        } finally {
            c.disconnect();
        }
    }

    static String sha256Of(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            StringBuilder hex = new StringBuilder();
            for (byte x : md.digest()) hex.append(String.format("%02x", x));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String readSmall(File f) {
        if (!f.isFile() || f.length() > 512) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8").trim() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeSmall(File f, String s) {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        } catch (IOException ignored) { }
    }
}
