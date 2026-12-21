package com.muyang.tvguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.view.Display;
import android.util.Log;

import com.muyang.tvguard.revival.GuardRepair;
import com.muyang.tvguard.remote.RemoteGrant;
import com.muyang.tvguard.remote.RemoteGrantClient;
import com.muyang.tvguard.remote.RemoteGrantManager;
import com.muyang.tvguard.remote.RemotePauseManager;
import com.muyang.tvguard.remote.LocalScreenshotServer;


/** Keeps the boot lock armed, enforces the local schedule, and re-launches the mask. */
public final class GuardService extends Service {
    private static final String TAG = "TVGuardGuard";
    public static final String ACTION_ARM = "com.muyang.tvguard.ARM";
    public static final String ACTION_ENFORCE = "com.muyang.tvguard.ENFORCE";
    public static final String ACTION_UNLOCKED = "com.muyang.tvguard.UNLOCKED";
    public static final String ACTION_WATCHDOG = "com.muyang.tvguard.WATCHDOG";
    public static final String ACTION_IDLE = "com.muyang.tvguard.IDLE";
    private static final int NOTIFICATION_ID = 0x5456;
    private static final long RETRY_DELAY_MS = 2500L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BroadcastReceiver screenReceiver;
    private BroadcastReceiver grantReceiver;
    private BroadcastReceiver pauseReceiver;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private int lastDisplayState = Display.STATE_UNKNOWN;
    private boolean displayListenerRegistered;
    private PowerManager.WakeLock wakeLock;
    private int launchAttempts;
    private boolean foregroundStarted;
    private boolean receiversRegistered;
    private boolean grantReceiverRegistered;
    private boolean pauseReceiverRegistered;
    private ExecutorService telemetryExecutor;
    private int lastNotificationHash;

    private final Runnable grantWatchRunnable = new Runnable() {
        @Override
        public void run() {
            if (!Store.isProvisioned(GuardService.this)) {
                return;
            }
            boolean changed = false;
            if (RemoteGrantManager.expireIfNeeded(GuardService.this)) {
                changed = true;
                updateNotification();
            }
            if (RemotePauseManager.expireIfNeeded(GuardService.this)) {
                changed = true;
                updateNotification();
            }
            if (changed) {
                DeadlineManager.enforceDue(GuardService.this);
            }
            long now = System.currentTimeMillis();
            if (Store.getPauseUntil(GuardService.this) > now
                    && Store.isLocked(GuardService.this)
                    && isScreenInteractive()) {
                scheduleLaunch(250);
            }
            if (RemoteGrantManager.isActive(GuardService.this)
                    && Store.getPauseUntil(GuardService.this) <= now
                    && Store.isLocked(GuardService.this)
                    && isScreenInteractive()) {
                // The lock screen observes the active grant and dismisses itself.
                scheduleLaunch(250);
            }
            handler.postDelayed(this, 5_000L);
        }
    };

    private final Runnable deadlineWatchRunnable = new Runnable() {
        @Override
        public void run() {
            if (!Store.isProvisioned(GuardService.this)) {
                return;
            }
            DeadlineManager.enforceDue(GuardService.this);
            handler.postDelayed(this, 5_000L);
        }
    };

    private final Runnable launchRunnable = new Runnable() {
        @Override
        public void run() {
            if (!Store.isProvisioned(GuardService.this) || !Store.isLocked(GuardService.this)) {
                return;
            }
            if (launchLockActivity()) {
                launchAttempts = 0;
            } else if (launchAttempts < 3) {
                launchAttempts++;
                handler.postDelayed(this, RETRY_DELAY_MS * launchAttempts);
            }
        }
    };

