package com.muyang.tvguard;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** All persistent configuration and lock state. PIN hashes are salted; secrets use SecureStore. */
public final class Store {
    static final String PREFS = "tvguard";
    static final String K_DEVICE_ID = "device_id";
    static final String K_PROVISIONED = "provisioned";
    static final String K_LOCAL_PIN = "local_pin_spec";
    static final String K_WINDOWS = "allow_windows";
    static final String K_STRATEGY_ORDER = "strategy_order";

    // Remote binding state. The old remote_link_* keys are intentionally not reused.
    static final String K_REMOTE_BOUND = "remote_bound";
    static final String K_REMOTE_BIND_CODE = "remote_bind_code";
    static final String K_REMOTE_BIND_EXPIRES = "remote_bind_expires";
    static final String K_REMOTE_WS_URL = "remote_ws_url";
    static final String K_REMOTE_TOKEN = "remote_device_token_enc";
    static final String K_REMOTE_SECRET = "remote_device_secret_enc";
    static final String K_REMOTE_SCHEDULE_MANAGED = "remote_schedule_managed";

    static final String K_FACE_ENABLED = "face_enabled";
    static final String K_FACE_AUTO = "face_auto";
    static final String K_FACE_PREVIEW_MIRROR = "face_preview_mirror";


    static final String K_LOCK_ON_BOOT = "lock_on_boot";
    static final String K_RELOCK_SCREEN_OFF = "relock_screen_off";
    static final String K_RELOCK_AFTER_WINDOW = "relock_after_window";
    static final String K_LOCKED = "locked";
    static final String K_LOCK_AT = "lock_at";
    static final String K_PAUSE_UNTIL = "pause_until";
    static final String K_LAST_LOCK = "last_lock_at";
    static final String K_LAST_UNLOCK = "last_unlock_at";
    static final String K_LAST_METHOD = "last_unlock_method";
    static final String K_LOCK_REASON = "last_lock_reason";

    static final String K_FAILED_COUNT = "failed_count";
    static final String K_LOCKOUT_UNTIL = "lockout_until";
    static final String K_LAST_FACE_AT = "last_face_at";
    static final String K_GUARD_HEARTBEAT_ELAPSED = "guard_heartbeat_elapsed";
    static final String K_GUARD_HEARTBEAT_UPTIME = "guard_heartbeat_uptime";
    static final String K_GUARD_HEARTBEAT_BOOT = "guard_heartbeat_boot";
    static final String K_GUARD_HEARTBEAT_WALL = "guard_heartbeat_wall";
    static final String K_GUARD_HEARTBEAT_INTERACTIVE = "guard_heartbeat_interactive";
    static final String K_LAST_REVIVAL_AT = "last_revival_at";
    static final String K_LAST_REVIVAL_REASON = "last_revival_reason";
    static final String K_LAST_A11Y_REPAIR = "last_a11y_repair_at";
    static final String K_GUARD_SCREEN_OFF_WALL = "guard_screen_off_wall";
    static final String K_GUARD_SCREEN_OFF_ELAPSED = "guard_screen_off_elapsed";
    static final String K_GUARD_SCREEN_OFF_BOOT = "guard_screen_off_boot";
    static final String K_GUARD_SCREEN_OFF_REASON = "guard_screen_off_reason";

    private Store() {
    }

