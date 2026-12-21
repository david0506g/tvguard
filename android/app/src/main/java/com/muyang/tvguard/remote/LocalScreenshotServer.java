package com.muyang.tvguard.remote;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import com.muyang.tvguard.LockAccessibilityService;
import com.muyang.tvguard.RemoteBindingClient;
import com.muyang.tvguard.RemoteConfig;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Same-LAN screenshot endpoint. TV is the WebSocket server; the mini program connects directly.
 * The session token is checked against the existing /api/devices bindings API, and the image
 * bytes never pass through the cloud.
 */
public final class LocalScreenshotServer {
    public static final int PORT = 8765;
    private static final String TAG = "TVGuardScreenshotServer";
    private static final Object LOCK = new Object();
    private static final ExecutorService AUTH_EXECUTOR = Executors.newCachedThreadPool();
    private static final ExecutorService CAPTURE_EXECUTOR = Executors.newSingleThreadExecutor();
    private static Server server;
    private static Context appContext;

    private LocalScreenshotServer() {
    }

    public static void start(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            if (!RemoteConfig.isConfigured(app)) return;
            if (server != null) {
                refreshNetwork(app);
                return;
            }
            try {
                Server created = new Server(new InetSocketAddress("0.0.0.0", PORT), app);
                created.setReuseAddr(true);
                created.setConnectionLostTimeout(30);
                created.start();
                server = created;
                Log.i(TAG, "Local screenshot server started on port " + PORT);
            } catch (Throwable t) {
                Log.w(TAG, "Could not start local screenshot server", t);
            }
        }
        refreshNetwork(app);
    }

    public static void refreshNetwork(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        if (app == null) return;
        synchronized (LOCK) {
            if (server == null) return;
        }
        final List<String> ips = localIps();
        CAPTURE_EXECUTOR.execute(() -> {
            try {
                RemoteBindingClient.reportLan(app, ips, PORT);
            } catch (Throwable t) {
                Log.w(TAG, "Could not report LAN address", t);
            }
        });
    }

    public static void stop(Context context) {
        Server old;
        synchronized (LOCK) {
            old = server;
            server = null;
        }
        if (old != null) {
            try {
                old.stop(1000);
            } catch (Throwable t) {
                Log.w(TAG, "Could not stop local screenshot server", t);
            }
        }
    }

    public static List<String> localIps() {
        List<String> result = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addresses = nif.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (!(address instanceof Inet4Address)) continue;
                    if (address.isLoopbackAddress() || !address.isSiteLocalAddress()) continue;
                    String ip = address.getHostAddress();
                    if (ip != null && !ip.isEmpty() && !result.contains(ip)) result.add(ip);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Could not enumerate LAN addresses", t);
        }
        Collections.sort(result);
        return result;
    }

    private static String bearer(ClientHandshake handshake) {
        String value = handshake.getFieldValue("Authorization");
        if (value == null || value.isEmpty()) value = handshake.getFieldValue("authorization");
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.startsWith("Bearer ") ? trimmed.substring(7).trim() : "";
    }

    private static final class Server extends WebSocketServer {
        private final Context context;
        private final Set<WebSocket> authorized = ConcurrentHashMap.newKeySet();

        Server(InetSocketAddress address, Context context) {
            super(address);
            this.context = context;
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            final String token = bearer(handshake);
            if (token.isEmpty()) {
                conn.close(1008, "unauthorized");
                return;
            }
            AUTH_EXECUTOR.execute(() -> {
                try {
                    if (!RemoteBindingClient.sessionOwnsCurrentDevice(context, token)) {
                        conn.close(1008, "unauthorized");
                        return;
                    }
                    authorized.add(conn);
                    if (conn.isOpen()) conn.send("{\"type\":\"ready\"}");
                } catch (Throwable t) {
                    Log.w(TAG, "Session validation failed", t);
                    conn.close(1011, "auth error");
                }
            });
        }

        @Override
        public void onMessage(WebSocket conn, String message) {
            if (!authorized.contains(conn)) {
                sendError(conn, "", "unauthorized");
                return;
            }
            String requestId = "";
            try {
                JSONObject request = new JSONObject(message);
                requestId = request.optString("requestId", "");
                if (!"screenshot".equals(request.optString("type"))) {
                    sendError(conn, requestId, "unsupported request");
                    return;
                }
            } catch (Throwable t) {
                sendError(conn, "", "invalid request");
                return;
            }
            final String id = requestId;
            CAPTURE_EXECUTOR.execute(() -> {
                LockAccessibilityService.captureScreenshot(new LockAccessibilityService.ScreenshotCallback() {
                    @Override
                    public void onSuccess(byte[] jpeg, int width, int height) {
                        try {
                            JSONObject response = new JSONObject();
                            response.put("type", "screenshot");
                            response.put("requestId", id);
                            response.put("mime", "image/jpeg");
                            response.put("width", width);
                            response.put("height", height);
                            response.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
                            if (conn.isOpen()) conn.send(response.toString());
                        } catch (Throwable t) {
                            Log.w(TAG, "Could not encode screenshot response", t);
                            sendError(conn, id, "encode failed");
                        }
                    }

                    @Override
                    public void onError(String error) {
                        sendError(conn, id, error);
                    }
                });
            });
        }

        @Override
        public void onClose(WebSocket conn, int code, String reason, boolean remote) {
            authorized.remove(conn);
        }

        @Override
        public void onError(WebSocket conn, Exception ex) {
            if (conn != null) authorized.remove(conn);
            Log.w(TAG, "WebSocket error", ex);
        }

        @Override
        public void onStart() {
            Log.i(TAG, "WebSocket listening on " + getAddress());
        }

        private void sendError(WebSocket conn, String requestId, String error) {
            if (conn == null || !conn.isOpen()) return;
            try {
                JSONObject response = new JSONObject();
                response.put("type", "error");
                if (requestId != null) response.put("requestId", requestId);
                response.put("error", error);
                conn.send(response.toString());
            } catch (Throwable ignored) {
            }
        }
    }
}