    private final Runnable periodicRunnable = new Runnable() {
        @Override
        public void run() {
            if (!Store.isProvisioned(GuardService.this)) {
                stopSelf();
                return;
            }
            if (Store.isLocked(GuardService.this) || Store.isRelockOnScreenOff(GuardService.this)) {
                WatchdogReceiver.schedule(GuardService.this, 15 * 60_000L);
            }
            if (Store.isProvisioned(GuardService.this)) {
                Store.writeGuardHeartbeat(GuardService.this);
                if (!App.isAccessibilityServiceAlive()) {
                    GuardRepair.ensureAccessibility(GuardService.this);
                }
                UsageTracker.tick(GuardService.this);
                LocalScreenshotServer.refreshNetwork(GuardService.this);
                if (Store.isRemoteBound(GuardService.this)) {
                    syncRemoteState();
                    if (UsageTracker.isReportDue(GuardService.this)) {
                        reportUsage();
                    }
                }
            }
            handler.postDelayed(this, 60_000L);
        }
    };

    public static void start(Context context, String action) {
        Context app = context.getApplicationContext();
        Intent intent = new Intent(app, GuardService.class);
        if (action != null) {
            intent.setAction(action);
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(intent);
            } else {
                app.startService(intent);
            }
        } catch (Exception e) {
            Log.w(TAG, "startForegroundService failed: " + e.getMessage());
            try {
                app.startService(intent);
            } catch (Exception e2) {
                Log.e(TAG, "Could not start guard service", e2);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startAsForeground("护苗屏锁正在运行", "锁屏守护已启用");
        App.setGuardServiceAlive(true);
        if (Store.isProvisioned(this)) {
            Store.writeGuardHeartbeat(this);
            if (!isScreenInteractive()) {
                // Aerial's noteStartedInStandby: the process may have been revived after the
                // firmware killed us in standby, with the SCREEN_OFF broadcast already missed.
                Store.noteScreenOff(this, "服务在息屏中启动");
            }
            handler.postDelayed(() -> GuardRepair.ensureAccessibility(this), 2500L);
        }
        registerScreenReceiver();
        registerGrantReceiver();
        registerPauseReceiver();
        registerDisplayListener();
        telemetryExecutor = Executors.newSingleThreadExecutor();
        if (Store.isProvisioned(this)) {
            UsageTracker.tick(this);
            if (Store.isRemoteBound(this) && UsageTracker.isReportDue(this)) {
                reportUsage();
            }
        }
        handler.post(periodicRunnable);
        handler.post(deadlineWatchRunnable);
        handler.post(grantWatchRunnable);
        if (Store.isRemoteBound(this)) {
            RemoteGrantClient.start(this);
        }
        LocalScreenshotServer.start(this);
        if (!Store.isProvisioned(this)) {
            stopSelf();
            return;
        }
        DeadlineManager.reconcile(this);
        if (Store.getPauseUntil(this) > System.currentTimeMillis() && !Store.isLocked(this)) {
            Store.markLocked(this, "家长临时停用");
            WatchdogReceiver.schedule(this, 10 * 60_000L);
        }
        if (Store.isLocked(this)) {
            scheduleLaunch(600);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Store.isProvisioned(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!foregroundStarted) {
            startAsForeground("护苗屏锁正在运行", "锁屏守护已启用");
        }
        if (Store.isProvisioned(this)) {
            Store.writeGuardHeartbeat(this);
            DeadlineManager.reconcile(this);
            if (Store.isRemoteBound(this)) {
                RemoteGrantClient.start(this);
            }
            LocalScreenshotServer.start(this);
        }
        String action = intent == null ? null : intent.getAction();
        if (action == null || ACTION_ARM.equals(action)) {
            // ACTION_ARM is only a request to keep the guard running. Every explicit arm path
            // (boot, wake, settings, notification, revival) persists the locked state first.
            // A START_STICKY restart may deliver a null or stale ARM intent after the viewer has
            // already unlocked; it must never re-lock that live session by itself.
            launchAttempts = 0;
            handler.removeCallbacks(periodicRunnable);
            handler.post(periodicRunnable);
            if (Store.isLocked(this)) {
                WatchdogReceiver.schedule(this, 10 * 60_000L);
                scheduleLaunch(650);
            }
            updateNotification();
        } else if (ACTION_ENFORCE.equals(action)) {
            if (Store.isLocked(this)) {
                scheduleLaunch(150);
            }
        } else if (ACTION_UNLOCKED.equals(action)) {
            handleUnlocked();
        } else if (ACTION_WATCHDOG.equals(action)) {
            if (Store.isLocked(this)) {
                scheduleLaunch(300);
                WatchdogReceiver.schedule(this, 15 * 60_000L);
            }
            updateNotification();
        } else if (ACTION_IDLE.equals(action)) {
            updateNotification();
        }
        return START_STICKY;
    }

    private void handleUnlocked() {
        handler.removeCallbacks(launchRunnable);
        updateNotification();
        long now = System.currentTimeMillis();
        long lockAt = Store.getLockAt(this);
        if (lockAt > now) {
            WindowEndReceiver.scheduleAt(this, lockAt);
        } else {
            WindowEndReceiver.cancel(this);
        }
        boolean remoteWatch = Store.isRemoteBound(this)
                || RemoteGrantManager.isActive(this)
                || Store.getPauseUntil(this) > now;
        boolean deadlineWatch = lockAt > now;
        if ((Store.isRelockOnScreenOff(this) || deadlineWatch || remoteWatch)
                && Store.isProvisioned(this)) {
            // Stay foreground so a Xiaomi fast-standby/off->on transition can re-arm the lock,
            // and so a lock deadline can be enforced while the TV stays on.
            WatchdogReceiver.schedule(this, 15 * 60_000L);
            Log.i(TAG, "Unlocked; staying alive for wake/deadline/remote relock");
        } else {
            WatchdogReceiver.cancel(this);
            stopForeground(true);
            foregroundStarted = false;
            stopSelf();
        }
    }

    private void scheduleLaunch(long delayMs) {
        if (!Store.isLocked(this)) {
            return;
        }
        handler.removeCallbacks(launchRunnable);
        handler.postDelayed(launchRunnable, delayMs);
    }

    private boolean launchLockActivity() {
        if (!Store.isProvisioned(this) || !Store.isLocked(this)) {
            return false;
        }
        if (!isScreenInteractive()) {
            // Never wake the panel while the user has turned the TV off.
            Log.i(TAG, "Screen is off; deferring lock until wake");
            return true;
        }
        if (App.isEnforcementPaused()) {
            Log.i(TAG, "Enforcement temporarily paused for a system permission dialog");
            return true;
        }
        if (App.isInternalScreenVisible()) {
            Log.i(TAG, "Admin/setup screen is visible; not interrupting it");
            return true;
        }
        try {
            Intent intent = new Intent(this, LockActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            intent.putExtra(LockActivity.EXTRA_FROM_GUARD, true);
            startActivity(intent);
            Log.i(TAG, "Requested lock screen: " + Store.getLockReason(this));
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Could not launch lock screen", e);
            return false;
        }
    }

    // --------------------------------------------------------------- lifecycle

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (Store.isProvisioned(this) && Store.isLocked(this)) {
            scheduleLaunch(250);
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        RemoteGrantClient.stop(this);
        LocalScreenshotServer.stop(this);
        if (telemetryExecutor != null) {
            telemetryExecutor.shutdownNow();
            telemetryExecutor = null;
        }
        if (pauseReceiverRegistered && pauseReceiver != null) {
            try {
                unregisterReceiver(pauseReceiver);
            } catch (Exception ignored) {
            }
        }
        if (grantReceiverRegistered && grantReceiver != null) {
            try {
                unregisterReceiver(grantReceiver);
            } catch (Exception ignored) {
            }
        }
        if (receiversRegistered && screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Exception ignored) {
            }
        }
        if (displayListenerRegistered && displayManager != null && displayListener != null) {
            try {
                displayManager.unregisterDisplayListener(displayListener);
            } catch (Exception ignored) {
            }
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        App.setGuardServiceAlive(false);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // --------------------------------------------------------------- receivers

    private void registerGrantReceiver() {
        grantReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !RemoteGrantManager.ACTION_GRANT_UPDATED.equals(intent.getAction())) {
                    return;
                }
                Log.i(TAG, "Temporary grant updated");
                long now = System.currentTimeMillis();
                boolean paused = Store.getPauseUntil(context) > now;
                RemoteGrant grant = RemoteGrantManager.current(context);
                if (grant != null && grant.endAt > now && !paused) {
                    long current = Store.getLockAt(context);
                    long next = Store.isLocked(context)
                            ? grant.endAt : Math.max(current, grant.endAt);
                    Store.setLockAt(context, next);
                    WindowEndReceiver.scheduleAt(context, next);
                }
                updateNotification();
                if (RemoteGrantManager.isActive(context)
                        && !paused
                        && Store.isLocked(context)) {
                    scheduleLaunch(150);
                }
            }
        };
        IntentFilter filter = new IntentFilter(RemoteGrantManager.ACTION_GRANT_UPDATED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(grantReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(grantReceiver, filter);
            }
            grantReceiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "Grant receiver registration failed", e);
        }
    }

