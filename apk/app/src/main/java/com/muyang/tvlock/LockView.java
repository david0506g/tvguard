package com.muyang.tvguard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Fully custom canvas lock screen. All D-pad keys stay inside this view; there are no standard
 * focusable children a TV remote could escape into.
 */
public final class LockView extends View {
    public interface Host {
        void onPinSubmitted(String pin);

        void onMenuRequested();

        void onFaceRequested();
    }

    private static final int DESIGN_W = 1920;
    private static final int DESIGN_H = 1080;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);

    private Host host;
    private PolicyManager.EffectivePolicy policy;
    private final StringBuilder pin = new StringBuilder();
    private int focusIndex = 4;
    private boolean focusTouched;
    private boolean verifying;
    private boolean success;
    private boolean online;
    private String error = "";
    private String successText = "";
    private long lockoutUntil;
    private long now = System.currentTimeMillis();
    private float offsetX;
    private float offsetY;
    private float scale = 1f;
    private final RectF[] keyRects = new RectF[12];
    private long lastTouchDown;
    private int lastTouchIndex = -1;
    private final Calendar calendar = Calendar.getInstance();

    public LockView(Context context) {
        super(context);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setContentDescription("电视已锁定，使用密码解锁");
        for (int i = 0; i < keyRects.length; i++) {
            keyRects[i] = new RectF();
        }
    }

    public void setHost(Host host) {
        this.host = host;
    }

    public void setPolicy(PolicyManager.EffectivePolicy policy) {
        this.policy = policy;
        invalidate();
    }

    public PolicyManager.EffectivePolicy getPolicy() {
        return policy;
    }

    public void setOnline(boolean online) {
        this.online = online;
        invalidate();
    }

    public void setVerifying(boolean verifying) {
        this.verifying = verifying;
        if (verifying) {
            this.error = "";
        }
        invalidate();
    }

    public boolean isBusy() {
        return verifying || success;
    }

    public void showError(String message, long lockoutUntil) {
        this.verifying = false;
        this.success = false;
        this.error = message == null ? "验证失败" : message;
        this.lockoutUntil = lockoutUntil;
        pin.setLength(0);
        focusIndex = 4;
        setContentDescription("解锁失败。" + error);
        sendAccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT);
        shake();
        invalidate();
    }

    public void showSuccess(String method) {
        this.verifying = false;
        this.success = true;
        this.error = "";
        this.successText = TextUtils.isEmpty(method) ? "验证成功" : method + "验证成功";
        setContentDescription(successText);
        sendAccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT);
        invalidate();
    }

    public void clearError() {
        this.error = "";
        this.lockoutUntil = 0L;
        invalidate();
    }

    public void setLockoutUntil(long timestamp) {
        this.lockoutUntil = Math.max(0L, timestamp);
        invalidate();
    }

    public boolean hasPinInput() {
        return pin.length() > 0 || verifying;
    }

    public void showNotice(String message) {
        this.verifying = false;
        this.error = message == null ? "" : message;
        invalidate();
        if (!TextUtils.isEmpty(message)) {
            setContentDescription(message);
            sendAccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT);
        }
    }

    private boolean isFaceCell() {
        return policy != null && policy.faceReady();
    }

    public void focusView() {
        requestFocus();
    }

    /**
     * Prefer the face cell while a camera is online and face unlock is ready. Only applies before
     * the viewer has started navigating/typing, so a late camera callback does not steal focus.
     */
    public void setFaceFocusPreferred(boolean preferred) {
        if (focusTouched || pin.length() > 0 || verifying || success || isBusy()) {
            return;
        }
        int target = preferred && isFaceCell() ? 9 : 4;
        if (focusIndex != target) {
            focusIndex = target;
            Log.i("TVGuardFocus", "Initial focus " + (target == 9 ? "face" : "pin")
                    + "; camera=" + preferred + ", faceReady=" + isFaceCell());
            invalidate();
        }
    }

    public void tick() {
        now = System.currentTimeMillis();
        invalidate();
    }

    private void shake() {
        animate().cancel();
        animate().translationX(-16f).setDuration(55)
                .withEndAction(() -> animate().translationX(16f).setDuration(55)
                        .withEndAction(() -> animate().translationX(-8f).setDuration(55)
                                .withEndAction(() -> animate().translationX(0f).setDuration(55).start())))
                .start();
    }

    private int pinLength() {
        return policy == null ? PinSpec.DEFAULT_LENGTH : policy.pinLength();
    }

    private boolean inputBlocked() {
        return System.currentTimeMillis() < lockoutUntil;
    }

    // ------------------------------------------------------------------- keys

    public boolean handleKeyDown(int keyCode) {
        if (verifying || success) {
            return true;
        }
        focusTouched = true;
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (!inputBlocked() && host != null) {
                host.onMenuRequested();
            }
            return true;
        }
        if (inputBlocked()) {
            return true;
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            appendDigit(String.valueOf(keyCode - KeyEvent.KEYCODE_0));
            return true;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            appendDigit(String.valueOf(keyCode - KeyEvent.KEYCODE_NUMPAD_0));
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_BACK) {
            deleteOne();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            moveFocus(0, -1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            moveFocus(0, 1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            moveFocus(-1, 0);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            moveFocus(1, 0);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            activateFocus();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return true;
        }
        return false;
    }

    private void moveFocus(int dx, int dy) {
        int col = focusIndex % 3;
        int row = focusIndex / 3;
        col = Math.max(0, Math.min(2, col + dx));
        row = Math.max(0, Math.min(3, row + dy));
        focusIndex = row * 3 + col;
        invalidate();
        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void activateFocus() {
        if (focusIndex <= 8) {
            appendDigit(String.valueOf(focusIndex + 1));
        } else if (focusIndex == 9) {
            if (isFaceCell()) {
                if (host != null) {
                    host.onFaceRequested();
                }
            } else {
                pin.setLength(0);
                error = "";
                invalidate();
            }
        } else if (focusIndex == 10) {
            appendDigit("0");
        } else {
            deleteOne();
        }
        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void appendDigit(String digit) {
        if (inputBlocked() || pin.length() >= pinLength() || verifying) {
            return;
        }
        pin.append(digit);
        error = "";
        setContentDescription("已输入 " + pin.length() + " 位密码");
        invalidate();
        if (pin.length() == pinLength()) {
            verifying = true;
            invalidate();
            if (host != null) {
                host.onPinSubmitted(pin.toString());
            }
        }
    }

    private void deleteOne() {
        if (pin.length() > 0) {
            pin.setLength(pin.length() - 1);
            error = "";
            invalidate();
        }
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            focusTouched = true;
            lastTouchDown = System.currentTimeMillis();
            lastTouchIndex = hitTest(event.getX(), event.getY());
            if (lastTouchIndex >= 0) {
                focusIndex = lastTouchIndex;
                invalidate();
            }
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_UP) {
            int index = hitTest(event.getX(), event.getY());
            if (index >= 0 && index == lastTouchIndex && System.currentTimeMillis() - lastTouchDown < 1200) {
                if (!verifying && !success && !inputBlocked()) {
                    activateFocus();
                }
            }
            lastTouchIndex = -1;
            return true;
        }
        return true;
    }

    private int hitTest(float x, float y) {
        if (scale <= 0) {
            return -1;
        }
        float dx = (x - offsetX) / scale;
        float dy = (y - offsetY) / scale;
        for (int i = 0; i < keyRects.length; i++) {
            if (keyRects[i].contains(dx, dy)) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ layout

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        scale = Math.min(w / (float) DESIGN_W, h / (float) DESIGN_H);
        offsetX = (w - DESIGN_W * scale) / 2f;
        offsetY = (h - DESIGN_H * scale) / 2f;
        buildKeyRects();
    }

    private void buildKeyRects() {
        float cardX = 1000f;
        float cardY = 165f;
        float cardW = 824f;
        float gap = 18f;
        float cellW = 200f;
        float cellH = 100f;
        float padLeft = cardX + (cardW - (cellW * 3 + gap * 2)) / 2f;
        float top = cardY + 285f;
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 3; col++) {
                int index = row * 3 + col;
                float left = padLeft + col * (cellW + gap);
                float t = top + row * (cellH + gap);
                keyRects[index].set(left, t, left + cellW, t + cellH);
            }
        }
    }

    // -------------------------------------------------------------------- draw

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        now = System.currentTimeMillis();
        drawBackdrop(canvas);
        canvas.save();
        canvas.translate(offsetX, offsetY);
        canvas.scale(scale, scale);
        drawHeader(canvas);
        drawLeftPanel(canvas);
        drawCard(canvas);
        drawFooter(canvas);
        canvas.restore();

        if (verifying) {
            postInvalidateDelayed(50);
        }
    }

    private void drawBackdrop(Canvas canvas) {
        paint.reset();
        paint.setAntiAlias(true);
        paint.setShader(new LinearGradient(0, 0, 0, getHeight(),
                new int[]{0xff06101d, 0xff0a1a2c, 0xff07131f},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setShader(new RadialGradient(getWidth() * 0.82f, getHeight() * 0.12f,
                Math.max(getWidth(), getHeight()) * 0.55f,
                new int[]{0x33e9b96b, 0x112d5f8c, 0x00000000},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f);
        paint.setColor(0x0d9fb0c4);
        for (int i = -getHeight(); i < getWidth(); i += 96) {
            canvas.drawLine(i, getHeight(), i + getHeight(), 0, paint);
        }
        paint.setColor(0x14e9b96b);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRect(0, 0, getWidth(), Math.max(1f, getHeight() / 540f), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(0x22e9b96b);
        canvas.drawCircle(getWidth() * 0.115f, getHeight() * 0.95f, Math.min(getWidth(), getHeight()) * 0.22f, paint);
        paint.setColor(0x143b6f9f);
        canvas.drawCircle(getWidth() * 0.115f, getHeight() * 0.95f, Math.min(getWidth(), getHeight()) * 0.30f, paint);
    }

    private void drawHeader(Canvas canvas) {
        // Brand mark
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(0x66e9b96b);
        canvas.drawCircle(126, 101, 36, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x1fe9b96b);
        canvas.drawCircle(126, 101, 33, paint);
        drawLockGlyph(canvas, 126, 101, 0xffe9b96b, 0.9f);

        drawText(canvas, "电视守护", 180, 94, 30, 0xfff4f7fb, bold, Paint.Align.LEFT);
        drawSpacedText(canvas, "FAMILY TV GUARD", 181, 124, 13, 0xff8fa4ba, medium, 2.2f, Paint.Align.LEFT);

        Calendar cal = Calendar.getInstance();
        String time = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
        drawText(canvas, time, 1824, 107, 46, 0xfff4f7fb, light, Paint.Align.RIGHT);
        String date = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(new Date());
        drawText(canvas, date, 1824, 143, 18, 0xff91a5ba, regular, Paint.Align.RIGHT);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x18ffffff);
        canvas.drawRect(96, 176, 1824, 177, paint);
    }

    private void drawLeftPanel(Canvas canvas) {
        drawSpacedText(canvas, "家庭电视 · 安心守护", 100, 276, 21, 0xffe9b96b, medium, 2.0f, Paint.Align.LEFT);

        drawText(canvas, "电视已锁定", 96, 374, 82, 0xfff5f7fa, bold, Paint.Align.LEFT);

        String headline = "请输入密码解锁";
        if (policy != null) {
            Calendar cal = Calendar.getInstance();
            if (policy.isAllowedNow(cal)) {
                headline = "当前处于允许时段";
            } else {
                headline = policy.policyHeadline();
            }
        }
        drawText(canvas, headline, 100, 438, 30, 0xffc4d2e1, light, Paint.Align.LEFT);

        drawText(canvas, "遥控器只会在锁屏内生效，无法切到其他应用。", 100, 486, 20,
                0xff7f95aa, regular, Paint.Align.LEFT);

        paint.setColor(0x18ffffff);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRect(100, 542, 860, 543, paint);

        String network = online ? NetworkMonitor.statusLabel(getContext()) : "网络未连接";
        int dotColor = online ? 0xff70d7a1 : 0xffff8b7a;
        drawInfoRow(canvas, "网络", network, 590, dotColor, true);
        String policyText = "本地策略";
        drawInfoRow(canvas, "策略", policyText, 643, 0xff8fa4ba, false);
        String timeLine;
        if (policy != null && !policy.windows.isEmpty()) {
            if (policy.isAllowedNow(Calendar.getInstance())) {
                timeLine = "当前允许 · 自动解锁中";
            } else {
                String next = policy.nextWindowLabel(Calendar.getInstance());
                timeLine = TextUtils.isEmpty(next) ? "当前不可用" : "下次允许 " + next;
            }
        } else {
            timeLine = "未配置允许时段";
        }
        drawInfoRow(canvas, "时段", timeLine, 696, 0xffe9b96b, false);

        drawSpacedText(canvas, "策略优先级", 100, 787, 15, 0xff7e93a9, medium, 1.6f, Paint.Align.LEFT);
        String priority = policy == null ? "允许时段 › 数字密码"
                : displayPriority(policy);
        drawText(canvas, priority, 100, 822, 24, 0xffd9e4ef, regular, Paint.Align.LEFT);
        drawText(canvas, isFaceCell()
                        ? "允许时段内自动解锁；也可使用本地人脸或密码。"
                        : "允许时段内自动解锁；其余时间需输入密码。",
                100, 862, 16, 0xff6f8398, regular, Paint.Align.LEFT);
    }

    private String displayPriority(PolicyManager.EffectivePolicy policy) {
        StringBuilder sb = new StringBuilder();
        if (policy != null && policy.strategyOrder != null) {
            for (String id : policy.strategyOrder) {
                if ("face".equals(id) && !policy.faceReady()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(" › ");
                }
                sb.append(PolicyManager.describeStrategy(id));
            }
        }
        if (sb.length() == 0) {
            sb.append("允许时段 › 数字密码");
        }
        return sb.toString();
    }

    private void drawInfoRow(Canvas canvas, String label, String value, float y, int valueColor, boolean dot) {
        drawText(canvas, label, 100, y, 16, 0xff70859b, regular, Paint.Align.LEFT);
        float valueX = 196;
        if (dot) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(valueColor);
            canvas.drawCircle(206, y - 6, 5, paint);
            valueX = 226;
        }
        int color = dot ? 0xffd6e2ef : valueColor;
        String safe = ellipsize(value, 620, 19, regular);
        drawText(canvas, safe, valueX, y, 19, color, regular, Paint.Align.LEFT);
    }

    private void drawCard(Canvas canvas) {
        float cardX = 1000f;
        float cardY = 165f;
        float cardW = 824f;
        float cardH = 770f;
        rect.set(cardX, cardY, cardX + cardW, cardY + cardH);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(cardX, cardY, cardX + cardW, cardY + cardH,
                new int[]{0xf212253b, 0xf20c1a2b}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, 28, 28, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(success ? 0xff70d7a1 : 0x553a5672);
        canvas.drawRoundRect(rect, 28, 28, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(success ? 0xff70d7a1 : 0xffe9b96b);
        rect.set(cardX + 58, cardY + 38, cardX + 158, cardY + 42);
        canvas.drawRoundRect(rect, 2, 2, paint);

        drawSpacedText(canvas, "PIN ACCESS", cardX + 58, cardY + 78, 13, 0xff8fa4ba, medium, 2.2f, Paint.Align.LEFT);
        drawText(canvas, success ? "验证成功" : "输入 " + pinLength() + " 位密码",
                cardX + 58, cardY + 124, 33, 0xfff4f7fb, bold, Paint.Align.LEFT);
        drawText(canvas, "使用遥控器数字键，或方向键选择后按 OK", cardX + 58, cardY + 160,
                16, 0xff8398ad, regular, Paint.Align.LEFT);

        drawPinDots(canvas, cardX + cardW / 2f, cardY + 203f);
        drawStatusLine(canvas, cardX + cardW / 2f, cardY + 248f);

        for (int i = 0; i < keyRects.length; i++) {
            drawKey(canvas, i, keyRects[i]);
        }

        if (verifying) {
            drawVerifyingOverlay(canvas, cardX, cardY, cardW, cardH);
        }
    }

    private void drawPinDots(Canvas canvas, float centerX, float centerY) {
        int count = pinLength();
        float gap = 32f;
        float radius = 9f;
        float total = count * radius * 2 + (count - 1) * gap;
        float left = centerX - total / 2f;
        for (int i = 0; i < count; i++) {
            float x = left + radius + i * (radius * 2 + gap);
            if (i < pin.length()) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x33e9b96b);
                canvas.drawCircle(x, centerY, radius + 8, paint);
                paint.setColor(0xffe9b96b);
                canvas.drawCircle(x, centerY, radius, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2f);
                paint.setColor(0xff40566f);
                canvas.drawCircle(x, centerY, radius, paint);
            }
        }
    }

    private void drawStatusLine(Canvas canvas, float centerX, float y) {
        String text;
        int color;
        long remaining = Math.max(0L, lockoutUntil - System.currentTimeMillis());
        if (remaining > 0) {
            text = "尝试次数过多 · 请 " + AuthManager.secondsText(remaining) + " 后重试";
            color = 0xffe9b96b;
        } else if (verifying) {
            text = "正在验证密码…";
            color = 0xffc4d2e1;
        } else if (success) {
            text = successText;
            color = 0xff70d7a1;
        } else if (!TextUtils.isEmpty(error)) {
            text = error;
            color = 0xffff8b7a;
        } else {
            text = isFaceCell() ? "支持本地人脸或密码 · 人脸数据不出电视"
                    : "密码只在本机校验，不会明文上传";
            color = 0xff6f8398;
        }
        drawText(canvas, text, centerX, y, 17, color, regular, Paint.Align.CENTER);
    }

    private void drawKey(Canvas canvas, int index, RectF r) {
        boolean focused = focusIndex == index && !verifying && !success;
        boolean disabled = inputBlocked() && !verifying;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(focused ? 0xff1c3b58 : 0xff102337);
        canvas.drawRoundRect(r, 16, 16, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(focused ? 2.5f : 1.2f);
        paint.setColor(focused ? 0xffe9b96b : 0xff243c53);
        canvas.drawRoundRect(r, 16, 16, paint);
        if (focused) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x14e9b96b);
            RectF glow = new RectF(r);
            glow.inset(-7, -7);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(0x55e9b96b);
            canvas.drawRoundRect(glow, 20, 20, paint);
        }

        String label;
        float size;
        Typeface typeface;
        if (index <= 8) {
            label = String.valueOf(index + 1);
            size = 40f;
            typeface = light;
        } else if (index == 9) {
            label = isFaceCell() ? "人脸" : "清空";
            size = isFaceCell() ? 24f : 22f;
            typeface = regular;
        } else if (index == 10) {
            label = "0";
            size = 40f;
            typeface = light;
        } else {
            label = "删除";
            size = 22f;
            typeface = regular;
        }
        int color = disabled ? 0xff4f6173 : (focused ? 0xffffe3b5 : 0xffe6eef7);
        float labelY = r.centerY() + (index <= 8 || index == 10 ? 14 : 8);
        if (index == 9 && isFaceCell()) {
            labelY = r.centerY() - 2;
        }
        drawText(canvas, label, r.centerX(), labelY, size, color, typeface, Paint.Align.CENTER);
        if (index == 9 && isFaceCell()) {
            drawText(canvas, "解锁", r.centerX(), r.centerY() + 24, 12, color, regular,
                    Paint.Align.CENTER);
        }
    }

    private void drawVerifyingOverlay(Canvas canvas, float cardX, float cardY, float cardW, float cardH) {
        rect.set(cardX, cardY, cardX + cardW, cardY + cardH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xaa081421);
        canvas.drawRoundRect(rect, 28, 28, paint);
        float cx = cardX + cardW / 2f;
        float cy = cardY + cardH / 2f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);
        paint.setColor(0x33e9b96b);
        canvas.drawCircle(cx, cy, 31, paint);
        float rotation = (SystemClock.uptimeMillis() % 1000) / 1000f * 360f;
        paint.setColor(0xffe9b96b);
        canvas.drawArc(cx - 31, cy - 31, cx + 31, cy + 31, rotation, 105, false, paint);
        drawText(canvas, "正在验证", cx, cy + 68, 18, 0xffc4d2e1, regular, Paint.Align.CENTER);
    }

    private void drawFooter(Canvas canvas) {
        paint.setColor(0x18ffffff);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRect(96, 970, 1824, 971, paint);
        drawText(canvas, "方向键选择   ·   OK 确认   ·   返回删除   ·   菜单进入设置",
                96, 1008, 17, 0xff74899e, regular, Paint.Align.LEFT);
        String network = "● " + (online ? "网络已连接" : "网络连接中");
        drawText(canvas, network, 1824, 1008, 15, online ? 0xff7fbd9c : 0xffb58b7a,
                regular, Paint.Align.RIGHT);
    }

    // ---------------------------------------------------------------- text util

    private void drawText(Canvas canvas, String text, float x, float y, float size, int color,
                          Typeface typeface, Paint.Align align) {
        textPaint.setAntiAlias(true);
        textPaint.setTypeface(typeface);
        textPaint.setTextSize(size);
        textPaint.setColor(color);
        textPaint.setTextAlign(align);
        textPaint.setLetterSpacing(0f);
        textPaint.setStyle(Paint.Style.FILL);
        canvas.drawText(text == null ? "" : text, x, y, textPaint);
    }

    private void drawSpacedText(Canvas canvas, String text, float x, float y, float size, int color,
                                Typeface typeface, float spacing, Paint.Align align) {
        textPaint.setAntiAlias(true);
        textPaint.setTypeface(typeface);
        textPaint.setTextSize(size);
        textPaint.setColor(color);
        textPaint.setTextAlign(align);
        textPaint.setLetterSpacing(spacing / size);
        canvas.drawText(text == null ? "" : text, x, y, textPaint);
        textPaint.setLetterSpacing(0f);
    }

    private String ellipsize(String text, float maxWidth, float size, Typeface typeface) {
        if (text == null) {
            return "";
        }
        textPaint.setTypeface(typeface);
        textPaint.setTextSize(size);
        if (textPaint.measureText(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        for (int end = text.length() - 1; end > 0; end--) {
            String candidate = text.substring(0, end) + ellipsis;
            if (textPaint.measureText(candidate) <= maxWidth) {
                return candidate;
            }
        }
        return ellipsis;
    }

    private void drawWrappedText(Canvas canvas, String text, float x, float y, float size,
                                 int color, Typeface typeface, float maxWidth, int maxLines, float lineHeight) {
        if (TextUtils.isEmpty(text)) {
            return;
        }
        textPaint.setTypeface(typeface);
        textPaint.setTextSize(size);
        textPaint.setColor(color);
        textPaint.setTextAlign(Paint.Align.LEFT);
        StringBuilder line = new StringBuilder();
        int lineCount = 1;
        float drawY = y;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            line.append(c);
            if (textPaint.measureText(line.toString()) > maxWidth && line.length() > 1) {
                line.deleteCharAt(line.length() - 1);
                canvas.drawText(line.toString(), x, drawY, textPaint);
                lineCount++;
                if (lineCount > maxLines) {
                    return;
                }
                line.setLength(0);
                line.append(c);
                drawY += lineHeight;
            }
        }
        if (line.length() > 0) {
            canvas.drawText(line.toString(), x, drawY, textPaint);
        }
    }

    private void drawLockGlyph(Canvas canvas, float cx, float cy, int color, float scaleFactor) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.4f * scaleFactor);
        paint.setColor(color);
        float bodyW = 20 * scaleFactor;
        float bodyH = 17 * scaleFactor;
        RectF body = new RectF(cx - bodyW / 2, cy - 2 * scaleFactor,
                cx + bodyW / 2, cy - 2 * scaleFactor + bodyH);
        canvas.drawRoundRect(body, 4, 4, paint);
        RectF shackle = new RectF(cx - 9 * scaleFactor, cy - 17 * scaleFactor,
                cx + 9 * scaleFactor, cy + 1 * scaleFactor);
        canvas.drawArc(shackle, 180, 180, false, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, body.centerY() - 1, 2.2f * scaleFactor, paint);
    }
}
