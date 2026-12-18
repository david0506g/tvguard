package com.muyang.tvguard;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.TimePickerDialog;
import android.hardware.camera2.CameraManager;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.muyang.tvguard.face.FaceActivity;
import com.muyang.tvguard.face.LocalFaceStore;
import com.muyang.tvguard.revival.GuardRepair;
import com.muyang.tvguard.remote.RemoteGrant;
import com.muyang.tvguard.remote.RemoteGrantClient;
import com.muyang.tvguard.remote.RemoteGrantManager;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Admin settings. Always requires the current effective PIN unless launched by first-run setup.
 * Everything is reachable with a TV remote.
 */
public final class SettingsActivity extends Activity implements PinPadView.Listener {
    public static final String EXTRA_FROM_LOCK = "from_lock";
    public static final String EXTRA_AUTHENTICATED = "already_authenticated";
    private static final String TAG = "TVGuardSettings";
    private static final int REQ_NOTIFICATIONS = 4401;
    private static final int REQ_FACE_ENROLL = 4402;
    private static final int REQ_FACE_TEST = 4403;

    private enum PinOverlay {AUTH, NEW_PIN, CONFIRM_PIN}

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private boolean authenticated;
    private boolean rebuildOnResume;
    private PinOverlay pinOverlay;
    private PinPadView pinPad;
    private String pendingPin;
    private View initialFocus;
    private View remoteFocus;
    private BroadcastReceiver screenOffReceiver;
    private final List<View> settingsFocusChain = new ArrayList<>();
    private boolean remotePolling;
    private final Runnable remotePollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!remotePolling || isFinishing()) {
                return;
            }
            executor.execute(() -> {
                try {
                    RemoteBindingClient.Status status = RemoteBindingClient.status(SettingsActivity.this);
                    handler.post(() -> {
                        if (!remotePolling || isFinishing()) {
                            return;
                        }
                        if (status.bound) {
                            remotePolling = false;
                            RemoteGrantClient.start(SettingsActivity.this);
                            Toast.makeText(SettingsActivity.this,
                                    "电视已绑定", Toast.LENGTH_SHORT).show();
                            showSettingsUi();
                        } else {
                            handler.postDelayed(remotePollRunnable, 2500L);
                        }
                    });
                } catch (Exception e) {
                    handler.post(() -> {
                        if (remotePolling && !isFinishing()) {
                            handler.postDelayed(remotePollRunnable, 5000L);
                        }
                    });
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupWindow();
        if (!Store.isProvisioned(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        authenticated = getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_AUTHENTICATED, false);
        if (authenticated) {
            showSettingsUi();
        } else {
            showAuthOverlay();
        }
        registerScreenOffReceiver();
    }

    private void registerScreenOffReceiver() {
        screenOffReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && !isChangingConfigurations()) {
                    // Do not leave an authenticated settings screen behind the wake lock.
                    finish();
                }
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF),
                        Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenOffReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pinPad != null) {
            pinPad.requestFocus();
        }
        if (authenticated && pinOverlay == null && rebuildOnResume) {
            rebuildOnResume = false;
            App.resumeEnforcement();
            showSettingsUi();
        }
        App.setInternalScreenVisible(pinOverlay != null || authenticated);
    }

    @Override
    protected void onPause() {
        App.setInternalScreenVisible(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        App.setInternalScreenVisible(false);
        remotePolling = false;
        handler.removeCallbacksAndMessages(null);
        if (screenOffReceiver != null) {
            try {
                unregisterReceiver(screenOffReceiver);
            } catch (Exception ignored) {
            }
        }
        executor.shutdown();
        super.onDestroy();
    }

    // ------------------------------------------------------------ authentication

    private void showAuthOverlay() {
        pinOverlay = PinOverlay.AUTH;
        pinPad = new PinPadView(this, this);
        pinPad.setAllowCancel(true);
        PolicyManager.EffectivePolicy policy = PolicyManager.load(this);
        pinPad.setPinLength(policy.pinLength());
        pinPad.setTitle("管理员验证", "输入电视解锁密码以进入设置");
        pinPad.setFooter("返回键取消 · 密码错误会触发输入延迟");
        setContentView(pinPad);
        pinPad.requestFocus();
    }

    @Override
    public void onCompleted(String pin) {
        if (pinOverlay == PinOverlay.AUTH) {
            pinPad.setBusy(true);
            AuthManager.verifyPin(this, pin, (success, message, lockoutUntil) -> {
                if (isFinishing()) {
                    return;
                }
                if (success) {
                    authenticated = true;
                    pinOverlay = null;
                    pinPad = null;
                    showSettingsUi();
                } else {
                    pinPad.showError(message);
                    pinPad.requestFocus();
                }
            });
        } else if (pinOverlay == PinOverlay.NEW_PIN) {
            pendingPin = pin;
            pinOverlay = PinOverlay.CONFIRM_PIN;
            pinPad.setTitle("确认新密码", "请再次输入 6 位密码");
            pinPad.setFooter("两次输入必须一致");
            pinPad.reset();
            pinPad.requestFocus();
        } else if (pinOverlay == PinOverlay.CONFIRM_PIN) {
            if (pendingPin == null || !pendingPin.equals(pin)) {
                pinOverlay = PinOverlay.NEW_PIN;
                pendingPin = null;
                pinPad.setTitle("设置新的本地密码", "请输入新的 6 位数字密码");
                pinPad.showError("两次输入不一致，请重新设置");
                pinPad.requestFocus();
                return;
            }
            saveNewPin(pin);
        }
    }

    @Override
    public void onBack() {
        if (pinOverlay == PinOverlay.AUTH) {
            finish();
        } else if (pinOverlay != null) {
            pinOverlay = null;
            pinPad = null;
            showSettingsUi();
        }
    }

    private void saveNewPin(String pin) {
        pinPad.setBusy(true);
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
                    pinPad.showError(failure);
                } else {
                    pinOverlay = null;
                    pinPad = null;
                    pendingPin = null;
                    Toast.makeText(this, "本地密码已更新", Toast.LENGTH_SHORT).show();
                    showSettingsUi();
                }
            });
        });
    }

    private void showChangePinOverlay() {
        pinOverlay = PinOverlay.NEW_PIN;
        pendingPin = null;
        pinPad = new PinPadView(this, this);
        pinPad.setAllowCancel(true);
        pinPad.setTitle("设置新的本地密码", "请输入新的 6 位数字密码");
        pinPad.setFooter("当前生效密码可能来自云端策略，详见说明");
        setContentView(pinPad);
        pinPad.requestFocus();
    }

    // ------------------------------------------------------------------- main UI

    private void showSettingsUi() {
        remotePolling = false;
        remoteFocus = null;
        handler.removeCallbacks(remotePollRunnable);
        pinOverlay = null;
        pinPad = null;
        PolicyManager.EffectivePolicy policy = PolicyManager.load(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackground(Ui.background(this));

        ScrollView scroll = new SafeScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, Ui.dp(this, 48));
        FrameLayout.LayoutParams scrollLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        root.addView(scroll, scrollLp);

        LinearLayout content = Ui.vertical(this);
        content.setPadding(Ui.dp(this, 72), Ui.dp(this, 32), Ui.dp(this, 72), Ui.dp(this, 240));
        scroll.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        View topAnchor = new View(this);
        topAnchor.setFocusable(true);
        topAnchor.setFocusableInTouchMode(true);
        topAnchor.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dp(this, 1)));
        topAnchor.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                scroll.post(() -> scroll.smoothScrollTo(0, 0));
            }
        });
        content.addView(topAnchor);

        addHeader(content, policy);
        // Remote binding lives at the top: refreshes/polls rebuild this page and would otherwise
        // force the user to scroll back down to the remote authorization card.
        addRemoteCard(content);
        addStatusCard(content, policy);
        addRevivalCard(content);
        addSecurityCard(content, policy);
        addFaceCard(content, policy);
        addScheduleCard(content, policy);
        addGuardCard(content);
        addAboutCard(content, policy);
        // Extra bottom breathing room for TV overscan and D-pad focus scrolling.
        content.addView(Ui.spacer(this, 120));
        if (remoteFocus != null) {
            initialFocus = remoteFocus;
        }

        installFocusChain(root);
        setContentView(root);
        root.post(() -> {
            hideSystemUi();
            if (initialFocus != null) {
                initialFocus.requestFocus();
            }
        });
    }

    /** Make D-pad Up/Down walk the settings in reading order instead of jumping by geometry. */
    private void installFocusChain(View root) {
        settingsFocusChain.clear();
        collectFocusable(root, settingsFocusChain);
        List<View> chain = settingsFocusChain;
        for (int i = 0; i < chain.size(); i++) {
            View view = chain.get(i);
            if (view.getId() == View.NO_ID) {
                view.setId(View.generateViewId());
            }
            if (i + 1 < chain.size()) {
                view.setNextFocusDownId(chain.get(i + 1).getId());
            }
            if (i > 0) {
                view.setNextFocusUpId(chain.get(i - 1).getId());
            }
        }
    }

    private void collectFocusable(View view, List<View> out) {
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectFocusable(group.getChildAt(i), out);
            }
        } else if (view.isFocusable() && view.getVisibility() == View.VISIBLE
                && view.isEnabled()) {
            out.add(view);
        }
    }

    private void addHeader(LinearLayout parent, PolicyManager.EffectivePolicy policy) {
        LinearLayout header = Ui.horizontal(this);
        header.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 20));
        LinearLayout left = Ui.vertical(this);
        TextView title = Ui.text(this, "护苗屏锁", 34, Ui.TEXT, true);
        left.addView(title);
        TextView sub = Ui.text(this, "开机锁 · 策略设置", 15, Ui.GOLD, false);
        sub.setLetterSpacing(0.08f);
        sub.setPadding(0, Ui.dp(this, 2), 0, 0);
        left.addView(sub);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(left, leftLp);

        LinearLayout right = Ui.vertical(this);
        right.setGravity(Gravity.END);
        String state = Store.isLocked(this) ? "锁屏已启用" : "锁屏待命";
        TextView status = Ui.text(this, state, 17, Store.isLocked(this) ? Ui.GOLD : Ui.MUTED, true);
        status.setGravity(Gravity.END);
        right.addView(status);
        TextView build = Ui.text(this, "v" + appVersion() + " · " + Store.buildInfo(), 12, Ui.FAINT, false);
        build.setGravity(Gravity.END);
        right.addView(build);
        header.addView(right);

        parent.addView(header);
        View line = new View(this);
        line.setBackgroundColor(0x22ffffff);
        parent.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));
        View gap = new View(this);
        parent.addView(gap, new LinearLayout.LayoutParams(1, Ui.dp(this, 18)));
    }

    private void addStatusCard(LinearLayout parent, PolicyManager.EffectivePolicy policy) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "运行状态"));

        String lockText;
        if (Store.isLocked(this)) {
            lockText = "已锁定。密码遮罩正在接管遥控器。";
        } else {
            long lockAt = Store.getLockAt(this);
            if (lockAt > System.currentTimeMillis()) {
                lockText = "已解除。本次放行到 " + formatDeadline(lockAt) + " 自动上锁。";
            } else if (lockAt > 0L) {
                lockText = "已解除。截止时间已到，等待重新检查。";
            } else {
                lockText = "已解除。无自动上锁截止（息屏/开机会重新锁定）。";
            }
        }
        String pinSource = "本地密码（" + policy.pinLength() + " 位）";
        String text = "锁定状态：" + lockText
                + "\n网络：" + NetworkMonitor.statusLabel(this)
                + "\n密码：" + pinSource
                + "\n人脸：" + (policy.faceEnrolled
                ? (policy.faceEnabled ? "已启用 · 本地模板 " + LocalFaceStore.templateCount(this) + " 个" : "已录入，未启用")
                : "未录入")
                + "\n策略：本地策略"
                + "\n远程：" + (Store.isRemoteBound(this) ? "已绑定微信小程序" : "未绑定")
                + "\n优先级：" + displayPriority(policy)
                + "\n允许时段：" + (policy.windows.isEmpty() ? "未配置（始终需要密码）"
                : "本地配置 " + policy.windows.size() + " 组");
        TextView body = Ui.text(this, text, 15, Ui.MUTED, false);
        card.addView(body);

        Button lock = Ui.button(this, "立即锁定并预览", true);
        initialFocus = lock;
        lock.setOnClickListener(v -> armAndPreview());
        card.addView(Ui.buttonRow(this, lock));
        card.addView(Ui.hint(this,
                "密码、人脸和时段保存在本机。远程授权默认关闭，绑定微信小程序后才启用；"
                        + "断网不影响本地锁屏。"));
    }

    private String displayPriority(PolicyManager.EffectivePolicy policy) {
        StringBuilder sb = new StringBuilder();
        for (String id : policy.strategyOrder) {
            if ("face".equals(id) && !policy.faceReady()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" › ");
            }
            sb.append(PolicyManager.describeStrategy(id));
        }
        if (sb.length() == 0) {
            sb.append("允许时段 › 数字密码");
        }
        return sb.toString();
    }

    private void addRevivalCard(LinearLayout parent) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "快速复活（通知监听）"));

        boolean listener = GuardRepair.isNotificationListenerEnabled(this);
        boolean secure = GuardRepair.hasWriteSecureSettings(this);
        boolean a11y = GuardRepair.isAccessibilityEnabled(this);
        boolean connected = App.isAccessibilityServiceAlive();
        String lastRevival = formatTimestamp(Store.getLastRevivalAt(this));
        String lastReason = Store.getLastRevivalReason(this);
        String repair = formatTimestamp(Store.getLastAccessibilityRepairAt(this));
        String detail = "通知监听（复活触发器）：" + (listener ? "已授权" : "未授权")
                + "\n无障碍自动恢复权限：" + (secure ? "已授予" : "未授予（需要 ADB）")
                + "\n当前无障碍服务：" + (a11y ? (connected ? "已启用且在线" : "已启用，尚未绑定")
                : "未启用")
                + "\n上次复活：" + lastRevival
                + (lastReason.isEmpty() ? "" : "（" + lastReason + "）")
                + "\n上次息屏：" + formatTimestamp(Store.getLastScreenOffAt(this))
                + "\n上次无障碍修复：" + repair;
        card.addView(Ui.label(this, detail));
        card.addView(Ui.hint(this,
                "HyperOS 3 待机时会强制停止第三方应用并移除无障碍授权。通知监听授权通常会被系统重新绑定，"
                        + "进程借此复活，再用 WRITE_SECURE_SETTINGS 自动恢复无障碍并重新上锁。"
                        + "通知内容不会被读取。"));

        Button listenerSettings = Ui.button(this, "打开通知使用权设置", true);
        Button refresh = Ui.button(this, "刷新状态", false);
        listenerSettings.setOnClickListener(v -> openSystemScreen(
                new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        refresh.setOnClickListener(v -> showSettingsUi());
        card.addView(Ui.buttonRow(this, listenerSettings, refresh));

        card.addView(Ui.hint(this,
                "ADB 授权（只需执行一次，安装脚本会自动执行）：\n"
                        + "adb shell pm grant com.muyang.tvguard android.permission.WRITE_SECURE_SETTINGS\n"
                        + "adb shell appops set com.muyang.tvguard ACCESS_RESTRICTED_SETTINGS allow\n"
                        + "adb shell cmd notification allow_listener "
                        + "com.muyang.tvguard/com.muyang.tvguard.revival.RevivalListener\n\n"
                        + "如果整页权限丢失，可重新执行本项目的 install.sh 修复。"));
    }

    private String appVersion() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return version == null || version.isEmpty() ? "未知" : version;
        } catch (Exception e) {
            return "未知";
        }
    }

    private String formatTimestamp(long timestamp) {
        if (timestamp <= 0) {
            return "暂无";
        }
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date(timestamp));
    }

    private void addSecurityCard(LinearLayout parent, PolicyManager.EffectivePolicy policy) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "密码与安全"));
        String detail = "当前生效：本地密码（" + policy.pinLength() + " 位）"
                + "\n本地密码：" + (Store.hasLocalPin(this) ? "已设置，PBKDF2 加盐哈希" : "未设置")
                + "\n连续 3 次输错后会触发递增延迟，最长 10 分钟。";
        card.addView(Ui.label(this, detail));

        Button change = Ui.button(this, "修改本地密码", false);
        Button reset = Ui.button(this, "清除输错锁定", false);
        change.setOnClickListener(v -> showChangePinOverlay());
        reset.setOnClickListener(v -> {
            AuthManager.resetThrottle(this);
            Toast.makeText(this, "输错计数已清除", Toast.LENGTH_SHORT).show();
            showSettingsUi();
        });
        card.addView(Ui.buttonRow(this, change, reset));
        card.addView(Ui.hint(this,
                "如果忘记密码，可通过 ADB 清除应用数据：adb shell pm clear com.muyang.tvguard。此操作会重置全部配置。"));
    }

    private void addScheduleCard(LinearLayout parent, PolicyManager.EffectivePolicy policy) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "允许时段"));
        card.addView(Ui.label(this,
                "允许时段内，锁屏会自动退出，直接进入电视；不在时段内则必须输入密码。"
                        + "支持跨午夜（如 22:00–02:00）。"));
        if (Store.isRemoteBound(this)) {
            card.addView(Ui.hint(this,
                    "电视和微信小程序都可以修改允许时段；最后保存的一方生效。"));
        }

        List<TimeWindow> windows = new ArrayList<>(policy.windows);
        if (windows.isEmpty()) {
            TextView empty = Ui.text(this, "尚未配置。当前每次启动 / 唤醒都需要密码。", 15, Ui.FAINT, false);
            empty.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
            card.addView(empty);
        } else {
            for (int i = 0; i < windows.size(); i++) {
                final int index = i;
                TimeWindow window = windows.get(i);
                LinearLayout row = Ui.horizontal(this);
                row.setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
                TextView desc = Ui.text(this, "• " + window.describe(), 16, Ui.TEXT, false);
                LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                row.addView(desc, descLp);
                Button edit = Ui.smallButton(this, "编辑");
                Button delete = Ui.smallButton(this, "删除");
                edit.setOnClickListener(v -> showScheduleDialog(index, windows.get(index)));
                delete.setOnClickListener(v -> {
                    List<TimeWindow> updated = new ArrayList<>(Store.getLocalWindows(this));
                    if (index >= 0 && index < updated.size()) {
                        updated.remove(index);
                        Store.setLocalWindows(this, updated);
                        DeadlineManager.onLocalScheduleChanged(this);
                        syncScheduleToCloud();
                        Toast.makeText(this, "允许时段已删除", Toast.LENGTH_SHORT).show();
                        showSettingsUi();
                    }
                });
                row.addView(edit);
                row.addView(delete);
                card.addView(row);
            }
        }

        Button add = Ui.button(this, "添加允许时段", true);
        add.setOnClickListener(v -> showScheduleDialog(-1, null));
        card.addView(Ui.buttonRow(this, add));

        Button relock = Ui.button(this, "允许时段结束后上锁："
                + onOff(Store.isRelockAfterWindow(this)), !Store.isRelockAfterWindow(this));
        relock.setOnClickListener(v -> {
            boolean next = !Store.isRelockAfterWindow(this);
            Store.setRelockAfterWindow(this, next);
            if (!Store.isLocked(this)) {
                long at = 0L;
                if (next) {
                    at = DeadlineManager.computeLockAt(this, Store.getLastUnlockMethod(this));
                } else {
                    com.muyang.tvguard.remote.RemoteGrant grant =
                            com.muyang.tvguard.remote.RemoteGrantManager.current(this);
                    if (grant != null && grant.endAt > System.currentTimeMillis()) {
                        at = grant.endAt;
                    }
                }
                Store.setLockAt(this, at);
                if (at > 0L) {
                    WindowEndReceiver.scheduleAt(this, at);
                } else {
                    WindowEndReceiver.cancel(this);
                }
            }
            Toast.makeText(this, next
                    ? "已开启：下一次允许时段结束会自动上锁"
                    : "已关闭：手动解锁不再受允许时段结束限制", Toast.LENGTH_SHORT).show();
            showSettingsUi();
        });
        card.addView(Ui.buttonRow(this, relock));
        card.addView(Ui.hint(this,
                "开启后，自动或手动解锁都会在下一个允许时段结束时重新上锁；"
                        + "远程授权另有到期时间。关闭后，手动解锁不受时段结束限制。"));
    }

    private void showScheduleDialog(int index, TimeWindow existing) {
        TimeWindow base = existing;
        if (base == null) {
            base = new TimeWindow(0x7f, 18 * 60, 21 * 60);
        }
        final boolean[] days = new boolean[7];
        for (int i = 0; i < 7; i++) {
            days[i] = (base.daysMask & (1 << i)) != 0;
        }
        final int[] startMinute = {base.startMinute};
        final int[] endMinute = {base.endMinute};

        LinearLayout content = Ui.vertical(this);
        content.setPadding(Ui.dp(this, 24), Ui.dp(this, 8), Ui.dp(this, 24), Ui.dp(this, 4));
        content.addView(Ui.label(this, "允许的星期（可多选）"));

        LinearLayout dayRow = Ui.horizontal(this);
        Button[] dayButtons = new Button[7];
        String[] dayNames = {"一", "二", "三", "四", "五", "六", "日"};
        for (int i = 0; i < 7; i++) {
            final int day = i;
            Button button = Ui.smallButton(this, dayNames[i]);
            button.setTextSize(15);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1f);
            lp.rightMargin = Ui.dp(this, 4);
            button.setLayoutParams(lp);
            dayButtons[i] = button;
            dayRow.addView(button);
        }
        updateDayButtons(dayButtons, days);
        content.addView(dayRow);
        for (int i = 0; i < dayButtons.length; i++) {
            final int dayIndex = i;
            dayButtons[i].setOnClickListener(v -> {
                days[dayIndex] = !days[dayIndex];
                updateDayButtons(dayButtons, days);
            });
        }

        content.addView(Ui.spacer(this, 8));
        content.addView(Ui.label(this, "开始与结束时间（结束早于开始表示跨夜）"));
        LinearLayout timeRow = Ui.horizontal(this);
        Button startButton = Ui.button(this, "", false);
        Button endButton = Ui.button(this, "", false);
        startButton.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(this, 50), 1f));
        endButton.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(this, 50), 1f));
        ((LinearLayout.LayoutParams) endButton.getLayoutParams()).leftMargin = Ui.dp(this, 10);
        timeRow.addView(startButton);
        timeRow.addView(endButton);
        content.addView(timeRow);

        final Runnable refreshTimeLabels = () -> {
            startButton.setText("开始  " + formatMinute(startMinute[0]));
            endButton.setText("结束  " + formatMinute(endMinute[0]));
        };
        refreshTimeLabels.run();
        startButton.setOnClickListener(v -> new TimePickerDialog(this, R.style.AppDialogTheme,
                (view, hour, minute) -> {
                    startMinute[0] = hour * 60 + minute;
                    refreshTimeLabels.run();
                }, startMinute[0] / 60, startMinute[0] % 60, true).show());
        endButton.setOnClickListener(v -> new TimePickerDialog(this, R.style.AppDialogTheme,
                (view, hour, minute) -> {
                    endMinute[0] = hour * 60 + minute;
                    refreshTimeLabels.run();
                }, endMinute[0] / 60, endMinute[0] % 60, true).show());

        content.addView(Ui.hint(this,
                "建议样例：工作日 17:00–21:00；周末 09:00–21:00。最多保存 12 组。"));

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(index >= 0 ? "编辑允许时段" : "添加允许时段");
        builder.setView(content);
        builder.setNegativeButton("取消", null);
        builder.setPositiveButton("保存", null);
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                int mask = 0;
                for (int i = 0; i < 7; i++) {
                    if (days[i]) {
                        mask |= 1 << i;
                    }
                }
                if (mask == 0) {
                    Toast.makeText(this, "请至少选择一个星期", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (startMinute[0] == endMinute[0]) {
                    Toast.makeText(this, "开始时间不能等于结束时间", Toast.LENGTH_SHORT).show();
                    return;
                }
                List<TimeWindow> updated = new ArrayList<>(Store.getLocalWindows(this));
                TimeWindow window = new TimeWindow(mask, startMinute[0], endMinute[0]);
                if (index >= 0 && index < updated.size()) {
                    updated.set(index, window);
                } else {
                    if (updated.size() >= 12) {
                        Toast.makeText(this, "最多保存 12 组允许时段", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    updated.add(window);
                }
                Store.setLocalWindows(this, updated);
                DeadlineManager.onLocalScheduleChanged(this);
                syncScheduleToCloud();
                dialog.dismiss();
                showSettingsUi();
            });
            dayButtons[0].post(dayButtons[0]::requestFocus);
        });
        dialog.show();
    }

    private void updateDayButtons(Button[] buttons, boolean[] days) {
        for (int i = 0; i < buttons.length; i++) {
            boolean selected = days[i];
            android.graphics.drawable.StateListDrawable states =
                    new android.graphics.drawable.StateListDrawable();
            if (selected) {
                states.addState(new int[]{android.R.attr.state_focused},
                        Ui.rounded(0xffffdc9e, 0xffffffff, 10, this));
                states.addState(new int[]{},
                        Ui.rounded(0xffe9b96b, 0xffffd993, 10, this));
                buttons[i].setTextColor(0xff172231);
            } else {
                states.addState(new int[]{android.R.attr.state_focused},
                        Ui.rounded(0xff234563, 0xffe9b96b, 10, this));
                states.addState(new int[]{},
                        Ui.rounded(0xff14283b, 0xff2a4056, 10, this));
                buttons[i].setTextColor(Ui.TEXT);
            }
            buttons[i].setBackground(states);
        }
    }

    private String formatMinute(int minute) {
        return String.format(Locale.US, "%02d:%02d", minute / 60, minute % 60);
    }

    private void addFaceCard(LinearLayout parent, PolicyManager.EffectivePolicy policy) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "本地人脸解锁"));

        boolean enrolled = LocalFaceStore.hasProfile(this);
        boolean enabled = Store.isFaceEnabled(this);
        String camera = cameraSummary();
        String detail = "状态：" + (enrolled
                ? (enabled ? "已启用" : "已录入，未启用")
                : "未录入")
                + "\n模板：" + LocalFaceStore.displayStatus(this)
                + "\n模型：MobileFaceNet 128-D · LiteRT 本机推理"
                + "\n摄像头：" + camera
                + "\n预览镜像：" + onOff(Store.isFacePreviewMirror(this))
                + "（仅影响预览显示，不改变识别帧）"
                + "\n安全：模板用安卓 Keystore 加密保存在本机，照片不保存，特征不上传；"
                + "人脸解锁是便利功能，可能存在照片/视频欺骗风险，请保留密码解锁。";
        card.addView(Ui.label(this, detail));

        Button toggle = Ui.button(this,
                enabled ? "关闭人脸解锁" : "开启人脸解锁", !enabled);
        Button enroll = Ui.button(this, enrolled ? "重新录入人脸" : "录入人脸", false);
        toggle.setOnClickListener(v -> {
            if (enabled) {
                Store.setFaceEnabled(this, false);
                Store.setFaceAuto(this, false);
                showSettingsUi();
                return;
            }
            if (!LocalFaceStore.hasProfile(this)) {
                launchFaceEnrollment();
                return;
            }
            Store.setFaceEnabled(this, true);
            showSettingsUi();
        });
        enroll.setOnClickListener(v -> launchFaceEnrollment());
        card.addView(Ui.buttonRow(this, toggle, enroll));

        Button auto = Ui.button(this, "自动人脸识别："
                + onOff(Store.isFaceAuto(this)), !Store.isFaceAuto(this));
        Button test = Ui.button(this, "测试本地识别", false);
        test.setEnabled(enrolled);
        auto.setOnClickListener(v -> {
            if (!Store.isFaceEnabled(this) || !LocalFaceStore.hasProfile(this)) {
                Toast.makeText(this, "请先录入并开启人脸解锁", Toast.LENGTH_SHORT).show();
                return;
            }
            Store.setFaceAuto(this, !Store.isFaceAuto(this));
            showSettingsUi();
        });
        test.setOnClickListener(v -> {
            if (!LocalFaceStore.hasProfile(this)) {
                Toast.makeText(this, "请先录入人脸", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent intent = new Intent(this, FaceActivity.class);
            intent.putExtra(FaceActivity.EXTRA_MODE, FaceActivity.MODE_VERIFY);
            startActivityForResult(intent, REQ_FACE_TEST);
        });
        card.addView(Ui.buttonRow(this, auto, test));

        Button mirror = Ui.button(this, "预览镜像："
                + onOff(Store.isFacePreviewMirror(this)), false);
        mirror.setOnClickListener(v -> {
            Store.setFacePreviewMirror(this, !Store.isFacePreviewMirror(this));
            showSettingsUi();
        });
        card.addView(Ui.buttonRow(this, mirror));

        Button delete = Ui.button(this, "删除本地人脸数据", false);
        delete.setEnabled(enrolled);
        delete.setOnClickListener(v -> {
            AlertDialog.Builder builder = new AlertDialog.Builder(this);
            builder.setTitle("删除本地人脸数据");
            builder.setMessage("将永久删除本机加密保存的人脸模板，并关闭人脸解锁。此操作无法撤销。");
            builder.setNegativeButton("取消", null);
            builder.setPositiveButton("删除", (dialog, which) -> {
                LocalFaceStore.deleteProfile(this);
                Toast.makeText(this, "本地人脸数据已删除", Toast.LENGTH_SHORT).show();
                showSettingsUi();
            });
            builder.show();
        });
        card.addView(Ui.buttonRow(this, delete));
        card.addView(Ui.hint(this,
                "需要外接支持 UVC 的 USB 摄像头（或电视自带摄像头）。录入和识别全部在电视本地完成，"
                        + "本功能不会调用云端人脸接口，也不会上传照片或特征。"));
    }

    private String cameraSummary() {
        try {
            CameraManager manager = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (manager == null) {
                return "系统没有提供摄像头服务";
            }
            if (checkSelfPermission(android.Manifest.permission.CAMERA)
                    != PackageManager.PERMISSION_GRANTED) {
                return "未授予相机权限";
            }
            String[] ids = manager.getCameraIdList();
            if (ids.length == 0) {
                int legacy = 0;
                try {
                    legacy = android.hardware.Camera.getNumberOfCameras();
                } catch (Exception ignored) {
                }
                if (legacy > 0) {
                    return "Camera2 为 0，Camera1 检测到 " + legacy + " 个摄像头（录入时会自动尝试）";
                }
                return "未检测到摄像头，请连接 USB UVC 摄像头";
            }
            return "检测到 " + ids.length + " 个摄像头";
        } catch (Exception e) {
            return "摄像头不可用";
        }
    }

    private void launchFaceEnrollment() {
        Intent intent = new Intent(this, FaceActivity.class);
        intent.putExtra(FaceActivity.EXTRA_MODE, FaceActivity.MODE_ENROLL);
        startActivityForResult(intent, REQ_FACE_ENROLL);
    }

    private String faceResultMessage(Intent data, String fallback) {
        String message = data == null ? null : data.getStringExtra(FaceActivity.EXTRA_RESULT_MESSAGE);
        return message == null || message.trim().isEmpty() ? fallback : message;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FACE_ENROLL) {
            if (resultCode == RESULT_OK) {
                Store.setFaceEnabled(this, true);
                Toast.makeText(this, "人脸已录入并保存在本机", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, faceResultMessage(data, "未录入人脸"), Toast.LENGTH_LONG).show();
            }
            showSettingsUi();
        } else if (requestCode == REQ_FACE_TEST) {
            if (resultCode == RESULT_OK) {
                Toast.makeText(this, "本地人脸识别成功", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, faceResultMessage(data, "未识别到已录入的人脸"), Toast.LENGTH_LONG).show();
            }
            showSettingsUi();
        }
    }

    private Bitmap qrBitmap(String content) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(content,
                    BarcodeFormat.QR_CODE, 560, 560);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                int offset = y * width;
                for (int x = 0; x < width; x++) {
                    pixels[offset + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            return bitmap;
        } catch (Exception e) {
            Log.w(TAG, "Could not generate bind QR", e);
            return null;
        }
    }

    private void addRemoteCard(LinearLayout parent) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "远程授权（微信小程序）"));
        card.addView(Ui.label(this,
                "绑定后，家长可以在微信小程序里临时允许观看。远程授权默认关闭，不影响本地密码、人脸和允许时段。"));
        if (!RemoteConfig.isConfigured(this)) {
            card.addView(Ui.hint(this, "当前 APK 未配置远程服务地址，远程功能不可用。"));
            return;
        }
        if (Store.isRemoteBound(this)) {
            RemoteGrant grant = RemoteGrantManager.current(this);
            String grantText;
            if (grant == null) {
                grantText = "当前无家长临时授权";
            } else {
                long remain = grant.remainingMs(System.currentTimeMillis());
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
                grantText = (grant.active(System.currentTimeMillis()) ? "授权中，至 " : "上次授权至 ")
                        + fmt.format(new java.util.Date(grant.endAt))
                        + "，剩余 " + Math.max(0, remain / 60_000L) + " 分钟";
            }
            card.addView(Ui.text(this, "✓ 已绑定", 18, Ui.GREEN, true));
            card.addView(Ui.hint(this, "连接状态：" + RemoteGrantClient.statusLabel(this)
                    + "\n" + grantText));
            Button reconnect = Ui.button(this, "重新连接远程服务", false);
            reconnect.setOnClickListener(v -> {
                RemoteGrantClient.restart(this);
                Toast.makeText(this, "正在重新连接", Toast.LENGTH_SHORT).show();
                showSettingsUi();
            });
            card.addView(Ui.buttonRow(this, reconnect));
            remoteFocus = reconnect;
            card.addView(Ui.hint(this,
                    "远程断线不会影响本地锁屏；家长授权到期后电视会自动重新上锁。"));
            return;
        }

        String code = Store.getRemoteBindCode(this);
        long expires = Store.getRemoteBindExpires(this);
        if (code != null && !code.isEmpty() && expires > System.currentTimeMillis()) {
            Bitmap qr = qrBitmap("TVGUARD-BIND:" + code);
            if (qr != null) {
                ImageView qrView = new ImageView(this);
                qrView.setImageBitmap(qr);
                qrView.setBackgroundColor(Color.WHITE);
                qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                qrView.setFocusable(true);
                int pad = Ui.dp(this, 10);
                qrView.setPadding(pad, pad, pad, pad);
                LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 280), Ui.dp(this, 280));
                qrLp.gravity = Gravity.CENTER_HORIZONTAL;
                qrLp.topMargin = Ui.dp(this, 12);
                card.addView(qrView, qrLp);
                remoteFocus = qrView;
                card.addView(Ui.hint(this,
                        "打开微信小程序「护苗屏锁」→ 扫码绑定，扫描上面的二维码。"
                                + "也可以手动输入下方绑定码。"));
            }
            TextView codeView = Ui.text(this, code, 34, Ui.GOLD, true);
            codeView.setGravity(Gravity.CENTER);
            codeView.setLetterSpacing(0.18f);
            codeView.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 10));
            card.addView(codeView);
            card.addView(Ui.label(this,
                    "在微信小程序「护苗屏锁」中输入这个绑定码。绑定码 10 分钟内有效，只能使用一次。"));
            startRemotePolling();
        } else {
            card.addView(Ui.hint(this, "尚未生成绑定码。点击下面的按钮，电视会向云托管申请一次性绑定码。"));
        }
        Button bind = Ui.button(this, code != null && !code.isEmpty()
                && expires > System.currentTimeMillis() ? "重新生成绑定码" : "生成绑定码", true);
        bind.setOnClickListener(v -> {
            bind.setEnabled(false);
            bind.setText("正在申请…");
            executor.execute(() -> {
                try {
                    RemoteBindingClient.Registration registration = RemoteBindingClient.register(this);
                    handler.post(() -> {
                        Toast.makeText(this, "绑定码已生成", Toast.LENGTH_SHORT).show();
                        showSettingsUi();
                        startRemotePolling();
                    });
                } catch (Exception e) {
                    Log.w(TAG, "Remote bind request failed", e);
                    handler.post(() -> {
                        bind.setEnabled(true);
                        bind.setText("生成绑定码");
                        Toast.makeText(this, e.getMessage() == null ? "申请绑定码失败" : e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    });
                }
            });
        });
        card.addView(Ui.buttonRow(this, bind));
        if (remoteFocus == null) {
            remoteFocus = bind;
        }
        card.addView(Ui.hint(this,
                "电视端只保存设备令牌和每设备签名密钥，不保存家长微信身份；绑定后不需要手动输入设备 ID 或 Token。"));
    }

    private void startRemotePolling() {
        if (remotePolling || Store.isRemoteBound(this) || isFinishing()) {
            return;
        }
        if (Store.getRemoteBindExpires(this) <= System.currentTimeMillis()) {
            return;
        }
        remotePolling = true;
        handler.removeCallbacks(remotePollRunnable);
        handler.postDelayed(remotePollRunnable, 1500L);
    }

    private void syncScheduleToCloud() {
        if (!Store.isRemoteBound(this)) {
            return;
        }
        executor.execute(() -> {
            try {
                RemoteBindingClient.uploadLocalWindows(this);
            } catch (Exception e) {
                Log.w(TAG, "Could not sync local windows", e);
            }
        });
    }

    private void addGuardCard(LinearLayout parent) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "看护与系统权限"));

        Button boot = Ui.button(this, "开机自动锁定：" + onOff(Store.isLockOnBoot(this)),
                !Store.isLockOnBoot(this));
        boot.setOnClickListener(v -> {
            Store.setLockOnBoot(this, !Store.isLockOnBoot(this));
            showSettingsUi();
        });
        Button wake = Ui.button(this, "唤醒后重新锁定：" + onOff(Store.isRelockOnScreenOff(this)),
                !Store.isRelockOnScreenOff(this));
        wake.setOnClickListener(v -> {
            boolean next = !Store.isRelockOnScreenOff(this);
            Store.setRelockOnScreenOff(this, next);
            if (next && !Store.isLocked(this)) {
                GuardService.start(this, GuardService.ACTION_IDLE);
            }
            Toast.makeText(this, next ? "已开启：息屏/待机唤醒后自动上锁" : "已关闭唤醒锁定",
                    Toast.LENGTH_LONG).show();
            showSettingsUi();
        });
        card.addView(Ui.buttonRow(this, boot, wake));
        card.addView(Ui.hint(this,
                "小米电视的“关机”可能是深度关机、快速待机或息屏。深度关机会走开机广播；"
                        + "快速待机/息屏由屏幕唤醒广播与前台看护服务接管。建议两项都开启。"));

        addPermissionRow(card, "悬浮窗权限",
                Settings.canDrawOverlays(this) ? "已授予，后台拉起锁屏更可靠" : "未授予，建议通过 ADB 或系统设置授予",
                Settings.canDrawOverlays(this), "授予悬浮窗权限",
                () -> openOverlaySettings());

        boolean accessibility = isAccessibilityEnabled();
        addPermissionRow(card, "防逃逸看护（无障碍）",
                accessibility ? "已开启，其他应用抢到前台时自动拉回锁屏" : "未开启，按 Home 可能短暂离开锁屏",
                accessibility, accessibility ? "查看无障碍设置" : "开启防逃逸看护",
                this::openAccessibilitySettings);

        boolean battery = isIgnoringBattery();
        addPermissionRow(card, "电池优化白名单",
                battery ? "已忽略电池优化"
                        : "未加入白名单，待机后可能限制后台\n没有系统页面时，请用 ADB 加入白名单",
                battery, "加入电池白名单", this::requestIgnoreBattery);

        boolean notifications = notificationsEnabled();
        addPermissionRow(card, "通知权限",
                notifications ? "已允许，前台守护状态可见" : "未允许，不影响锁屏但看不到守护通知",
                notifications, "允许通知", this::requestNotificationPermission);

        Button appSettings = Ui.button(this, "打开应用系统设置（自启动/权限）", false);
        appSettings.setOnClickListener(v -> openAppDetails());
        card.addView(Ui.buttonRow(this, appSettings));
        card.addView(Ui.hint(this,
                "ADB 快捷授权（电视连接电脑后执行）：\n"
                        + "adb shell appops set com.muyang.tvguard SYSTEM_ALERT_WINDOW allow\n"
                        + "adb shell settings put secure enabled_accessibility_services "
                        + "com.muyang.tvguard/com.muyang.tvguard.LockAccessibilityService\n"
                        + "adb shell settings put secure accessibility_enabled 1\n"
                        + "adb shell dumpsys deviceidle whitelist +com.muyang.tvguard"));
    }

    private void addPermissionRow(LinearLayout card, String title, String detail, boolean granted,
                                  String buttonText, Runnable action) {
        LinearLayout row = Ui.horizontal(this);
        row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        LinearLayout textCol = Ui.vertical(this);
        TextView name = Ui.text(this, (granted ? "✓ " : "○ ") + title, 16,
                granted ? Ui.GREEN : Ui.TEXT, true);
        textCol.addView(name);
        TextView desc = Ui.text(this, detail, 13, Ui.FAINT, false);
        textCol.addView(desc);
        row.addView(textCol, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button actionButton = Ui.smallButton(this, buttonText);
        actionButton.setOnClickListener(v -> action.run());
        row.addView(actionButton);
        card.addView(row);
    }

    private void addAboutCard(LinearLayout parent, PolicyManager.EffectivePolicy policy) {
        LinearLayout card = Ui.card(this);
        parent.addView(card);
        card.addView(Ui.sectionTitle(this, "关于"));
        String version = appVersion();
        String strategies = policy.strategyOrder.toString();
        card.addView(Ui.label(this,
                "护苗屏锁 " + version + " · 策略 schema 1 · 密码 + 允许时段\n"
                        + "设备：" + Store.buildInfo() + "\n"
                        + "已识别策略顺序：" + strategies + "（face 为预留槽位，当前跳过）\n"
                        + "本地数据仅保存在电视上；云端同步使用 HTTPS 与可选 HMAC 校验。"));
        Button lock = Ui.button(this, "立即锁定测试", true);
        lock.setOnClickListener(v -> armAndPreview());
        card.addView(Ui.buttonRow(this, lock));
    }

    // ------------------------------------------------------------- permissions

    private void openOverlaySettings() {
        Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        openSystemScreen(intent);
    }

    private void openAccessibilitySettings() {
        openSystemScreen(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    private void requestIgnoreBattery() {
        Toast.makeText(this, "正在打开电池优化设置；如页面不可用，请用 ADB 加入白名单",
                Toast.LENGTH_LONG).show();
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            openSystemScreen(intent);
        } catch (Exception e) {
            try {
                openSystemScreen(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                openSystemScreen(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFICATIONS);
        } else {
            openAppDetails();
        }
    }

    private void openAppDetails() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        openSystemScreen(intent);
    }

    private void openSystemScreen(Intent intent) {
        hideKeyboard();
        App.pauseEnforcement(90_000);
        rebuildOnResume = true;
        try {
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
                Toast.makeText(this, "系统没有提供该设置页面，已打开应用详情",
                        Toast.LENGTH_LONG).show();
            } catch (Exception ignored) {
                Toast.makeText(this, "系统没有提供该设置页面", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Toast.makeText(this, granted ? "通知权限已授予" : "通知权限未授予", Toast.LENGTH_SHORT).show();
            showSettingsUi();
        }
    }

    private boolean isAccessibilityEnabled() {
        String expected = getPackageName() + "/" + LockAccessibilityService.class.getName();
        String expectedShort = getPackageName() + "/.LockAccessibilityService";
        String value = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return value != null && (value.contains(expected) || value.contains(expectedShort));
    }

    private boolean isIgnoringBattery() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private boolean notificationsEnabled() {
        if (Build.VERSION.SDK_INT >= 24) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            return nm == null || nm.areNotificationsEnabled();
        }
        return true;
    }

    private String onOff(boolean value) {
        return value ? "已开启" : "已关闭";
    }

    // ---------------------------------------------------------------- helpers

    private void armAndPreview() {
        hideKeyboard();
        Store.setLockAt(this, 0L);
        WindowEndReceiver.cancel(this);
        Store.markLocked(this, "设置中手动锁定");
        WatchdogReceiver.schedule(this, 10 * 60_000L);
        GuardService.start(this, GuardService.ACTION_ARM);
        finish();
    }

    private String formatDeadline(long at) {
        java.util.Calendar target = java.util.Calendar.getInstance();
        target.setTimeInMillis(at);
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar tomorrow = (java.util.Calendar) now.clone();
        tomorrow.add(java.util.Calendar.DAY_OF_MONTH, 1);
        String clock = String.format(java.util.Locale.US, "%02d:%02d",
                target.get(java.util.Calendar.HOUR_OF_DAY),
                target.get(java.util.Calendar.MINUTE));
        if (sameDay(target, now)) {
            return "今天 " + clock;
        }
        if (sameDay(target, tomorrow)) {
            return "明天 " + clock;
        }
        return String.format(java.util.Locale.US, "%02d-%02d %s",
                target.get(java.util.Calendar.MONTH) + 1,
                target.get(java.util.Calendar.DAY_OF_MONTH), clock);
    }

    private static boolean sameDay(java.util.Calendar a, java.util.Calendar b) {
        return a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR)
                && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR);
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            View focus = getCurrentFocus();
            if (imm != null && focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    private void setupWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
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

    @Override
    public void onBackPressed() {
        if (pinPad != null) {
            pinPad.handleKeyDown(KeyEvent.KEYCODE_BACK);
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (pinPad != null) {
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
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN
                || event.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP)) {
            View focused = getCurrentFocus();
            int index = settingsFocusChain.indexOf(focused);
            if (index >= 0) {
                int target = index + (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                if (target >= 0 && target < settingsFocusChain.size()) {
                    settingsFocusChain.get(target).requestFocus();
                    return true;
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
