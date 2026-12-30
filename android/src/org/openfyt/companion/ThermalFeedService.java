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
import android.os.PowerManager;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Foreground service that feeds Android SoC temperature (0xF1 02) to the OpenFYT MCU every
 * 5 seconds over the shared MCU link so closed-loop fan control continues while driving
 * even when MainActivity is in the background or closed.
 */
public final class ThermalFeedService extends Service {
    public static final String ACTION_STOP = "org.openfyt.companion.STOP_THERMAL_FEED";
    private static final String CHANNEL_ID = "openfyt_thermal_feed";
    private static final int NOTIF_ID = 4102;
    private static final long INTERVAL_MS = 5000L;

    /** Whether any instance runs, for the switch on the dashboard. Each instance stops its own loop. */
    private static volatile boolean active = false;
    private static final AtomicLong START_SEQ = new AtomicLong();
    private static volatile long completedStartId = -1;
    private static volatile boolean completedStartOk;
    /** Registered on the main thread only; delivers the real startForeground outcome. */
    private static final Map<Long, java.util.function.Consumer<Boolean>> START_CALLBACKS = new HashMap<>();

    public static boolean isRunning() {
        return active;
    }

    /** Requests the service; only the main-thread callback variant reports the foreground outcome on the main thread. */
    public static boolean start(Context ctx) {
        return start(ctx, null);
    }

    /**
     * Starts the foreground service and reports the actual {@code startForeground} outcome.
     * Called on the main thread, {@code onStartCommand} cannot run before this method returns,
     * so pass a callback there; off the main thread this waits briefly for the real outcome.
     */
    public static boolean start(Context ctx, java.util.function.Consumer<Boolean> onResult) {
        long id = START_SEQ.incrementAndGet();
        Intent i = new Intent(ctx, ThermalFeedService.class);
        i.putExtra("startId", id);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (RuntimeException refused) {
            if (onResult != null) onResult.accept(false);
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (onResult != null) START_CALLBACKS.put(id, onResult);
            return active;
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + 2500;
        while (completedStartId < id && android.os.SystemClock.elapsedRealtime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        boolean ok = completedStartId >= id && completedStartOk;
        if (onResult != null) onResult.accept(ok);
        return ok;
    }

    private static void reportStart(long id, boolean ok) {
        completedStartId = id;
        completedStartOk = ok;
        for (java.util.Iterator<Map.Entry<Long, java.util.function.Consumer<Boolean>>> it =
                     START_CALLBACKS.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, java.util.function.Consumer<Boolean>> e = it.next();
            if (e.getKey() <= id) {
                it.remove();
                e.getValue().accept(ok);
            }
        }
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, ThermalFeedService.class));
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PollLoop loop = new PollLoop(handler::postDelayed, this::pollTemp, this::feed, INTERVAL_MS);
    private PowerManager.WakeLock wakeLock;
    private SerialLink serial;
    private String lastNotificationText;

    private int pollTemp() {
        acquireWakeLock();
        try {
            return ThermalReader.readSocTempC();
        } finally {
            releaseWakeLock();
        }
    }

    private void acquireWakeLock() {
        PowerManager.WakeLock wl = wakeLock;
        if (wl != null) wl.acquire();
    }

    private void releaseWakeLock() {
        PowerManager.WakeLock wl = wakeLock;
        if (wl != null && wl.isHeld()) wl.release();
    }

    private void feed(int temp) {
        acquireWakeLock();
        try {
            SerialLink link = serial;
            if (link == null) return;
            if (!link.isConnected()) link.connectPreferred();
            if (temp >= 0 && link.isConnected()) {
                link.send(OpenFytProtocol.cmdSocTemp(temp));
                updateNotificationIfChanged("SoC " + temp + " °C · Feeding MCU every 5s");
            } else if (temp >= 0) {
                updateNotificationIfChanged("SoC " + temp + " °C · Waiting for MCU UART");
            }
        } finally {
            releaseWakeLock();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        serial = SerialLink.retain(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenFYT:ThermalFeed");
            wakeLock.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        long startReqId = intent == null ? -1 : intent.getLongExtra("startId", -1);
        active = false;
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            BootReceiver.setEnabled(this, false);
            reportStart(startReqId, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification n = buildNotification("Closed-loop SoC thermal feed active");
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (RuntimeException ignored) {
            // Fallback for Android builds that restrict connectedDevice FGS without runtime grant.
            try {
                startForeground(NOTIF_ID, n);
            } catch (RuntimeException refused) {
                // Without the foreground state Android kills the app; stop cleanly instead.
                reportStart(startReqId, false);
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        active = true;
        reportStart(startReqId, true);
        loop.start();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        active = false;
        loop.stop();
        handler.removeCallbacksAndMessages(null);
        releaseWakeLock();
        // Release this service's reference; the Activity keeps its own while alive.
        if (serial != null) {
            serial.close();
            serial = null;
        }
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

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        b.setSmallIcon(R.drawable.ic_openfyt)
                .setContentTitle("OpenFYT Thermal Fan Feed")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        return b.build();
    }

    private void updateNotificationIfChanged(String text) {
        if (text.equals(lastNotificationText)) return;
        lastNotificationText = text;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, buildNotification(text));
            } catch (SecurityException ignored) {
            }
        }
    }
}
