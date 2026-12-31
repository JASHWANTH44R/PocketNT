package io.github.jashwanth44r.kalibox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;

/** Keeps KaliBox terminal sessions, daemons, and VNC desktop alive in the background. */
public final class SessionService extends Service {
    static final String ACTION_START = "io.github.jashwanth44r.kalibox.START";
    static final String ACTION_STOP = "io.github.jashwanth44r.kalibox.STOP";
    private static final String CHANNEL = "kalibox_session";
    private static final int NOTIF_ID = 1001;

    private PowerManager.WakeLock wakeLock;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            SessionManager.get().stopAll(this);
            releaseWakeLock();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        updateWakeLock();
        startForeground(NOTIF_ID, buildNotification());
        return START_STICKY;
    }

    private Notification buildNotification() {
        Intent termIntent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent termPi = PendingIntent.getActivity(this, 1, termIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent deskIntent = new Intent(this, DesktopActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent deskPi = PendingIntent.getActivity(this, 2, deskIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, SessionService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 3, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        int count = SessionManager.get().count();
        boolean desk = SessionManager.get().hasDesktopProcess();
        String text = count > 0
                ? getString(R.string.notif_text, count)
                : (desk ? getString(R.string.desktop_title) : getString(R.string.notif_text, 0));
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(text)
                .setContentIntent(termPi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.notif_action_term), termPi).build())
                .addAction(new Notification.Action.Builder(null, getString(R.string.notif_action_desktop), deskPi).build())
                .addAction(new Notification.Action.Builder(null, getString(R.string.notif_action_stop), stopPi).build())
                .build();
    }

    private void updateWakeLock() {
        boolean want = KaliEnv.prefs(this).getBoolean(KaliEnv.KEY_KEEP_AWAKE, true);
        if (want) {
            if (wakeLock == null) {
                PowerManager pm = getSystemService(PowerManager.class);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KaliBox:Session");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire();
        } else {
            releaseWakeLock();
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
