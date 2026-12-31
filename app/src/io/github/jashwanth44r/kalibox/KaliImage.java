package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Official Kali NetHunter ARM64 rootfs catalog, SHA256SUMS fetcher, and native extractor runner. */
final class KaliImage {
    static final String BASE_URL = "https://kali.download/nethunter-images/current/rootfs/";
    static final String SUMS_URL = BASE_URL + "SHA256SUMS";

    enum Edition {
        MINIMAL("minimal", "kali-nethunter-rootfs-minimal-arm64.tar.xz", 126_112_944L, 1_500_000_000L,
                R.string.edition_minimal_title, R.string.edition_minimal_desc),
        NANO("nano", "kali-nethunter-rootfs-nano-arm64.tar.xz", 179_529_232L, 2_000_000_000L,
                R.string.edition_nano_title, R.string.edition_nano_desc),
        FULL("full", "kali-nethunter-rootfs-full-arm64.tar.xz", 1_759_811_236L, 10_000_000_000L,
                R.string.edition_full_title, R.string.edition_full_desc);

        final String id;
        final String filename;
        final long approxBytes;
        final long neededFreeBytes;
        final int titleRes;
        final int descRes;

        Edition(String id, String filename, long approxBytes, long neededFreeBytes, int titleRes, int descRes) {
            this.id = id;
            this.filename = filename;
            this.approxBytes = approxBytes;
            this.neededFreeBytes = neededFreeBytes;
            this.titleRes = titleRes;
            this.descRes = descRes;
        }

        String url() {
            return BASE_URL + filename;
        }

        File archiveFile(Context ctx) {
            File dir = new File(ctx.getCacheDir(), "downloads");
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, filename);
        }
    }

    interface ExtractProgress {
        void onProgress(long files, long bytesOut, long bytesIn, long totalIn);
    }

    private KaliImage() { }

    static Map<String, String> fetchSha256Sums() throws IOException {
        Map<String, String> map = new HashMap<>();
        HttpURLConnection c = (HttpURLConnection) new URL(SUMS_URL).openConnection();
        try {
            c.setRequestProperty("User-Agent", "KaliBox/0.1.0");
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            if (c.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("SHA256SUMS HTTP " + c.getResponseCode());
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                for (String line; (line = br.readLine()) != null; ) {
                    String t = line.trim();
                    if (t.isEmpty()) continue;
                    String[] parts = t.split("\\s+", 2);
                    if (parts.length == 2 && parts[0].matches("[0-9a-fA-F]{64}")) {
                        String name = parts[1].replaceFirst("^\\*", "").trim();
                        map.put(name, parts[0].toLowerCase(Locale.ROOT));
                    }
                }
            }
        } finally {
            c.disconnect();
        }
        return map;
    }

    static void extract(Context ctx, File archive, boolean stripTop, ExtractProgress progress) throws IOException {
        File staging = new File(ctx.getFilesDir(), "rootfs.new");
        KaliEnv.deleteRecursive(staging);
        if (!staging.mkdirs()) throw new IOException("Cannot create staging dir " + staging);

        File extractor = KaliEnv.extractBin(ctx);
        ProcessBuilder pb = new ProcessBuilder(
                extractor.getAbsolutePath(),
                archive.getAbsolutePath(),
                staging.getAbsolutePath(),
                stripTop ? "--strip-top" : "--no-strip");
        pb.redirectErrorStream(false);
        Process proc = pb.start();

        StringBuilder errBuf = new StringBuilder();
        Thread errThread = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream()))) {
                for (String line; (line = br.readLine()) != null; ) {
                    if (errBuf.length() < 4096) errBuf.append(line).append('\n');
                    Log.w(KaliEnv.TAG, "extract: " + line);
                }
            } catch (IOException ignored) { }
        }, "kalibox-extract-err");
        errThread.start();

        try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
            for (String line; (line = br.readLine()) != null; ) {
                if (line.startsWith("P ")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 5) {
                        try {
                            long files = Long.parseLong(parts[1]);
                            long bytesOut = Long.parseLong(parts[2]);
                            long bytesIn = Long.parseLong(parts[3]);
                            long totalIn = Long.parseLong(parts[4]);
                            progress.onProgress(files, bytesOut, bytesIn, totalIn);
                        } catch (NumberFormatException ignored) { }
                    }
                }
            }
        }

        int code;
        try {
            code = proc.waitFor();
            errThread.join(2000);
        } catch (InterruptedException e) {
            proc.destroy();
            throw new IOException("Extraction interrupted", e);
        }

        if (code != 0) {
            KaliEnv.deleteRecursive(staging);
            throw new IOException("Extractor exited with code " + code + (errBuf.length() > 0 ? ": " + errBuf : ""));
        }

        // Handle archives wrapped in a single directory like kali-arm64/ even if stripTop wasn't passed.
        File actualRoot = staging;
        if (!new File(staging, "etc/os-release").isFile()) {
            File[] kids = staging.listFiles();
            if (kids != null && kids.length == 1 && kids[0].isDirectory()
                    && new File(kids[0], "etc/os-release").isFile()) {
                actualRoot = kids[0];
            }
        }

        File dest = KaliEnv.rootfsDir(ctx);
        KaliEnv.deleteRecursive(dest);
        if (!actualRoot.renameTo(dest)) {
            KaliEnv.deleteRecursive(staging);
            throw new IOException("Failed to move extracted rootfs into " + dest);
        }
        if (!actualRoot.equals(staging)) {
            KaliEnv.deleteRecursive(staging);
        }
    }

    static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.getDefault(), "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.getDefault(), "%.1f MB", mb);
        return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0);
    }
}
