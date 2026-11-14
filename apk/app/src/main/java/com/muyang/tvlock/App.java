package com.muyang.tvguard;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class App extends Application {
    public static final String CHANNEL_GUARD = "guard";
    private static volatile long sEnforcementPausedUntil = 0L;
    private static volatile boolean sInternalScreenVisible = false;
    private static volatile boolean sGuardServiceAlive = false;
    private static volatile boolean sAccessibilityServiceAlive = false;

    @Override
    public void onCreate() {
        super.onCreate();
        Store.clearLegacyCloudData(this);
        createChannel();
        installCrashLogger();
        Log.i("TVGuard", "Application started on " + Store.buildInfo());
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        NotificationChannel old = nm.getNotificationChannel(CHANNEL_GUARD);
        if (old != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_GUARD, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_description));
        channel.setShowBadge(false);
        channel.enableLights(false);
        channel.enableVibration(false);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                File file = new File(getFilesDir(), "crash.log");
                StringWriter sw = new StringWriter();
                throwable.printStackTrace(new PrintWriter(sw));
                String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
                try (FileWriter writer = new FileWriter(file, true)) {
                    writer.write("\n\n===== " + stamp + " =====\n");
                    writer.write(sw.toString());
                }
            } catch (Exception ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    /** Temporarily suppress the accessibility watchdog while a system permission dialog is shown. */
    public static void pauseEnforcement(long millis) {
        sEnforcementPausedUntil = Math.max(sEnforcementPausedUntil, System.currentTimeMillis() + millis);
    }

    public static boolean isEnforcementPaused() {
        return System.currentTimeMillis() < sEnforcementPausedUntil;
    }

    public static void resumeEnforcement() {
        sEnforcementPausedUntil = 0L;
    }

    /** Setup/Settings are internal screens; do not slam the lock screen over an admin view. */
    public static void setInternalScreenVisible(boolean visible) {
        sInternalScreenVisible = visible;
    }

    public static boolean isInternalScreenVisible() {
        return sInternalScreenVisible;
    }

    public static void setGuardServiceAlive(boolean alive) {
        sGuardServiceAlive = alive;
    }

    public static boolean isGuardServiceAlive() {
        return sGuardServiceAlive;
    }

    public static void setAccessibilityServiceAlive(boolean alive) {
        sAccessibilityServiceAlive = alive;
    }

    public static boolean isAccessibilityServiceAlive() {
        return sAccessibilityServiceAlive;
    }
}
