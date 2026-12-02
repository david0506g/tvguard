package com.muyang.tvguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;

/**
 * Handles Xiaomi TV power-state transitions that do not cold-boot Android:
 * - screen off / fast standby: mark armed
 * - screen on / wake / user present: re-launch the guard mask
 * Cold boot still goes through BootReceiver.
 */
public final class WakeReceiver extends BroadcastReceiver {
    private static final String TAG = "TVGuardWake";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Store.isProvisioned(context)) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            if (!Store.isRelockOnScreenOff(context)) {
                return;
            }
            Store.noteScreenOff(context, "息屏广播");
            Store.markLocked(context, "息屏/待机");
            Store.writeGuardHeartbeat(context);
            GuardService.start(context, GuardService.ACTION_IDLE);
            return;
        }
        if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
            boolean interactive = true;
            try {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                interactive = pm == null || pm.isInteractive();
            } catch (Exception ignored) {
            }
            if (!interactive) {
                return;
            }
            if (!Store.isLocked(context)) {
                if (!Store.isRelockOnScreenOff(context)) {
                    return;
                }
                Store.markLocked(context, "唤醒后重新锁定");
            }
            Log.i(TAG, "Wake detected (" + action + "), re-arming lock");
            WatchdogReceiver.schedule(context, 10 * 60_000L);
            GuardService.start(context, GuardService.ACTION_ARM);
        }
    }
}
