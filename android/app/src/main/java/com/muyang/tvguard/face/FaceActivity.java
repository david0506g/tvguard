package com.muyang.tvguard.face;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.YuvImage;
import android.hardware.Camera;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.muyang.tvguard.App;
import com.muyang.tvguard.GuardService;
import com.muyang.tvguard.Store;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local face enrollment / verification. Camera frames are converted in memory, cropped, and
 * passed to TFLite; only normalized embeddings are stored (encrypted). No image file is written
 * and no face data touches the network.
 */
public final class FaceActivity extends Activity {
    public static final String EXTRA_MODE = "face_mode";
    public static final String EXTRA_RESULT_MESSAGE = "face_result_message";
    public static final String EXTRA_SCORE = "face_score";
    public static final int MODE_ENROLL = FaceOverlayView.MODE_ENROLL;
    public static final int MODE_VERIFY = FaceOverlayView.MODE_VERIFY;
    private static final String TAG = "TVGuardFaceActivity";
    private static final int REQ_CAMERA = 0xface;
    private static final long ANALYZE_THROTTLE_MS = 280L;
    private static final long ENROLL_SPACING_MS = 520L;
    private static final long ENROLL_COUNTDOWN_MS = 3_000L;
    private static final long VERIFY_TIMEOUT_MS = 16_000L;
    private static final long SUCCESS_HOLD_MS = 650L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<float[]> enrollment = new ArrayList<>();
    private List<float[]> templates = new ArrayList<>();

    private TextureView textureView;
    private FaceOverlayView overlay;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraManager cameraManager;
    private CameraDevice cameraDevice;
    private android.hardware.Camera legacyCamera;
    private int cameraProbeAttempts;
    private boolean cameraProbeScheduled;
    private final Runnable cameraProbeRunnable = () -> {
        cameraProbeScheduled = false;
        startCamera();
    };
    private byte[] legacyBuffer;
    private int legacyWidth;
    private int legacyHeight;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;
    private Surface previewSurface;
    private String cameraId;
    private Size frameSize;
    private int sensorOrientation;
    private int lensFacing;
    private int mode;

    private volatile boolean processing;
    private volatile boolean closing;
    private volatile boolean finished;
    private boolean previewReady;
    private boolean overlayReady;
    private boolean awaitingRetry;
    private boolean success;
    private boolean saving;
    private boolean permissionAsked;
    private boolean permissionDenied;
    private boolean permissionRequestInFlight;
    private volatile boolean paused;
    private int cameraGeneration;
    private CameraCharacteristics characteristics;
    private long lastAnalyzeAt;
    private long lastEnrollAt;
    private long verifyStartedAt;
    private int matchStreak;
    private boolean enrollCountdownRunning;
    private long enrollCountdownEnd;
    private float bestScore = -1f;
    private String lastError = "";

    private final Runnable enrollCountdownRunnable = new Runnable() {
        @Override
        public void run() {
            if (!enrollCountdownRunning) {
                return;
            }
            if (finished || paused || success || saving || awaitingRetry) {
                cancelEnrollCountdown();
                return;
            }
            long remaining = enrollCountdownEnd - System.currentTimeMillis();
            int seconds = (int) Math.ceil(remaining / 1000.0);
            if (seconds <= 0) {
                enrollCountdownRunning = false;
                if (overlay != null) {
                    overlay.setCountdown(0);
                    overlay.setStatus("开始采集，请保持正对镜头");
                    overlay.setHint("自动采集 " + FaceEngine.ENROLL_TEMPLATES
                            + " 个样本 · 请勿离开画面");
                }
                lastEnrollAt = 0L;
                Log.i(TAG, "Enrollment countdown finished; capture enabled");
                return;
            }
            if (overlay != null) {
                overlay.setCountdown(seconds);
                overlay.setStatus("准备开始采集 · " + seconds + " 秒");
                overlay.setHint("请正对摄像头，保持约 1 米距离");
            }
            main.postDelayed(this, Math.min(1000L, Math.max(150L, remaining)));
        }
    };

