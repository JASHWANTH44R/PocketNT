package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;
import android.widget.Toast;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks GitHub releases for newer KaliBox versions. */
final class Updates {
    static final String PAGE = "https://github.com/" + KaliEnv.REPO + "/releases/latest";
    private static final Pattern TAG = Pattern.compile("/releases/tag/v(\\d+(?:\\.\\d+)*)$");

    private Updates() { }

    static String version(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0.1.0";
        }
    }

    static long build(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return 1;
        }
    }

    static void lookNow(Activity a) {
        Toast.makeText(a, R.string.update_looking, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String latest = fetchLatest();
            String mine = version(a);
            a.runOnUiThread(() -> {
                if (a.isDestroyed() || a.isFinishing()) return;
                if (latest != null && newer(latest, mine)) {
                    new AlertDialog.Builder(a)
                            .setTitle(a.getString(R.string.update_title, latest))
                            .setMessage(a.getString(R.string.update_about, mine))
                            .setPositiveButton(R.string.update_now, (d, w) -> Help.open(a, PAGE))
                            .setNegativeButton(R.string.update_later, null)
                            .show();
                } else {
                    new AlertDialog.Builder(a)
                            .setTitle(latest == null ? R.string.update_unknown : R.string.update_none)
                            .setMessage(a.getString(R.string.update_yours, mine))
                            .setPositiveButton(R.string.close, null)
                            .show();
                }
            });
        }, "kalibox-updates").start();
    }

    private static String fetchLatest() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(PAGE).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("HEAD");
            c.setRequestProperty("User-Agent", "KaliBox/0.1.0");
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.getResponseCode();
            Matcher m = TAG.matcher(String.valueOf(c.getHeaderField("Location")));
            return m.find() ? m.group(1) : null;
        } catch (IOException e) {
            Log.i(KaliEnv.TAG, "updates: " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int d = Integer.compare(parsePart(x, i), parsePart(y, i));
            if (d != 0) return d > 0;
        }
        return false;
    }

    private static int parsePart(String[] parts, int i) {
        try {
            return i < parts.length ? Integer.parseInt(parts[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
