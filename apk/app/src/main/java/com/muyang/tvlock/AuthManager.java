package com.muyang.tvguard;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Verifies a PIN off the UI thread and applies exponential lockout after repeated failures. */
public final class AuthManager {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int FREE_ATTEMPTS = 3;
    private static final long BASE_DELAY_MS = 15_000L;
    private static final long MAX_DELAY_MS = 10 * 60_000L;

    public interface Callback {
        void onResult(boolean success, String message, long lockoutUntil);
    }

    private AuthManager() {
    }

    public static void verifyPin(Context context, String pin, Callback callback) {
        Context app = context.getApplicationContext();
        long remaining = Store.getLockoutRemainingMs(app);
        if (remaining > 0) {
            finish(callback, false, "尝试次数过多，请 " + secondsText(remaining) + " 后再试", Store.getLockoutUntil(app));
            return;
        }
        PolicyManager.EffectivePolicy policy = PolicyManager.load(app);
        PinSpec primary = policy.pinSpec;
        if (primary == null) {
            finish(callback, false, "尚未设置解锁密码", 0L);
            return;
        }

        EXECUTOR.execute(() -> {
            boolean ok = primary != null && primary.verify(pin);
            long lockout;
            String message;
            if (ok) {
                lockout = 0L;
                Store.setFailedCount(app, 0);
                Store.setLockoutUntil(app, 0L);
                message = "验证成功";
            } else {
                int fails = Store.getFailedCount(app) + 1;
                Store.setFailedCount(app, fails);
                lockout = 0L;
                if (fails >= FREE_ATTEMPTS) {
                    int extra = Math.min(fails - FREE_ATTEMPTS, 8);
                    long delay = Math.min(MAX_DELAY_MS, BASE_DELAY_MS << Math.min(extra, 5));
                    lockout = System.currentTimeMillis() + delay;
                    Store.setLockoutUntil(app, lockout);
                    message = "密码错误，请 " + (delay / 1000) + " 秒后再试";
                } else {
                    int left = FREE_ATTEMPTS - fails;
                    message = "密码错误，还可尝试 " + left + " 次";
                }
            }
            final boolean success = ok;
            final long finalLockout = lockout;
            final String finalMessage = message;
            MAIN.post(() -> {
                if (callback != null) {
                    callback.onResult(success, finalMessage, finalLockout);
                }
            });
        });
    }

    public static String secondsText(long ms) {
        long seconds = Math.max(1L, (ms + 999L) / 1000L);
        if (seconds >= 60) {
            long minutes = (seconds + 59) / 60;
            return minutes + " 分钟";
        }
        return seconds + " 秒";
    }

    private static void finish(Callback callback, boolean success, String message, long lockout) {
        if (callback != null) {
            MAIN.post(() -> callback.onResult(success, message, lockout));
        }
    }

    public static void resetThrottle(Context context) {
        Store.setFailedCount(context, 0);
        Store.setLockoutUntil(context, 0L);
    }
}
