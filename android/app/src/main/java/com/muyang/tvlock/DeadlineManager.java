package com.muyang.tvguard;

import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;

import com.muyang.tvguard.remote.RemoteGrant;
import com.muyang.tvguard.remote.RemoteGrantManager;

import java.util.Calendar;

/**
 * Single place that turns an unlocked session into a lock deadline.
 *
 * <p>Every unlock writes {@link Store#setLockAt}; the alarm and the guard service both call
 * {@link #enforceDue(Context)}. At the deadline the session is extended only when a grant or an
 * allowed window still covers "now"; otherwise the TV is locked.
 */
public final class DeadlineManager {
    private static final String TAG = "TVGuardDeadline";
    private static final long RETRY_MS = 30_000L;

    private DeadlineManager() {
    }

    /** Deadline for a new unlock session; 0 = no automatic deadline. */
    public static long computeLockAt(Context context, String method) {
        Context app = context.getApplicationContext();
        long now = System.currentTimeMillis();
        long grantEnd = 0L;
        RemoteGrant grant = RemoteGrantManager.current(app);
        if (grant != null && grant.endAt > now) {
            grantEnd = grant.endAt;
        }
        long windowEnd = 0L;
        if (Store.isRelockAfterWindow(app)) {
            windowEnd = PolicyManager.nextWindowEnd(app, Calendar.getInstance());
        }
        if ("家长临时授权".equals(method)) {
            return grantEnd > 0L ? grantEnd : windowEnd;
        }
        return Math.max(grantEnd, windowEnd);
    }

    public static void applyUnlock(Context context, String method) {
        Context app = context.getApplicationContext();
        long at = computeLockAt(app, method);
        Store.setLockAt(app, at);
        if (at > 0L) {
            WindowEndReceiver.scheduleAt(app, at);
        } else {
            WindowEndReceiver.cancel(app);
        }
    }

    /** Recompute the deadline after the local allowed windows were edited. */
    public static void onLocalScheduleChanged(Context context) {
        Context app = context.getApplicationContext();
        if (Store.isLocked(app)) {
            return;
        }
        long now = System.currentTimeMillis();
        RemoteGrant grant = RemoteGrantManager.current(app);
        if (grant != null && grant.endAt > now) {
            long current = Store.getLockAt(app);
            long next = Math.max(current, grant.endAt);
            Store.setLockAt(app, next);
            WindowEndReceiver.scheduleAt(app, next);
            return;
        }
        if (!Store.isRelockAfterWindow(app)) {
            Store.setLockAt(app, 0L);
            WindowEndReceiver.cancel(app);
            return;
        }
        long next = PolicyManager.nextWindowEnd(app, Calendar.getInstance());
        if (next > now) {
            Store.setLockAt(app, next);
            WindowEndReceiver.scheduleAt(app, next);
        } else {
            Store.setLockAt(app, 0L);
            WindowEndReceiver.cancel(app);
        }
    }

    /** Re-arm after process/service start. */
    public static void reconcile(Context context) {
        Context app = context.getApplicationContext();
        if (!Store.isProvisioned(app) || Store.isLocked(app)) {
            return;
        }
        long at = Store.getLockAt(app);
        if (at <= 0L) {
            WindowEndReceiver.cancel(app);
            return;
        }
        if (System.currentTimeMillis() >= at) {
            enforceDue(app);
        } else {
            WindowEndReceiver.scheduleAt(app, at);
        }
    }

    /** Checks the persisted deadline; locks, or extends it when the TV is still allowed to be on. */
    public static synchronized void enforceDue(Context context) {
        Context app = context.getApplicationContext();
        if (!Store.isProvisioned(app) || Store.isLocked(app)) {
            return;
        }
        long now = System.currentTimeMillis();
        long at = Store.getLockAt(app);
        if (at > now) {
            WindowEndReceiver.scheduleAt(app, at);
            return;
        }
        if (at <= 0L) {
            WindowEndReceiver.cancel(app);
            return;
        }
        if (App.isEnforcementPaused() || App.isInternalScreenVisible()) {
            WindowEndReceiver.scheduleAt(app, now + RETRY_MS);
            return;
        }

        PolicyManager.EffectivePolicy policy = PolicyManager.load(app);
        Calendar calendar = Calendar.getInstance();
        boolean allowed = policy.isAllowedNow(calendar);
        long nextWindowEnd = allowed ? PolicyManager.nextWindowEnd(app, calendar) : 0L;
        RemoteGrant grant = RemoteGrantManager.current(app);
        long grantEnd = grant != null ? grant.endAt : 0L;

        DeadlinePolicy.Action action = DeadlinePolicy.decide(
                now, at, Store.getPauseUntil(app), grantEnd, allowed, nextWindowEnd);
        switch (action) {
            case WAIT:
                WindowEndReceiver.scheduleAt(app, at);
                return;
            case CANCEL:
                WindowEndReceiver.cancel(app);
                return;
            case EXTEND_GRANT:
                if (grantEnd > now) {
                    Store.setLockAt(app, grantEnd);
                    WindowEndReceiver.scheduleAt(app, grantEnd);
                    return;
                }
                break;
            case EXTEND_WINDOW:
                if (nextWindowEnd > now) {
                    Store.setLockAt(app, nextWindowEnd);
                    WindowEndReceiver.scheduleAt(app, nextWindowEnd);
                    return;
                }
                break;
            case LOCK:
            default:
                break;
        }

        lock(app, reason(app), !isScreenInteractive(app));
    }

    private static void lock(Context app, String reason, boolean screenOff) {
        Store.markLocked(app, reason);
        WindowEndReceiver.cancel(app);
        WatchdogReceiver.schedule(app, 10 * 60_000L);
        if (screenOff) {
            Log.i(TAG, "Deadline reached in standby; lock deferred until wake");
            return;
        }
        try {
            Intent intent = new Intent(app, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            app.startActivity(intent);
        } catch (Exception e) {
            Log.w(TAG, "Could not launch lock at deadline", e);
            GuardService.start(app, GuardService.ACTION_ENFORCE);
        }
    }

    private static String reason(Context app) {
        return "家长临时授权".equals(Store.getLastUnlockMethod(app))
                ? "家长临时授权到期" : "允许时段结束";
    }

    private static boolean isScreenInteractive(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }
}
