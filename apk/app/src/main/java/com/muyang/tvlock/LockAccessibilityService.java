package com.muyang.tvguard;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Optional anti-escape watchdog. It never reads screen content; it only observes which package is
 * in front and asks the guard service to re-show the mask. Needs the user/ADB to enable it.
 */
public final class LockAccessibilityService extends AccessibilityService {
    private static final String TAG = "TVGuardA11y";
    private static final Set<String> IGNORED_PACKAGES = new HashSet<>(Arrays.asList(
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.inputmethod.latin",
            "com.google.android.inputmethod.latin",
            "com.baidu.input",
            "com.sohu.inputmethod.sogou",
            "com.iflytek.inputmethod"
    ));
    private long lastEnforceAt;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        App.setAccessibilityServiceAlive(true);
        Log.i(TAG, "Accessibility watchdog connected");
        if (!App.isEnforcementPaused() && !App.isInternalScreenVisible()) {
            enforceIfLocked();
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        App.setAccessibilityServiceAlive(false);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        App.setAccessibilityServiceAlive(false);
        super.onDestroy();
    }

    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    private void bringLockForward() {
        if (App.isEnforcementPaused() || App.isInternalScreenVisible()
                || !isScreenInteractive()) {
            return;
        }
        try {
            Intent intent = new Intent(this, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(intent);
        } catch (Exception e) {
            Log.w(TAG, "Could not restore lock after accessibility reconnect", e);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return;
        }
        if (App.isEnforcementPaused()) {
            return;
        }
        if (!Store.isProvisioned(this) || !Store.isLocked(this)) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        String packageName = pkg == null ? "" : pkg.toString();
        if (packageName.isEmpty() || packageName.equals(getPackageName())
                || IGNORED_PACKAGES.contains(packageName)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastEnforceAt < 1200) {
            return;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                return;
            }
        } catch (Exception ignored) {
        }
        lastEnforceAt = now;
        Log.i(TAG, "Foreground package " + packageName + " escaped; restoring lock");
        bringLockForward();
        GuardService.start(this, GuardService.ACTION_ENFORCE);
    }

    private void enforceIfLocked() {
        if (Store.isProvisioned(this) && Store.isLocked(this)
                && !App.isEnforcementPaused() && !App.isInternalScreenVisible()) {
            bringLockForward();
            GuardService.start(this, GuardService.ACTION_ENFORCE);
        }
    }

    @Override
    public void onInterrupt() {
        // Nothing to interrupt.
    }
}
