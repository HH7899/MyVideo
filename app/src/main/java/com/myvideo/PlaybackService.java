package com.myvideo;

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
import android.util.Log;

/**
 * 后台播放保活服务：播放器切到后台 / 锁屏时持续持有 WakeLock 并以前台服务保活，
 * 让 WebView 内的音视频继续解码。通知栏可返回页面或退出播放。
 */
public class PlaybackService extends Service {

    private static final String TAG = "LBPlay";
    private static final String CHANNEL = "playback";
    private static final int NOTI_ID = 1002;

    public static final String EX_TITLE = "title";
    public static final String EX_ACTION = "action";
    public static final String ACTION_STOP = "stop";

    private PowerManager.WakeLock wakeLock;

    public static void start(Context c, String title) {
        try {
            Intent i = new Intent(c, PlaybackService.class);
            i.putExtra(EX_TITLE, title == null ? "正在播放" : title);
            if (Build.VERSION.SDK_INT >= 26) {
                c.startForegroundService(i);
            } else {
                c.startService(i);
            }
        } catch (Throwable t) {
            Log.w(TAG, "start playback service fail", t);
        }
    }

    public static void stop(Context c) {
        try {
            c.stopService(new Intent(c, PlaybackService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        acquireWakeLock();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getStringExtra(EX_ACTION);
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String title = intent == null ? "正在播放" : intent.getStringExtra(EX_TITLE);
        if (title == null || title.length() == 0) title = "正在播放";

        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel(nm);
        Notification n = buildNotification(title);

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTI_ID, n);
            }
        } catch (Throwable t) {
            Log.w(TAG, "startForeground fail", t);
        }
        return START_STICKY;
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myvideo:playback");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        } catch (Throwable t) {
            Log.w(TAG, "wakelock fail", t);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        wakeLock = null;
    }

    private void createChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "播放", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent openIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getActivity(this, 0, i, flag);
    }

    private PendingIntent stopIntent() {
        Intent i = new Intent(this, PlaybackService.class);
        i.putExtra(EX_ACTION, ACTION_STOP);
        int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getService(this, 1, i, flag);
    }

    private Notification buildNotification(String title) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("我的视频")
                .setContentText(title)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(openIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "退出播放", stopIntent());
        return b.build();
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
