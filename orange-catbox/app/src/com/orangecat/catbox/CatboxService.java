package com.orangecat.catbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground service that keeps Orange Catbox working in the background
 * (0.06, Cat: "Have app work in background"): advertising/scanning, the
 * Bluetooth link and file transfers keep running when the user switches
 * apps or the screen turns off, instead of Android/OEM battery saving
 * killing the process and aborting the sockets mid-transfer.
 *
 * The engine itself lives in MainActivity (kept alive by this service's
 * process importance + a partial wake lock); this service owns the
 * persistent notification, its Stop action, and the wake lock.
 */
public class CatboxService extends Service {
    static final String ACTION_START = "com.orangecat.catbox.START";
    static final String ACTION_STOP = "com.orangecat.catbox.STOP";
    static final String EXTRA_TEXT = "text";
    private static final String CHANNEL = "catbox";
    private static final int NOTIF_ID = 1;

    private static volatile CatboxService instance;
    private static volatile Runnable stopListener;
    private static volatile String currentText = "Orange Catbox running";
    private PowerManager.WakeLock wakeLock;

    static void setStopListener(Runnable r) { stopListener = r; }
    static boolean isRunning() { return instance != null; }

    static void start(Context ctx, String text) {
        if (text != null && !text.isEmpty()) currentText = text;
        Intent i = new Intent(ctx, CatboxService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {
            // Background-start restrictions: the service is normally started
            // while the app is in the foreground; if that ever fails the app
            // still works in the foreground like 0.05.
        }
    }

    static void updateText(Context ctx, String text) {
        if (text == null || text.isEmpty()) return;
        currentText = text;
        CatboxService s = instance;
        if (s != null) s.postNotification();
    }

    static void stop(Context ctx) {
        try { ctx.stopService(new Intent(ctx, CatboxService.class)); }
        catch (Exception ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    "Orange Catbox", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "OrangeCatbox:background");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Exception ignored) {}
        postNotification();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Runnable r = stopListener;
            if (r != null) r.run();   // engine teardown + stopService
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            String t = intent.getStringExtra(EXTRA_TEXT);
            if (t != null && !t.isEmpty()) currentText = t;
        }
        postNotification();
        // Not sticky: if the system ever kills the process, a bare service
        // restart without the engine would advertise nothing; the user
        // reopening the app restarts everything cleanly.
        return START_NOT_STICKY;
    }

    private void postNotification() {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, CatboxService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        Notification n = b
                .setContentTitle("Orange Catbox")
                .setContentText(currentText)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                                | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // e.g. connected-device prerequisites not met on some build:
            // fall back to data-sync only, then plain, rather than die
            // (a foreground service that never calls startForeground
            // crashes the app).
            try {
                if (Build.VERSION.SDK_INT >= 29)
                    startForeground(NOTIF_ID, n,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                else startForeground(NOTIF_ID, n);
            } catch (Exception e2) {
                try { startForeground(NOTIF_ID, n); } catch (Exception ignored) {}
            }
        }
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); }
        catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
