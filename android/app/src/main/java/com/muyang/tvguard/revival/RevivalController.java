package com.muyang.tvguard.revival;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Log;

import com.muyang.tvguard.App;
import com.muyang.tvguard.GuardService;
import com.muyang.tvguard.LockActivity;
import com.muyang.tvguard.Store;
import com.muyang.tvguard.WatchdogReceiver;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Orchestrates recovery after the notification listener binds. It never assumes that the process
 * was killed while the TV was in active use: boot-count and kernel-sleep evidence decide whether
 * to re-arm the lock, and a screen-off process never wakes the panel.
 */
public final class RevivalController {
    private static final String TAG = "TVGuardRevivalCtl";
    private static final long SLEEP_TRIGGER_MS = 10_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RECOVERING = new AtomicBoolean(false);
    private static boolean screenReceiverRegistered;
    private static BroadcastReceiver screenReceiver;
    private static long lastRecoveryAt;

    private RevivalController() {
    }

    public static void onListenerEvent(Context context, String reason) {
        Context app = context.getApplicationContext();
        if (!isUserUnlocked(app)) {
            Log.i(TAG, "waiting for user unlock before revival");
            return;
        }
        // Capture this immediately, not 1.1 s later: a quick off/on can light the panel before
        // the delayed recovery runs. Aerial's noteStartedInStandby does the same.
        try {
            if (!isInteractive(app)) {
                Store.noteScreenOff(app, "通知监听复活时屏幕已熄");
            }
        } catch (Throwable ignored) {
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastRecoveryAt < 2_500L || !RECOVERING.compareAndSet(false, true)) {
            return;
        }
        lastRecoveryAt = now;
        MAIN.postDelayed(() -> recover(app, reason), 1_100L);
    }

    private static void recover(Context app, String reason) {
        try {
            if (!Store.isProvisioned(app)) {
                return;
            }
            registerScreenReceiver(app);

            boolean interactive = isInteractive(app);
            boolean hadHeartbeat = Store.hasGuardHeartbeat(app);
            boolean bootChanged = hadHeartbeat && Store.bootCountChangedSinceHeartbeat(app);
            long sleepMs = hadHeartbeat ? Store.estimatedSleepSinceHeartbeatMs(app) : 0L;
            boolean bootArm = bootChanged && Store.isLockOnBoot(app);
            // A screen-off marker written after the last unlock survives even when the app was
            // killed before it could receive SCREEN_ON. This is the quick-standby case Aerial
            // handles with its persisted screen-off timestamp.
            boolean screenOffAfterUnlock = Store.screenOffAfterLastUnlock(app);
            boolean lastHeartbeatDark = hadHeartbeat && !Store.lastHeartbeatScreenInteractive(app);
            boolean wakeArm = (screenOffAfterUnlock || !interactive
                    || (hadHeartbeat && sleepMs >= SLEEP_TRIGGER_MS))
                    && Store.isRelockOnScreenOff(app);
            boolean triggerLock = Store.isLocked(app) || bootArm || wakeArm;

            String outcome = triggerLock ? "armed" : "kept-unlocked";
            Store.noteRevival(app, reason + "，" + outcome
                    + "，boot=" + (bootChanged ? "changed" : "same")
                    + "，sleepMs=" + sleepMs
                    + "，screen=" + (interactive ? "on" : "off")
                    + "，offAfterUnlock=" + screenOffAfterUnlock
                    + "，heartbeatDark=" + lastHeartbeatDark);
            if (triggerLock) {
                Store.markLocked(app, "快速复活 / 待机恢复");
                WatchdogReceiver.schedule(app, 10 * 60_000L);
                Log.i(TAG, "revival arms lock: " + reason);
            } else {
                Log.i(TAG, "revival keeps current unlocked state: " + reason);
            }

            // This is the core repair: put the accessibility service back after the firmware
            // dropped it. It preserves other enabled accessibility services.
            GuardRepair.ensureAccessibility(app);
            GuardService.start(app, triggerLock ? GuardService.ACTION_ARM : GuardService.ACTION_IDLE);

            if (triggerLock && interactive) {
                MAIN.postDelayed(() -> startLock(app, "revival"), 1_000L);
            }
            scheduleAccessibilityChecks(app, 0);
            Store.writeGuardHeartbeat(app);
        } finally {
            RECOVERING.set(false);
        }
    }

    private static void scheduleAccessibilityChecks(Context app, int attempt) {
        if (attempt > 3 || App.isAccessibilityServiceAlive()) {
            return;
        }
        long delay = attempt == 0 ? 2_200L : 3_500L;
        MAIN.postDelayed(() -> {
            if (App.isAccessibilityServiceAlive()) {
                return;
            }
            GuardRepair.ensureAccessibility(app);
            scheduleAccessibilityChecks(app, attempt + 1);
        }, delay);
    }

    private static void registerScreenReceiver(Context app) {
        if (screenReceiverRegistered) {
            return;
        }
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!isInteractive(context) || !Store.isProvisioned(context)
                        || !Store.isLocked(context)) {
                    return;
                }
                Log.i(TAG, "screen on after revival; showing lock");
                storeHeartbeat(context);
                GuardService.start(context, GuardService.ACTION_ENFORCE);
                MAIN.postDelayed(() -> startLock(context, "screen on"), 250L);
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(screenReceiver, filter);
            }
            screenReceiverRegistered = true;
        } catch (Throwable t) {
            Log.w(TAG, "screen receiver registration failed");
        }
    }

    private static void startLock(Context app, String source) {
        if (!Store.isProvisioned(app) || !Store.isLocked(app) || !isInteractive(app)
                || App.isEnforcementPaused() || App.isInternalScreenVisible()) {
            return;
        }
        try {
            Intent intent = new Intent(app, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            app.startActivity(intent);
            Log.i(TAG, "requested lock after revival (" + source + ")");
        } catch (Throwable t) {
            Log.w(TAG, "could not start lock after revival; accessibility will retry: "
                    + t.getClass().getSimpleName());
        }
    }

    private static void storeHeartbeat(Context context) {
        Store.writeGuardHeartbeat(context);
    }

    private static boolean isInteractive(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean isUserUnlocked(Context context) {
        try {
            if (Build.VERSION.SDK_INT < 24) {
                return true;
            }
            UserManager um = (UserManager) context.getSystemService(Context.USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return true;
        }
    }
}
