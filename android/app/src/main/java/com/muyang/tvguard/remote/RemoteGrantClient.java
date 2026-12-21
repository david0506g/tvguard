package com.muyang.tvguard.remote;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import com.muyang.tvguard.Store;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONObject;

import java.net.URI;

/** A small authenticated WebSocket receiver for signed temporary grants. */
public final class RemoteGrantClient {
    private static final String TAG = "TVGuardWebSocket";
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Context appContext;
    private static WebSocketClient socket;
    private static boolean stopped = true;
    private static boolean reconnectScheduled;
    private static int reconnectAttempt;
    private static String status = "未配置";
    private static String lastError = "";

    private RemoteGrantClient() {
    }

    public static boolean isConfigured(Context context) {
        return !TextUtils.isEmpty(Store.getRemoteLinkUrl(context))
                && !TextUtils.isEmpty(Store.getRemoteLinkToken(context));
    }

    public static boolean isAllowedUrl(String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if ("wss".equalsIgnoreCase(scheme)) {
                return true;
            }
            if ("ws".equalsIgnoreCase(scheme)) {
                String host = uri.getHost();
                return "10.0.2.2".equals(host) || "127.0.0.1".equals(host)
                        || "localhost".equalsIgnoreCase(host);
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static void start(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            if (!isConfigured(app)) {
                status = "未配置";
                return;
            }
            stopped = false;
            if (socket != null && !socket.isClosed()) {
                return;
            }
            connectLocked();
        }
    }

    public static void restart(Context context) {
        stop(context);
        start(context);
    }

    public static void stop(Context context) {
        synchronized (LOCK) {
            stopped = true;
            reconnectScheduled = false;
            MAIN.removeCallbacksAndMessages(null);
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
                socket = null;
            }
            status = isConfigured(context) ? "已断开" : "未配置";
        }
    }

    public static String statusLabel(Context context) {
        synchronized (LOCK) {
            if (!isConfigured(context)) {
                return "未配置";
            }
            if (!lastError.isEmpty()) {
                return status + " · " + lastError;
            }
            return status;
        }
    }

    public static boolean isConnected() {
        synchronized (LOCK) {
            return socket != null && socket.isOpen();
        }
    }

    private static void connectLocked() {
        if (stopped || appContext == null) {
            return;
        }
        String url = Store.getRemoteLinkUrl(appContext);
        String token = Store.getRemoteLinkToken(appContext);
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(token)) {
            status = "未配置";
            stopped = true;
            return;
        }
        if (!isAllowedUrl(url)) {
            status = "地址无效";
            lastError = "远程授权地址必须使用 wss://；本机测试允许 ws://10.0.2.2";
            return;
        }
        try {
            URI uri = new URI(url);
            status = "连接中…";
            WebSocketClient created = new WebSocketClient(uri) {
                @Override
                public void onOpen(ServerHandshake handshake) {
                    synchronized (LOCK) {
                        reconnectAttempt = 0;
                        lastError = "";
                        status = "已连接";
                    }
                    try {
                        JSONObject auth = new JSONObject();
                        auth.put("type", "auth");
                        auth.put("v", 1);
                        auth.put("deviceId", Store.getDeviceId(appContext));
                        auth.put("token", Store.getRemoteLinkToken(appContext));
                        send(auth.toString());
                        LocalScreenshotServer.refreshNetwork(appContext);
                    } catch (Exception e) {
                        lastError = "发送认证失败";
                        Log.w(TAG, "Auth send failed", e);
                        close();
                    }
                }

                @Override
                public void onMessage(String message) {
                    handleMessage(message);
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    synchronized (LOCK) {
                        if (socket == null || socket.isClosed()) {
                            status = "已断开";
                        }
                    }
                    Log.i(TAG, "WebSocket closed: " + code + " " + (reason == null ? "" : reason));
                    scheduleReconnect();
                }

                @Override
                public void onError(Exception ex) {
                    synchronized (LOCK) {
                        lastError = ex == null ? "连接错误" : ex.getClass().getSimpleName();
                        status = "连接失败";
                    }
                    Log.w(TAG, "WebSocket error", ex);
                    scheduleReconnect();
                }
            };
            created.setConnectionLostTimeout(30);
            created.setTcpNoDelay(true);
            synchronized (LOCK) {
                socket = created;
            }
            created.connect();
        } catch (Exception e) {
            synchronized (LOCK) {
                status = "连接失败";
                lastError = e.getClass().getSimpleName();
            }
            Log.w(TAG, "Could not connect WebSocket", e);
            scheduleReconnect();
        }
    }

    private static void handleMessage(String message) {
        if (TextUtils.isEmpty(message)) {
            return;
        }
        try {
            JSONObject object = new JSONObject(message);
            String type = object.optString("type", "");
            if ("hello".equals(type)) {
                synchronized (LOCK) {
                    status = "已连接";
                    lastError = "";
                }
                return;
            }
            if ("error".equals(type)) {
                synchronized (LOCK) {
                    lastError = object.optString("message", "服务端拒绝");
                    status = "认证失败";
                }
                return;
            }
            if ("schedule_query".equals(type)) {
                new Thread(() -> {
                    try {
                        com.muyang.tvguard.RemoteBindingClient.uploadLocalWindows(appContext);
                    } catch (Exception e) {
                        Log.w(TAG, "Could not upload local windows", e);
                    }
                }, "tvguard-schedule-init").start();
                return;
            }
            if ("schedule".equals(type)) {
                RemoteScheduleManager.handleEnvelope(appContext,
                        object.optString("payload", ""), object.optString("signature", ""));
                return;
            }
            if ("pause".equals(type)) {
                RemotePauseManager.handlePauseEnvelope(appContext,
                        object.optString("payload", ""), object.optString("signature", ""));
                return;
            }
            if ("resume".equals(type)) {
                RemotePauseManager.handleResumeEnvelope(appContext,
                        object.optString("payload", ""), object.optString("signature", ""));
                return;
            }
            if ("unbound".equals(type)) {
                Store.clearRemoteBinding(appContext);
                RemoteGrantManager.clear(appContext);
                RemotePauseManager.clear(appContext);
                synchronized (LOCK) {
                    status = "未绑定";
                    lastError = "";
                }
                stop(appContext);
                return;
            }
            if ("grant".equals(type)) {
                boolean ok = RemoteGrantManager.handleEnvelope(appContext,
                        object.optString("payload", ""), object.optString("signature", ""));
                synchronized (LOCK) {
                    if (ok) {
                        status = "授权已接收";
                        lastError = "";
                    } else {
                        lastError = RemoteGrantManager.getLastError(appContext);
                        status = "授权无效";
                    }
                }
            }
        } catch (Exception e) {
            synchronized (LOCK) {
                lastError = "消息格式无效";
                status = "授权无效";
            }
            Log.w(TAG, "Invalid WebSocket message", e);
        }
    }

    private static void scheduleReconnect() {
        synchronized (LOCK) {
            if (stopped || reconnectScheduled) {
                return;
            }
            reconnectScheduled = true;
            long delay = Math.min(60_000L, 3_000L << Math.min(reconnectAttempt, 4));
            reconnectAttempt++;
            status = "重连中…";
            MAIN.postDelayed(() -> {
                synchronized (LOCK) {
                    reconnectScheduled = false;
                    if (stopped) {
                        return;
                    }
                    connectLocked();
                }
            }, delay);
        }
    }
}
