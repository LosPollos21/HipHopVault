package de.vault.hiphop.next;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** An explicit, visible long run requested from the open app. Never auto-started in background. */
public final class QueueForegroundService extends Service {
    private static final String STOP = "de.vault.hiphop.vault20.STOP_LONG_RUN";
    private static final String CHANNEL = "vault_collection_sync";
    private static final int NOTICE = 2107;
    private static volatile boolean running;
    private volatile boolean stopping;
    private ExecutorService executor;
    private long lastNotice;

    static boolean running() { return running; }

    static void start(Context context) {
        context.startForegroundService(new Intent(context, QueueForegroundService.class));
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, QueueForegroundService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (executor != null) return START_NOT_STICKY;
        NotificationManager notices = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Album-Ergänzung", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Fortschritt eines von dir gestarteten langen Suchlaufs.");
        channel.setShowBadge(false);
        notices.createNotificationChannel(channel);
        Notification initial = notification(-1);
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTICE, initial);
        } catch (IllegalStateException | SecurityException cannotStart) {
            stopSelf();
            return START_NOT_STICKY;
        }

        running = true;
        Context c = getApplicationContext();
        executor = Executors.newSingleThreadExecutor();
        executor.execute(() -> {
            PowerManager power = getSystemService(PowerManager.class);
            PowerManager.WakeLock wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HipHopVault:collectionSync");
            wake.setReferenceCounted(false);
            try {
                wake.acquire(QueueWorker.FOREGROUND_MS + 30_000);
                QueueWorker.runForeground(c, () -> stopping || Thread.currentThread().isInterrupted(), this::progress);
            } finally {
                if (wake.isHeld()) wake.release();
                stopSelf();
            }
        });
        return START_NOT_STICKY;
    }

    private void progress(int open) {
        long now = SystemClock.elapsedRealtime();
        if (stopping || (open > 0 && lastNotice != 0 && now - lastNotice < 4_000)) return;
        lastNotice = now;
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED)
            getSystemService(NotificationManager.class).notify(NOTICE, notification(open));
    }

    private Notification notification(int open) {
        int f = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent launch = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent app = PendingIntent.getActivity(this, 1, launch, f);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, QueueForegroundService.class).setAction(STOP), f);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Hip-Hop Vault ergänzt deine Sammlung")
                .setContentText(open >= 0 ? open + " offene Aufträge" : "Gespeicherte Aufträge werden geladen")
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOnlyAlertOnce(true).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(app)
                .addAction(new Notification.Action.Builder(null, "Zurück in den Hintergrund", stop).build())
                .build();
    }

    @Override public void onTimeout(int startId, int fgsType) {
        stopping = true;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        stopping = true;
        running = false;
        if (executor != null) executor.shutdownNow();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
