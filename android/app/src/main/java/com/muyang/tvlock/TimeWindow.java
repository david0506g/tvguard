package com.muyang.tvguard;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** One allowed-time window. Days use ISO numbering (Mon=1 ... Sun=7). */
public final class TimeWindow {
    public final int daysMask;
    public final int startMinute;
    public final int endMinute;

    public TimeWindow(int daysMask, int startMinute, int endMinute) {
        this.daysMask = daysMask & 0x7f;
        this.startMinute = clamp(startMinute, 0, 1439);
        this.endMinute = clamp(endMinute, 0, 1439);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public boolean isValid() {
        return daysMask != 0 && startMinute != endMinute;
    }

    public boolean contains(Calendar now) {
        if (!isValid()) {
            return false;
        }
        int day = now.get(Calendar.DAY_OF_WEEK);
        int isoDay = day == Calendar.SUNDAY ? 7 : day - 1;
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        boolean selected = (daysMask & (1 << (isoDay - 1))) != 0;

        if (startMinute < endMinute) {
            return selected && minute >= startMinute && minute < endMinute;
        }
        // Crosses midnight: the start day owns the window.
        if (selected && minute >= startMinute) {
            return true;
        }
        int previous = isoDay == 1 ? 7 : isoDay - 1;
        return (daysMask & (1 << (previous - 1))) != 0 && minute < endMinute;
    }

    public String formatTime(int minute) {
        return String.format(Locale.US, "%02d:%02d", minute / 60, minute % 60);
    }

    public String daysText() {
        if (daysMask == 0x7f) {
            return "每天";
        }
        if (daysMask == 0x1f) {
            return "工作日";
        }
        if (daysMask == 0x60) {
            return "周末";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if ((daysMask & (1 << i)) != 0) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append("一二三四五六日".charAt(i));
            }
        }
        return sb.toString();
    }

    public String describe() {
        return daysText() + "  " + formatTime(startMinute) + "–" + formatTime(endMinute);
    }

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        JSONArray days = new JSONArray();
        for (int i = 0; i < 7; i++) {
            if ((daysMask & (1 << i)) != 0) {
                days.put(i + 1);
            }
        }
        o.put("days", days);
        o.put("start", formatTime(startMinute));
        o.put("end", formatTime(endMinute));
        return o;
    }

    public static TimeWindow fromJson(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        int mask = 0;
        JSONArray days = obj.optJSONArray("days");
        if (days != null) {
            for (int i = 0; i < days.length(); i++) {
                int day = days.optInt(i, 0);
                if (day >= 1 && day <= 7) {
                    mask |= 1 << (day - 1);
                }
            }
        } else {
            mask = obj.optInt("daysMask", 0);
        }
        int start = parseTime(obj.optString("start", ""), -1);
        int end = parseTime(obj.optString("end", ""), -1);
        if (start < 0 || end < 0) {
            start = obj.optInt("startMinute", -1);
            end = obj.optInt("endMinute", -1);
        }
        TimeWindow window = new TimeWindow(mask, start, end);
        return window.isValid() ? window : null;
    }

    public static int parseTime(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        String[] parts = value.trim().split(":");
        if (parts.length != 2) {
            return fallback;
        }
        try {
            int hour = Integer.parseInt(parts[0]);
            int minute = Integer.parseInt(parts[1]);
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                return fallback;
            }
            return hour * 60 + minute;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static List<TimeWindow> parseList(JSONArray array) {
        List<TimeWindow> out = new ArrayList<>();
        if (array == null) {
            return out;
        }
        for (int i = 0; i < array.length() && i < 32; i++) {
            TimeWindow window = fromJson(array.optJSONObject(i));
            if (window != null) {
                out.add(window);
            }
        }
        return out;
    }

    public static JSONArray toArray(List<TimeWindow> windows) throws Exception {
        JSONArray array = new JSONArray();
        for (TimeWindow window : windows) {
            array.put(window.toJson());
        }
        return array;
    }
}
