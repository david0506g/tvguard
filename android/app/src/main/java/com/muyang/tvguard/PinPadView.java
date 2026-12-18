package com.muyang.tvguard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;

/**
 * Reusable remote-first PIN keypad for first-run setup and settings authentication.
 * It consumes keys itself so a TV remote cannot accidentally move focus behind the overlay.
 */
public final class PinPadView extends View {
    public interface Listener {
        void onCompleted(String pin);

        void onBack();
    }

    private static final int DESIGN_W = 1920;
    private static final int DESIGN_H = 1080;
    private static final int COLS = 3;
    private static final int ROWS = 4;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);
    private final String versionText;

    private final StringBuilder pin = new StringBuilder();
    private final RectF[] cells = new RectF[12];
    private final Listener listener;
    private String title = "输入密码";
    private String subtitle = "请输入 6 位数字密码";
    private String footer = "方向键选择 · OK 确认 · 删除键退格";
    private String error = "";
    private int length = 6;
    private int focus = 4;
    private boolean busy;
    private boolean allowCancel;
    private float scale = 1f;
    private float offsetX;
    private float offsetY;
    private float keyLeft;
    private float keyTop;
    private float keyCellW;
    private float keyCellH;
    private final float keyGap = 16f;
    private float pinY;
    private float titleY;
    private float subtitleY;
    private float errorY;
    private long lastTouch;

    public PinPadView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        String version = "";
        try {
            version = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        versionText = "TV GUARD  v" + (version == null || version.isEmpty() ? "?" : version);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setContentDescription("密码输入键盘");
        for (int i = 0; i < cells.length; i++) {
            cells[i] = new RectF();
        }
        buildGeometry();
    }

    public void setTitle(String title, String subtitle) {
        this.title = title == null ? "" : title;
        this.subtitle = subtitle == null ? "" : subtitle;
        invalidate();
    }

    public void setFooter(String footer) {
        this.footer = footer == null ? "" : footer;
        invalidate();
    }

    public void setPinLength(int length) {
        this.length = Math.max(4, Math.min(8, length));
        pin.setLength(0);
        invalidate();
    }

    public void setAllowCancel(boolean allowCancel) {
        this.allowCancel = allowCancel;
    }

    public void reset() {
        pin.setLength(0);
        focus = 4;
        busy = false;
        error = "";
        invalidate();
        setContentDescription("密码输入键盘");
    }

    public void clearError() {
        error = "";
        invalidate();
    }

    public void showError(String message) {
        this.error = message == null ? "输入有误" : message;
        this.busy = false;
        this.pin.setLength(0);
        this.focus = 4;
        invalidate();
        setContentDescription(error);
        sendAccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT);
    }

    public void setBusy(boolean busy) {
        this.busy = busy;
        invalidate();
    }

    public String currentPin() {
        return pin.toString();
    }

    public boolean isBusy() {
        return busy;
    }

    private void buildGeometry() {
        keyCellW = 180f;
        keyCellH = 92f;
        float totalW = keyCellW * COLS + keyGap * 2;
        keyLeft = (DESIGN_W - totalW) / 2f;
        keyTop = 555f;
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                int i = row * COLS + col;
                float left = keyLeft + col * (keyCellW + keyGap);
                float top = keyTop + row * (keyCellH + keyGap);
                cells[i].set(left, top, left + keyCellW, top + keyCellH);
            }
        }
        titleY = 300f;
        subtitleY = 348f;
        pinY = 442f;
        errorY = 505f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        scale = Math.min(w / (float) DESIGN_W, h / (float) DESIGN_H);
        offsetX = (w - DESIGN_W * scale) / 2f;
        offsetY = (h - DESIGN_H * scale) / 2f;
    }

    public boolean handleKeyDown(int keyCode) {
        if (busy) {
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (allowCancel && listener != null) {
                listener.onBack();
            }
            return true;
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            append(String.valueOf(keyCode - KeyEvent.KEYCODE_0));
            return true;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            append(String.valueOf(keyCode - KeyEvent.KEYCODE_NUMPAD_0));
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            deleteOne();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            move(0, -1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            move(0, 1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            move(-1, 0);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            move(1, 0);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            activate();
            return true;
        }
        return true;
    }

    private void move(int dx, int dy) {
        int col = Math.max(0, Math.min(COLS - 1, focus % COLS + dx));
        int row = Math.max(0, Math.min(ROWS - 1, focus / COLS + dy));
        focus = row * COLS + col;
        invalidate();
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void activate() {
        if (focus <= 8) {
            append(String.valueOf(focus + 1));
        } else if (focus == 9) {
            pin.setLength(0);
            error = "";
            invalidate();
        } else if (focus == 10) {
            append("0");
        } else {
            deleteOne();
        }
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void append(String digit) {
        if (busy || pin.length() >= length) {
            return;
        }
        pin.append(digit);
        error = "";
        invalidate();
        if (pin.length() == length) {
            busy = true;
            invalidate();
            String value = pin.toString();
            if (listener != null) {
                listener.onCompleted(value);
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

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float dx = (event.getX() - offsetX) / scale;
        float dy = (event.getY() - offsetY) / scale;
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            lastTouch = System.currentTimeMillis();
            for (int i = 0; i < cells.length; i++) {
                if (cells[i].contains(dx, dy)) {
                    focus = i;
                    invalidate();
                    return true;
                }
            }
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_UP) {
            if (System.currentTimeMillis() - lastTouch < 1200 && cells[focus].contains(dx, dy)) {
                activate();
            }
            return true;
        }
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        drawBackground(canvas);
        canvas.save();
        canvas.translate(offsetX, offsetY);
        canvas.scale(scale, scale);
        drawContent(canvas);
        canvas.restore();
        if (busy) {
            postInvalidateDelayed(350);
        }
    }

    private void drawBackground(Canvas canvas) {
        fill.setShader(new LinearGradient(0, 0, 0, getHeight(),
                new int[]{0xff06101d, 0xff0b1c2e, 0xff07131f},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), fill);
        fill.setShader(new RadialGradient(getWidth() * 0.5f, getHeight() * 0.18f,
                Math.max(getWidth(), getHeight()) * 0.55f,
                new int[]{0x22e9b96b, 0x0d325c86, 0x00000000},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, getWidth(), getHeight(), fill);
        fill.setShader(null);
    }

    private void drawContent(Canvas canvas) {
        // brand
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2f);
        stroke.setColor(0x66e9b96b);
        canvas.drawCircle(960, 128, 30, stroke);
        // padlock glyph
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2.2f);
        stroke.setColor(0xffe9b96b);
        float cx = 960f;
        float cy = 128f;
        canvas.drawRoundRect(new RectF(cx - 12, cy - 2, cx + 12, cy + 15), 4, 4, stroke);
        canvas.drawArc(new RectF(cx - 9, cy - 17, cx + 9, cy + 3), 180, 180, false, stroke);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xffe9b96b);
        canvas.drawCircle(cx, cy + 5, 2.6f, fill);
        canvas.drawRect(cx - 1.3f, cy + 5, cx + 1.3f, cy + 11, fill);
        text(canvas, "护苗屏锁", 960, 202, 25, 0xffe9b96b, medium, Paint.Align.CENTER);
        text(canvas, "FAMILY TV GUARD", 960, 230, 12, 0xff788da3, medium, Paint.Align.CENTER, 2.4f);

        text(canvas, title, 960, titleY, 40, 0xfff4f7fb, bold, Paint.Align.CENTER);
        text(canvas, subtitle, 960, subtitleY, 19, 0xff91a5ba, regular, Paint.Align.CENTER);

        drawDots(canvas);
        if (!TextUtils.isEmpty(error)) {
            text(canvas, error, 960, errorY, 17, 0xffff8b7a, regular, Paint.Align.CENTER);
        } else if (busy) {
            text(canvas, "处理中…", 960, errorY, 17, 0xffe9b96b, regular, Paint.Align.CENTER);
        } else {
            text(canvas, "本机校验 · 不保存明文密码", 960, errorY, 15,
                    0xff6f8398, regular, Paint.Align.CENTER);
        }

        for (int i = 0; i < cells.length; i++) {
            drawCell(canvas, i);
        }
        text(canvas, footer, 960, 1022, 16, 0xff74899e, regular, Paint.Align.CENTER);
        if (allowCancel) {
            text(canvas, "返回键取消", 1824, 72, 15, 0xff74899e, regular, Paint.Align.RIGHT);
        }
        text(canvas, versionText, 96, 1038, 13, 0xff53687d, regular, Paint.Align.LEFT, 1.2f);
    }

    private void drawDots(Canvas canvas) {
        float gap = 30f;
        float radius = 9f;
        float total = length * radius * 2 + (length - 1) * gap;
        float left = 960 - total / 2f;
        for (int i = 0; i < length; i++) {
            float x = left + radius + i * (radius * 2 + gap);
            if (i < pin.length()) {
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(0x33e9b96b);
                canvas.drawCircle(x, pinY, radius + 7, fill);
                fill.setColor(0xffe9b96b);
                canvas.drawCircle(x, pinY, radius, fill);
            } else {
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2f);
                stroke.setColor(0xff40566f);
                canvas.drawCircle(x, pinY, radius, stroke);
            }
        }
    }

    private void drawCell(Canvas canvas, int index) {
        RectF r = cells[index];
        boolean focused = focus == index && !busy;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(focused ? 0xff1c3b58 : 0xff102337);
        canvas.drawRoundRect(r, 15, 15, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(focused ? 2.2f : 1.2f);
        stroke.setColor(focused ? 0xffe9b96b : 0xff243c53);
        canvas.drawRoundRect(r, 15, 15, stroke);
        String label;
        float size;
        Typeface type;
        if (index <= 8) {
            label = String.valueOf(index + 1);
            size = 36f;
            type = light;
        } else if (index == 9) {
            label = "清空";
            size = 20f;
            type = regular;
        } else if (index == 10) {
            label = "0";
            size = 36f;
            type = light;
        } else {
            label = "删除";
            size = 20f;
            type = regular;
        }
        text(canvas, label, r.centerX(), r.centerY() + (index <= 8 || index == 10 ? 12 : 7),
                size, focused ? 0xffffe3b5 : 0xffe6eef7, type, Paint.Align.CENTER);
    }

    private void text(Canvas canvas, String value, float x, float y, float size, int color,
                      Typeface type, Paint.Align align) {
        text(canvas, value, x, y, size, color, type, align, 0f);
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
}
