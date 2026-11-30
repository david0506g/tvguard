package com.muyang.tvguard.remote;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/** A server-signed instruction that keeps the TV locked for a fixed interval. */
public final class RemotePause {
    static final int VERSION = 1;
    static final long MAX_DURATION_MS = 24L * 60L * 60L * 1000L;

    public final String pauseId;
    public final String deviceId;
    public final long issuedAt;
    public final long startAt;
    public final long endAt;
    public final int minutes;
    public final String message;

    private RemotePause(String pauseId, String deviceId, long issuedAt,
                        long startAt, long endAt, int minutes, String message) {
        this.pauseId = pauseId;
        this.deviceId = deviceId;
        this.issuedAt = issuedAt;
        this.startAt = startAt;
        this.endAt = endAt;
        this.minutes = minutes;
        this.message = message;
    }

    static RemotePause parse(byte[] payload) throws Exception {
        if (payload == null || payload.length == 0 || payload.length > 8 * 1024) {
            throw new IllegalArgumentException("停用载荷大小异常");
        }
        JSONObject root = new JSONObject(new String(payload, StandardCharsets.UTF_8));
        if (root.optInt("v", 0) != VERSION || !"pause".equals(root.optString("kind", ""))) {
            throw new IllegalArgumentException("停用协议无效");
        }
        String id = root.optString("pauseId", "").trim();
        String device = root.optString("deviceId", "").trim();
        long issuedAt = root.optLong("issuedAt", 0L);
        long startAt = root.optLong("startAt", 0L);
        long endAt = root.optLong("endAt", 0L);
        int minutes = root.optInt("minutes", 0);
        String message = root.optString("message", "").replace('\n', ' ').replace('\r', ' ').trim();
        if (id.isEmpty() || id.length() > 128 || device.isEmpty()) {
            throw new IllegalArgumentException("停用标识无效");
        }
        if (issuedAt <= 0 || startAt <= 0 || endAt <= 0 || endAt <= startAt) {
            throw new IllegalArgumentException("停用时间无效");
        }
        if (endAt - startAt > MAX_DURATION_MS) {
            throw new IllegalArgumentException("停用时长超过限制");
        }
        if (message.length() > 200) {
            message = message.substring(0, 200);
        }
        return new RemotePause(id, device, issuedAt, startAt, endAt, minutes, message);
    }

    public boolean active(long now) {
        return now >= startAt && now < endAt;
    }

    public long remainingMs(long now) {
        return Math.max(0L, endAt - now);
    }
}
