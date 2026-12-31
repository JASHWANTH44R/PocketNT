package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.Locale;

/** Tracks download progress speed and network health. */
final class Flow {
    private static final long STALLED = 4000, WINDOW = 10000, WEAK = 200_000;

    volatile boolean cancelled;
    volatile boolean pauseOnly;

    private volatile long at = -1, moved = SystemClock.elapsedRealtime();
    private final ArrayDeque<long[]> seen = new ArrayDeque<>();

    void at(long done) {
        if (done == at) return;
        at = done;
        moved = SystemClock.elapsedRealtime();
    }

    static boolean online(Context ctx) {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        return cm != null && cm.getActiveNetwork() != null;
    }

    static boolean metered(Context ctx) {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        return cm != null && cm.getActiveNetwork() != null && cm.isActiveNetworkMetered();
    }

    boolean stalled() {
        return SystemClock.elapsedRealtime() - moved > STALLED;
    }

    void look() {
        long t = SystemClock.elapsedRealtime(), done = at;
        if (done < 0) return;
        if (!seen.isEmpty() && (done < seen.peekLast()[1] || stalled())) seen.clear();
        seen.add(new long[]{t, done});
        while (t - seen.peekFirst()[0] > WINDOW) seen.removeFirst();
    }

    long speed() {
        if (seen.size() < 3) return -1;
        long[] a = seen.peekFirst(), b = seen.peekLast();
        return (b[1] - a[1]) * 1000 / Math.max(1, b[0] - a[0]);
    }

    String speedText() {
        long s = speed();
        return s <= 0 || stalled() ? "" : String.format(Locale.getDefault(), " \u00b7 %.1f MB/s", s / 1e6);
    }

    Integer problem(Context ctx) {
        if (stalled()) return online(ctx) ? R.string.net_silent : R.string.net_none;
        return seen.size() >= 9 && speed() < WEAK ? R.string.net_weak : null;
    }
}
