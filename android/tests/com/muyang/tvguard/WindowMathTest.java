package com.muyang.tvguard;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Plain-JDK tests for WindowMath; not part of the APK. */
public final class WindowMathTest {
    private static int failures;

    public static void main(String[] args) {
        // 2026-12-01 is a Tuesday (iso day 2).
        Calendar now = at(2026, Calendar.DECEMBER, 1, 12, 0);

        // 18:00-19:00 today, now 12:00 -> 19:00 today.
        expect("simple next end", ms(2026, Calendar.DECEMBER, 1, 19, 0),
                WindowMath.nextEnd(now, list(spec(0x7F, 18 * 60, 19 * 60))));

        // Inside the window -> its end.
        expect("inside window", ms(2026, Calendar.DECEMBER, 1, 19, 0),
                WindowMath.nextEnd(at(2026, Calendar.DECEMBER, 1, 18, 30),
                        list(spec(0x7F, 18 * 60, 19 * 60))));

        // Two future windows -> earliest end.
        expect("earliest future end", ms(2026, Calendar.DECEMBER, 1, 19, 0),
                WindowMath.nextEnd(now, list(
                        spec(0x7F, 18 * 60, 19 * 60),
                        spec(0x7F, 20 * 60, 21 * 60))));

        // Overlapping windows -> earliest end, caller extends at that point.
        expect("overlap first end", ms(2026, Calendar.DECEMBER, 1, 20, 0),
                WindowMath.nextEnd(at(2026, Calendar.DECEMBER, 1, 18, 30), list(
                        spec(0x7F, 18 * 60, 20 * 60),
                        spec(0x7F, 19 * 60, 21 * 60))));

        // Cross-midnight 22:00-02:00, now 23:00 -> 02:00 next day.
        expect("cross midnight evening", ms(2026, Calendar.DECEMBER, 2, 2, 0),
                WindowMath.nextEnd(at(2026, Calendar.DECEMBER, 1, 23, 0),
                        list(spec(0x7F, 22 * 60, 2 * 60))));

        // Cross-midnight 22:00-02:00, now 01:00 -> 02:00 today (started yesterday).
        expect("cross midnight morning", ms(2026, Calendar.DECEMBER, 1, 2, 0),
                WindowMath.nextEnd(at(2026, Calendar.DECEMBER, 1, 1, 0),
                        list(spec(0x7F, 22 * 60, 2 * 60))));

        // Only Monday (mask bit 0), now Tuesday -> next Monday 19:00.
        expect("day mask", ms(2026, Calendar.DECEMBER, 7, 19, 0),
                WindowMath.nextEnd(now, list(spec(0x01, 18 * 60, 19 * 60))));

        // No windows -> 0.
        expect("empty", 0L, WindowMath.nextEnd(now, new ArrayList<WindowMath.Spec>()));

        if (failures == 0) {
            System.out.println("WindowMathTest OK");
        } else {
            System.out.println("WindowMathTest FAILED: " + failures);
            System.exit(1);
        }
    }

    private static WindowMath.Spec spec(int mask, int start, int end) {
        return new WindowMath.Spec(mask, start, end);
    }

    private static List<WindowMath.Spec> list(WindowMath.Spec... specs) {
        List<WindowMath.Spec> out = new ArrayList<>();
        for (WindowMath.Spec s : specs) {
            out.add(s);
        }
        return out;
    }

    private static long ms(int year, int month, int day, int hour, int minute) {
        return at(year, month, day, hour, minute).getTimeInMillis();
    }

    private static Calendar at(int year, int month, int day, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month, day, hour, minute, 0);
        return c;
    }

    private static void expect(String name, long expected, long actual) {
        if (expected != actual) {
            failures++;
            System.out.println("FAIL " + name + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("ok   " + name);
        }
    }
}
