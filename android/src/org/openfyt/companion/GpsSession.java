package org.openfyt.companion;

import android.app.Activity;
import android.app.AlertDialog;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import java.util.function.Consumer;

/** Owns the listener only while the calibration dialog is active. */
final class GpsSession implements LocationListener {
    private final LocationManager manager;
    private final Handler ui;
    private final AlertDialog dialog;
    private final GpsCalibration fit = new GpsCalibration(SystemClock.elapsedRealtime());
    private boolean running;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            fit.advance(SystemClock.elapsedRealtime());
            dialog.setMessage("Collecting · Review only when parked.\n" + fit.report());
            ui.postDelayed(this, 500);
        }
    };

    GpsSession(Activity activity, Handler ui, Consumer<GpsCalibration> finish) {
        this.ui = ui;
        manager = activity.getSystemService(LocationManager.class);
        dialog = new AlertDialog.Builder(activity).setTitle("WK2 GPS calibration")
                .setMessage("Waiting for GPS speed…")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Finish", null).create();
        dialog.setOnDismissListener(d -> stop());
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!running) return;
            stop();
            fit.advance(SystemClock.elapsedRealtime());
            dialog.dismiss();
            finish.accept(fit);
        });
        try {
            if (manager != null && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, this);
                running = true;
                tick.run();
                return;
            }
        } catch (SecurityException | IllegalArgumentException ignored) {}
        unavailable();
    }

    private void unavailable() {
        stop();
        dialog.setMessage("GPS unavailable. Check precise location permission and the GPS provider.");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(android.view.View.GONE);
    }

    void frame(long now, byte[] f) {
        if (running && f.length == 8 && f[1] == 0x28) fit.frame.raw(now, Wk2Motion.littleEndian(f, 3));
    }

    void callback(long now, int[] values) {
        if (running && values != null && values.length > 0 && values[0] >= 0) fit.syu.raw(now, values[0]);
    }

    @Override public void onLocationChanged(Location location) {
        if (!running) return;
        boolean mock = android.os.Build.VERSION.SDK_INT >= 31 ? location.isMock() : location.isFromMockProvider();
        boolean usable = location.hasSpeed() && location.hasSpeedAccuracy() && !mock;
        fit.fix(SystemClock.elapsedRealtime(), location.getElapsedRealtimeNanos() / 1000000L,
                usable ? location.getSpeed() : Double.NaN, location.getSpeedAccuracyMetersPerSecond());
    }

    @Override public void onProviderDisabled(String provider) { if (running) unavailable(); }
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    private void stop() {
        ui.removeCallbacks(tick);
        if (!running) return;
        running = false;
        try { manager.removeUpdates(this); } catch (SecurityException ignored) {}
    }

    void close() {
        stop();
        dialog.dismiss();
    }
}
