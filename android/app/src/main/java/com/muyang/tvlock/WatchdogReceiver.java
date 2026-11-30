package com.muyang.tvguard;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** Cheap inexact alarm watchdog; complements the foreground service after boot. */
public final class WatchdogReceiver extends BroadcastReceiver {
    private static final int REQUEST_CODE = 0x54564c;
    private static final String ACTION_WATCHDOG = "com.muyang.tvguard.WATCHDOG";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Store.isProvisioned(context)) {
            return;
        }
        if (Store.isLocked(context) || Store.isRelockOnScreenOff(context)) {
            Log.i("TVGuardWatchdog", "Re-arming guard process");
            GuardService.start(context, GuardService.ACTION_WATCHDOG);
            schedule(context, 15 * 60_000L);
        }
    }

    public static void schedule(Context context, long delayMs) {
        Context app = context.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        Intent intent = new Intent(app, WatchdogReceiver.class).setAction(ACTION_WATCHDOG);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(app, REQUEST_CODE, intent, flags);
        long triggerAt = System.currentTimeMillis() + Math.max(60_000L, delayMs);
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (Exception e) {
            Log.w("TVGuardWatchdog", "Could not schedule watchdog", e);
        }
    }

    public static void cancel(Context context) {
        Context app = context.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        Intent intent = new Intent(app, WatchdogReceiver.class).setAction(ACTION_WATCHDOG);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(app, REQUEST_CODE, intent, flags);
        am.cancel(pi);
        pi.cancel();
    }
}