    public static SharedPreferences sp(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ setup

    public static boolean isProvisioned(Context context) {
        return sp(context).getBoolean(K_PROVISIONED, false) && getLocalPin(context) != null;
    }

    public static void setProvisioned(Context context, boolean value) {
        sp(context).edit().putBoolean(K_PROVISIONED, value).apply();
    }

    public static PinSpec getLocalPin(Context context) {
        String raw = sp(context).getString(K_LOCAL_PIN, "");
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            PinSpec spec = PinSpec.fromJson(new org.json.JSONObject(raw));
            return spec != null && spec.isWellFormed() ? spec : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static void setLocalPin(Context context, PinSpec spec) {
        try {
            sp(context).edit().putString(K_LOCAL_PIN, spec.toJson().toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static boolean hasLocalPin(Context context) {
        return getLocalPin(context) != null;
    }

    // --------------------------------------------------------------- schedule

    public static List<TimeWindow> getLocalWindows(Context context) {
        String raw = sp(context).getString(K_WINDOWS, "[]");
        try {
            return TimeWindow.parseList(new JSONArray(raw == null ? "[]" : raw));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static void setLocalWindows(Context context, List<TimeWindow> windows) {
        try {
            sp(context).edit().putString(K_WINDOWS, TimeWindow.toArray(windows).toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static List<String> getLocalStrategyOrder(Context context) {
        String raw = sp(context).getString(K_STRATEGY_ORDER, "");
        if (raw != null && !raw.isEmpty()) {
            List<String> parsed = PolicyManager.sanitizeStrategyOrder(
                    PolicyManager.stringList(raw.split(",")),
                    new HashSet<>(Arrays.asList("allowed_window", "face", "pin")));
            if (!parsed.isEmpty()) {
                return parsed;
            }
        }
        return new ArrayList<>(Arrays.asList("allowed_window", "face", "pin"));
    }

    public static void setLocalStrategyOrder(Context context, List<String> order) {
        StringBuilder sb = new StringBuilder();
        if (order != null) {
            for (String s : order) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(s);
            }
        }
        sp(context).edit().putString(K_STRATEGY_ORDER, sb.toString()).apply();
    }

    // ------------------------------------------------------------------- face

    public static boolean isFaceEnabled(Context context) {
        return sp(context).getBoolean(K_FACE_ENABLED, false);
    }

    public static void setFaceEnabled(Context context, boolean value) {
        sp(context).edit().putBoolean(K_FACE_ENABLED, value).apply();
    }

    public static boolean isFaceAuto(Context context) {
        return sp(context).getBoolean(K_FACE_AUTO, false);
    }

    public static void setFaceAuto(Context context, boolean value) {
        sp(context).edit().putBoolean(K_FACE_AUTO, value).apply();
    }

    /** Mirror only the on-screen preview; camera frames used for recognition stay untouched. */
    public static boolean isFacePreviewMirror(Context context) {
        return sp(context).getBoolean(K_FACE_PREVIEW_MIRROR, true);
    }

    public static void setFacePreviewMirror(Context context, boolean value) {
        sp(context).edit().putBoolean(K_FACE_PREVIEW_MIRROR, value).apply();
    }

    // ------------------------------------------------------------------ flags

    public static boolean isLockOnBoot(Context context) {
        return sp(context).getBoolean(K_LOCK_ON_BOOT, true);
    }

    public static void setLockOnBoot(Context context, boolean value) {
        sp(context).edit().putBoolean(K_LOCK_ON_BOOT, value).apply();
    }

    public static boolean isRelockOnScreenOff(Context context) {
        // Xiaomi TVs can be in deep-off, fast-standby, or screen-off states. Default to locking
        // again on every wake so a resume is never less protected than a cold boot.
        return sp(context).getBoolean(K_RELOCK_SCREEN_OFF, true);
    }

    public static void setRelockOnScreenOff(Context context, boolean value) {
        sp(context).edit().putBoolean(K_RELOCK_SCREEN_OFF, value).apply();
    }

    public static boolean isRelockAfterWindow(Context context) {
        return sp(context).getBoolean(K_RELOCK_AFTER_WINDOW, true);
    }

    public static void setRelockAfterWindow(Context context, boolean value) {
        sp(context).edit().putBoolean(K_RELOCK_AFTER_WINDOW, value).apply();
    }

    /** Absolute time at which the current unlocked session must lock; 0 = no deadline. */
    public static long getLockAt(Context context) {
        return sp(context).getLong(K_LOCK_AT, 0L);
    }

    public static void setLockAt(Context context, long at) {
        sp(context).edit().putLong(K_LOCK_AT, Math.max(0L, at)).commit();
    }

    /** Remote pause: automatic unlock is blocked until this time; 0 = not paused. */
    public static long getPauseUntil(Context context) {
        return sp(context).getLong(K_PAUSE_UNTIL, 0L);
    }

    public static void setPauseUntil(Context context, long at) {
        sp(context).edit().putLong(K_PAUSE_UNTIL, Math.max(0L, at)).commit();
    }

    // ------------------------------------------------------------------- state

    public static boolean isLocked(Context context) {
        return sp(context).getBoolean(K_LOCKED, false);
    }

    public static void markLocked(Context context, String reason) {
        // commit, not apply: Xiaomi force-stops third-party apps about 1.3 s after the screen
        // goes off. The lock state must already be on disk before that kill.
        sp(context).edit()
                .putBoolean(K_LOCKED, true)
                .putLong(K_LAST_LOCK, System.currentTimeMillis())
                .putString(K_LOCK_REASON, reason == null ? "" : reason)
                .putLong(K_LOCK_AT, 0L)
                .commit();
    }

    public static void markUnlocked(Context context, String method) {
        sp(context).edit()
                .putBoolean(K_LOCKED, false)
                .putLong(K_LAST_UNLOCK, System.currentTimeMillis())
                .putString(K_LAST_METHOD, method == null ? "" : method)
                .putInt(K_FAILED_COUNT, 0)
                .putLong(K_LOCKOUT_UNTIL, 0L)
                .commit();
    }

    /** Persist the standby/SCREEN_OFF marker synchronously for the next process. */
    public static void noteScreenOff(Context context, String reason) {
        sp(context).edit()
                .putLong(K_GUARD_SCREEN_OFF_WALL, System.currentTimeMillis())
                .putLong(K_GUARD_SCREEN_OFF_ELAPSED, SystemClock.elapsedRealtime())
                .putInt(K_GUARD_SCREEN_OFF_BOOT, readBootCount(context))
                .putString(K_GUARD_SCREEN_OFF_REASON, reason == null ? "" : reason)
                .commit();
    }

    /** True when this boot recorded a screen-off after the last successful unlock. */
    public static boolean screenOffAfterLastUnlock(Context context) {
        int currentBoot = readBootCount(context);
        int offBoot = sp(context).getInt(K_GUARD_SCREEN_OFF_BOOT, -1);
        if (currentBoot >= 0 && offBoot >= 0 && currentBoot != offBoot) {
            return false;
        }
        long off = sp(context).getLong(K_GUARD_SCREEN_OFF_WALL, 0L);
        long unlocked = sp(context).getLong(K_LAST_UNLOCK, 0L);
        return off > 0L && off > unlocked;
    }

    public static long getLastScreenOffAt(Context context) {
        return sp(context).getLong(K_GUARD_SCREEN_OFF_WALL, 0L);
    }

    public static long getLastLockAt(Context context) {
        return sp(context).getLong(K_LAST_LOCK, 0L);
    }

    public static long getLastUnlockAt(Context context) {
        return sp(context).getLong(K_LAST_UNLOCK, 0L);
    }

    public static String getLastUnlockMethod(Context context) {
        return sp(context).getString(K_LAST_METHOD, "");
    }

    public static String getLockReason(Context context) {
        return sp(context).getString(K_LOCK_REASON, "");
    }

    // ---------------------------------------------------------------- lockout

    public static int getFailedCount(Context context) {
        return sp(context).getInt(K_FAILED_COUNT, 0);
    }

    public static void setFailedCount(Context context, int count) {
        sp(context).edit().putInt(K_FAILED_COUNT, Math.max(0, count)).apply();
    }

    public static long getLockoutUntil(Context context) {
        return sp(context).getLong(K_LOCKOUT_UNTIL, 0L);
    }

    public static void setLockoutUntil(Context context, long timestamp) {
        sp(context).edit().putLong(K_LOCKOUT_UNTIL, timestamp).apply();
    }

    public static long getLockoutRemainingMs(Context context) {
        return Math.max(0L, getLockoutUntil(context) - System.currentTimeMillis());
    }

    /** Persist enough timing state to recognize a firmware kill + deep standby after a new process. */
    public static void writeGuardHeartbeat(Context context) {
        boolean interactive = true;
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            interactive = pm == null || pm.isInteractive();
        } catch (Exception ignored) {
        }
        sp(context).edit()
                .putLong(K_GUARD_HEARTBEAT_ELAPSED, SystemClock.elapsedRealtime())
                .putLong(K_GUARD_HEARTBEAT_UPTIME, SystemClock.uptimeMillis())
                .putLong(K_GUARD_HEARTBEAT_WALL, System.currentTimeMillis())
                .putInt(K_GUARD_HEARTBEAT_BOOT, readBootCount(context))
                .putBoolean(K_GUARD_HEARTBEAT_INTERACTIVE, interactive)
                .commit();
    }

    public static boolean hasGuardHeartbeat(Context context) {
        return sp(context).contains(K_GUARD_HEARTBEAT_ELAPSED);
    }

    public static int readBootCount(Context context) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        } catch (Exception e) {
            return -1;
        }
    }

    public static boolean bootCountChangedSinceHeartbeat(Context context) {
        int current = readBootCount(context);
        int last = sp(context).getInt(K_GUARD_HEARTBEAT_BOOT, -1);
        return current >= 0 && last >= 0 && current != last;
    }

    /**
     * Kernel sleep time since the last heartbeat. Xiaomi can kill the process before delivering
     * SCREEN_OFF, so elapsed-vs-uptime is the surviving clue that the TV actually went to standby.
     */
    public static long estimatedSleepSinceHeartbeatMs(Context context) {
        long elapsed = sp(context).getLong(K_GUARD_HEARTBEAT_ELAPSED, -1L);
        long uptime = sp(context).getLong(K_GUARD_HEARTBEAT_UPTIME, -1L);
        if (elapsed <= 0 || uptime <= 0) {
            return 0L;
        }
        long elapsedDelta = SystemClock.elapsedRealtime() - elapsed;
        long uptimeDelta = SystemClock.uptimeMillis() - uptime;
        if (elapsedDelta <= 0 || uptimeDelta < 0) {
            return 0L;
        }
        return Math.max(0L, elapsedDelta - uptimeDelta);
    }

    public static boolean lastHeartbeatScreenInteractive(Context context) {
        return sp(context).getBoolean(K_GUARD_HEARTBEAT_INTERACTIVE, true);
    }

    public static void noteRevival(Context context, String reason) {
        sp(context).edit()
                .putLong(K_LAST_REVIVAL_AT, System.currentTimeMillis())
                .putString(K_LAST_REVIVAL_REASON, reason == null ? "" : reason)
                .commit();
    }

    public static long getLastRevivalAt(Context context) {
        return sp(context).getLong(K_LAST_REVIVAL_AT, 0L);
    }

    public static String getLastRevivalReason(Context context) {
        return sp(context).getString(K_LAST_REVIVAL_REASON, "");
    }

    public static void noteAccessibilityRepair(Context context) {
        sp(context).edit().putLong(K_LAST_A11Y_REPAIR, System.currentTimeMillis()).commit();
    }

    public static long getLastAccessibilityRepairAt(Context context) {
        return sp(context).getLong(K_LAST_A11Y_REPAIR, 0L);
    }

    public static void touchFaceAttempt(Context context) {
        sp(context).edit().putLong(K_LAST_FACE_AT, System.currentTimeMillis()).apply();
    }

    /** Remove leftover cloud/remote credentials from pre-1.4.0-local builds. */
    public static void clearLegacyCloudData(Context context) {
        sp(context).edit()
                .remove("cloud_url")
                .remove("secure_cloud_secret")
                .remove("cloud_interval_min")
                .remove("remote_policy_raw_b64")
                .remove("remote_policy_raw")
                .remove("remote_policy_signature")
                .remove("remote_policy_etag")
                .remove("remote_sync_at")
                .remove("remote_error")
                .remove("remote_link_url")
                .remove("remote_link_token_enc")
                .remove("remote_link_secret_enc")
                .remove("unlocked_by_window")
                .apply();
    }

    // ---------------------------------------------------------------- remote

    public static boolean isRemoteBound(Context context) {
        return sp(context).getBoolean(K_REMOTE_BOUND, false)
                && !getRemoteLinkToken(context).isEmpty()
                && !getRemoteGrantSecret(context).isEmpty()
                && !getRemoteLinkUrl(context).isEmpty();
    }

    public static void setRemoteBound(Context context, boolean value) {
        sp(context).edit().putBoolean(K_REMOTE_BOUND, value).apply();
    }

    public static String getRemoteBindCode(Context context) {
        return sp(context).getString(K_REMOTE_BIND_CODE, "");
    }

    public static long getRemoteBindExpires(Context context) {
        return sp(context).getLong(K_REMOTE_BIND_EXPIRES, 0L);
    }

    public static void setRemoteBindCode(Context context, String code, long expiresAt) {
        sp(context).edit()
                .putString(K_REMOTE_BIND_CODE, code == null ? "" : code)
                .putLong(K_REMOTE_BIND_EXPIRES, expiresAt)
                .apply();
    }

    public static String getRemoteLinkUrl(Context context) {
        return sp(context).getString(K_REMOTE_WS_URL, "");
    }

    public static void setRemoteLinkUrl(Context context, String value) {
        sp(context).edit().putString(K_REMOTE_WS_URL, value == null ? "" : value.trim()).apply();
    }

    public static String getRemoteLinkToken(Context context) {
        return SecureStore.get(context, K_REMOTE_TOKEN, "");
    }

    public static void setRemoteLinkToken(Context context, String value) {
        SecureStore.put(context, K_REMOTE_TOKEN, value == null ? "" : value.trim());
    }

    public static String getRemoteLinkSecret(Context context) {
        return SecureStore.get(context, K_REMOTE_SECRET, "");
    }

    public static void setRemoteLinkSecret(Context context, String value) {
        SecureStore.put(context, K_REMOTE_SECRET, value == null ? "" : value.trim());
    }

    public static String getRemoteGrantSecret(Context context) {
        return getRemoteLinkSecret(context);
    }

    public static boolean isRemoteScheduleManaged(Context context) {
        return sp(context).getBoolean(K_REMOTE_SCHEDULE_MANAGED, false);
    }

    public static void setRemoteScheduleManaged(Context context, boolean value) {
        sp(context).edit().putBoolean(K_REMOTE_SCHEDULE_MANAGED, value).apply();
    }

    public static void clearRemoteBinding(Context context) {
        sp(context).edit()
                .remove(K_REMOTE_BOUND)
                .remove(K_REMOTE_BIND_CODE)
                .remove(K_REMOTE_BIND_EXPIRES)
                .remove(K_REMOTE_WS_URL)
                .remove(K_PAUSE_UNTIL)
                .apply();
        SecureStore.put(context, K_REMOTE_TOKEN, "");
        SecureStore.put(context, K_REMOTE_SECRET, "");
    }

    // ---------------------------------------------------------------- devices

    public static String getDeviceId(Context context) {
        return SecureStore.deviceId(context);
    }

    public static int sdkInt() {
        return Build.VERSION.SDK_INT;
    }

    public static String buildInfo() {
        return SecureStore.deviceLabel() + " · Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")";
    }
}
