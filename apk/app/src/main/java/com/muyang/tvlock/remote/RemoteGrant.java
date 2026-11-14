package com.muyang.tvguard.remote;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/** A short-lived, server-signed permission to unlock the TV for a fixed interval. */
public final class RemoteGrant {
    static final int VERSION = 1;
    static final long MAX_DURATION_MS = 24L * 60L * 60L * 1000L;
    static final long MAX_START_SKEW_MS = 5L * 60L * 1000L;

    public final String grantId;
    public final String deviceId;
    public final String message;
    public final long issuedAt;
    public final long startAt;
    public final long endAt;
    public final int minutes;

    private RemoteGrant(String grantId, String deviceId, String message,
                        long issuedAt, long startAt, long endAt, int minutes) {
        this.grantId = grantId;
        this.deviceId = deviceId;
        this.message = message;
        this.issuedAt = issuedAt;
        this.startAt = startAt;
        this.endAt = endAt;
        this.minutes = minutes;
    }

    static RemoteGrant parse(byte[] payload) throws Exception {
        if (payload == null || payload.length == 0 || payload.length > 8 * 1024) {
            throw new IllegalArgumentException("授权载荷大小异常");
        }
        JSONObject root = new JSONObject(new String(payload, StandardCharsets.UTF_8));
        if (root.optInt("v", 0) != VERSION) {
            throw new IllegalArgumentException("授权协议版本不支持");
        }
        String id = root.optString("grantId", "").trim();
        String device = root.optString("deviceId", "").trim();
        long issuedAt = root.optLong("issuedAt", 0L);
        long startAt = root.optLong("startAt", 0L);
        long endAt = root.optLong("endAt", 0L);
        int minutes = root.optInt("minutes", 0);
        String message = root.optString("message", "").replace('\n', ' ').replace('\r', ' ').trim();
        if (id.isEmpty() || id.length() > 128 || device.isEmpty()) {
            throw new IllegalArgumentException("授权标识无效");
        }
        if (issuedAt <= 0 || startAt <= 0 || endAt <= 0 || endAt <= startAt) {
            throw new IllegalArgumentException("授权时间无效");
        }
        if (endAt - startAt > MAX_DURATION_MS) {
            throw new IllegalArgumentException("授权时长超过限制");
        }
        if (startAt > System.currentTimeMillis() + MAX_START_SKEW_MS) {
            throw new IllegalArgumentException("授权开始时间过晚");
        }
        if (message.length() > 200) {
            message = message.substring(0, 200);
        }
        return new RemoteGrant(id, device, message, issuedAt, startAt, endAt, minutes);
    }

    public boolean active(long now) {
        return now >= startAt && now < endAt;
    }

    public long remainingMs(long now) {
        return Math.max(0L, endAt - now);
    }
}
