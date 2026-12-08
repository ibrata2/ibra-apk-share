package com.ibraprogram.apkshare;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.List;

/** يبقي سيرفر الواي فاي شغالاً حتى لو خرجت من التطبيق. */
public class ServerService extends Service {

    public static final String ACTION_STOP = "com.ibraprogram.apkshare.STOP_SERVER";
    private static final String CHANNEL = "server";
    private static final int NOTIF_ID = 7;

    /** حالة مشتركة تقرأها الواجهة. */
    public static volatile ShareServer server;
    public static volatile String lastEvent = "";
    public static volatile String error;
    public static volatile Runnable uiListener;

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifiLock;

    public static void start(Context c) {
        Intent i = new Intent(c, ServerService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, ServerService.class));
    }

    public static boolean isRunning() {
        ShareServer s = server;
        return s != null && s.isRunning();
    }

    private static void notifyUi() {
        Runnable r = uiListener;
        if (r != null) r.run();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundCompat(buildNotification(getString(R.string.tr_starting)));
        if (server == null || !server.isRunning()) {
            error = null;
            ShareServer s = new ShareServer(this, new ShareServer.Listener() {
                @Override
                public void onEvent(String text) {
                    lastEvent = text;
                    notifyUi();
                }
            });
            try {
                s.start();
                server = s;
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
                notifyUi();
                stopSelf();
                return START_NOT_STICKY;
            }
            acquireLocks();
        }
        updateNotification();
        notifyUi();
        return START_NOT_STICKY;
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IbraApkShare:server");
            wake.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            //noinspection deprecation
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "IbraApkShare:wifi");
            wifiLock.acquire();
        } catch (Exception ignored) {
        }
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    public static String addressText(ShareServer s) {
        List<String> ips = ShareServer.addresses();
        if (ips.isEmpty()) return null;
        return ips.get(0) + ":" + s.port;
    }

    private void updateNotification() {
        ShareServer s = server;
        if (s == null) return;
        String addr = addressText(s);
        String text = addr == null ? getString(R.string.tr_no_wifi)
                : getString(R.string.tr_notif_fmt, addr, s.pin);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIF_ID, buildNotification(text));
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, getString(R.string.tr_channel), NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent open = PendingIntent.getActivity(this, 1,
                new Intent(this, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, ServerService.class).setAction(ACTION_STOP), flags);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_share)
                .setContentTitle(getString(R.string.tr_notif_title))
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(0, getString(R.string.tr_stop), stop).build());
        return b.build();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        ShareServer s = server;
        server = null;
        if (s != null) s.stop();
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Exception ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {
        }
        notifyUi();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
