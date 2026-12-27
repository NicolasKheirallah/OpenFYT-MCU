package org.openfyt.companion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Foreground service that feeds Android SoC temperature (0xF1 02) to the OpenFYT MCU every
 * 5 seconds over the shared USB-UART link so closed-loop fan control continues while driving
 * even when MainActivity is in the background or closed.
 */
public final class ThermalFeedService extends Service {
    public static final String ACTION_STOP = "org.openfyt.companion.STOP_THERMAL_FEED";
    private static final String CHANNEL_ID = "openfyt_thermal_feed";
    private static final int NOTIF_ID = 4102;
    private static final long INTERVAL_MS = 5000L;

    private static volatile boolean active = false;

    public static boolean isRunning() {
        return active;
    }

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, ThermalFeedService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, ThermalFeedService.class));
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int lastSentTemp = -1;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            reader.execute(() -> {
                int temp = ThermalReader.readSocTempC();
                handler.post(() -> feed(temp));
            });
        }
    };

    private final java.util.concurrent.ExecutorService reader = java.util.concurrent.Executors.newSingleThreadExecutor();

    private void feed(int temp) {
            if (!active) return;
            SerialLink link = SerialLink.shared(ThermalFeedService.this);
            if (!link.isConnected()) link.connectFirstUsb();
            if (temp >= 0 && link.isConnected()) {
                link.send(OpenFytProtocol.cmdSocTemp(temp));
                if (temp != lastSentTemp) {
                    lastSentTemp = temp;
                    updateNotification("SoC " + temp + " °C · Feeding MCU every 5s");
                }
            } else if (temp >= 0) {
                updateNotification("SoC " + temp + " °C · Waiting for USB-UART");
            }
            handler.postDelayed(pollTask, INTERVAL_MS);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        active = true;
        Notification n = buildNotification("Closed-loop SoC thermal feed active");
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (RuntimeException ignored) {
            // Fallback for Android builds that restrict connectedDevice FGS without runtime grant.
            try {
                startForeground(NOTIF_ID, n);
            } catch (RuntimeException refused) {
                // Without the foreground state Android kills the app; stop cleanly instead.
                active = false;
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        handler.removeCallbacks(pollTask);
        handler.post(pollTask);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        active = false;
        handler.removeCallbacksAndMessages(null);
        reader.shutdown();
        // With no screen open nothing else would release the adapter.
        if (!MainActivity.alive) SerialLink.shared(this).close();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "OpenFYT Thermal Feed", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Sends head-unit SoC temperature to OpenFYT MCU for closed-loop fan control");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Intent stopIntent = new Intent(this, ThermalFeedService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_openfyt)
                .setContentTitle("OpenFYT Thermal Fan Feed")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        return b.build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(text));
        }
    }
}
