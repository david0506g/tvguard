package com.muyang.tvguard;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import java.util.Calendar;

/** AlarmManager backup for the allowed-window end, independent of the foreground service. */
public final class WindowEndReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.muyang.tvguard.WINDOW_END";
    private static final String TAG = "TVGuardWindowAlarm";
    private static final int REQUEST_CODE = 0x5745;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        if (!Store.isProvisioned(context) || !Store.isRelockAfterWindow(context)
                || !Store.isUnlockedByWindow(context)) {
            return;
        }
        Calendar now = Calendar.getInstance();
        PolicyManager.EffectivePolicy policy = PolicyManager.load(context);
        if (policy.isAllowedNow(now)) {
            scheduleNext(context);
            return;
        }
        if (App.isEnforcementPaused() || App.isInternalScreenVisible()) {
            scheduleAt(context, System.currentTimeMillis() + 30_000L);
            return;
        }
        if (!isScreenOn(context)) {
            // Mark it locked without waking the panel; WakeReceiver will show the mask on wake.
            Store.markLocked(context, "允许时段结束（待机）");
            Log.i(TAG, "Window ended in standby; lock deferred until wake");
            return;
        }
        Store.markLocked(context, "允许时段结束");
        WatchdogReceiver.schedule(context, 10 * 60_000L);
        try {
            Intent lock = new Intent(context, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(lock);
        } catch (Exception e) {
            Log.w(TAG, "Could not show lock from window-end alarm", e);
            GuardService.start(context, GuardService.ACTION_ENFORCE);
        }
        Log.i(TAG, "Allowed window ended; alarm locked the TV");
    }

    /** Schedule the earliest/max end among windows currently active. */
    public static void scheduleNext(Context context) {
        if (!Store.isProvisioned(context) || !Store.isRelockAfterWindow(context)
                || !Store.isUnlockedByWindow(context)) {
            cancel(context);
            return;
        }
        long at = nextActiveEnd(context);
        if (at <= 0) {
            cancel(context);
            return;
        }
        scheduleAt(context, at);
    }

    public static void cancel(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.cancel(pendingIntent(context));
            }
        } catch (Exception ignored) {
        }
    }

    private static void scheduleAt(Context context, long at) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            PendingIntent pi = pendingIntent(context);
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC, at, pi);
            } else if (Build.VERSION.SDK_INT >= 23) {
                // Inexact by a few minutes is acceptable as a backup; the live watcher is exact.
                am.setAndAllowWhileIdle(AlarmManager.RTC, at, pi);
            } else {
                am.set(AlarmManager.RTC, at, pi);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not schedule window-end alarm", e);
        }
    }

    private static long nextActiveEnd(Context context) {
        Calendar now = Calendar.getInstance();
        PolicyManager.EffectivePolicy policy = PolicyManager.load(context);
        long best = 0L;
        for (TimeWindow window : policy.windows) {
            if (!window.contains(now)) {
                continue;
            }
            long end = endAt(window, now);
            if (end > now.getTimeInMillis() && end > best) {
                best = end;
            }
        }
        return best;
    }

    private static long endAt(TimeWindow window, Calendar now) {
        Calendar end = (Calendar) now.clone();
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        end.set(Calendar.SECOND, 0);
        end.set(Calendar.MILLISECOND, 0);
        if (window.startMinute < window.endMinute) {
            end.set(Calendar.HOUR_OF_DAY, window.endMinute / 60);
            end.set(Calendar.MINUTE, window.endMinute % 60);
        } else {
            // Cross-midnight: after the start, the end is tomorrow; early morning it is today.
            if (minute >= window.startMinute) {
                end.add(Calendar.DAY_OF_MONTH, 1);
            }
            end.set(Calendar.HOUR_OF_DAY, window.endMinute / 60);
            end.set(Calendar.MINUTE, window.endMinute % 60);
        }
        if (end.getTimeInMillis() <= now.getTimeInMillis()) {
            end.add(Calendar.DAY_OF_MONTH, 1);
        }
        return end.getTimeInMillis();
    }

    private static PendingIntent pendingIntent(Context context) {
        Intent intent = new Intent(context, WindowEndReceiver.class).setAction(ACTION);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags);
    }

    private static boolean isScreenOn(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }
}
