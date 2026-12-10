package org.goten.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** Keeps an active radio session eligible to receive while its screen is hidden. */
public final class RadioMonitor extends Service {
    private static final String CHANNEL = "active_radio";
    static final String STATUS = "radio_status";
    static final int FOREGROUND_ID = 42;
    static final int STATUS_ID = 44;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String status = intent == null ? null : intent.getStringExtra(STATUS);
        startForeground(FOREGROUND_ID, statusNotification(this,
                status == null ? "goTenna disconnected" : status));
        getSystemService(NotificationManager.class).cancel(STATUS_ID);
        return START_NOT_STICKY;
    }

    static Notification statusNotification(android.content.Context context, String status) {
        if (Build.VERSION.SDK_INT >= 26) {
            context.getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "Radio connection", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent action = PendingIntent.getActivity(context, 42, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder notification = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        return notification.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("GoTen").setContentText(status)
                .setContentIntent(action).setOngoing(true).setOnlyAlertOnce(true).build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
