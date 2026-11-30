package com.muyang.tvguard.remote;

import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import android.util.Log;

import com.muyang.tvguard.CryptoUtil;
import com.muyang.tvguard.GuardService;
import com.muyang.tvguard.Store;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Verifies and persists the parent's temporary pause instruction. */
public final class RemotePauseManager {
    public static final String ACTION_PAUSE_UPDATED = "com.muyang.tvguard.PAUSE_UPDATED";
    private static final String TAG = "TVGuardPause";
    private static final String PREFS = "remote_pause";
    private static final String K_PAYLOAD = "payload_b64";
    private static final String K_SIGNATURE = "signature";

    private RemotePauseManager() {
    }

    public static synchronized boolean handlePauseEnvelope(Context context, String payloadB64,
                                                           String signature) {
        Context app = context.getApplicationContext();
        String secret = Store.getRemoteGrantSecret(app);
        if (secret == null || secret.isEmpty()) {
            Log.w(TAG, "Missing device secret; pause rejected");
            return false;
        }
        byte[] payload = decode(payloadB64);
        if (payload == null || !verify(secret, payload, signature)) {
            Log.w(TAG, "Pause signature rejected");
            return false;
        }
        RemotePause pause;
        try {
            pause = RemotePause.parse(payload);
        } catch (Exception e) {
            Log.w(TAG, "Invalid pause payload", e);
            return false;
        }
        long now = System.currentTimeMillis();
        // Server clocks can be a few seconds ahead; a pause must take effect now.
        if (!Store.getDeviceId(app).equals(pause.deviceId)
                || pause.endAt <= now
                || pause.startAt > now + 5 * 60_000L) {
            return false;
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(K_PAYLOAD, payloadB64)
                .putString(K_SIGNATURE, signature.trim())
                .commit();
        Log.i(TAG, "Pause accepted: " + pause.pauseId + ", remaining="
                + pause.remainingMs(System.currentTimeMillis()) / 1000 + "s");
        Store.setPauseUntil(app, pause.endAt);
        // Do not rely only on the service receiver: WSS may be running while the
        // guard was stopped. Mark locked and start the service explicitly.
        if (!Store.isLocked(app)) {
            Store.markLocked(app, "家长临时禁止");
        }
        GuardService.start(app, GuardService.ACTION_ENFORCE);
        notifyUpdate(app);
        return true;
    }

    public static synchronized boolean handleResumeEnvelope(Context context, String payloadB64,
                                                            String signature) {
        Context app = context.getApplicationContext();
        String secret = Store.getRemoteGrantSecret(app);
        if (secret == null || secret.isEmpty()) {
            return false;
        }
        byte[] payload = decode(payloadB64);
        if (payload == null || !verify(secret, payload, signature)) {
            return false;
        }
        try {
            JSONObject root = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            if (root.optInt("v", 0) != 1 || !"resume".equals(root.optString("kind", ""))
                    || !Store.getDeviceId(app).equals(root.optString("deviceId", ""))) {
                return false;
            }
        } catch (Exception e) {
            return false;
        }
        Store.setPauseUntil(app, 0L);
        clear(app);
        Log.i(TAG, "Pause resumed by parent");
        notifyUpdate(app);
        return true;
    }

    public static synchronized RemotePause current(Context context) {
        Context app = context.getApplicationContext();
        String payloadB64 = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_PAYLOAD, "");
        String signature = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(K_SIGNATURE, "");
        String secret = Store.getRemoteGrantSecret(app);
        if (payloadB64 == null || payloadB64.isEmpty() || secret == null || secret.isEmpty()) {
            return null;
        }
        byte[] payload = decode(payloadB64);
        if (payload == null || !verify(secret, payload, signature)) {
            clear(app);
            return null;
        }
        try {
            RemotePause pause = RemotePause.parse(payload);
            if (!Store.getDeviceId(app).equals(pause.deviceId)) {
                clear(app);
                return null;
            }
            return pause;
        } catch (Exception e) {
            clear(app);
            return null;
        }
    }

    public static boolean isActive(Context context) {
        RemotePause pause = current(context);
        long now = System.currentTimeMillis();
        return pause != null && pause.endAt > now && pause.startAt <= now + 5 * 60_000L;
    }

    public static long remainingMs(Context context) {
        RemotePause pause = current(context);
        return pause == null ? 0L : pause.remainingMs(System.currentTimeMillis());
    }

    public static long endAt(Context context) {
        RemotePause pause = current(context);
        return pause == null ? 0L : pause.endAt;
    }

    public static synchronized boolean expireIfNeeded(Context context) {
        Context app = context.getApplicationContext();
        RemotePause pause = current(app);
        if (pause != null && System.currentTimeMillis() < pause.endAt) {
            return false;
        }
        if (pause != null) {
            Store.setPauseUntil(app, 0L);
            clear(app);
            notifyUpdate(app);
            return true;
        }
        return false;
    }

    public static synchronized void clear(Context context) {
        Context app = context.getApplicationContext();
        Store.setPauseUntil(app, 0L);
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(K_PAYLOAD).remove(K_SIGNATURE).apply();
    }

    private static void notifyUpdate(Context context) {
        context.sendBroadcast(new Intent(ACTION_PAUSE_UPDATED).setPackage(context.getPackageName()));
    }

    private static byte[] decode(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Base64.decode(value, Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean verify(String secret, byte[] payload, String signature) {
        String expected = CryptoUtil.hmacSha256Hex(secret, payload);
        byte[] expectedBytes = CryptoUtil.fromHex(expected);
        byte[] actualBytes = CryptoUtil.fromHex(signature == null ? "" : signature.trim());
        return expectedBytes != null && actualBytes != null
                && MessageDigest.isEqual(expectedBytes, actualBytes);
    }
}
