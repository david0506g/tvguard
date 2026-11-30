package com.muyang.tvguard.remote;

import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import android.util.Log;

import com.muyang.tvguard.CryptoUtil;
import com.muyang.tvguard.GuardService;
import com.muyang.tvguard.PolicyManager;
import com.muyang.tvguard.Store;
import com.muyang.tvguard.TimeWindow;
import com.muyang.tvguard.WindowEndReceiver;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Applies parent-managed allowed windows delivered by the cloud. */
public final class RemoteScheduleManager {
    public static final String ACTION_SCHEDULE_UPDATED = "com.muyang.tvguard.SCHEDULE_UPDATED";
    private static final String TAG = "TVGuardSchedule";

    private RemoteScheduleManager() {
    }

    public static synchronized boolean handleEnvelope(Context context, String payloadB64,
                                                       String signature) {
        Context app = context.getApplicationContext();
        String secret = Store.getRemoteGrantSecret(app);
        if (secret == null || secret.isEmpty() || payloadB64 == null) {
            return false;
        }
        byte[] payload;
        try {
            payload = Base64.decode(payloadB64, Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String expected = CryptoUtil.hmacSha256Hex(secret, payload);
        byte[] expectedBytes = CryptoUtil.fromHex(expected);
        byte[] actualBytes = CryptoUtil.fromHex(signature == null ? "" : signature.trim());
        if (expectedBytes == null || actualBytes == null
                || !MessageDigest.isEqual(expectedBytes, actualBytes)) {
            Log.w(TAG, "Schedule signature rejected");
            return false;
        }
        try {
            JSONObject root = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            if (root.optInt("v", 0) != 1
                    || !"schedule".equals(root.optString("kind", ""))
                    || !Store.getDeviceId(app).equals(root.optString("deviceId", ""))) {
                return false;
            }
            JSONArray array = root.optJSONArray("windows");
            if (array == null || array.length() > 12) {
                return false;
            }
            List<TimeWindow> windows = TimeWindow.parseList(array);
            // Reject if any item was malformed instead of silently dropping it.
            if (windows.size() != array.length()) {
                return false;
            }
            Store.setLocalWindows(app, new ArrayList<>(windows));
            Store.setRemoteScheduleManaged(app, true);
            Log.i(TAG, "Remote schedule applied: " + windows.size() + " window(s)");
            if (!Store.isLocked(app)) {
                long now = System.currentTimeMillis();
                RemoteGrant grant = RemoteGrantManager.current(app);
                long next = PolicyManager.nextWindowEnd(Calendar.getInstance(), windows);
                if (grant != null && grant.endAt > now) {
                    Store.setLockAt(app, grant.endAt);
                    WindowEndReceiver.scheduleAt(app, grant.endAt);
                } else {
                    boolean autoSession = "允许时段".equals(Store.getLastUnlockMethod(app));
                    boolean allowedNow = PolicyManager.load(app)
                            .isAllowedNow(Calendar.getInstance());
                    if (autoSession && !allowedNow) {
                        // A window-triggered session lost its window: lock immediately.
                        Store.markLocked(app, "允许时段已更新");
                        WindowEndReceiver.cancel(app);
                        GuardService.start(app, GuardService.ACTION_ENFORCE);
                    } else if (next > now) {
                        if (Store.isRelockAfterWindow(app)) {
                            Store.setLockAt(app, next);
                            WindowEndReceiver.scheduleAt(app, next);
                        } else {
                            Store.setLockAt(app, 0L);
                            WindowEndReceiver.cancel(app);
                        }
                    } else {
                        // The parent removed every future allowed window while the TV was unlocked.
                        Store.markLocked(app, "允许时段已删除");
                        WindowEndReceiver.cancel(app);
                        GuardService.start(app, GuardService.ACTION_ENFORCE);
                    }
                }
            }
            app.sendBroadcast(new Intent(ACTION_SCHEDULE_UPDATED)
                    .setPackage(app.getPackageName()));
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Invalid remote schedule", e);
            return false;
        }
    }
}
