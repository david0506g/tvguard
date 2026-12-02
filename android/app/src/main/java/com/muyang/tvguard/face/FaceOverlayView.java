package com.muyang.tvguard.face;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/** Camera overlay: face oval, local-only badge, enrollment progress and error states. */
public final class FaceOverlayView extends View {
    public static final int MODE_ENROLL = 1;
    public static final int MODE_VERIFY = 2;
    private static final int DESIGN_W = 1920;
    private static final int DESIGN_H = 1080;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);
    private final Path dimPath = new Path();
    private final RectF oval = new RectF();

    private int mode = MODE_VERIFY;
    private String status = "正在准备摄像头…";
    private String hint = "返回键取消";
    private String cameraLabel = "";
    private boolean facePresent;
    private boolean cameraReady;
    private boolean success;
    private boolean failure;
    private boolean canRetry;
    private int progress;
    private int total;
    private int countdown;

    public FaceOverlayView(Context context) {
        super(context);
        init();
    }

    public FaceOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        setContentDescription("人脸识别画面");
    }

    public void setMode(int mode) {
        this.mode = mode;
        invalidate();
    }

    public void setStatus(String status) {
        this.status = status == null ? "" : status;
        invalidate();
    }

    public void setHint(String hint) {
        this.hint = hint == null ? "" : hint;
        invalidate();
    }

    public void setCameraLabel(String label) {
        this.cameraLabel = label == null ? "" : label;
        invalidate();
    }

    public void setCameraReady(boolean ready) {
        this.cameraReady = ready;
        if (ready) {
            this.failure = false;
            this.success = false;
        }
        invalidate();
    }

    public void setFacePresent(boolean present) {
        this.facePresent = present;
        invalidate();
    }

    public void setProgress(int progress, int total) {
        this.progress = Math.max(0, progress);
        this.total = Math.max(0, total);
        invalidate();
    }

    /** Seconds before enrollment capture starts; 0 hides the countdown. */
    public void setCountdown(int seconds) {
        this.countdown = Math.max(0, seconds);
        invalidate();
    }

    public void showFailure(String message, boolean canRetry) {
        this.failure = true;
        this.success = false;
        this.status = message == null ? "人脸识别未完成" : message;
        this.canRetry = canRetry;
        this.facePresent = false;
        invalidate();
    }

    public void showSuccess(String message) {
        this.success = true;
        this.failure = false;
        this.status = message == null ? "识别成功" : message;
        this.canRetry = false;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth() / (float) DESIGN_W, getHeight() / (float) DESIGN_H);
        float ox = (getWidth() - DESIGN_W * scale) / 2f;
        float oy = (getHeight() - DESIGN_H * scale) / 2f;

        // Dim everything except the face oval. The actual camera preview is behind this view.
        canvas.save();
        canvas.translate(ox, oy);
        canvas.scale(scale, scale);
        oval.set(960f - 215f, 300f, 960f + 215f, 835f);
        dimPath.reset();
        dimPath.setFillType(Path.FillType.EVEN_ODD);
        dimPath.addRect(0, 0, DESIGN_W, DESIGN_H, Path.Direction.CW);
        dimPath.addOval(oval, Path.Direction.CW);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0x8a07111f);
        canvas.drawPath(dimPath, fill);

        // Readability bands.
        fill.setShader(new LinearGradient(0, 0, 0, 240,
                new int[]{0xd907111f, 0x0007111f}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, DESIGN_W, 240, fill);
        fill.setShader(new LinearGradient(0, 860, 0, 1080,
                new int[]{0x0007111f, 0xd907111f}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 860, DESIGN_W, DESIGN_H, fill);
        fill.setShader(null);

        drawHeader(canvas);
        drawGuide(canvas);
        drawCountdown(canvas);
        drawFooter(canvas);
        canvas.restore();
    }

    private void drawHeader(Canvas canvas) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0x1fe9b96b);
        canvas.drawCircle(126, 90, 30, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2f);
        stroke.setColor(0xffe9b96b);
        canvas.drawCircle(126, 90, 30, stroke);
        drawLock(canvas, 126, 90);
        text(canvas, "护苗屏锁", 176, 83, 28, 0xfff4f7fb, bold, Paint.Align.LEFT, 0);
        text(canvas, "LOCAL FACE ACCESS", 177, 113, 12, 0xff8fa4ba, medium,
                Paint.Align.LEFT, 2.2f);

        boolean ok = success;
        int badgeColor = ok ? 0xff70d7a1 : 0xffe9b96b;
        String badge = "● 本地识别 · 数据不上传";
        float badgeWidth = textWidth(badge, 15, medium, 0.5f) + 44;
        RectF badgeRect = new RectF(1824 - badgeWidth, 58, 1824, 110);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0x33132234);
        canvas.drawRoundRect(badgeRect, 26, 26, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.2f);
        stroke.setColor(0x664a687f);
        canvas.drawRoundRect(badgeRect, 26, 26, stroke);
        text(canvas, badge, 1824 - 22, 91, 15, badgeColor, medium, Paint.Align.RIGHT, 0.5f);

        text(canvas, mode == MODE_ENROLL ? "录入人脸" : "人脸解锁", 960, 205, 48,
                0xfff4f7fb, bold, Paint.Align.CENTER, 0);
        text(canvas, status, 960, 252, 21,
                success ? 0xff70d7a1 : (failure ? 0xffff9b8b : 0xffc4d2e1),
                regular, Paint.Align.CENTER, 0);
        if (cameraReady && cameraLabel != null && !cameraLabel.isEmpty()) {
            text(canvas, cameraLabel, 960, 282, 13, 0xff71879d, regular,
                    Paint.Align.CENTER, 0.6f);
        }
    }

    private void drawGuide(Canvas canvas) {
        int color;
        if (success) {
            color = 0xff70d7a1;
        } else if (failure) {
            color = 0xffff8b7a;
        } else if (facePresent) {
            color = 0xff70d7a1;
        } else {
            color = 0xffe9b96b;
        }
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3f);
        stroke.setColor(color);
        stroke.setPathEffect(new DashPathEffect(new float[]{18f, 12f}, 0f));
        canvas.drawOval(oval, stroke);
        stroke.setPathEffect(null);

        stroke.setStrokeWidth(1f);
        stroke.setColor((color & 0x00ffffff) | 0x33000000);
        RectF glow = new RectF(oval);
        glow.inset(-12f, -12f);
        canvas.drawOval(glow, stroke);

        if (total > 0) {
            float gap = 26f;
            float radius = 7f;
            float width = total * radius * 2 + (total - 1) * gap;
            float left = 960 - width / 2f;
            for (int i = 0; i < total; i++) {
                float x = left + radius + i * (radius * 2 + gap);
                if (i < progress) {
                    fill.setColor(success ? 0xff70d7a1 : 0xffe9b96b);
                    canvas.drawCircle(x, 870, radius, fill);
                } else {
                    stroke.setStyle(Paint.Style.STROKE);
                    stroke.setStrokeWidth(1.5f);
                    stroke.setColor(0x99647a8f);
                    canvas.drawCircle(x, 870, radius, stroke);
                }
            }
        }
        if (mode == MODE_ENROLL && total > 0) {
            text(canvas, "采集进度 " + Math.min(progress, total) + " / " + total,
                    960, 914, 15, 0xff8ea3b8, regular, Paint.Align.CENTER, 0);
        }
    }

    private void drawCountdown(Canvas canvas) {
        if (mode != MODE_ENROLL || countdown <= 0) {
            return;
        }
        float cx = 960f;
        float cy = 566f;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xcc07111f);
        canvas.drawCircle(cx, cy, 92f, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(3f);
        stroke.setColor(0xffe9b96b);
        canvas.drawCircle(cx, cy, 92f, stroke);
        text(canvas, String.valueOf(countdown), cx, cy + 22f, 84f,
                0xffffe3b5, bold, Paint.Align.CENTER, 0);
        text(canvas, "秒后开始采集", cx, cy + 58f, 14f,
                0xffa9bbcc, regular, Paint.Align.CENTER, 0);
    }

    private void drawFooter(Canvas canvas) {
        if (failure) {
            text(canvas, mode == MODE_ENROLL ? "人脸录入未完成" : "没有识别到已录入的人脸",
                    960, 950, 17, 0xffff9b8b, medium, Paint.Align.CENTER, 0);
            text(canvas, canRetry ? "按 OK 重试   ·   返回键返回密码" : "返回键返回密码",
                    960, 982, 15, 0xff93a7bb, regular, Paint.Align.CENTER, 0);
        } else if (success) {
            text(canvas, "匹配成功", 960, 950, 18, 0xff70d7a1, medium,
                    Paint.Align.CENTER, 0);
            text(canvas, "正在返回电视…", 960, 982, 14, 0xff879cae, regular,
                    Paint.Align.CENTER, 0);
        } else {
            text(canvas, hint, 960, 955, 16, 0xffa9bbcc, regular,
                    Paint.Align.CENTER, 0);
            text(canvas, "请保持脸部完整、光线充足，避免逆光 · 人脸数据只留在这台电视",
                    960, 988, 13, 0xff6f8398, regular, Paint.Align.CENTER, 0);
        }
        text(canvas, "TV GUARD  /  LOCAL BIOMETRIC  /  NO CLOUD", 96, 1025, 12,
                0xff53687d, regular, Paint.Align.LEFT, 1.3f);
    }

    private void drawLock(Canvas canvas, float cx, float cy) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.8f);
        stroke.setColor(0xffe9b96b);
        RectF body = new RectF(cx - 10, cy - 2, cx + 10, cy + 12);
        canvas.drawRoundRect(body, 3, 3, stroke);
        canvas.drawArc(new RectF(cx - 7, cy - 13, cx + 7, cy + 3), 180, 180, false, stroke);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xffe9b96b);
        canvas.drawCircle(cx, cy + 4, 2, fill);
    }

    private void text(Canvas canvas, String value, float x, float y, float size, int color,
                      Typeface type, Paint.Align align, float letterSpacing) {
        txt.setAntiAlias(true);
        txt.setTypeface(type);
        txt.setTextSize(size);
        txt.setColor(color);
        txt.setTextAlign(align);
        txt.setLetterSpacing(size > 0 ? letterSpacing / size : 0f);
        canvas.drawText(value == null ? "" : value, x, y, txt);
        txt.setLetterSpacing(0f);
    }

    private float textWidth(String value, float size, Typeface type, float letterSpacing) {
        txt.setTypeface(type);
        txt.setTextSize(size);
        txt.setLetterSpacing(size > 0 ? letterSpacing / size : 0f);
        float width = txt.measureText(value);
        txt.setLetterSpacing(0f);
        return width;
    }
}
