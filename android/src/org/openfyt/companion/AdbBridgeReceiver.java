package org.openfyt.companion;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.io.File;
import java.util.Locale;

/**
 * ADB-only diagnostic bridge protected by android.permission.DUMP in AndroidManifest.xml.
 * Allows adb shell (and LLM tooling via adb) to trigger read-only telemetry refreshes,
 * toggle the non-intrusive 0xF5 01 CAN tap, clear the tap ring buffer, or export
 * snapshot.json + can_tap.jsonl to app-private internal storage.
 *
 * Never exposes destructive actions (flashing, bootloader entry, CAN injection, calibration).
 */
public final class AdbBridgeReceiver extends BroadcastReceiver {
    public static final String ACTION = "org.openfyt.companion.ADB_CMD";
    private static final String TAG = "OpenFYT.ADB";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null) cmd = "status";
        cmd = cmd.trim().toLowerCase(Locale.US);

        String result;
        switch (cmd) {
            case "status":
                result = AdbTelemetry.SHARED.snapshotJson(System.currentTimeMillis());
                break;
            case "clear_tap": {
                int cleared = AdbTelemetry.SHARED.clearTapFrames();
                result = "{\"ok\":true,\"cmd\":\"clear_tap\",\"cleared\":" + cleared + "}";
                break;
            }
            case "export": {
                try {
                    File dir = context.getNoBackupFilesDir();
                    if (dir == null) dir = context.getFilesDir();
                    result = AdbTelemetry.SHARED.exportToDir(dir, System.currentTimeMillis());
                } catch (Exception e) {
                    StringBuilder sb = new StringBuilder("{\"ok\":false,\"cmd\":\"export\",\"error\":");
                    AdbTelemetry.appendJsonString(sb, e.getMessage());
                    sb.append('}');
                    result = sb.toString();
                }
                break;
            }
            case "refresh":
                result = MainActivity.handleAdbRefresh();
                break;
            case "tap_result":
                result = MainActivity.handleTapResult();
                break;
            case "tap": {
                int mask = intent.getIntExtra("mask", 3) & 3;
                result = MainActivity.handleAdbTap(mask);
                break;
            }
            default: {
                StringBuilder sb = new StringBuilder("{\"ok\":false,\"error\":\"unknown cmd\",\"cmd\":");
                AdbTelemetry.appendJsonString(sb, cmd);
                sb.append(",\"supported\":[\"status\",\"refresh\",\"tap\",\"tap_result\",\"clear_tap\",\"export\"]}");
                result = sb.toString();
                break;
            }
        }
        Log.i(TAG, result);
        if (isOrderedBroadcast()) {
            setResult(Activity.RESULT_OK, result, null);
        }
    }
}
