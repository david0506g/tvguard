package com.muyang.tvguard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** First-run flow: set a 6-digit PIN, then optionally arm the lock or configure policies. */
public final class SetupActivity extends Activity implements PinPadView.Listener {
    private enum Stage { FIRST, CONFIRM, SAVING, DONE }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Stage stage = Stage.FIRST;
    private PinPadView pinPad;
    private String firstPin;
    private Button lockNowButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupWindow();
        if (Store.isProvisioned(this)) {
            startActivity(new Intent(this, SettingsActivity.class)
                    .putExtra(SettingsActivity.EXTRA_AUTHENTICATED, true));
            finish();
            return;
        }
        showPinStep();
    }

    private void showPinStep() {
        stage = Stage.FIRST;
        pinPad = new PinPadView(this, this);
        pinPad.setPinLength(6);
        pinPad.setAllowCancel(false);
        pinPad.setTitle("设置开机密码", "首次使用，请设置 6 位数字密码");
        pinPad.setFooter("方向键选择 · OK 确认 · 删除键退格");
        setContentView(pinPad);
        pinPad.requestFocus();
    }

    private void showConfirmStep() {
        stage = Stage.CONFIRM;
        pinPad.setTitle("再次输入密码", "请再次输入 6 位密码以确认");
        pinPad.setFooter("两次输入必须一致 · 返回键不能退出当前设置");
        pinPad.reset();
        pinPad.requestFocus();
    }

    @Override
    public void onCompleted(String pin) {
        if (stage == Stage.FIRST) {
            firstPin = pin;
            handler.postDelayed(this::showConfirmStep, 80);
        } else if (stage == Stage.CONFIRM) {
            if (firstPin == null || !firstPin.equals(pin)) {
                stage = Stage.FIRST;
                firstPin = null;
                pinPad.setTitle("设置开机密码", "首次使用，请设置 6 位数字密码");
                pinPad.setFooter("两次输入不一致，请重新设置");
                pinPad.showError("两次输入不一致，请重新设置");
                pinPad.requestFocus();
                return;
            }
            savePin(pin);
        }
    }

    private void savePin(String pin) {
        stage = Stage.SAVING;
        pinPad.setBusy(true);
        pinPad.setTitle("正在保存", "正在生成加盐密码哈希…");
        executor.execute(() -> {
            String error = null;
            try {
                PinSpec spec = PinSpec.create(pin);
                Store.setLocalPin(this, spec);
                Store.setProvisioned(this, true);
                AuthManager.resetThrottle(this);
            } catch (Exception e) {
                error = "保存失败：" + e.getClass().getSimpleName();
            }
            final String failure = error;
            handler.post(() -> {
                if (failure != null) {
                    stage = Stage.FIRST;
                    firstPin = null;
                    pinPad.setTitle("设置开机密码", "请重新设置 6 位数字密码");
                    pinPad.showError(failure);
                } else {
                    showDone();
                }
            });
        });
    }

    private void showDone() {
        stage = Stage.DONE;
        FrameLayout root = new FrameLayout(this);
        root.setBackground(Ui.background(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        FrameLayout.LayoutParams scrollLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        scrollLp.leftMargin = Ui.dp(this, 80);
        scrollLp.rightMargin = Ui.dp(this, 80);
        root.addView(scroll, scrollLp);

        LinearLayout content = Ui.vertical(this);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(0, Ui.dp(this, 44), 0, Ui.dp(this, 44));
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        LinearLayout card = Ui.vertical(this);
        card.setPadding(Ui.dp(this, 40), Ui.dp(this, 34), Ui.dp(this, 40), Ui.dp(this, 34));
        card.setBackground(Ui.rounded(0xff102236, 0x553a5672, 20, this));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        card.setLayoutParams(cardLp);
        content.addView(card);

        TextView eyebrow = Ui.text(this, "SETUP COMPLETE", 13, Ui.GOLD, true);
        eyebrow.setLetterSpacing(0.18f);
        card.addView(eyebrow);

        TextView title = Ui.text(this, "电视守护已就绪", 38, Ui.TEXT, true);
        title.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 6));
        card.addView(title);

        TextView body = Ui.text(this,
                "6 位密码已加盐哈希保存在本机。开机后会自动覆盖电视画面，密码在锁屏内输入；"
                        + "允许时段内则直接进入电视。",
                17, Ui.MUTED, false);
        card.addView(body);

        LinearLayout checklist = Ui.vertical(this);
        checklist.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 14));
        card.addView(checklist);
        checklist.addView(checkLine("密码解锁", "已启用，连续输错会自动延迟", true));
        checklist.addView(checkLine("允许时段", "尚未配置，默认始终需要密码", false));
        checklist.addView(checkLine("人脸识别", "支持本地录入/识别，默认关闭，需外接摄像头", false));
        checklist.addView(checkLine("云端策略", "可在设置中配置签名地址", false));

        TextView warning = Ui.text(this,
                "建议随后在设置中开启“防逃逸看护 / 悬浮窗 / 电池白名单”，并在系统自启动管理中允许电视守护。",
                14, 0xffe8c78f, false);
        warning.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 18));
        card.addView(warning);

        LinearLayout buttons = Ui.horizontal(this);
        lockNowButton = Ui.button(this, "立即锁定电视", true);
        Button settings = Ui.button(this, "继续设置允许时段", false);
        buttons.addView(lockNowButton);
        buttons.addView(settings);
        lockNowButton.setOnClickListener(v -> armNow());
        settings.setOnClickListener(v -> {
            Intent intent = new Intent(this, SettingsActivity.class);
            intent.putExtra(SettingsActivity.EXTRA_AUTHENTICATED, true);
            startActivity(intent);
        });
        card.addView(buttons);

        setContentView(root);
        root.post(lockNowButton::requestFocus);
        handler.postDelayed(() -> {
            if (!isFinishing() && stage == Stage.DONE) {
                hideSystemUi();
            }
        }, 100);
    }

    private LinearLayout checkLine(String title, String detail, boolean done) {
        LinearLayout row = Ui.horizontal(this);
        row.setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
        TextView mark = Ui.text(this, done ? "✓" : "○", 16, done ? Ui.GREEN : Ui.FAINT, true);
        mark.setPadding(0, 0, Ui.dp(this, 12), 0);
        row.addView(mark);
        TextView name = Ui.text(this, title, 15, Ui.TEXT, true);
        name.setMinWidth(Ui.dp(this, 110));
        row.addView(name);
        TextView value = Ui.text(this, detail, 14, Ui.MUTED, false);
        row.addView(value);
        return row;
    }

    private void armNow() {
        Store.markLocked(this, "首次设置完成");
        WatchdogReceiver.schedule(this, 10 * 60_000L);
        GuardService.start(this, GuardService.ACTION_ARM);
        finish();
    }

    @Override
    public void onBack() {
        // Back cannot leave an overlay while the PIN pad owns focus.
    }

    @Override
    protected void onResume() {
        super.onResume();
        App.setInternalScreenVisible(true);
    }

    @Override
    protected void onPause() {
        App.setInternalScreenVisible(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        App.setInternalScreenVisible(false);
        handler.removeCallbacksAndMessages(null);
        executor.shutdown();
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (stage != Stage.DONE && pinPad != null) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                    || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                    || event.getKeyCode() == KeyEvent.KEYCODE_POWER) {
                return super.dispatchKeyEvent(event);
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                pinPad.handleKeyDown(event.getKeyCode());
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void setupWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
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
            if (stage == Stage.DONE && lockNowButton != null) {
                lockNowButton.requestFocus();
            } else if (pinPad != null) {
                pinPad.requestFocus();
            }
        }
    }
}
