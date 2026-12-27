package org.openfyt.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts the thermal feed after a reboot, if the user left it on. */
public final class BootReceiver extends BroadcastReceiver {
    static boolean enabled(Context ctx) {
        return ctx.getSharedPreferences("boot", Context.MODE_PRIVATE).getBoolean("tempFeed", false);
    }

    static void setEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences("boot", Context.MODE_PRIVATE).edit().putBoolean("tempFeed", on).apply();
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) && enabled(ctx)) {
            ThermalFeedService.start(ctx);
        }
    }
}
