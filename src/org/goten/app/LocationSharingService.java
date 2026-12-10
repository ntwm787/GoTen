package org.goten.app;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

public final class LocationSharingService extends Service {
    static final String STOP_SHARING = "org.goten.app.STOP_SHARING";
    static boolean active;
    private PowerManager.WakeLock wakeLock;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String channel = "location_sharing";
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(channel, "Auto-share location", NotificationManager.IMPORTANCE_LOW));
        }
        Intent stop = new Intent(this, MainActivity.class).setAction(STOP_SHARING)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent action = PendingIntent.getActivity(this, 45, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder notification = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channel) : new Notification.Builder(this);
        try {
            startForeground(45, notification.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("GoTen is sharing your location")
                .setContentText("Updates continue while the screen is off.")
                .setOngoing(true).setContentIntent(action)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop sharing", action).build());
        } catch (SecurityException | IllegalStateException denied) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "GoTen:location-sharing");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        }
        active = true;
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        active = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
