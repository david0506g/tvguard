package com.muyang.tvguard;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** AlarmManager backup for {@link Store#getLockAt}; the live guard service checks every 5s too. */
public final class WindowEndReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.muyang.tvguard.WINDOW_END";
    private static final String TAG = "TVGuardWindowAlarm";
    private static final int REQUEST_CODE = 0x5745;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) {
            return;
        }
        DeadlineManager.enforceDue(context);
    }

    public static void scheduleAt(Context context, long at) {
        if (at <= 0L) {
            cancel(context);
            return;
        }
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            PendingIntent pi = pendingIntent(context);
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC, at, pi);
            } else if (Build.VERSION.SDK_INT >= 23) {
                // Inexact by a few minutes is acceptable; the 5s service check is the backup.
                am.setAndAllowWhileIdle(AlarmManager.RTC, at, pi);
            } else {
                am.set(AlarmManager.RTC, at, pi);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not schedule lock deadline", e);
        }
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

    private static PendingIntent pendingIntent(Context context) {
        Intent intent = new Intent(context, WindowEndReceiver.class).setAction(ACTION);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags);
    }
}
