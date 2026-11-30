package com.muyang.tvguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.muyang.tvguard.revival.GuardRepair;

/** Boot / package-replaced entry point. The service launches the lock screen as a fallback-safe FGS. */
public final class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "TVGuardBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        Log.i(TAG, "Received " + action);
        if (!Store.isProvisioned(context)) {
            return;
        }
        GuardRepair.restoreComponents(context);
        GuardRepair.ensureAccessibility(context);
        Store.writeGuardHeartbeat(context);
        if (!Store.isLockOnBoot(context)) {
            Store.setLockAt(context, 0L);
            WindowEndReceiver.cancel(context);
            return;
        }
        Store.markLocked(context, "开机启动");
        GuardService.start(context, GuardService.ACTION_ARM);
        WatchdogReceiver.schedule(context, 10 * 60_000L);
    }
}