    private void registerPauseReceiver() {
        pauseReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !RemotePauseManager.ACTION_PAUSE_UPDATED.equals(intent.getAction())) {
                    return;
                }
                updateNotification();
                long now = System.currentTimeMillis();
                long pauseEnd = RemotePauseManager.endAt(context);
                if (pauseEnd > now) {
                    Store.setPauseUntil(context, pauseEnd);
                    Store.setLockAt(context, 0L);
                    WindowEndReceiver.cancel(context);
                    Store.markLocked(context, "家长临时停用");
                    WatchdogReceiver.schedule(context, 10 * 60_000L);
                    scheduleLaunch(150);
                    Log.i(TAG, "Temporary pause active; lock requested");
                } else {
                    Store.setPauseUntil(context, 0L);
                }
            }
        };
        IntentFilter filter = new IntentFilter(RemotePauseManager.ACTION_PAUSE_UPDATED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pauseReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(pauseReceiver, filter);
            }
            pauseReceiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "Pause receiver registration failed", e);
        }
    }

    private void syncRemoteState() {
        ExecutorService executor = telemetryExecutor;
        if (executor == null || executor.isShutdown()) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    RemoteBindingClient.syncRemoteState(GuardService.this);
                } catch (Exception e) {
                    Log.w(TAG, "Remote state sync failed", e);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "Remote state sync scheduling failed", e);
        }
    }

    private void reportUsage() {
        ExecutorService executor = telemetryExecutor;
        if (executor == null || executor.isShutdown()) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    RemoteBindingClient.reportUsage(GuardService.this);
                } catch (Exception e) {
                    Log.w(TAG, "Usage report failed", e);
                    UsageTracker.markReported(GuardService.this);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "Usage report scheduling failed", e);
        }
    }

    private void registerScreenReceiver() {
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? "" : intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    if (Store.isProvisioned(context)) {
                        Store.noteScreenOff(context, "广播息屏");
                    }
                    if (Store.isProvisioned(context) && Store.isRelockOnScreenOff(GuardService.this)
                            && !Store.isLocked(context)) {
                        Store.markLocked(context, "息屏重新锁定");
                    }
                    Store.writeGuardHeartbeat(context);
                    updateNotification();
                } else if (Intent.ACTION_SCREEN_ON.equals(action)
                        || Intent.ACTION_USER_PRESENT.equals(action)) {
                    if (!Store.isProvisioned(context)) {
                        return;
                    }
                    if (!Store.isLocked(context)) {
                        if (!Store.isRelockOnScreenOff(GuardService.this)) {
                            return;
                        }
                        Store.markLocked(context, "唤醒后重新锁定");
                    }
                    updateNotification();
                    WatchdogReceiver.schedule(context, 10 * 60_000L);
                    scheduleLaunch(350);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, filter);
            }
            receiversRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "Screen receiver registration failed", e);
        }
    }

    private void registerDisplayListener() {
        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (displayManager == null) {
            return;
        }
        try {
            Display display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            if (display != null) {
                lastDisplayState = display.getState();
            }
        } catch (Exception ignored) {
        }
        displayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
            }

            @Override
            public void onDisplayRemoved(int displayId) {
            }

            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId != Display.DEFAULT_DISPLAY) {
                    return;
                }
                try {
                    Display display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
                    if (display == null) {
                        return;
                    }
                    int state = display.getState();
                    int previous = lastDisplayState;
                    lastDisplayState = state;
                    if (state == Display.STATE_OFF || state == Display.STATE_DOZE
                            || state == Display.STATE_DOZE_SUSPEND) {
                        if (Store.isProvisioned(GuardService.this)) {
                            Store.noteScreenOff(GuardService.this, "显示状态息屏");
                        }
                        if (Store.isProvisioned(GuardService.this)
                                && Store.isRelockOnScreenOff(GuardService.this)
                                && !Store.isLocked(GuardService.this)) {
                            Store.markLocked(GuardService.this, "息屏/待机");
                            updateNotification();
                        }
                        Store.writeGuardHeartbeat(GuardService.this);
                        handler.removeCallbacks(launchRunnable);
                    } else if (state == Display.STATE_ON
                            && (previous == Display.STATE_OFF
                            || previous == Display.STATE_DOZE
                            || previous == Display.STATE_DOZE_SUSPEND
                            || previous == Display.STATE_UNKNOWN)) {
                        if (Store.isProvisioned(GuardService.this)) {
                            if (!Store.isLocked(GuardService.this)) {
                                if (!Store.isRelockOnScreenOff(GuardService.this)) {
                                    return;
                                }
                                Store.markLocked(GuardService.this, "唤醒后重新锁定");
                            }
                            Store.writeGuardHeartbeat(GuardService.this);
                            updateNotification();
                            WatchdogReceiver.schedule(GuardService.this, 10 * 60_000L);
                            scheduleLaunch(350);
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Display change handling failed", e);
                }
            }
        };
        try {
            displayManager.registerDisplayListener(displayListener, handler);
            displayListenerRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "Display listener registration failed", e);
        }
    }

    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    // ------------------------------------------------------------- notification

    private void startAsForeground(String title, String text) {
        Notification notification = buildNotification(title, text);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            foregroundStarted = true;
            acquireWakeBriefly();
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    private void updateNotification() {
        if (!foregroundStarted) {
            return;
        }
        boolean locked = Store.isLocked(this);
        String title = locked ? "护苗屏锁 · 锁屏已启用" : "护苗屏锁 · 守护待命";
        String text = locked ? "点击返回锁屏。遥控器操作将由锁屏接管。"
                : (Store.isRelockOnScreenOff(GuardService.this) ? "已解除。下次开机或唤醒电视时会重新锁定。"
                : "已解除。下次开机时会重新锁定。");
        Notification notification = buildNotification(title, text);
        int hash = (title + "|" + text).hashCode();
        if (hash == lastNotificationHash) {
            return;
        }
        lastNotificationHash = hash;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, notification);
            }
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification(String title, String text) {
        Intent contentIntent = new Intent(this, Store.isLocked(this) ? LockActivity.class : SettingsActivity.class);
        contentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(this, 10, contentIntent, piFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, App.CHANNEL_GUARD);
        } else {
            builder = new Notification.Builder(this);
            builder.setPriority(Notification.PRIORITY_LOW);
        }
        builder.setSmallIcon(R.drawable.ic_stat_lock)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_SECRET);

        Intent lockIntent = new Intent(this, GuardReceiver.class).setAction(ACTION_ARM);
        PendingIntent lockPi = PendingIntent.getBroadcast(this, 11, lockIntent, piFlags);
        builder.addAction(new Notification.Action.Builder(
                R.drawable.ic_stat_lock, "立即锁定", lockPi).build());

        if (Store.isLocked(this)) {
            Intent openIntent = new Intent(this, LockActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent openPi = PendingIntent.getActivity(this, 12, openIntent, piFlags);
            builder.addAction(new Notification.Action.Builder(
                    R.drawable.ic_stat_lock, "打开锁屏", openPi).build());
        }
        return builder.build();
    }

    private void acquireWakeBriefly() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) {
                return;
            }
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TVGuard:guard");
                wakeLock.setReferenceCounted(false);
            }
            wakeLock.acquire(45_000L);
        } catch (Exception ignored) {
        }
    }
}
