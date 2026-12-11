package com.muyang.tvguard.installer;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

import dadb.AdbKeyPair;
import dadb.AdbShellResponse;
import dadb.Dadb;
import dadb.InstallResult;

public final class MainActivity extends Activity {
    private static final String TAG = "TVGuardPhone";
    private static final String TARGET_PACKAGE = "com.muyang.tvguard";
    private static final String API_URL =
            "https://gitee.com/api/v5/repos/david0506/tvguard/releases?per_page=100";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 TVGuardPhoneInstaller/1.0";
    private static final int BG = 0xff07111f;
    private static final int CARD = 0xff102337;
    private static final int BORDER = 0xff2a4056;
    private static final int GOLD = 0xffe9b96b;
    private static final int TEXT = 0xffe6eef7;
    private static final int MUTED = 0xff8ea3b8;
    private static final int GREEN = 0xff70d7a1;
    private static final int RED = 0xffff9b8b;

    private final Handler main = new Handler(Looper.getMainLooper());
    private EditText ipInput;
    private EditText portInput;
    private Button installButton;
    private TextView statusView;
    private TextView logView;
    private ProgressBar progressBar;
    private ScrollView logScroll;
    private volatile boolean running;
    private volatile Dadb adb;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        window.setStatusBarColor(BG);
        window.setNavigationBarColor(BG);
        buildUi();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(22), dp(18), dp(22), dp(18));

        TextView title = text("TVGuard 安装助手", 28, TEXT, true);
        root.addView(title);
        TextView subtitle = text("通过 Wi-Fi ADB 给电视安装护苗屏锁", 14, MUTED, false);
        subtitle.setPadding(0, dp(4), 0, dp(20));
        root.addView(subtitle);

        LinearLayout card = card();
        root.addView(card, cardParams());
        card.addView(text("连接电视", 18, TEXT, true));
        card.addView(text("手机和电视要在同一 Wi-Fi；电视需开启 ADB 网络调试（5555）。",
                13, MUTED, false), topParams(dp(8)));

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        ipInput = edit("192.168.1.100", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(0,
                dp(50), 1f);
        inputRow.addView(ipInput, ipLp);
        portInput = edit("5555", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams portLp = new LinearLayout.LayoutParams(dp(92), dp(50));
        portLp.leftMargin = dp(10);
        inputRow.addView(portInput, portLp);
        card.addView(inputRow, topParams(dp(16)));

        installButton = new Button(this);
        installButton.setText("连接并安装");
        installButton.setAllCaps(false);
        installButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        installButton.setTextColor(BG);
        installButton.setTypeface(Typeface.DEFAULT_BOLD);
        installButton.setGravity(Gravity.CENTER);
        installButton.setBackground(round(GOLD, GOLD, 14));
        installButton.setStateListAnimator(null);
        installButton.setOnClickListener(v -> startInstall());
        card.addView(installButton, topParams(dp(16), dp(52)));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(GOLD));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(BORDER));
        progressBar.setVisibility(View.GONE);
        card.addView(progressBar, topParams(dp(16), dp(10)));

        statusView = text("准备就绪", 14, GOLD, false);
        statusView.setPadding(0, dp(12), 0, 0);
        card.addView(statusView);

        LinearLayout logCard = card();
        LinearLayout.LayoutParams logCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        logCardLp.bottomMargin = dp(12);
        root.addView(logCard, logCardLp);
        logCard.addView(text("安装日志", 16, TEXT, true));
        logScroll = new ScrollView(this);
        logScroll.setBackground(round(0xff0a1b2a, BORDER, 12));
        logView = text("选择电视 IP 和端口后点击「连接并安装」。\n首次连接时，请看电视遥控器弹窗并选择允许调试。",
                12, MUTED, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(dp(14), dp(12), dp(14), dp(12));
        logView.setTextIsSelectable(false);
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        logLp.topMargin = dp(10);
        logCard.addView(logScroll, logLp);

        TextView footer = text("APK 从 Gitee 在线下载；安装助手不会上传电视数据。",
                12, MUTED, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(18), 0, 0);
        root.addView(footer);

        setContentView(root);
    }

    private void startInstall() {
        if (running) return;
        String host = ipInput.getText().toString().trim();
        String portText = portInput.getText().toString().trim();
        if (host.isEmpty() || !host.matches("[A-Za-z0-9.:-]+")) {
            toast("请输入正确的电视 IP");
            return;
        }
        if (portText.isEmpty()) portText = "5555";
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (Exception e) {
            toast("端口不正确");
            return;
        }
        if (port < 1 || port > 65535) {
            toast("端口不正确");
            return;
        }
        running = true;
        installButton.setEnabled(false);
        installButton.setText("正在安装…");
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        logView.setText("");
        appendLog("TVGuard 手机安装助手");
        appendLog("目标电视：" + host + ":" + port);
        Thread worker = new Thread(() -> runInstall(host, port), "tvguard-install");
        worker.start();
    }

    private void runInstall(String host, int port) {
        try {
            status("准备 ADB 密钥…");
            AdbKeyPair key = ensureKey();
            status("连接电视…");
            appendLog("正在连接电视，首次使用需要在电视上允许调试。");
            Dadb local = connectWithRetry(host, port, key);
            adb = local;
            appendLog("电视已连接。");
            File apk = downloadLatestApk();
            status("安装 APK…");
            appendLog("正在安装 " + apk.getName());
            InstallResult result = local.install(apk, "-r", "-g");
            if (result instanceof InstallResult.Failure) {
                throw new IOException("APK 安装失败："
                        + ((InstallResult.Failure) result).getReason());
            }
            appendLog("APK 安装成功。");
            status("授予权限…");
            grantPermissions(local);
            local.shell("am start -n " + TARGET_PACKAGE + "/.MainActivity");
            appendLog("已启动护苗屏锁。");
            status("安装完成");
            progress(100);
        } catch (Throwable e) {
            status("失败");
            appendLog("✗ " + friendlyError(e));
        } finally {
            closeAdb();
            running = false;
            main.post(() -> {
                installButton.setEnabled(true);
                installButton.setText("连接并安装");
                if (!"安装完成".equals(statusView.getText().toString())) {
                    progressBar.setVisibility(View.GONE);
                }
            });
        }
    }

    private AdbKeyPair ensureKey() throws Exception {
        File dir = new File(getFilesDir(), "adb");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建 ADB 密钥目录");
        }
        File privateKey = new File(dir, "adbkey");
        File publicKey = new File(dir, "adbkey.pub");
        if (!privateKey.exists() || !publicKey.exists()) {
            AdbKeyPair.generate(privateKey, publicKey);
        }
        return AdbKeyPair.read(privateKey, publicKey);
    }

    private Dadb connectWithRetry(String host, int port, AdbKeyPair key) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) {
                status("等待电视允许调试…");
                appendLog("请看电视屏幕，用遥控器允许调试；3 秒后重试。");
                sleep(3000);
            }
            try {
                return Dadb.create(host, port, key, 15000, 60000, false);
            } catch (Exception e) {
                last = e;
                appendLog("连接尝试失败：" + shortError(e));
            }
        }
        throw last == null ? new IOException("连接电视失败") : last;
    }

    private File downloadLatestApk() throws Exception {
        status("检查 Gitee 最新版…");
        appendLog("检查 Gitee 最新版本…");
        JSONArray releases = new JSONArray(httpText(API_URL));
        Release best = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject rel = releases.optJSONObject(i);
            if (rel == null || rel.optBoolean("prerelease")) continue;
            String tag = rel.optString("tag_name", "");
            if (tag.isEmpty()) continue;
            JSONArray assets = rel.optJSONArray("assets");
            if (assets == null) continue;
            String version = tag.startsWith("v") ? tag.substring(1) : tag;
            String apkUrl = null;
            String shaUrl = null;
            for (int j = 0; j < assets.length(); j++) {
                JSONObject asset = assets.optJSONObject(j);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                String url = asset.optString("browser_download_url", "");
                if (name.equals("TVGuard-" + version + ".apk")) {
                    apkUrl = url;
                } else if (apkUrl == null && name.startsWith("TVGuard-")
                        && name.endsWith(".apk") && !name.contains("Installer")) {
                    apkUrl = url;
                }
                if (name.equals("TVGuard-" + version + ".sha256")) {
                    shaUrl = url;
                } else if (shaUrl == null && name.endsWith(".sha256")) {
                    shaUrl = url;
                }
            }
            if (apkUrl == null || shaUrl == null) continue;
            if (best == null || compareVersion(version, best.version) > 0) {
                best = new Release(version, apkUrl, shaUrl);
            }
        }
        if (best == null) throw new IOException("Gitee 上没有找到 APK");
        appendLog("最新版本：" + best.version);
        status("获取校验信息…");
        String expected = httpText(best.shaUrl)
                .replace("\uFEFF", "")
                .trim()
                .split("\\s+")[0]
                .toLowerCase(Locale.US);
        File cache = new File(getCacheDir(), "TVGuard-" + best.version + ".apk");
        if (cache.exists() && expected.equals(sha256(cache))) {
            appendLog("使用已缓存的 APK。");
            return cache;
        }
        if (cache.exists()) cache.delete();
        download(best.apkUrl, cache, best.version);
        status("校验 APK…");
        String actual = sha256(cache);
        if (!expected.equals(actual)) {
            appendLog("SHA 期望：" + expected);
            appendLog("SHA 实际：" + actual);
            appendLog("APK 大小：" + cache.length() + " 字节");
            cache.delete();
            throw new IOException("APK SHA-256 校验失败");
        }
        appendLog("SHA-256 校验通过。");
        return cache;
    }

    private void download(String urlString, File target, String version) throws Exception {
        status("下载最新 APK 0%");
        appendLog("正在下载 " + version + "…");
        URL url = new URL(urlString);
        for (int redirect = 0; redirect < 8; redirect++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/octet-stream,*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Referer", "https://gitee.com/david0506/tvguard/releases");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("下载重定向缺少地址");
                }
                url = new URL(url, location);
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("下载失败：HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            int lastPercent = -1;
            int lastLogged = -1;
            long received = 0;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    received += read;
                    if (total > 0) {
                        int percent = (int) Math.min(100, received * 100 / total);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            progress(percent);
                            status("下载最新 APK " + percent + "%");
                        }
                        if (percent / 10 != lastLogged / 10) {
                            lastLogged = percent;
                            appendLog("下载进度：" + percent + "%");
                        }
                    }
                }
            } finally {
                conn.disconnect();
            }
            if (received <= 0) throw new IOException("下载为空");
            return;
        }
        throw new IOException("下载重定向次数过多");
    }

    private void grantPermissions(Dadb local) {
        appendLog("正在授予常用权限…");
        shell(local, "pm grant " + TARGET_PACKAGE + " android.permission.CAMERA");
        shell(local, "pm grant " + TARGET_PACKAGE + " android.permission.POST_NOTIFICATIONS");
        shell(local, "pm grant " + TARGET_PACKAGE + " android.permission.WRITE_SECURE_SETTINGS");
        shell(local, "appops set " + TARGET_PACKAGE + " SYSTEM_ALERT_WINDOW allow");
        shell(local, "appops set " + TARGET_PACKAGE + " ACCESS_RESTRICTED_SETTINGS allow");
        shell(local, "dumpsys deviceidle whitelist +" + TARGET_PACKAGE);
        shell(local, "cmd notification allow_listener " + TARGET_PACKAGE + "/"
                + TARGET_PACKAGE + ".revival.RevivalListener");
        String service = TARGET_PACKAGE + "/" + TARGET_PACKAGE + ".LockAccessibilityService";
        String existing = shellOutput(local,
                "settings get secure enabled_accessibility_services");
        if (existing == null || existing.equals("null")) existing = "";
        if (!existing.contains(service)) {
            String next = existing.isEmpty() ? service : existing + ":" + service;
            shell(local, "settings put secure enabled_accessibility_services '" + next + "'");
        }
        shell(local, "settings put secure accessibility_enabled 1");
        appendLog("权限授予完成（个别电视不支持的命令会忽略）。");
    }

    private void shell(Dadb local, String command) {
        try {
            AdbShellResponse response = local.shell(command);
            String output = response.getAllOutput();
            if (output != null && !output.trim().isEmpty()
                    && (output.toLowerCase(Locale.US).contains("error")
                    || output.toLowerCase(Locale.US).contains("exception")
                    || output.toLowerCase(Locale.US).contains("failure"))) {
                appendLog("ADB: " + output.trim());
            }
        } catch (Throwable e) {
            appendLog("ADB 命令失败：" + command.split(" ")[0] + "（" + shortError(e) + "）");
        }
    }

    private String shellOutput(Dadb local, String command) {
        try {
            return local.shell(command).getAllOutput().trim();
        } catch (Throwable e) {
            return "";
        }
    }

    private String httpText(String urlString) throws IOException {
        URL url = new URL(urlString);
        for (int redirect = 0; redirect < 8; redirect++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Referer", "https://gitee.com/david0506/tvguard/releases");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("请求重定向缺少地址");
                }
                url = new URL(url, location);
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                return out.toString(StandardCharsets.UTF_8.name());
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("请求重定向次数过多");
    }

    private String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        StringBuilder out = new StringBuilder();
        for (byte b : digest.digest()) out.append(String.format(Locale.US, "%02x", b));
        return out.toString();
    }

    private int compareVersion(String a, String b) {
        String[] left = a.split("\\.");
        String[] right = b.split("\\.");
        int count = Math.max(left.length, right.length);
        for (int i = 0; i < count; i++) {
            int x = i < left.length ? parseInt(left[i]) : 0;
            int y = i < right.length ? parseInt(right[i]) : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    private int parseInt(String value) {
        try {
            return Integer.parseInt(value.replaceAll("[^0-9].*$", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private String friendlyError(Throwable e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        String lower = message.toLowerCase(Locale.US);
        if (lower.contains("unauthorized") || lower.contains("auth")) {
            return "电视没有允许调试。请重新点击安装，并在电视弹窗选择允许。";
        }
        if (lower.contains("connect") || lower.contains("timeout")
                || lower.contains("refused") || lower.contains("route")) {
            return "连接电视失败。请确认 IP 正确、手机和电视在同一 Wi-Fi，且电视 ADB 网络调试已开启。";
        }
        return message;
    }

    private String shortError(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) return e.getClass().getSimpleName();
        return message.length() > 160 ? message.substring(0, 160) : message;
    }

    private void closeAdb() {
        Dadb local = adb;
        adb = null;
        if (local != null) {
            try {
                local.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void status(String value) {
        main.post(() -> statusView.setText(value));
    }

    private void progress(int value) {
        main.post(() -> progressBar.setProgress(Math.max(0, Math.min(100, value))));
    }

    private void appendLog(String value) {
        main.post(() -> {
            if (logView == null) return;
            if (logView.length() > 20_000) logView.setText(logView.getText().subSequence(
                    logView.length() - 15_000, logView.length()));
            logView.append("\n" + value);
            if (logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }

    private void toast(String value) {
        android.widget.Toast.makeText(this, value, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private TextView text(String value, int sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setLineSpacing(dp(3), 1f);
        view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return view;
    }

    private EditText edit(String hint, int inputType) {
        EditText edit = new EditText(this);
        edit.setHint(hint);
        edit.setHintTextColor(0xff64798e);
        edit.setTextColor(TEXT);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        edit.setSingleLine(true);
        edit.setInputType(inputType);
        edit.setPadding(dp(14), 0, dp(14), 0);
        edit.setBackground(round(0xff071522, BORDER, 12));
        return edit;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(round(CARD, BORDER, 18));
        return card;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(18);
        return lp;
    }

    private LinearLayout.LayoutParams topParams(int top) {
        return topParams(top, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams topParams(int top, int height) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height);
        lp.topMargin = top;
        return lp;
    }

    private GradientDrawable round(int fill, int stroke, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class Release {
        final String version;
        final String apkUrl;
        final String shaUrl;

        Release(String version, String apkUrl, String shaUrl) {
            this.version = version;
            this.apkUrl = apkUrl;
            this.shaUrl = shaUrl;
        }
    }
}
