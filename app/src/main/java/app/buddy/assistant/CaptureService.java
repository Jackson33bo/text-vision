package app.buddy.assistant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service required by Android 10+ / Android 13 to keep MediaProjection capture active.
 */
public class CaptureService extends Service {
    static final String CHANNEL = "screen_capture";
    private static final int NOTIF_ID = 42;
    private static final String ACTION_START = "app.buddy.assistant.CAPTURE_START";
    private static final String ACTION_STOP = "app.buddy.assistant.CAPTURE_STOP";

    static void start(Context c) {
        Intent i = new Intent(c, CaptureService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }

    static void stop(Context c) {
        try { c.stopService(new Intent(c, CaptureService.class)); } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Screen capture", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Allows Buddy to see the screen when you ask it to");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            ScreenCapture.stop();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        Notification n = b.setContentTitle("Buddy screen capture")
                .setContentText("Buddy can see the screen while this is active")
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // If FGS fails, stop; screenshot will fall back to accessibility
            stopSelf();
            return START_NOT_STICKY;
        }
        // Try to (re)start projection from saved consent
        ScreenCapture.ensureStarted(this);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        // keep projection? no, stop it when service dies
        // ScreenCapture.stop(); // don't force stop; may be re-started
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
