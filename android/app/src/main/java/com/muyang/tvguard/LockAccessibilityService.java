package com.muyang.tvguard;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.ScreenshotResult;
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Optional anti-escape watchdog. It never reads screen content; it only observes which package is
 * in front and asks the guard service to re-show the mask. Needs the user/ADB to enable it.
 */
public final class LockAccessibilityService extends AccessibilityService {
    private static final String TAG = "TVGuardA11y";
    private static volatile LockAccessibilityService sInstance;
    private final ExecutorService screenshotExecutor = Executors.newSingleThreadExecutor();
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
        sInstance = this;
        App.setAccessibilityServiceAlive(true);
        Log.i(TAG, "Accessibility watchdog connected");
        if (!App.isEnforcementPaused() && !App.isInternalScreenVisible()) {
            enforceIfLocked();
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (sInstance == this) sInstance = null;
        App.setAccessibilityServiceAlive(false);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) sInstance = null;
        screenshotExecutor.shutdownNow();
        App.setAccessibilityServiceAlive(false);
        super.onDestroy();
    }

    public interface ScreenshotCallback {
        void onSuccess(byte[] jpeg, int width, int height);

        void onError(String message);
    }

    /** Silent one-shot screenshot through the enabled accessibility service. */
    public static void captureScreenshot(ScreenshotCallback callback) {
        LockAccessibilityService service = sInstance;
        if (service == null) {
            callback.onError("无障碍服务未启用");
            return;
        }
        if (Build.VERSION.SDK_INT < 30) {
            callback.onError("电视系统低于 Android 11，无法静默截屏");
            return;
        }
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, service.screenshotExecutor,
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult result) {
                            service.screenshotExecutor.execute(() -> {
                                HardwareBuffer buffer = null;
                                Bitmap wrapped = null;
                                Bitmap copy = null;
                                try {
                                    buffer = result.getHardwareBuffer();
                                    ColorSpace colorSpace = result.getColorSpace();
                                    wrapped = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
                                    Log.i(TAG, "Accessibility screenshot bufferFormat=" + buffer.getFormat()
                                            + " colorSpace=" + colorSpace
                                            + " bitmapConfig=" + (wrapped == null ? "null" : wrapped.getConfig()));
                                    if (wrapped == null) throw new IllegalStateException("空截图");
                                    copy = wrapped.copy(Bitmap.Config.ARGB_8888, false);
                                    if (copy == null) throw new IllegalStateException("截图转换失败");
                                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                                    if (!copy.compress(Bitmap.CompressFormat.JPEG, 70, out)) {
                                        throw new IllegalStateException("截图编码失败");
                                    }
                                    callback.onSuccess(out.toByteArray(), copy.getWidth(), copy.getHeight());
                                } catch (Throwable t) {
                                    Log.w(TAG, "Accessibility screenshot failed", t);
                                    callback.onError("截屏失败");
                                } finally {
                                    if (copy != null) copy.recycle();
                                    if (wrapped != null) wrapped.recycle();
                                    if (buffer != null) buffer.close();
                                }
                            });
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            callback.onError("系统截屏失败 (" + errorCode + ")");
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "Accessibility screenshot request failed", t);
            callback.onError("截屏请求失败");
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
