package com.muyang.tvguard.revival;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import com.muyang.tvguard.App;
import com.muyang.tvguard.BootReceiver;
import com.muyang.tvguard.GuardReceiver;
import com.muyang.tvguard.LockAccessibilityService;
import com.muyang.tvguard.Store;
import com.muyang.tvguard.WakeReceiver;
import com.muyang.tvguard.WatchdogReceiver;
import com.muyang.tvguard.WindowEndReceiver;

import java.util.ArrayList;
import java.util.List;

/**
 * Repairs the permissions that Xiaomi clears when it force-stops TV Guard at standby.
 *
 * Accessibility approval is dropped for force-stopped apps, but an ADB grant of
 * WRITE_SECURE_SETTINGS lets the app put its accessibility component back. Notification-listener
 * approval survives the force-stop and is what brings the process back in the first place.
 */
public final class GuardRepair {
    private static final String TAG = "TVGuardRepair";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static long lastToggleAt;

    private GuardRepair() {
    }

    public static ComponentName accessibilityComponent(Context context) {
        return new ComponentName(context, LockAccessibilityService.class);
    }

    public static ComponentName revivalComponent(Context context) {
        return new ComponentName(context, RevivalListener.class);
    }

    public static boolean hasWriteSecureSettings(Context context) {
        try {
            return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isAccessibilityEnabled(Context context) {
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String target = accessibilityComponent(context).flattenToString();
            for (String entry : split(enabled)) {
                ComponentName component = ComponentName.unflattenFromString(entry);
                if (component != null && component.flattenToString().equals(target)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isNotificationListenerEnabled(Context context) {
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(),
                    "enabled_notification_listeners");
            String target = revivalComponent(context).flattenToString();
            for (String entry : split(enabled)) {
                ComponentName component = ComponentName.unflattenFromString(entry);
                if (component != null && component.flattenToString().equals(target)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Ensures our accessibility service is in the secure setting. If it is already listed but not
     * connected (a dead process was force-stopped), removes and re-adds it after a short delay
     * because writing the same value does not make AccessibilityManagerService rebind it.
     *
     * @return true when a repair was attempted
     */
    public static boolean ensureAccessibility(Context context) {
        Context app = context.getApplicationContext();
        if (!hasWriteSecureSettings(app) || !Store.isProvisioned(app)) {
            return false;
        }
        restoreComponents(app);
        boolean listed = isAccessibilityEnabled(app);
        boolean connected = App.isAccessibilityServiceAlive();
        if (listed && connected) {
            return false;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastToggleAt < 8_000L) {
            return false;
        }
        try {
            if (!listed) {
                addAccessibility(app);
                Store.noteAccessibilityRepair(app);
                Log.i(TAG, "Accessibility service was cleared; re-added");
                return true;
            }
            if (connected) {
                return false;
            }
            lastToggleAt = now;
            removeAccessibility(app);
            MAIN.postDelayed(() -> {
                addAccessibility(app);
                Store.noteAccessibilityRepair(app);
                Log.i(TAG, "Accessibility service was enabled but unbound; rebound");
            }, 1_400L);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Could not repair accessibility: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static void addAccessibility(Context context) {
        try {
            String current = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            List<String> entries = split(current);
            String target = accessibilityComponent(context).flattenToString();
            boolean found = false;
            for (String entry : entries) {
                ComponentName c = ComponentName.unflattenFromString(entry);
                if (c != null && c.flattenToString().equals(target)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                entries.add(target);
            }
            Settings.Secure.putString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, join(entries));
            Settings.Secure.putInt(context.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (Throwable t) {
            Log.w(TAG, "Accessibility write failed: " + t.getClass().getSimpleName());
        }
    }

    private static void removeAccessibility(Context context) {
        try {
            String current = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            List<String> entries = split(current);
            String target = accessibilityComponent(context).flattenToString();
            entries.removeIf(entry -> {
                ComponentName c = ComponentName.unflattenFromString(entry);
                return c != null && c.flattenToString().equals(target);
            });
            Settings.Secure.putString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, join(entries));
        } catch (Throwable t) {
            Log.w(TAG, "Accessibility remove failed: " + t.getClass().getSimpleName());
        }
    }

    /** Re-enable receivers/components that may have been disabled by an aggressive firmware. */
    public static void restoreComponents(Context context) {
        PackageManager pm = context.getPackageManager();
        ComponentName[] components = {
                new ComponentName(context, BootReceiver.class),
                new ComponentName(context, WakeReceiver.class),
                new ComponentName(context, WatchdogReceiver.class),
                new ComponentName(context, WindowEndReceiver.class),
                new ComponentName(context, GuardReceiver.class),
                new ComponentName(context, RevivalListener.class)
        };
        for (ComponentName component : components) {
            try {
                int state = pm.getComponentEnabledSetting(component);
                if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        || state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                        || state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED) {
                    pm.setComponentEnabledSetting(component,
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                            PackageManager.DONT_KILL_APP);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static String adbCommands(Context context) {
        String pkg = context.getPackageName();
        return "adb shell pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS\n"
                + "adb shell appops set " + pkg + " ACCESS_RESTRICTED_SETTINGS allow\n"
                + "adb shell cmd notification allow_listener " + pkg + "/"
                + pkg + ".revival.RevivalListener";
    }

    private static List<String> split(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (String part : value.split(":")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static String join(List<String> entries) {
        StringBuilder sb = new StringBuilder();
        for (String entry : entries) {
            if (entry == null || entry.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(':');
            }
            sb.append(entry.trim());
        }
        return sb.toString();
    }
}
