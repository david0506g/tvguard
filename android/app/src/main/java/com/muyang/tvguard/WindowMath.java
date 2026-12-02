package com.muyang.tvguard;

import java.util.Calendar;
import java.util.List;

/**
 * Pure allowed-window math, independent of Android so it can be unit-tested with plain javac.
 *
 * <p>{@link #nextEnd(Calendar, List)} returns the earliest end of any window occurrence after
 * {@code now}. At that instant the caller must re-check {@link TimeWindow#contains(Calendar)}:
 * if another window still covers the time, schedule the next end; otherwise lock.
 */
public final class WindowMath {
    public static final class Spec {
        public final int daysMask;
        public final int startMinute;
        public final int endMinute;

        public Spec(int daysMask, int startMinute, int endMinute) {
            this.daysMask = daysMask;
            this.startMinute = clamp(startMinute);
            this.endMinute = clamp(endMinute);
        }

        public boolean valid() {
            return daysMask != 0 && startMinute != endMinute;
        }
    }

    private WindowMath() {
    }

    public static long nextEnd(Calendar now, List<Spec> specs) {
        if (now == null || specs == null || specs.isEmpty()) {
            return 0L;
        }
        long nowMs = now.getTimeInMillis();
        long best = 0L;
        for (Spec spec : specs) {
            if (spec == null || !spec.valid()) {
                continue;
            }
            // -1 catches a cross-midnight window that started yesterday and ends today.
            for (int offset = -1; offset <= 8; offset++) {
                Calendar start = (Calendar) now.clone();
                start.add(Calendar.DAY_OF_MONTH, offset);
                start.set(Calendar.HOUR_OF_DAY, spec.startMinute / 60);
                start.set(Calendar.MINUTE, spec.startMinute % 60);
                start.set(Calendar.SECOND, 0);
                start.set(Calendar.MILLISECOND, 0);
                int day = isoDay(start);
                if ((spec.daysMask & (1 << (day - 1))) == 0) {
                    continue;
                }
                Calendar end = (Calendar) start.clone();
                end.set(Calendar.HOUR_OF_DAY, spec.endMinute / 60);
                end.set(Calendar.MINUTE, spec.endMinute % 60);
                if (spec.endMinute <= spec.startMinute) {
                    // Crosses midnight: the start day owns the window.
                    end.add(Calendar.DAY_OF_MONTH, 1);
                }
                long endMs = end.getTimeInMillis();
                if (endMs > nowMs && (best == 0L || endMs < best)) {
                    best = endMs;
                }
            }
        }
        return best;
    }

    static int isoDay(Calendar calendar) {
        int day = calendar.get(Calendar.DAY_OF_WEEK);
        return day == Calendar.SUNDAY ? 7 : day - 1;
    }

    private static int clamp(int minute) {
        return Math.max(0, Math.min(1439, minute));
    }
}
