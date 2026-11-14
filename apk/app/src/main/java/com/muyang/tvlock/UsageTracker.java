package com.muyang.tvguard;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Aggregate screen/unlocked duration only. No content, app names or screenshots. */
public final class UsageTracker {
    static final String K_DAY = "usage_day";
    static final String K_SCREEN_MS = "usage_screen_ms";
    static final String K_UNLOCKED_MS = "usage_unlocked_ms";
    static final String K_LAST_ELAPSED = "usage_last_elapsed";
    static final String K_LAST_REPORT = "usage_last_report_wall";

    private UsageTracker() {
    }

    public static final class Snapshot {
        public final long bootAt;
        public final long uptimeMs;
        public final String todayKey;
        public final long todayScreenMs;
        public final long todayUnlockedMs;
        public final long reportedAt;

        Snapshot(long bootAt, long uptimeMs, String todayKey, long todayScreenMs,
                 long todayUnlockedMs, long reportedAt) {
            this.bootAt = bootAt;
            this.uptimeMs = uptimeMs;
            this.todayKey = todayKey;
            this.todayScreenMs = todayScreenMs;
            this.todayUnlockedMs = todayUnlockedMs;
            this.reportedAt = reportedAt;
        }

        public org.json.JSONObject toJson() {
            org.json.JSONObject json = new org.json.JSONObject();
            try {
                json.put("bootAt", bootAt);
                json.put("uptimeMs", uptimeMs);
                json.put("todayKey", todayKey);
                json.put("todayScreenMs", todayScreenMs);
                json.put("todayUnlockedMs", todayUnlockedMs);
                json.put("reportedAt", reportedAt);
            } catch (Exception ignored) {
            }
            return json;
        }
    }

    public static synchronized Snapshot tick(Context context) {
        Context app = context.getApplicationContext();
        long nowElapsed = SystemClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();
        String day = new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(new Date(nowWall));
        String storedDay = Store.sp(app).getString(K_DAY, "");
        long screen = Store.sp(app).getLong(K_SCREEN_MS, 0L);
        long unlocked = Store.sp(app).getLong(K_UNLOCKED_MS, 0L);
        boolean dayChanged = !day.equals(storedDay);
        if (dayChanged) {
            screen = 0L;
            unlocked = 0L;
        }
        long lastElapsed = Store.sp(app).getLong(K_LAST_ELAPSED, 0L);
        if (!dayChanged && lastElapsed > 0L && nowElapsed > lastElapsed) {
            long delta = nowElapsed - lastElapsed;
            // Ignore long gaps (process was killed/standby) instead of over-counting.
            if (delta <= 120_000L && isScreenOn(app)) {
                screen += delta;
                if (!Store.isLocked(app)) {
                    unlocked += delta;
                }
            }
        }
        Store.sp(app).edit()
                .putString(K_DAY, day)
                .putLong(K_SCREEN_MS, Math.max(0L, screen))
                .putLong(K_UNLOCKED_MS, Math.max(0L, unlocked))
                .putLong(K_LAST_ELAPSED, nowElapsed)
                .apply();
        return snapshot(app, day, screen, unlocked, nowElapsed, nowWall);
    }

    public static Snapshot snapshot(Context context) {
        Context app = context.getApplicationContext();
        long nowElapsed = SystemClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();
        String day = new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(new Date(nowWall));
        String storedDay = Store.sp(app).getString(K_DAY, "");
        long screen = day.equals(storedDay) ? Store.sp(app).getLong(K_SCREEN_MS, 0L) : 0L;
        long unlocked = day.equals(storedDay) ? Store.sp(app).getLong(K_UNLOCKED_MS, 0L) : 0L;
        return snapshot(app, day, screen, unlocked, nowElapsed, nowWall);
    }

    private static Snapshot snapshot(Context context, String day, long screen, long unlocked,
                                     long nowElapsed, long nowWall) {
        return new Snapshot(nowWall - nowElapsed, nowElapsed, day,
                Math.max(0L, screen), Math.max(0L, unlocked), nowWall);
    }

    public static boolean isReportDue(Context context) {
        long last = Store.sp(context).getLong(K_LAST_REPORT, 0L);
        return last <= 0L || System.currentTimeMillis() - last >= 5 * 60_000L;
    }

    public static void markReported(Context context) {
        Store.sp(context).edit().putLong(K_LAST_REPORT, System.currentTimeMillis()).apply();
    }

    private static boolean isScreenOn(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Exception e) {
            return false;
        }
    }
}
