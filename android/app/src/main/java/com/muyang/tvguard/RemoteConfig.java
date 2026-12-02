package com.muyang.tvguard;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import java.io.InputStream;
import java.util.Properties;

/** Build-time remote endpoint configuration. No per-device URL/token entry is exposed. */
public final class RemoteConfig {
    private static final String TAG = "TVGuardRemoteConfig";
    private static final String ASSET = "remote_config.properties";
    private static volatile String apiBase;
    private static volatile String wsUrl;

    private RemoteConfig() {
    }

    public static String apiBase(Context context) {
        load(context);
        return apiBase == null ? "" : apiBase;
    }

    public static String wsUrl(Context context) {
        load(context);
        if (!TextUtils.isEmpty(wsUrl)) {
            return wsUrl;
        }
        String base = apiBase(context);
        if (base.startsWith("https://")) {
            return "wss://" + base.substring("https://".length()) + "/ws";
        }
        if (base.startsWith("http://")) {
            return "ws://" + base.substring("http://".length()) + "/ws";
        }
        return "";
    }

    public static boolean isConfigured(Context context) {
        String base = apiBase(context);
        return base.startsWith("https://") || base.startsWith("http://");
    }

    private static void load(Context context) {
        if (apiBase != null && wsUrl != null) {
            return;
        }
        synchronized (RemoteConfig.class) {
            if (apiBase != null && wsUrl != null) {
                return;
            }
            Properties properties = new Properties();
            try (InputStream in = context.getAssets().open(ASSET)) {
                properties.load(in);
            } catch (Exception e) {
                Log.w(TAG, "Could not read " + ASSET, e);
            }
            apiBase = trimSlash(properties.getProperty("api_base", ""));
            wsUrl = properties.getProperty("ws_url", "").trim();
        }
    }

    private static String trimSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