    private final Runnable timeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (finished || success || awaitingRetry || closing) {
                return;
            }
            awaitingRetry = true;
            overlay.showFailure("识别超时。请让已录入的用户正对摄像头，光线充足后重试。", true);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mode = getIntent().getIntExtra(EXTRA_MODE, 0);
        if (mode != MODE_ENROLL && mode != MODE_VERIFY) {
            finish();
            return;
        }
        setupWindow();
        if (mode == MODE_VERIFY) {
            templates = LocalFaceStore.loadTemplates(this);
            if (templates.isEmpty()) {
                finishWithResult(RESULT_CANCELED, "尚未录入本地人脸，请先用密码进入设置录入", -1f, 0);
                return;
            }
        }
        buildUi();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xff02070d);
        textureView = new TextureView(this);
        textureView.setKeepScreenOn(true);
        root.addView(textureView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        overlay = new FaceOverlayView(this);
        overlay.setMode(mode);
        overlay.setStatus("正在准备摄像头…");
        overlay.setCameraLabel("");
        overlay.setProgress(0, mode == MODE_ENROLL ? FaceEngine.ENROLL_TEMPLATES : 0);
        overlay.setHint("正在准备摄像头…");
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                previewReady = true;
                ensurePermissionThenStart();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                updatePreviewTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                previewReady = false;
                closeCamera();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        paused = false;
        App.setInternalScreenVisible(true);
        if (!finished && previewReady && cameraDevice == null && legacyCamera == null
                && (hasCameraPermission() || (!permissionAsked && !permissionRequestInFlight))) {
            ensurePermissionThenStart();
        }
    }

    @Override
    protected void onPause() {
        paused = true;
        App.setInternalScreenVisible(false);
        closeCamera();
        cancelEnrollCountdown();
        main.removeCallbacks(timeoutRunnable);
        if (!finished && !success) {
            enrollment.clear();
            saving = false;
            matchStreak = 0;
            awaitingRetry = false;
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // If the screen turns off, another activity takes over, or the user presses Home,
        // do not leave a live camera activity behind for a later accidental resume.
        if (!finished && !isChangingConfigurations() && !permissionRequestInFlight) {
            cancel();
            // Defense in depth for TVs where the optional accessibility watchdog is off:
            // leaving the face screen (Home/other app) must not leave the TV usable.
            GuardService.start(this, GuardService.ACTION_ENFORCE);
        }
    }

    @Override
    protected void onDestroy() {
        finished = true;
        cancelEnrollCountdown();
        main.removeCallbacksAndMessages(null);
        closeCamera();
        worker.shutdownNow();
        if (cameraThread != null) {
            cameraThread.quitSafely();
        }
        App.setInternalScreenVisible(false);
        super.onDestroy();
    }

    private void setupWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_SECURE);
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
        }
    }

    // ----------------------------------------------------------------- permission

    private boolean hasCameraPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissionThenStart() {
        if (finished || permissionRequestInFlight) {
            return;
        }
        if (!hasCameraPermission()) {
            if (permissionDenied) {
                overlay.showFailure("未授予相机权限。请在系统设置中允许护苗屏锁使用摄像头。", false);
                overlay.setHint("返回键返回");
                return;
            }
            if (permissionAsked) {
                return;
            }
            overlay.setStatus("需要相机权限才能进行本地人脸识别");
            overlay.setHint("请在系统弹窗中允许使用摄像头");
            if (Build.VERSION.SDK_INT >= 23) {
                permissionRequestInFlight = true;
                permissionAsked = true;
                // The lock screen's internal-screen flag keeps GuardService from covering this
                // activity. Do NOT disable the accessibility watchdog here: if the user presses
                // Home during the permission dialog, the watchdog should restore the mask.
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            }
            return;
        }
        startCamera();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CAMERA) {
            return;
        }
        permissionRequestInFlight = false;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        permissionDenied = !granted;
        if (!granted) {
            lastError = "未授予相机权限。请在系统设置中允许护苗屏锁使用摄像头。";
            overlay.showFailure(lastError, false);
            overlay.setHint("返回键返回");
            return;
        }
        startCamera();
    }

    // ------------------------------------------------------------------- camera

    private void startCamera() {
        if (finished || paused || cameraDevice != null || legacyCamera != null || !previewReady) {
            return;
        }
        try {
            cameraManager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (cameraManager == null) {
                showCameraError("系统没有提供摄像头服务", true);
                return;
            }
            String[] ids = cameraManager.getCameraIdList();
            if (ids.length == 0) {
                if (startLegacyCamera()) {
                    return;
                }
                if (cameraProbeAttempts < 12) {
                    cameraProbeAttempts++;
                    if (!cameraProbeScheduled) {
                        cameraProbeScheduled = true;
                        overlay.setStatus("正在检测摄像头…");
                        overlay.setHint("电视初始化摄像头中，请稍候");
                        main.postDelayed(cameraProbeRunnable, 500);
                    }
                    return;
                }
                int legacyCount = 0;
                try {
                    legacyCount = android.hardware.Camera.getNumberOfCameras();
                } catch (Exception ignored) {
                }
                showCameraError("未检测到摄像头（Camera2 0 / Camera1 "
                        + legacyCount + "）。可能是电视未初始化摄像头，请重启电视后重试。", true);
                return;
            }
            cameraProbeAttempts = 0;
            CameraChoice choice = chooseCamera(ids);
            if (choice == null) {
                showCameraError("摄像头不支持所需的预览或 YUV 格式。请换一个 UVC 摄像头。", true);
                return;
            }
            cameraId = choice.id;
            lensFacing = choice.facing;
            sensorOrientation = choice.sensorOrientation;
            frameSize = choice.size;
            try {
                characteristics = cameraManager.getCameraCharacteristics(cameraId);
            } catch (Exception ignored) {
                characteristics = null;
            }
            prepareCameraThread();
            imageReader = ImageReader.newInstance(frameSize.getWidth(), frameSize.getHeight(),
                    android.graphics.ImageFormat.YUV_420_888, 3);
            imageReader.setOnImageAvailableListener(this::onImageAvailable, cameraHandler);
            if (previewSurface != null) {
                previewSurface.release();
            }
            previewSurface = new Surface(textureView.getSurfaceTexture());
            overlay.setStatus("正在打开摄像头…");
            overlay.setCameraLabel(cameraLabel(choice.facing));
            overlay.setHint("请稍候");
            updatePreviewTransform();
            final int generation = ++cameraGeneration;
            cameraManager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (finished || generation != cameraGeneration) {
                        camera.close();
                        return;
                    }
                    cameraDevice = camera;
                    createSession(generation);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    if (generation != cameraGeneration) {
                        return;
                    }
                    cameraDevice = null;
                    if (!finished) {
                        showCameraError("摄像头已断开，请检查 USB 连接后重试。", true);
                    }
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    if (generation != cameraGeneration) {
                        return;
                    }
                    cameraDevice = null;
                    if (!finished) {
                        showCameraError("摄像头发生错误（" + error + "），请重新插拔后重试。", true);
                    }
                }
            }, cameraHandler);
        } catch (SecurityException e) {
            showCameraError("没有相机权限", false);
        } catch (CameraAccessException | IllegalArgumentException | IllegalStateException e) {
            Log.w(TAG, "Camera open failed: " + e.getClass().getSimpleName());
            showCameraError("无法打开摄像头：" + friendlyCameraError(e), true);
        } catch (Exception e) {
            Log.e(TAG, "Unexpected camera error", e);
            showCameraError("摄像头初始化失败", true);
        }
    }

    private CameraChoice chooseCamera(String[] ids) throws CameraAccessException {
        CameraChoice best = null;
        int bestRank = Integer.MAX_VALUE;
        for (String id : ids) {
            CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(id);
            StreamConfigurationMap map = characteristics.get(
                    CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                continue;
            }
            Size size = chooseFrameSize(map);
            if (size == null) {
                continue;
            }
            Integer facingRaw = characteristics.get(CameraCharacteristics.LENS_FACING);
            int facing = facingRaw == null ? CameraCharacteristics.LENS_FACING_EXTERNAL : facingRaw;
            int rank = facing == CameraCharacteristics.LENS_FACING_EXTERNAL ? 0
                    : facing == CameraCharacteristics.LENS_FACING_FRONT ? 1 : 2;
            if (rank < bestRank) {
                Integer orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
                best = new CameraChoice(id, facing, orientation == null ? 0 : orientation, size);
                bestRank = rank;
            }
        }
        return best;
    }

    private Size chooseFrameSize(StreamConfigurationMap map) {
        Size[] yuvSizes = map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888);
        Size[] previewSizes = map.getOutputSizes(SurfaceTexture.class);
        if (yuvSizes == null || previewSizes == null) {
            return null;
        }
        List<Size> common = new ArrayList<>();
        for (Size yuv : yuvSizes) {
            for (Size preview : previewSizes) {
                if (yuv.getWidth() == preview.getWidth() && yuv.getHeight() == preview.getHeight()) {
                    common.add(yuv);
                    break;
                }
            }
        }
        if (common.isEmpty()) {
            return null;
        }
        Size[] preferred = {
                new Size(1280, 720), new Size(960, 540), new Size(1024, 576),
                new Size(800, 600), new Size(640, 480)
        };
        for (Size target : preferred) {
            for (Size candidate : common) {
                if (candidate.equals(target)) {
                    return candidate;
                }
            }
        }
        // Fall back to the largest common size that is not larger than 720p.
        Size best = null;
        for (Size candidate : common) {
            int area = candidate.getWidth() * candidate.getHeight();
            if (area > 1280 * 720) {
                continue;
            }
            if (best == null || area > best.getWidth() * best.getHeight()) {
                best = candidate;
            }
        }
        if (best != null) {
            return best;
        }
        // Extreme camera: use the smallest available rather than 4K.
        best = common.get(0);
        for (Size candidate : common) {
            if (candidate.getWidth() * candidate.getHeight()
                    < best.getWidth() * best.getHeight()) {
                best = candidate;
            }
        }
        return best;
    }

    private void createSession(int generation) {
        if (cameraDevice == null || imageReader == null || previewSurface == null) {
            return;
        }
        try {
            List<Surface> surfaces = Arrays.asList(previewSurface, imageReader.getSurface());
            cameraDevice.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    if (finished || closing || cameraDevice == null || generation != cameraGeneration) {
                        session.close();
                        return;
                    }
                    captureSession = session;
                    try {
                        CaptureRequest.Builder builder =
                                cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        builder.addTarget(previewSurface);
                        builder.addTarget(imageReader.getSurface());
                        builder.set(CaptureRequest.CONTROL_MODE,
                                CaptureRequest.CONTROL_MODE_AUTO);
                        try {
                            builder.set(CaptureRequest.CONTROL_AE_MODE,
                                    CaptureRequest.CONTROL_AE_MODE_ON);
                            int[] afModes = characteristics == null ? null
                                    : characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                            if (afModes != null) {
                                int selected = -1;
                                for (int mode : afModes) {
                                    if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                                        selected = mode;
                                        break;
                                    }
                                    if (mode == CaptureRequest.CONTROL_AF_MODE_AUTO) {
                                        selected = mode;
                                    }
                                }
                                if (selected >= 0) {
                                    builder.set(CaptureRequest.CONTROL_AF_MODE, selected);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        session.setRepeatingRequest(builder.build(), null, cameraHandler);
                        main.post(FaceActivity.this::onCaptureReady);
                    } catch (Exception e) {
                        Log.w(TAG, "Session request failed", e);
                        showCameraError("无法开始摄像头预览", true);
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    showCameraError("摄像头不支持同时预览和本地分析", true);
                }
            }, cameraHandler);
        } catch (Exception e) {
            Log.w(TAG, "createCaptureSession failed", e);
            showCameraError("无法建立摄像头画面", true);
        }
    }

    private void onCaptureReady() {
        if (finished) {
            return;
        }
        overlayReady = true;
        overlay.setCameraReady(true);
        Log.i(TAG, "Camera preview ready, frame=" + (frameSize == null ? "?" :
                frameSize.getWidth() + "x" + frameSize.getHeight()) + ", rotation=" + computeRotation());
        if (mode == MODE_ENROLL) {
            overlay.setProgress(0, FaceEngine.ENROLL_TEMPLATES);
            startEnrollCountdown();
        } else {
            verifyStartedAt = System.currentTimeMillis();
            matchStreak = 0;
            bestScore = -1f;
            overlay.setStatus("请正对摄像头开始识别");
            overlay.setHint("保持脸部在虚线内 · 返回键使用密码");
            scheduleVerifyTimeout();
        }
        updatePreviewTransform();
    }

    private void scheduleVerifyTimeout() {
        main.removeCallbacks(timeoutRunnable);
        if (mode == MODE_VERIFY && !finished && !success && !awaitingRetry) {
            long elapsed = Math.max(0, System.currentTimeMillis() - verifyStartedAt);
            main.postDelayed(timeoutRunnable, Math.max(1000, VERIFY_TIMEOUT_MS - elapsed));
        }
    }

    private String friendlyCameraError(Exception e) {
        String className = e.getClass().getSimpleName();
        if (e instanceof CameraAccessException) {
            int reason = ((CameraAccessException) e).getReason();
            if (reason == CameraAccessException.CAMERA_DISABLED) {
                return "相机被系统禁用";
            }
            if (reason == CameraAccessException.CAMERA_IN_USE) {
                return "摄像头被其他应用占用";
            }
            if (reason == CameraAccessException.MAX_CAMERAS_IN_USE) {
                return "摄像头数量达到上限";
            }
        }
        return className;
    }

    // ---------------------------------------------------------------- image loop

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) {
                return;
            }
            long now = System.currentTimeMillis();
            if (finished || paused || closing || processing || awaitingRetry || success || saving
                    || now - lastAnalyzeAt < ANALYZE_THROTTLE_MS) {
                image.close();
                return;
            }
            lastAnalyzeAt = now;
            processing = true;
            final Image frame = image;
            worker.execute(() -> analyzeFrame(frame));
        } catch (Exception e) {
            if (image != null) {
                try {
                    image.close();
                } catch (Exception ignored) {
                }
            }
            processing = false;
            Log.w(TAG, "Could not acquire camera frame", e);
        }
    }

    private void analyzeFrame(Image image) {
        Bitmap full = null;
        FaceImageUtils.Analysis analysis = null;
        float[] embedding = null;
        String error = null;
        try {
            int rotation = computeRotation();
            full = FaceImageUtils.yuvToBitmap(image, rotation);
            if (full != null) {
                analysis = FaceImageUtils.detectAndAlign(full);
                if (analysis != null && analysis.face112 != null) {
                    FaceEngine engine = FaceEngine.get(getApplicationContext());
                    embedding = engine.embed(analysis.face112);
                }
            }
        } catch (Throwable t) {
            error = "本地识别引擎异常：" + t.getClass().getSimpleName();
            Log.e(TAG, "Local face analysis failed", t);
        } finally {
            try {
                image.close();
            } catch (Exception ignored) {
            }
            FaceImageUtils.safeRecycle(full);
            if (analysis != null) {
                FaceImageUtils.safeRecycle(analysis.face112);
            }
        }
        final String issue = analysis == null ? null : analysis.issue;
        final boolean faceFound = embedding != null;
        final float[] result = embedding;
        final String failure = error;
        main.post(() -> onAnalyzed(faceFound, issue, result, failure));
    }

    private int computeRotation() {
        int rotation = sensorOrientation;
        // TVs report a landscape natural display, so display rotation is normally 0. Applying the
        // sensor orientation is enough for external UVC cameras and most built-in TV cameras.
        int displayRotation = 0;
        try {
            displayRotation = getWindowManager().getDefaultDisplay().getRotation() * 90;
        } catch (Exception ignored) {
        }
        if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            rotation = (sensorOrientation + displayRotation) % 360;
        } else {
            rotation = (sensorOrientation - displayRotation + 360) % 360;
        }
        return rotation;
    }

    private void onAnalyzed(boolean faceFound, String issue, float[] embedding, String engineError) {
        processing = false;
        if (finished || paused || success || saving) {
            return;
        }
        if (engineError != null) {
            cancelEnrollCountdown();
            awaitingRetry = true;
            overlay.showFailure(engineError, true);
            overlay.setHint("按 OK 重试 · 返回键返回");
            return;
        }
        if (!faceFound) {
            overlay.setFacePresent(false);
            if (!awaitingRetry && !enrollCountdownRunning) {
                overlay.setStatus(issue == null ? "请正对摄像头" : issue);
            }
            if (mode == MODE_VERIFY) {
                matchStreak = 0;
            }
            return;
        }
        overlay.setFacePresent(true);
        if (mode == MODE_ENROLL) {
            handleEnrollment(embedding);
        } else {
            handleVerification(embedding);
        }
    }

    private void handleEnrollment(float[] embedding) {
        if (enrollCountdownRunning || success || awaitingRetry || saving) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastEnrollAt < ENROLL_SPACING_MS) {
            return;
        }
        lastEnrollAt = now;
        if (!enrollment.isEmpty()) {
            float similarity = FaceEngine.cosine(enrollment.get(enrollment.size() - 1), embedding);
            if (similarity < 0.10f) {
                enrollment.clear();
                overlay.setProgress(0, FaceEngine.ENROLL_TEMPLATES);
                overlay.setStatus("检测到人脸变化，请保持同一人正对镜头");
                return;
            }
        }
        enrollment.add(embedding);
        overlay.setProgress(enrollment.size(), FaceEngine.ENROLL_TEMPLATES);
        overlay.setStatus("正在采集 " + enrollment.size() + " / " + FaceEngine.ENROLL_TEMPLATES
                + "，请保持正对镜头");
        overlay.setHint("采集完成前请勿离开画面");
        if (enrollment.size() >= FaceEngine.ENROLL_TEMPLATES) {
            saving = true;
            saveEnrollment(new ArrayList<>(enrollment));
        }
    }

    private void saveEnrollment(List<float[]> samples) {
        overlay.setStatus("正在加密保存本地人脸模板…");
        overlay.setHint("数据只写入本机，不上传云端");
        worker.execute(() -> {
            String error = null;
            try {
                float min = FaceEngine.minPairwiseSimilarity(samples);
                if (min < 0.12f) {
                    error = "采集到的人脸变化过大，请保持一人正对镜头后重试";
                } else {
                    LocalFaceStore.saveTemplates(getApplicationContext(), samples);
                    Store.setFaceEnabled(getApplicationContext(), true);
                }
            } catch (Throwable t) {
                error = "人脸模板保存失败：" + t.getClass().getSimpleName();
                Log.e(TAG, "Could not save local face templates", t);
            }
            final String failure = error;
            main.post(() -> {
                saving = false;
                if (failure != null) {
                    enrollment.clear();
                    overlay.setProgress(0, FaceEngine.ENROLL_TEMPLATES);
                    awaitingRetry = true;
                    overlay.showFailure(failure, true);
                    overlay.setHint("按 OK 重试采集 · 返回键取消");
                } else {
                    success = true;
                    main.removeCallbacks(timeoutRunnable);
                    overlay.showSuccess("人脸录入完成");
                    finishWithResult(RESULT_OK, "人脸已录入本机", -1f, SUCCESS_HOLD_MS);
                }
            });
        });
    }

    private void handleVerification(float[] embedding) {
        if (success || awaitingRetry) {
            return;
        }
        float score = FaceEngine.bestScore(embedding, templates);
        bestScore = Math.max(bestScore, score);
        if (score >= FaceEngine.HIGH_CONFIDENCE_THRESHOLD) {
            succeed(score);
            return;
        }
        if (score >= FaceEngine.MATCH_THRESHOLD) {
            matchStreak++;
            overlay.setStatus(matchStreak >= FaceEngine.REQUIRED_MATCH_FRAMES
                    ? "识别成功" : "正在确认，请保持不动…");
            if (matchStreak >= FaceEngine.REQUIRED_MATCH_FRAMES) {
                succeed(score);
            }
        } else {
            matchStreak = 0;
            overlay.setStatus("未匹配到已录入用户，请正对镜头");
            overlay.setHint("可以再试一次，或按返回键改用密码");
        }
    }

    private void succeed(float score) {
        success = true;
        awaitingRetry = false;
        main.removeCallbacks(timeoutRunnable);
        overlay.showSuccess("识别成功");
        finishWithResult(RESULT_OK, "本地人脸识别成功", score, SUCCESS_HOLD_MS);
    }

    private void startEnrollCountdown() {
        if (mode != MODE_ENROLL || finished || paused) {
            return;
        }
        main.removeCallbacks(enrollCountdownRunnable);
        enrollCountdownRunning = true;
        enrollCountdownEnd = System.currentTimeMillis() + ENROLL_COUNTDOWN_MS;
        overlay.setCountdown(3);
        overlay.setStatus("准备开始采集 · 3 秒");
        overlay.setHint("请正对摄像头，保持约 1 米距离");
        Log.i(TAG, "Enrollment countdown started: 3s");
        main.post(enrollCountdownRunnable);
    }

    private void cancelEnrollCountdown() {
        enrollCountdownRunning = false;
        main.removeCallbacks(enrollCountdownRunnable);
        if (overlay != null) {
            overlay.setCountdown(0);
        }
    }

    private void retry() {
        if (finished || success) {
            return;
        }
        awaitingRetry = false;
        saving = false;
        lastError = "";
        matchStreak = 0;
        bestScore = -1f;
        verifyStartedAt = System.currentTimeMillis();
        permissionAsked = false;
        permissionDenied = false;
        permissionRequestInFlight = false;
        cancelEnrollCountdown();
        if (mode == MODE_ENROLL) {
            enrollment.clear();
            overlay.setProgress(0, FaceEngine.ENROLL_TEMPLATES);
        }
        if (!hasCameraPermission()) {
            ensurePermissionThenStart();
            return;
        }
        if (cameraDevice == null) {
            overlay.setCameraReady(false);
            overlay.setStatus("正在重新打开摄像头…");
            overlay.setHint("请稍候");
            startCamera();
            return;
        }
        overlay.setCameraReady(true);
        if (mode == MODE_ENROLL) {
            startEnrollCountdown();
        } else {
            overlay.setStatus("请正对摄像头开始识别");
            overlay.setHint("保持脸部在虚线内 · 返回键使用密码");
            scheduleVerifyTimeout();
        }
    }

    private void showCameraError(String message, boolean canRetry) {
        cancelEnrollCountdown();
        lastError = message;
        awaitingRetry = canRetry;
        overlay.setCameraReady(false);
        overlay.showFailure(message, canRetry);
        overlay.setHint(canRetry ? "按 OK 重试 · 返回键返回密码" : "返回键返回密码");
        closeCamera();
    }

    // ---------------------------------------------------------------- finish/keys

    private void finishWithResult(int resultCode, String message, float score, long delayMs) {
        if (finished) {
            return;
        }
        cancelEnrollCountdown();
        finished = true;
        success = resultCode == RESULT_OK;
        main.removeCallbacks(timeoutRunnable);
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT_MESSAGE, message == null ? "" : message);
        data.putExtra(EXTRA_SCORE, score);
        setResult(resultCode, data);
        closeCamera();
        if (delayMs <= 0) {
            finish();
        } else {
            main.postDelayed(this::finish, delayMs);
        }
    }

    private void cancel() {
        if (finished) {
            return;
        }
        finished = true;
        main.removeCallbacks(timeoutRunnable);
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT_MESSAGE, success ? "识别成功" : "已取消人脸识别");
        data.putExtra(EXTRA_SCORE, bestScore);
        setResult(RESULT_CANCELED, data);
        closeCamera();
        finish();
    }

    @Override
    public void onBackPressed() {
        cancel();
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
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                cancel();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (awaitingRetry || overlay != null && !overlayReady && hasCameraPermission()) {
                    retry();
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_MENU) {
                return true;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ surface

    private void updatePreviewTransform() {
        if (textureView == null || frameSize == null
                || textureView.getWidth() == 0 || textureView.getHeight() == 0) {
            return;
        }
        int viewW = textureView.getWidth();
        int viewH = textureView.getHeight();
        int rotation = computeRotation();
        int bufferW = frameSize.getWidth();
        int bufferH = frameSize.getHeight();
        boolean swap = rotation == 90 || rotation == 270;
        float rotatedW = swap ? bufferH : bufferW;
        float rotatedH = swap ? bufferW : bufferH;
        float scale = Math.max(viewW / rotatedW, viewH / rotatedH);
        boolean mirror = shouldMirrorPreview();
        Matrix matrix = new Matrix();
        matrix.postRotate(rotation, viewW / 2f, viewH / 2f);
        matrix.postScale(scale, scale, viewW / 2f, viewH / 2f);
        if (mirror) {
            // Display-only selfie-style mirror. The YUV frames used for face detection and
            // embeddings remain unmirrored, so enrolled templates and matching do not change.
            matrix.postScale(-1f, 1f, viewW / 2f, viewH / 2f);
        }
        textureView.setTransform(matrix);
        Log.i(TAG, "Preview transform rotation=" + rotation + ", mirror=" + mirror);
    }

    private boolean shouldMirrorPreview() {
        // TV/UVC cameras report FRONT, EXTERNAL or even BACK inconsistently. Face unlock is
        // inherently user-facing, so mirroring is one explicit setting rather than a guess based
        // on LENS_FACING; a camera mounted differently can switch it off.
        return Store.isFacePreviewMirror(this);
    }

    private void prepareCameraThread() {
        if (cameraThread == null) {
            cameraThread = new HandlerThread("TVGuardFaceCamera");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
        }
    }

    /**
     * Some Xiaomi TV camera HALs expose only the legacy Camera1 API even though
     * a UVC camera is connected. Use Camera1 preview + NV21 frames as fallback.
     */
    private boolean startLegacyCamera() {
        try {
            int count = android.hardware.Camera.getNumberOfCameras();
            if (count <= 0) return false;
            int index = 0;
            android.hardware.Camera.CameraInfo info = new android.hardware.Camera.CameraInfo();
            android.hardware.Camera.getCameraInfo(index, info);
            legacyCamera = android.hardware.Camera.open(index);
            if (legacyCamera == null) return false;
            android.hardware.Camera.Parameters params = legacyCamera.getParameters();
            List<android.hardware.Camera.Size> sizes = params.getSupportedPreviewSizes();
            android.hardware.Camera.Size chosen = null;
            if (sizes != null) {
                for (android.hardware.Camera.Size size : sizes) {
                    if (size.width <= 1280 && size.height <= 720
                            && (chosen == null || size.width * size.height > chosen.width * chosen.height)) {
                        chosen = size;
                    }
                }
                if (chosen == null) chosen = sizes.get(0);
            }
            if (chosen == null) {
                legacyCamera.release();
                legacyCamera = null;
                return false;
            }
            legacyWidth = chosen.width;
            legacyHeight = chosen.height;
            frameSize = new Size(legacyWidth, legacyHeight);
            sensorOrientation = info.orientation;
            lensFacing = info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT
                    ? CameraCharacteristics.LENS_FACING_FRONT
                    : CameraCharacteristics.LENS_FACING_EXTERNAL;
            params.setPreviewSize(legacyWidth, legacyHeight);
            params.setPreviewFormat(ImageFormat.NV21);
            legacyCamera.setParameters(params);
            legacyCamera.setPreviewTexture(textureView.getSurfaceTexture());
            legacyCamera.setDisplayOrientation(0);
            legacyBuffer = new byte[legacyWidth * legacyHeight * 3 / 2];
            legacyCamera.addCallbackBuffer(legacyBuffer);
            legacyCamera.setPreviewCallbackWithBuffer((data, camera) -> {
                if (finished || paused || closing || processing || awaitingRetry || success || saving) {
                    camera.addCallbackBuffer(data);
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastAnalyzeAt < ANALYZE_THROTTLE_MS) {
                    camera.addCallbackBuffer(data);
                    return;
                }
                lastAnalyzeAt = now;
                processing = true;
                final byte[] copy = Arrays.copyOf(data, data.length);
                camera.addCallbackBuffer(data);
                worker.execute(() -> analyzeLegacyFrame(copy));
            });
            overlay.setStatus("正在打开摄像头…");
            overlay.setCameraLabel("外接 USB 摄像头 · Camera1 · 本机处理");
            overlay.setHint("请稍候");
            updatePreviewTransform();
            legacyCamera.startPreview();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Legacy camera fallback failed", t);
            if (legacyCamera != null) {
                try { legacyCamera.release(); } catch (Exception ignored) {}
                legacyCamera = null;
            }
            return false;
        }
    }

    private void analyzeLegacyFrame(byte[] nv21) {
        Bitmap full = null;
        FaceImageUtils.Analysis analysis = null;
        float[] embedding = null;
        String error = null;
        try {
            YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, legacyWidth, legacyHeight, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            yuv.compressToJpeg(new Rect(0, 0, legacyWidth, legacyHeight), 82, out);
            Bitmap raw = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size());
            if (raw != null) {
                int rotation = computeRotation();
                Matrix matrix = new Matrix();
                matrix.postRotate(rotation);
                full = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), matrix, true);
                if (full != raw) raw.recycle();
            }
            if (full != null) {
                analysis = FaceImageUtils.detectAndAlign(full);
                if (analysis != null && analysis.face112 != null) {
                    embedding = FaceEngine.get(getApplicationContext()).embed(analysis.face112);
                }
            }
        } catch (Throwable t) {
            error = "本地识别引擎异常：" + t.getClass().getSimpleName();
            Log.e(TAG, "Legacy face analysis failed", t);
        } finally {
            FaceImageUtils.safeRecycle(full);
            if (analysis != null) FaceImageUtils.safeRecycle(analysis.face112);
        }
        final String issue = analysis == null ? null : analysis.issue;
        final boolean faceFound = embedding != null;
        final float[] result = embedding;
        final String failure = error;
        processing = false;
        main.post(() -> onAnalyzed(faceFound, issue, result, failure));
    }

    private void closeCamera() {
        closing = true;
        cameraGeneration++;
        main.removeCallbacks(cameraProbeRunnable);
        cameraProbeScheduled = false;
        cameraProbeAttempts = 0;
        if (legacyCamera != null) {
            try {
                legacyCamera.setPreviewCallbackWithBuffer(null);
                legacyCamera.stopPreview();
            } catch (Exception ignored) {
            }
            try { legacyCamera.release(); } catch (Exception ignored) {}
            legacyCamera = null;
        }
        if (captureSession != null) {
            try {
                captureSession.close();
            } catch (Exception ignored) {
            }
            captureSession = null;
        }
        if (cameraDevice != null) {
            try {
                cameraDevice.close();
            } catch (Exception ignored) {
            }
            cameraDevice = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
        if (previewSurface != null) {
            try {
                previewSurface.release();
            } catch (Exception ignored) {
            }
            previewSurface = null;
        }
        processing = false;
        overlayReady = false;
        closing = false;
    }

    private String cameraLabel(int facing) {
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
            return "外接 USB 摄像头 · 本机处理";
        }
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
            return "内置前置摄像头 · 本机处理";
        }
        return "电视摄像头 · 本机处理";
    }

    private static final class CameraChoice {
        final String id;
        final int facing;
        final int sensorOrientation;
        final Size size;

        CameraChoice(String id, int facing, int sensorOrientation, Size size) {
            this.id = id;
            this.facing = facing;
            this.sensorOrientation = sensorOrientation;
            this.size = size;
        }
    }
}
