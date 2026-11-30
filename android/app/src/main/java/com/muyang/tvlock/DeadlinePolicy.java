package com.muyang.tvguard;

/** Pure decision for a due lock deadline; unit-testable without Android. */
public final class DeadlinePolicy {
    public enum Action {
        WAIT,
        CANCEL,
        LOCK,
        EXTEND_GRANT,
        EXTEND_WINDOW
    }

    private DeadlinePolicy() {
    }

    public static Action decide(long now, long lockAt, long pauseUntil, long grantEnd,
                                boolean allowedNow, long nextWindowEnd) {
        if (lockAt <= 0L) {
            return Action.CANCEL;
        }
        if (now < lockAt) {
            return Action.WAIT;
        }
        if (pauseUntil > now) {
            if (allowedNow && nextWindowEnd > now) {
                return Action.EXTEND_WINDOW;
            }
            return Action.LOCK;
        }
        if (grantEnd > now) {
            return Action.EXTEND_GRANT;
        }
        if (allowedNow && nextWindowEnd > now) {
            return Action.EXTEND_WINDOW;
        }
        return Action.LOCK;
    }
}
