package com.muyang.tvguard;

import android.content.Context;
import android.text.TextUtils;

import com.muyang.tvguard.face.LocalFaceStore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Loads the purely local configuration and evaluates the allowed-time windows. */
public final class PolicyManager {
    public static final List<String> DEFAULT_ORDER =
            new ArrayList<>(Arrays.asList("allowed_window", "face", "pin"));

    private PolicyManager() {
    }

    public static EffectivePolicy load(Context context) {
        EffectivePolicy policy = new EffectivePolicy();
        policy.localWindows = Store.getLocalWindows(context);
        policy.windows = policy.localWindows;
        policy.localOrder = Store.getLocalStrategyOrder(context);
        policy.strategyOrder = policy.localOrder;
        policy.faceEnabled = Store.isFaceEnabled(context);
        policy.faceAuto = Store.isFaceAuto(context);
        policy.faceEnrolled = LocalFaceStore.hasProfile(context);
        policy.pinSpec = Store.getLocalPin(context);
        policy.provisioned = Store.isProvisioned(context);
        return policy;
    }

    /** Earliest end of any allowed window occurrence after {@code now}; 0 when none. */
    public static long nextWindowEnd(Context context, Calendar now) {
        return nextWindowEnd(now, Store.getLocalWindows(context));
    }

    public static long nextWindowEnd(Calendar now, List<TimeWindow> windows) {
        if (windows == null || windows.isEmpty()) {
            return 0L;
        }
        List<WindowMath.Spec> specs = new ArrayList<>();
        for (TimeWindow window : windows) {
            if (window != null) {
                specs.add(new WindowMath.Spec(window.daysMask, window.startMinute, window.endMinute));
            }
        }
        return WindowMath.nextEnd(now, specs);
    }

    public static List<String> sanitizeStrategyOrder(List<String> raw, Set<String> known) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        Set<String> seen = new HashSet<>();
        for (String id : raw) {
            if (id == null) {
                continue;
            }
            String clean = id.trim();
            if (known.contains(clean) && seen.add(clean)) {
                out.add(clean);
            }
        }
        return out;
    }

    public static List<String> stringList(String[] raw) {
        return new ArrayList<>(Arrays.asList(raw));
    }

    public static String describeStrategy(String id) {
        if ("allowed_window".equals(id)) {
            return "允许时段";
        }
        if ("face".equals(id)) {
            return "人脸识别";
        }
        if ("pin".equals(id)) {
            return "数字密码";
        }
        return id;
    }

    public static final class EffectivePolicy {
        public List<TimeWindow> localWindows = new ArrayList<>();
        public List<TimeWindow> windows = new ArrayList<>();
        public List<String> localOrder = new ArrayList<>(DEFAULT_ORDER);
        public List<String> strategyOrder = new ArrayList<>(DEFAULT_ORDER);
        public boolean faceEnabled;
        public boolean faceAuto;
        public boolean faceEnrolled;
        public PinSpec pinSpec;
        public boolean provisioned;

        public int pinLength() {
            return pinSpec == null ? PinSpec.DEFAULT_LENGTH : pinSpec.length;
        }

        public boolean pinAvailable() {
            return pinSpec != null;
        }

        public boolean faceInOrder() {
            return strategyOrder == null || strategyOrder.contains("face");
        }

        public boolean faceAvailable() {
            return faceEnabled && faceInOrder();
        }

        public boolean faceConfigured() {
            return faceEnrolled;
        }

        public boolean faceReady() {
            return faceAvailable() && faceEnrolled;
        }

        /** Automatic bypass: only the allowed-time window can exit without interaction. */
        public String autoUnlockReason(Calendar now) {
            if (windows == null) {
                return null;
            }
            for (TimeWindow window : windows) {
                if (window.contains(now)) {
                    return "允许时段";
                }
            }
            return null;
        }

        public boolean isAllowedNow(Calendar now) {
            return autoUnlockReason(now) != null;
        }

        public String policySourceLabel() {
            return "本地策略";
        }

        public String strategyPriorityLabel() {
            StringBuilder sb = new StringBuilder();
            for (String id : strategyOrder) {
                if (sb.length() > 0) {
                    sb.append(" › ");
                }
                sb.append(describeStrategy(id));
            }
            return sb.toString();
        }

        public String availabilityLabel() {
            List<String> methods = new ArrayList<>();
            if (windows != null && !windows.isEmpty()) {
                methods.add("允许时段");
            }
            if (faceReady()) {
                methods.add("本地人脸");
            }
            if (pinAvailable()) {
                methods.add("密码");
            }
            if (methods.isEmpty()) {
                return "未配置可用解锁方式";
            }
            return TextUtils.join(" / ", methods);
        }

        public String nextWindowLabel(Calendar now) {
            if (windows == null || windows.isEmpty()) {
                return "";
            }
            Calendar cursor = (Calendar) now.clone();
            for (int dayOffset = 0; dayOffset <= 8; dayOffset++) {
                int iso = isoDay(cursor);
                int startOfDay = cursor.get(Calendar.HOUR_OF_DAY) * 60 + cursor.get(Calendar.MINUTE);
                for (TimeWindow window : windows) {
                    if ((window.daysMask & (1 << (iso - 1))) == 0) {
                        continue;
                    }
                    int candidate = window.startMinute;
                    boolean today = dayOffset == 0;
                    if (today && candidate <= startOfDay) {
                        continue;
                    }
                    if (today) {
                        Calendar target = (Calendar) now.clone();
                        target.set(Calendar.HOUR_OF_DAY, candidate / 60);
                        target.set(Calendar.MINUTE, candidate % 60);
                        target.set(Calendar.SECOND, 0);
                        target.set(Calendar.MILLISECOND, 0);
                        return formatTarget(target, now);
                    }
                    Calendar target = (Calendar) cursor.clone();
                    target.set(Calendar.HOUR_OF_DAY, candidate / 60);
                    target.set(Calendar.MINUTE, candidate % 60);
                    target.set(Calendar.SECOND, 0);
                    target.set(Calendar.MILLISECOND, 0);
                    return formatTarget(target, now);
                }
                cursor.add(Calendar.DAY_OF_MONTH, 1);
            }
            return "";
        }

        private static String formatTarget(Calendar target, Calendar now) {
            Calendar today = (Calendar) now.clone();
            Calendar tomorrow = (Calendar) now.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            String clock = String.format(Locale.US, "%02d:%02d",
                    target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE));
            if (sameDay(target, today)) {
                return "今天 " + clock;
            }
            if (sameDay(target, tomorrow)) {
                return "明天 " + clock;
            }
            String[] week = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
            return week[isoDay(target)] + " " + clock;
        }

        private static boolean sameDay(Calendar a, Calendar b) {
            return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                    && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
        }

        private static int isoDay(Calendar c) {
            int day = c.get(Calendar.DAY_OF_WEEK);
            return day == Calendar.SUNDAY ? 7 : day - 1;
        }

        public String policyHeadline() {
            Calendar now = Calendar.getInstance();
            if (isAllowedNow(now)) {
                return "当前处于允许时段";
            }
            if (!windows.isEmpty()) {
                String next = nextWindowLabel(now);
                if (!TextUtils.isEmpty(next)) {
                    return "当前不可用 · 下次允许 " + next;
                }
            }
            return "当前不在允许时段";
        }
    }
}
