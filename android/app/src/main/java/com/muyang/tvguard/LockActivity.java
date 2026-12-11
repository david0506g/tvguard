package com.muyang.tvguard;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.Manifest;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import com.muyang.tvguard.face.FaceActivity;
import com.muyang.tvguard.remote.RemoteGrantManager;
import com.muyang.tvguard.remote.RemotePauseManager;

import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;

/** Full-screen mask. It owns every remote key while locked and evaluates the policy once a second. */
public final class LockActivity extends Activity implements LockView.Host {
    public static final String EXTRA_FROM_GUARD = "from_guard";
    private static final String TAG = "TVGuardScreen";
    private static final int REQ_FACE = 0x6601;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<Integer> consumedKeys = new HashSet<>();
    private LockView lockView;
    private PolicyManager.EffectivePolicy policy;
    private boolean unlocking;
    private boolean temporaryExit;
    private long lastPolicyLoad;
    private long autoUnlockArmedAt;
    private boolean faceAttemptInFlight;
    private boolean faceAutoTried;
    private boolean faceAutoScheduled;
    private CameraManager cameraManager;
    private final Set<String> availableCameras = new HashSet<>();
    private CameraManager.AvailabilityCallback cameraCallback;
    private boolean cameraCallbackRegistered;
    private boolean legacyCameraAvailable;
    private int cameraProbeAttempts;
    private final Runnable cameraProbeRunnable = () -> {
        if (!isFinishing()) {
            refreshCameraAvailability();
        }
    };

