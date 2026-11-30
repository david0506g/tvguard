package com.muyang.tvguard.revival;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * Survival trigger, not a notification reader.
 *
 * Xiaomi's HyperOS kills every third-party process on TV standby and drops its accessibility
 * approval. Notification-listener approval survives that force-stop, and the system binds this
 * service again shortly after the process dies. That bind restarts our process; we then restore
 * the accessibility service (using ADB-granted WRITE_SECURE_SETTINGS) and arm the lock again.
 *
 * No notification content is read, stored or forwarded.
 */
public final class RevivalListener extends NotificationListenerService {
    private static final String TAG = "TVGuardRevival";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private BroadcastReceiver unlockReceiver;
    private boolean unlockRegistered;

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "revival listener created");
        registerUnlockReceiverIfNeeded();
        RevivalController.onListenerEvent(this, "service created");
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "revived by notification listener binding");
        registerUnlockReceiverIfNeeded();
        RevivalController.onListenerEvent(this, "listener connected");
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.w(TAG, "notification listener disconnected; asking system to rebind");
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                requestRebind(new ComponentName(this, RevivalListener.class));
            }
        } catch (Throwable ignored) {
        }
        MAIN.postDelayed(() -> RevivalController.onListenerEvent(this, "listener disconnected"),
                1500L);
    }

    private void registerUnlockReceiverIfNeeded() {
        if (isUserUnlocked()) {
            return;
        }
        if (unlockRegistered) {
            return;
        }
        unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                Log.i(TAG, "user unlocked; resuming revival");
                RevivalController.onListenerEvent(RevivalListener.this, "user unlocked");
            }
        };
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(unlockReceiver, filter);
            }
            unlockRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private boolean isUserUnlocked() {
        try {
            if (Build.VERSION.SDK_INT < 24) {
                return true;
            }
            UserManager um = (UserManager) getSystemService(Context.USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return true;
        }
    }

    @Override
    public void onDestroy() {
        if (unlockRegistered && unlockReceiver != null) {
            try {
                unregisterReceiver(unlockReceiver);
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }
}
