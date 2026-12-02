package com.muyang.tvguard.remote;

import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import android.util.Log;

import com.muyang.tvguard.CryptoUtil;
import com.muyang.tvguard.Store;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Verifies, persists and expires WebSocket-delivered temporary grants. */
public final class RemoteGrantManager {
    public static final String ACTION_GRANT_UPDATED = "com.muyang.tvguard.GRANT_UPDATED";
    private static final String TAG = "TVGuardGrant";
    private static final String PREFS = "remote_grant";
    private static final String K_PAYLOAD = "payload_b64";
    private static final String K_SIGNATURE = "signature";
    private static final String K_LAST_ERROR = "last_error";

    private RemoteGrantManager() {
    }

    /** Envelope from the server; payload is base64 of the exact signed JSON bytes. */
    public static synchronized boolean handleEnvelope(Context context, String payloadB64,
                                                       String signature) {
        Context app = context.getApplicationContext();
        String secret = Store.getRemoteGrantSecret(app);
        if (secret == null || secret.isEmpty()) {
            setError(app, "未配置云端 HMAC 密钥，拒绝远程授权");
            return false;
        }
        if (payloadB64 == null || payloadB64.isEmpty() || signature == null) {
            setError(app, "远程授权载荷缺失");
            return false;
        }
        byte[] payload;
        try {
            payload = Base64.decode(payloadB64, Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            setError(app, "远程授权载荷不是有效 Base64");
            return false;
        }
        String expected = CryptoUtil.hmacSha256Hex(secret, payload);
        byte[] expectedBytes = CryptoUtil.fromHex(expected);
        byte[] actualBytes = CryptoUtil.fromHex(signature.trim());
        if (expectedBytes == null || actualBytes == null
                || !MessageDigest.isEqual(expectedBytes, actualBytes)) {
            setError(app, "远程授权签名校验失败");
            return false;
        }
        RemoteGrant grant;
        try {
            grant = RemoteGrant.parse(payload);
        } catch (Exception e) {
            setError(app, e.getMessage() == null ? "远程授权格式无效" : e.getMessage());
            return false;
        }
        if (!Store.getDeviceId(app).equals(grant.deviceId)) {
            setError(app, "远程授权不属于本设备");
            return false;
        }
        long now = System.currentTimeMillis();
        if (now >= grant.endAt) {
            setError(app, "远程授权已过期");
            return false;
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(K_PAYLOAD, payloadB64)
                .putString(K_SIGNATURE, signature.trim())
                .remove(K_LAST_ERROR)
                .commit();
        Log.i(TAG, "Temporary grant accepted: " + grant.grantId
                + ", remaining=" + grant.remainingMs(now) / 1000 + "s");
        Intent update = new Intent(ACTION_GRANT_UPDATED).setPackage(app.getPackageName());
        app.sendBroadcast(update);
        return true;
    }

    public static synchronized RemoteGrant current(Context context) {
        Context app = context.getApplicationContext();
        String payloadB64 = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_PAYLOAD, "");
        String signature = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_SIGNATURE, "");
        String secret = Store.getRemoteGrantSecret(app);
        if (payloadB64 == null || payloadB64.isEmpty() || secret == null || secret.isEmpty()) {
            return null;
        }
        byte[] payload;
        try {
            payload = Base64.decode(payloadB64, Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            clear(app);
            return null;
        }
        String expected = CryptoUtil.hmacSha256Hex(secret, payload);
        byte[] expectedBytes = CryptoUtil.fromHex(expected);
        byte[] actualBytes = CryptoUtil.fromHex(signature);
        if (expectedBytes == null || actualBytes == null
                || !MessageDigest.isEqual(expectedBytes, actualBytes)) {
            clear(app);
            return null;
        }
        try {
            RemoteGrant grant = RemoteGrant.parse(payload);
            if (!Store.getDeviceId(app).equals(grant.deviceId)) {
                clear(app);
                return null;
            }
            return grant;
        } catch (Exception e) {
            clear(app);
            return null;
        }
    }

    public static boolean isActive(Context context) {
        RemoteGrant grant = current(context);
        return grant != null && grant.active(System.currentTimeMillis());
    }

    public static long remainingMs(Context context) {
        RemoteGrant grant = current(context);
        return grant == null ? 0L : grant.remainingMs(System.currentTimeMillis());
    }

    /** Clears an expired grant and reports whether an active grant just ended. */
    public static synchronized boolean expireIfNeeded(Context context) {
        Context app = context.getApplicationContext();
        RemoteGrant grant = current(app);
        if (grant != null && System.currentTimeMillis() < grant.endAt) {
            return false;
        }
        if (grant != null || hasStoredGrant(app)) {
            clear(app);
            return true;
        }
        return false;
    }

    public static synchronized void clear(Context context) {
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(K_PAYLOAD).remove(K_SIGNATURE).apply();
    }

    public static String getLastError(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_LAST_ERROR, "");
    }

    private static boolean hasStoredGrant(Context context) {
        return !context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_PAYLOAD, "").isEmpty();
    }

    private static void setError(Context context, String message) {
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(K_LAST_ERROR, message == null ? "" : message).apply();
        Log.w(TAG, message == null ? "" : message);
    }
}
