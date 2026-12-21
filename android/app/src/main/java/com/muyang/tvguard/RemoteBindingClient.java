package com.muyang.tvguard;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import com.muyang.tvguard.remote.RemoteGrantManager;
import com.muyang.tvguard.remote.RemotePauseManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Registers the TV and polls the cloud binding state. Never exposes a token/ID input. */
public final class RemoteBindingClient {
    private static final String TAG = "TVGuardRemoteBind";
    public static final class Registration {
        public final String bindCode;
        public final long expiresAt;
        public final String wsUrl;

        Registration(String bindCode, long expiresAt, String wsUrl) {
            this.bindCode = bindCode;
            this.expiresAt = expiresAt;
            this.wsUrl = wsUrl;
        }
    }

    public static final class Status {
        public final boolean bound;
        public final String name;

        Status(boolean bound, String name) {
            this.bound = bound;
            this.name = name;
        }
    }

    private RemoteBindingClient() {
    }

    /** Blocking; call from a worker thread. */
    public static Registration register(Context context) throws Exception {
        String base = RemoteConfig.apiBase(context);
        if (TextUtils.isEmpty(base)) {
            throw new IllegalStateException("未配置远程服务地址");
        }
        JSONObject body = new JSONObject();
        body.put("deviceId", Store.getDeviceId(context));
        body.put("name", deviceName());
        body.put("appVersion", "2.0.0");
        JSONObject response = request(context, "POST", "/api/device/register", body, false);
        String token = response.optString("token", "");
        String secret = response.optString("secret", "");
        String code = response.optString("bindCode", "");
        String ws = response.optString("wsUrl", "");
        long expires = response.optLong("bindExpiresAt", 0L);
        if (token.isEmpty() || secret.isEmpty() || code.isEmpty()) {
            throw new IllegalStateException("云服务返回的绑定信息不完整");
        }
        if (ws.isEmpty()) {
            ws = RemoteConfig.wsUrl(context);
        }
        Store.setRemoteLinkToken(context, token);
        Store.setRemoteLinkSecret(context, secret);
        Store.setRemoteLinkUrl(context, ws);
        Store.setRemoteBindCode(context, code, expires);
        Store.setRemoteBound(context, false);
        return new Registration(code, expires, ws);
    }

    /** Blocking; call from a worker thread. */
    public static Status status(Context context) throws Exception {
        String token = Store.getRemoteLinkToken(context);
        if (TextUtils.isEmpty(token)) {
            throw new IllegalStateException("尚未生成绑定码");
        }
        JSONObject response = request(context, "GET", "/api/device/status", null, true);
        boolean bound = response.optBoolean("bound", false);
        String ws = response.optString("wsUrl", "");
        if (!ws.isEmpty()) {
            Store.setRemoteLinkUrl(context, ws);
        }
        if (bound) {
            Store.setRemoteBound(context, true);
        }
        return new Status(bound, response.optString("name", ""));
    }

    /** Push local window changes to the cloud; last writer wins. */
    public static void uploadLocalWindows(Context context) throws Exception {
        if (!Store.isRemoteBound(context)) {
            return;
        }
        org.json.JSONArray windows = com.muyang.tvguard.TimeWindow.toArray(
                Store.getLocalWindows(context));
        JSONObject body = new JSONObject();
        body.put("windows", windows);
        request(context, "POST", "/api/device/windows", body, true);
    }

    /** HTTP fallback for a missed/dropped WSS command. */
    public static void syncRemoteState(Context context) throws Exception {
        if (!Store.isRemoteBound(context)) {
            return;
        }
        JSONObject response = request(context, "GET", "/api/device/status", null, true);
        JSONObject pause = response.optJSONObject("pause");
        if (pause != null) {
            RemotePauseManager.handlePauseEnvelope(context,
                    pause.optString("payload", ""), pause.optString("signature", ""));
        }
        JSONObject grant = response.optJSONObject("grant");
        if (grant != null) {
            RemoteGrantManager.handleEnvelope(context,
                    grant.optString("payload", ""), grant.optString("signature", ""));
        }
    }

    /** Validate a mini-program session against the current TV binding using the existing devices API. */
    public static boolean sessionOwnsCurrentDevice(Context context, String sessionToken) throws Exception {
        if (TextUtils.isEmpty(sessionToken)) return false;
        JSONObject response = requestWithAuth(context, "GET", "/api/devices", null, sessionToken, false);
        JSONArray devices = response.optJSONArray("devices");
        String deviceId = Store.getDeviceId(context);
        if (devices == null || deviceId == null || deviceId.isEmpty()) return false;
        for (int i = 0; i < devices.length(); i++) {
            JSONObject device = devices.optJSONObject(i);
            if (device != null && deviceId.equals(device.optString("deviceId"))) return true;
        }
        return false;
    }

    /** Blocking; call from a worker thread. Report the TV local WebSocket endpoint. */
    public static void reportLan(Context context, java.util.List<String> lanIps, int lanPort) throws Exception {
        if (!Store.isRemoteBound(context)) return;
        JSONObject body = new JSONObject();
        JSONArray array = new JSONArray();
        if (lanIps != null) {
            for (String ip : lanIps) {
                if (ip != null && !ip.isEmpty()) array.put(ip);
            }
        }
        body.put("lanIps", array);
        body.put("lanPort", lanPort);
        request(context, "POST", "/api/device/network", body, true);
    }

    /** Blocking; call from a worker thread. Reports duration only, never content. */
    public static void reportUsage(Context context) throws Exception {
        if (!Store.isRemoteBound(context)) {
            return;
        }
        JSONObject body = UsageTracker.tick(context).toJson();
        request(context, "POST", "/api/device/telemetry", body, true);
        UsageTracker.markReported(context);
    }

    private static JSONObject request(Context context, String method, String path,
                                      JSONObject body, boolean deviceAuth) throws Exception {
        String bearer = deviceAuth ? Store.getRemoteLinkToken(context) : "";
        return requestWithAuth(context, method, path, body, bearer, deviceAuth);
    }

    private static JSONObject requestWithAuth(Context context, String method, String path,
                                              JSONObject body, String bearer,
                                              boolean deviceAuth) throws Exception {
        String base = RemoteConfig.apiBase(context);
        if (TextUtils.isEmpty(base)) {
            throw new IllegalStateException("未配置远程服务地址");
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(base + path).openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(15_000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "TVGuard/2.0.0");
            if (!TextUtils.isEmpty(bearer)) {
                connection.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (deviceAuth) {
                connection.setRequestProperty("X-Device-Id", Store.getDeviceId(context));
            }
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            InputStream input = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String text = readAll(input);
            if (status < 200 || status >= 300) {
                String error = "云服务请求失败 (" + status + ")";
                try {
                    JSONObject json = new JSONObject(text);
                    if (!json.optString("error", "").isEmpty()) {
                        error = json.optString("error");
                    }
                } catch (Exception ignored) {
                }
                throw new IllegalStateException(error);
            }
            return new JSONObject(text);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String readAll(InputStream input) throws Exception {
        if (input == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line);
            }
        }
        return builder.toString();
    }

    private static String deviceName() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String value = (manufacturer + " " + model).trim();
        return value.isEmpty() ? "Android TV" : value;
    }
}
