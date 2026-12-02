package com.muyang.tvguard;

/** Plain-JDK tests for DeadlinePolicy; not part of the APK. */
public final class DeadlinePolicyTest {
    private static int failures;

    public static void main(String[] args) {
        long now = 1_000_000L;

        expect("future waits", DeadlinePolicy.Action.WAIT,
                DeadlinePolicy.decide(now, now + 10, 0, 0, true, now + 20));
        expect("zero cancels", DeadlinePolicy.Action.CANCEL,
                DeadlinePolicy.decide(now, 0, 0, 0, false, 0));

        // Pause priority: only overlapping windows extend it, otherwise lock.
        expect("pause + window extends", DeadlinePolicy.Action.EXTEND_WINDOW,
                DeadlinePolicy.decide(now, now - 1, now + 50, now + 100, true, now + 20));
        expect("pause + no window locks", DeadlinePolicy.Action.LOCK,
                DeadlinePolicy.decide(now, now - 1, now + 50, now + 100, false, 0));
        expect("pause + allowed but no end locks", DeadlinePolicy.Action.LOCK,
                DeadlinePolicy.decide(now, now - 1, now + 50, 0, true, 0));

        // Grant keeps the session alive until its own end.
        expect("grant extends", DeadlinePolicy.Action.EXTEND_GRANT,
                DeadlinePolicy.decide(now, now - 1, 0, now + 100, false, 0));
        expect("grant wins over window", DeadlinePolicy.Action.EXTEND_GRANT,
                DeadlinePolicy.decide(now, now - 1, 0, now + 100, true, now + 20));

        // Overlapping window extends; no window/past grant locks.
        expect("window extends", DeadlinePolicy.Action.EXTEND_WINDOW,
                DeadlinePolicy.decide(now, now - 1, 0, now - 1, true, now + 20));
        expect("no window locks", DeadlinePolicy.Action.LOCK,
                DeadlinePolicy.decide(now, now - 1, 0, 0, false, 0));
        expect("allowed without end locks", DeadlinePolicy.Action.LOCK,
                DeadlinePolicy.decide(now, now - 1, 0, 0, true, 0));

        if (failures == 0) {
            System.out.println("DeadlinePolicyTest OK");
        } else {
            System.out.println("DeadlinePolicyTest FAILED: " + failures);
            System.exit(1);
        }
    }

    private static void expect(String name, DeadlinePolicy.Action expected,
                               DeadlinePolicy.Action actual) {
        if (expected != actual) {
            failures++;
            System.out.println("FAIL " + name + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("ok   " + name);
        }
    }
}