    private final Runnable autoFaceRunnable = new Runnable() {
        @Override
        public void run() {
            faceAutoScheduled = false;
            if (!isFinishing() && !unlocking && !temporaryExit && !faceAttemptInFlight
                    && !lockView.hasPinInput() && policy != null && policy.faceReady()
                    && policy.faceAuto && hasCameraPermission()
                    && policy.autoUnlockReason(Calendar.getInstance()) == null) {
                launchFace(true);
            }
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || unlocking) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastPolicyLoad > 3000) {
                refreshPolicy(false);
                lastPolicyLoad = now;
            }
            lockView.setOnline(NetworkMonitor.isNetworkAvailable(LockActivity.this));
            lockView.tick();
            boolean paused = Store.getPauseUntil(LockActivity.this) > System.currentTimeMillis();
            if (!paused && !lockView.hasPinInput()
                    && RemoteGrantManager.isActive(LockActivity.this)) {
                finishUnlock("家长临时授权", true);
                return;
            }
            if (!paused) {
                maybeAutoFace();
            }
            if (!lockView.isBusy() && policy != null) {
                Calendar calendar = Calendar.getInstance();
                String reason = paused ? null : policy.autoUnlockReason(calendar);
                if (reason != null && autoUnlockArmedAt == 0L) {
                    autoUnlockArmedAt = now;
                }
                if (reason != null && now - autoUnlockArmedAt >= 500) {
                    finishUnlock(reason, true);
                    return;
                }
                if (reason == null) {
                    autoUnlockArmedAt = 0L;
                }
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupWindow();
        lockView = new LockView(this);
        lockView.setHost(this);
        if (Store.getLockoutRemainingMs(this) > 0) {
            lockView.setLockoutUntil(Store.getLockoutUntil(this));
        }
        setContentView(lockView);
        lockView.focusView();
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_FROM_GUARD, false)) {
            Log.i(TAG, "Lock screen opened by guard service");
        }
        if (!Store.isProvisioned(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        // If a stale unlocked flag was left after a crash, treat this launch as armed.
        Store.markLocked(this, "锁屏前台");
        refreshPolicy(true);
        refreshCameraAvailability();
        autoUnlockArmedAt = 0L;
        faceAutoTried = false;
        faceAutoScheduled = false;
        handler.post(ticker);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (lockView != null) {
            lockView.focusView();
            refreshPolicy(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        temporaryExit = false;
        cameraProbeAttempts = 0;
        hideSystemUi();
        registerCameraAvailabilityCallback();
        refreshCameraAvailability();
        if (lockView != null) {
            lockView.focusView();
            refreshPolicy(true);
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(cameraProbeRunnable);
        unregisterCameraAvailabilityCallback();
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (!unlocking && !temporaryExit && Store.isLocked(this) && isScreenOn()) {
            GuardService.start(this, GuardService.ACTION_ENFORCE);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private boolean isScreenOn() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    private void setupWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        hideSystemUi();
    }

    private void hideSystemUi() {
        Window window = getWindow();
        if (window == null) {
            return;
        }
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attrs);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemUi();
            if (lockView != null) {
                lockView.focusView();
            }
        }
    }

    private void refreshPolicy(boolean force) {
        if (!force && System.currentTimeMillis() - lastPolicyLoad < 2500) {
            return;
        }
        policy = PolicyManager.load(this);
        lastPolicyLoad = System.currentTimeMillis();
        if (lockView != null) {
            lockView.setPolicy(policy);
            lockView.setOnline(NetworkMonitor.isNetworkAvailable(this));
            lockView.setFaceFocusPreferred(hasAvailableCamera());
        }
    }

    private boolean hasAvailableCamera() {
        synchronized (availableCameras) {
            return !availableCameras.isEmpty() || legacyCameraAvailable;
        }
    }

    private void refreshCameraAvailability() {
        Set<String> ids = new HashSet<>();
        boolean legacy = false;
        try {
            if (cameraManager == null) {
                cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);
            }
            if (cameraManager != null) {
                for (String id : cameraManager.getCameraIdList()) {
                    if (id != null) {
                        ids.add(id);
                    }
                }
            }
            if (ids.isEmpty()) {
                try {
                    legacy = android.hardware.Camera.getNumberOfCameras() > 0;
                } catch (Throwable ignored) {
                }
            }
            synchronized (availableCameras) {
                availableCameras.clear();
                availableCameras.addAll(ids);
                legacyCameraAvailable = legacy;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Could not query camera availability", t);
        }
        Log.i(TAG, "Camera availability count=" + ids.size() + ", legacy=" + legacy);
        if (ids.isEmpty() && !legacy && cameraProbeAttempts < 12) {
            cameraProbeAttempts++;
            handler.removeCallbacks(cameraProbeRunnable);
            handler.postDelayed(cameraProbeRunnable, 500);
        } else if (!ids.isEmpty() || legacy) {
            cameraProbeAttempts = 0;
            handler.removeCallbacks(cameraProbeRunnable);
        }
        if (lockView != null) {
            lockView.setFaceFocusPreferred(hasAvailableCamera());
        }
    }

    private void registerCameraAvailabilityCallback() {
        if (cameraCallbackRegistered) {
            return;
        }
        try {
            if (cameraManager == null) {
                cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);
            }
            if (cameraManager == null) {
                return;
            }
            if (cameraCallback == null) {
                cameraCallback = new CameraManager.AvailabilityCallback() {
                    @Override
                    public void onCameraAvailable(String cameraId) {
                        if (cameraId == null) {
                            return;
                        }
                        synchronized (availableCameras) {
                            availableCameras.add(cameraId);
                            cameraProbeAttempts = 0;
                        }
                        handler.removeCallbacks(cameraProbeRunnable);
                        if (lockView != null) {
                            lockView.setFaceFocusPreferred(hasAvailableCamera());
                        }
                    }

                    @Override
                    public void onCameraUnavailable(String cameraId) {
                        if (cameraId == null) {
                            return;
                        }
                        synchronized (availableCameras) {
                            availableCameras.remove(cameraId);
                        }
                        if (lockView != null) {
                            lockView.setFaceFocusPreferred(hasAvailableCamera());
                        }
                    }
                };
            }
            cameraManager.registerAvailabilityCallback(cameraCallback, handler);
            cameraCallbackRegistered = true;
        } catch (Throwable t) {
            Log.w(TAG, "Could not register camera availability callback", t);
        }
    }

    private void unregisterCameraAvailabilityCallback() {
        if (!cameraCallbackRegistered || cameraManager == null || cameraCallback == null) {
            return;
        }
        try {
            cameraManager.unregisterAvailabilityCallback(cameraCallback);
        } catch (Throwable ignored) {
        }
        cameraCallbackRegistered = false;
    }

    @Override
    public void onPinSubmitted(String pin) {
        if (unlocking) {
            return;
        }
        refreshPolicy(true);
        if (policy == null || policy.pinSpec == null) {
            lockView.showError("尚未配置解锁密码", 0L);
            return;
        }
        final String submitted = pin;
        AuthManager.verifyPin(this, submitted, (success, message, lockoutUntil) -> {
            if (isFinishing() || unlocking) {
                return;
            }
            if (success) {
                finishUnlock("密码", false);
            } else {
                lockView.showError(message, lockoutUntil);
            }
        });
    }

    @Override
    public void onMenuRequested() {
        if (unlocking) {
            return;
        }
        temporaryExit = true;
        Intent intent = new Intent(this, SettingsActivity.class);
        intent.putExtra(SettingsActivity.EXTRA_FROM_LOCK, true);
        try {
            startActivity(intent);
        } catch (Exception e) {
            temporaryExit = false;
            Log.w(TAG, "Could not open settings", e);
        }
    }

    @Override
    public void onFaceRequested() {
        if (unlocking || faceAttemptInFlight) {
            return;
        }
        refreshPolicy(true);
        if (policy == null || !policy.faceReady()) {
            lockView.showNotice("尚未启用或录入本地人脸，请先用密码进入设置");
            lockView.focusView();
            return;
        }
        faceAutoTried = true;
        launchFace(false);
    }

    private boolean hasCameraPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void maybeAutoFace() {
        if (faceAutoTried || faceAutoScheduled || unlocking || temporaryExit
                || faceAttemptInFlight || lockView == null || policy == null) {
            return;
        }
        if (!policy.faceReady() || !policy.faceAuto || lockView.hasPinInput()
                || !hasCameraPermission()) {
            return;
        }
        if (policy.autoUnlockReason(Calendar.getInstance()) != null) {
            // The allowed-time strategy wins; don't open a camera just before auto-unlock.
            return;
        }
        faceAutoTried = true;
        faceAutoScheduled = true;
        handler.postDelayed(autoFaceRunnable, 1400L);
    }

    private void launchFace(boolean automatic) {
        if (unlocking || faceAttemptInFlight) {
            return;
        }
        if (!Store.isProvisioned(this) || !Store.isFaceEnabled(this)
                || !com.muyang.tvguard.face.LocalFaceStore.hasProfile(this)) {
            if (!automatic) {
                lockView.showNotice("本机尚未录入人脸，请先用密码进入设置");
                lockView.focusView();
            }
            return;
        }
        faceAttemptInFlight = true;
        temporaryExit = true;
        try {
            Intent intent = new Intent(this, FaceActivity.class);
            intent.putExtra(FaceActivity.EXTRA_MODE, FaceActivity.MODE_VERIFY);
            startActivityForResult(intent, REQ_FACE);
        } catch (Exception e) {
            faceAttemptInFlight = false;
            temporaryExit = false;
            Log.w(TAG, "Could not open local face activity", e);
            lockView.showNotice("无法启动本地人脸识别");
            lockView.focusView();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FACE) {
            return;
        }
        faceAttemptInFlight = false;
        temporaryExit = false;
        if (resultCode == RESULT_OK) {
            finishUnlock("人脸识别", false);
            return;
        }
        String message = data == null ? null : data.getStringExtra(FaceActivity.EXTRA_RESULT_MESSAGE);
        if (message == null || message.trim().isEmpty()) {
            message = "人脸识别未完成，请重试或使用密码";
        }
        refreshPolicy(true);
        lockView.showNotice(message);
        lockView.focusView();
        hideSystemUi();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    private void finishUnlock(String method, boolean automatic) {
        if (unlocking) {
            return;
        }
        unlocking = true;
        handler.removeCallbacksAndMessages(null);
        Store.markUnlocked(this, method);
        DeadlineManager.applyUnlock(this, method);
        WatchdogReceiver.cancel(this);
        if (!automatic && lockView != null) {
            lockView.showSuccess(method);
        }
        GuardService.start(this, GuardService.ACTION_UNLOCKED);
        long delay = automatic ? 120L : 450L;
        handler.postDelayed(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 21) {
                    finishAndRemoveTask();
                } else {
                    finish();
                }
            } catch (Exception e) {
                finish();
            }
        }, delay);
    }

    @Override
    protected void onUserLeaveHint() {
        if (!unlocking && !temporaryExit && Store.isLocked(this)) {
            GuardService.start(this, GuardService.ACTION_ENFORCE);
        }
        super.onUserLeaveHint();
    }

    @Override
    public void onBackPressed() {
        // Never allow Back to leave the mask. LockView consumes it for deletion.
        if (lockView != null) {
            lockView.handleKeyDown(KeyEvent.KEYCODE_BACK);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER
                || code == KeyEvent.KEYCODE_HOME) {
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            boolean handled = lockView != null && lockView.handleKeyDown(code);
            if (handled) {
                consumedKeys.add(code);
                return true;
            }
            // Swallow launcher/Media/TV shortcut keys while the mask is up.
            if (isSwallowedShortcut(code)) {
                consumedKeys.add(code);
                return true;
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (consumedKeys.remove(code)) {
                return true;
            }
            return true;
        }
        return true;
    }

    private boolean isSwallowedShortcut(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_TV:
            case KeyEvent.KEYCODE_GUIDE:
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_SEARCH:
            case KeyEvent.KEYCODE_SETTINGS:
            case KeyEvent.KEYCODE_LAST_CHANNEL:
            case KeyEvent.KEYCODE_TV_INPUT:
            case KeyEvent.KEYCODE_STB_POWER:
            case KeyEvent.KEYCODE_STB_INPUT:
                return true;
            default:
                return false;
        }
    }
}
