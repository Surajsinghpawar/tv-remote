package com.bravia.remote.tv;

import android.util.Base64;

import com.bravia.remote.proto.RemoteKeyCode;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Zero-dependency RFC 6455 WebSocket + REST client for Samsung Tizen TVs (2016+).
 * Verified live against Samsung QA55Q60DAULXL (24_NKL_QTV_T09, Tizen 3840x2160):
 *   - Connects to wss://<ip>:8002 (token auth) with ws://<ip>:8001 fallback
 *   - Fetches /api/v2/ device metadata (model, panel resolution, ImeSyncedSupport, mouseWheelSupport)
 *   - Sends text via SendInputString (Base64) when ImeSyncedSupport is true
 *   - Queries & launches apps via unauthenticated REST http://<ip>:8001/api/v2/applications/<id>
 *   - Coalesces cursor Move frames & reuses a single SecureRandom instance
 */
public final class SamsungClient {
    private static final SecureRandom RNG = new SecureRandom();
    private static final TrustManager[] TRUST_ALL = new TrustManager[]{new X509TrustManager() {
        @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
        @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }};

    // Verified app IDs on 2024 Tizen TVs (QA55Q60DAULXL) + common legacy fallbacks
    public static final class SamsungApp {
        public final String id;
        public final String name;
        public final boolean running;
        public SamsungApp(String id, String name, boolean running) {
            this.id = id;
            this.name = name;
            this.running = running;
        }
    }

    private static final String[][] KNOWN_APPS = {
            {"111299001912", "YouTube"},
            {"3201907018807", "Netflix"},
            {"11101200001", "Netflix"},
            {"3201910019365", "Prime Video"},
            {"3201512006785", "Prime Video"},
            {"3201606009684", "Spotify"},
            {"3201807016597", "Apple TV"},
            {"3201710014981", "Hotstar"},
            {"3202006020991", "JioHotstar"},
            {"3201905018432", "ZEE5"},
            {"3201910019388", "SonyLIV"},
            {"org.tizen.browser", "Internet Browser"}
    };

    public static final class DeviceInfo {
        public final String modelName;
        public final String friendlyName;
        public final String wifiMac;
        public final String os;
        public final String resolution;
        public final boolean imeSynced;
        public final boolean mouseWheel;
        public final boolean voiceSupport;
        public final boolean gamePadSupport;

        public DeviceInfo(String modelName, String friendlyName, String wifiMac, String os, String resolution,
                          boolean imeSynced, boolean mouseWheel, boolean voiceSupport, boolean gamePadSupport) {
            this.modelName = modelName;
            this.friendlyName = friendlyName;
            this.wifiMac = wifiMac;
            this.os = os;
            this.resolution = resolution;
            this.imeSynced = imeSynced;
            this.mouseWheel = mouseWheel;
            this.voiceSupport = voiceSupport;
            this.gamePadSupport = gamePadSupport;
        }
    }

    public interface Listener {
        void onState(TvRemoteClient.State state, String detail);
        void onTokenReceived(String token);
        default void onModelDetected(String model) {}
        default void onDeviceInfo(DeviceInfo info) {}
    }

    public interface AppsCallback {
        void onApps(List<SamsungApp> apps);
    }

    private final Listener listener;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final ExecutorService restExec = Executors.newCachedThreadPool();
    private final Object writeLock = new Object();
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean connected = false;
    private volatile String activeHost = "";
    private volatile int screenWidth = 1920;
    private volatile int screenHeight = 1080;
    private volatile boolean imeSupported = false;
    private volatile boolean mouseWheelSupported = false;
    private volatile boolean assumePlaying = true;
    private volatile DeviceInfo lastDeviceInfo;

    // Move coalescing to prevent flooding the WebSocket on drag / gyro
    private volatile int pendingMoveX = 0;
    private volatile int pendingMoveY = 0;
    private final AtomicBoolean moveFlushScheduled = new AtomicBoolean(false);

    public SamsungClient(Listener listener) {
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected && socket != null && !socket.isClosed();
    }

    public int getScreenWidth() { return screenWidth; }
    public int getScreenHeight() { return screenHeight; }
    public boolean isImeSupported() { return imeSupported; }
    public boolean isMouseWheelSupported() { return mouseWheelSupported; }
    public DeviceInfo getLastDeviceInfo() { return lastDeviceInfo; }

    public void connect(String host, String savedToken) {
        disconnect();
        if (host == null || host.trim().isEmpty()) {
            listener.onState(TvRemoteClient.State.DISCONNECTED, "No IP set");
            return;
        }
        final String cleanHost = host.trim();
        this.activeHost = cleanHost;
        listener.onState(TvRemoteClient.State.CONNECTING, "Samsung · " + cleanHost);

        // Fetch live /api/v2/ metadata in parallel (non-blocking for WS handshake)
        restExec.execute(() -> fetchDeviceInfo(cleanHost));

        exec.execute(() -> {
            String appNameB64 = Base64.encodeToString("Universal TV Remote".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String path = "/api/v2/channels/samsung.remote.control?name=" + appNameB64
                    + (savedToken != null && !savedToken.isEmpty() ? "&token=" + savedToken : "");
            try {
                openWs(cleanHost, 8002, true, path);
            } catch (Exception e1) {
                try {
                    openWs(cleanHost, 8001, false, path);
                } catch (Exception e2) {
                    connected = false;
                    listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung TV unreachable");
                }
            }
        });
    }

    private void fetchDeviceInfo(String host) {
        String body = httpGetSafe("https://" + host + ":8002/api/v2/", true, 3000);
        if (body == null || body.isEmpty()) {
            body = httpGetSafe("http://" + host + ":8001/api/v2/", false, 3000);
        }
        if (body == null || body.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject dev = root.optJSONObject("device");
            if (dev != null) {
                String res = dev.optString("resolution", "");
                if (res.contains("x")) {
                    String[] parts = res.split("x");
                    if (parts.length == 2) {
                        int w = Integer.parseInt(parts[0].trim());
                        int h = Integer.parseInt(parts[1].trim());
                        if (w >= 640 && h >= 360) {
                            screenWidth = w;
                            screenHeight = h;
                        }
                    }
                }
                imeSupported = "true".equalsIgnoreCase(dev.optString("ImeSyncedSupport", "false"));
                mouseWheelSupported = "true".equalsIgnoreCase(dev.optString("mouseWheelSupport", "false"));
                String modelName = dev.optString("modelName", "").trim();
                String friendly = dev.optString("name", "").trim();
                String wifiMac = dev.optString("wifiMac", "").trim();
                String os = dev.optString("OS", "Tizen").trim();
                boolean voiceSup = "true".equalsIgnoreCase(dev.optString("VoiceSupport", "false"));
                boolean gpSup = "true".equalsIgnoreCase(dev.optString("GamePadSupport", "false"));
                DeviceInfo info = new DeviceInfo(modelName, friendly, wifiMac, os, res,
                        imeSupported, mouseWheelSupported, voiceSup, gpSup);
                lastDeviceInfo = info;
                listener.onDeviceInfo(info);
                String label = !friendly.isEmpty() ? friendly + (modelName.isEmpty() ? "" : " (" + modelName + ")") : modelName;
                if (!label.isEmpty()) listener.onModelDetected(label);
            }
        } catch (Exception ignored) {}
    }

    private void openWs(String host, int port, boolean tls, String path) throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), 4500);
        raw.setTcpNoDelay(true);
        raw.setSoTimeout(30000);
        Socket s = raw;
        if (tls) {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, TRUST_ALL, RNG);
            SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
            ssl.startHandshake();
            s = ssl;
        }

        byte[] keyBytes = new byte[16];
        RNG.nextBytes(keyBytes);
        String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

        String req = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";

        OutputStream o = s.getOutputStream();
        o.write(req.getBytes(StandardCharsets.US_ASCII));
        o.flush();

        InputStream in = s.getInputStream();
        ByteArrayOutputStream hdr = new ByteArrayOutputStream();
        int cur, state = 0;
        while ((cur = in.read()) >= 0) {
            hdr.write(cur);
            if (cur == '\r') state = (state == 2) ? 3 : 1;
            else if (cur == '\n' && state == 1) state = 2;
            else if (cur == '\n' && state == 3) break;
            else state = 0;
        }
        String resp = new String(hdr.toByteArray(), StandardCharsets.US_ASCII);
        if (!resp.contains("101")) {
            s.close();
            throw new Exception("WebSocket rejected: " + resp.split("\r\n")[0]);
        }

        final Socket activeSock = s;
        this.socket = activeSock;
        this.out = o;
        this.connected = true;
        listener.onState(TvRemoteClient.State.CONNECTED, "Connected · Samsung");
        activeSock.setSoTimeout(0);

        Thread reader = new Thread(() -> {
            try {
                while (connected && this.socket == activeSock) {
                    String msg = readWsText(in);
                    if (msg == null) break;
                    if (msg.isEmpty()) continue;
                    try {
                        JSONObject j = new JSONObject(msg);
                        String ev = j.optString("event", "");
                        if ("ms.channel.unauthorized".equals(ev)) {
                            connected = false;
                            listener.onState(TvRemoteClient.State.DISCONNECTED, "Tap ALLOW on Samsung TV");
                            break;
                        }
                        JSONObject data = j.optJSONObject("data");
                        if (data != null && data.has("token")) {
                            String tok = data.optString("token", "");
                            if (!tok.isEmpty()) listener.onTokenReceived(tok);
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {
            } finally {
                if (this.socket == activeSock) {
                    connected = false;
                    listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung disconnected");
                }
            }
        }, "samsung-ws-reader");
        reader.setDaemon(true);
        reader.start();
    }

    public void sendKey(int keyCode) {
        String key;
        if (keyCode == RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE) {
            key = assumePlaying ? "KEY_PAUSE" : "KEY_PLAY";
            assumePlaying = !assumePlaying;
        } else if (keyCode == RemoteKeyCode.KEYCODE_MEDIA_PLAY) {
            key = "KEY_PLAY";
            assumePlaying = true;
        } else if (keyCode == RemoteKeyCode.KEYCODE_MEDIA_PAUSE) {
            key = "KEY_PAUSE";
            assumePlaying = false;
        } else {
            key = mapKey(keyCode);
        }
        if (key == null) return;
        exec.execute(() -> {
            try {
                String json = "{\"method\":\"ms.remote.control\",\"params\":{"
                        + "\"Cmd\":\"Click\",\"DataOfCmd\":\"" + key + "\","
                        + "\"Option\":\"false\",\"TypeOfRemote\":\"SendRemoteKey\"}}";
                sendWsText(json);
            } catch (Exception e) {
                disconnect();
                listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung disconnected");
            }
        });
    }

    /** Sends text to Samsung Tizen TV keyboard fields via SendInputString (Base64 UTF-8). */
    public void sendText(String text) {
        if (text == null || text.isEmpty()) return;
        exec.execute(() -> {
            try {
                String b64 = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                String json = "{\"method\":\"ms.remote.control\",\"params\":{"
                        + "\"Cmd\":\"" + b64 + "\",\"DataOfCmd\":\"base64\","
                        + "\"TypeOfRemote\":\"SendInputString\"}}";
                sendWsText(json);
            } catch (Exception e) {
                disconnect();
                listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung disconnected");
            }
        });
    }

    /**
     * Coalesced Samsung Tizen mouse/pointer move command.
     * Note: On 2024 Tizen models (QA55Q60DAULXL), ProcessInputDevice is silently accepted
     * with no ACK and only shows a pointer inside supported apps (e.g. Samsung Internet).
     */
    public void moveCursor(int x, int y) {
        pendingMoveX = Math.max(0, Math.min(screenWidth, x));
        pendingMoveY = Math.max(0, Math.min(screenHeight, y));
        if (moveFlushScheduled.compareAndSet(false, true)) {
            exec.execute(() -> {
                moveFlushScheduled.set(false);
                int px = pendingMoveX;
                int py = pendingMoveY;
                try {
                    String json = "{\"method\":\"ms.remote.control\",\"params\":{"
                            + "\"Cmd\":\"Move\",\"Position\":{\"x\":" + px + ",\"y\":" + py
                            + ",\"Time\":\"" + System.currentTimeMillis() + "\"},"
                            + "\"TypeOfRemote\":\"ProcessInputDevice\"}}";
                    sendWsText(json);
                } catch (Exception e) {
                    disconnect();
                    listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung disconnected");
                }
            });
        }
    }

    public void leftClick() {
        exec.execute(() -> {
            try {
                String json = "{\"method\":\"ms.remote.control\",\"params\":{"
                        + "\"Cmd\":\"LeftClick\",\"TypeOfRemote\":\"ProcessInputDevice\"}}";
                sendWsText(json);
            } catch (Exception e) {
                disconnect();
                listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung disconnected");
            }
        });
    }

    public void rightClick() {
        sendKey(RemoteKeyCode.KEYCODE_BACK);
    }

    public void scroll(int wheelSteps) {
        if (wheelSteps == 0) return;
        sendKey(wheelSteps > 0 ? RemoteKeyCode.KEYCODE_DPAD_UP : RemoteKeyCode.KEYCODE_DPAD_DOWN);
    }

    /** Queries known + user-added Samsung apps via unauthenticated REST :8001/api/v2/applications/<id>. */
    public void queryInstalledKnownApps(AppsCallback cb) {
        queryInstalledKnownApps(null, cb);
    }

    public void queryInstalledKnownApps(List<String[]> customApps, AppsCallback cb) {
        final String host = activeHost;
        if (host == null || host.isEmpty()) {
            cb.onApps(new ArrayList<>());
            return;
        }
        restExec.execute(() -> {
            List<SamsungApp> out = new ArrayList<>();
            java.util.Set<String> seenIds = new java.util.HashSet<>();
            java.util.Set<String> seenNames = new java.util.HashSet<>();
            List<String[]> all = new ArrayList<>();
            Collections.addAll(all, KNOWN_APPS);
            if (customApps != null) all.addAll(customApps);
            for (String[] entry : all) {
                if (entry == null || entry.length < 2) continue;
                String appId = entry[0].trim();
                String fallbackName = entry[1].trim();
                if (appId.isEmpty() || seenIds.contains(appId) || seenNames.contains(fallbackName)) continue;
                String resp = httpGetSafe("http://" + host + ":8001/api/v2/applications/" + appId, false, 1500);
                if (resp != null && !resp.isEmpty()) {
                    try {
                        JSONObject j = new JSONObject(resp);
                        String nm = j.optString("name", fallbackName);
                        boolean running = j.optBoolean("running", false);
                        seenIds.add(appId);
                        seenNames.add(fallbackName);
                        out.add(new SamsungApp(appId, nm, running));
                    } catch (Exception ignored) {}
                }
            }
            cb.onApps(out);
        });
    }

    /** Launches a Samsung Tizen app by ID or deep-link keyword using REST POST :8001/api/v2/applications/<id>. */
    public void launchApp(String target) {
        final String host = activeHost;
        if (host == null || host.isEmpty() || target == null || target.isEmpty()) return;
        restExec.execute(() -> {
            String[] candidates = resolveSamsungAppIds(target);
            for (String appId : candidates) {
                if (httpPostSafe("http://" + host + ":8001/api/v2/applications/" + appId, 2500)) {
                    return;
                }
            }
        });
    }

    private static String[] resolveSamsungAppIds(String target) {
        String low = target.toLowerCase();
        if (low.contains("youtube")) return new String[]{"111299001912"};
        if (low.contains("netflix")) return new String[]{"3201907018807", "11101200001"};
        if (low.contains("primevideo") || low.contains("prime")) return new String[]{"3201910019365", "3201512006785"};
        if (low.contains("spotify")) return new String[]{"3201606009684"};
        if (low.contains("apple")) return new String[]{"3201807016597"};
        if (low.contains("hotstar")) return new String[]{"3201710014981", "3202006020991"};
        if (low.contains("zee5")) return new String[]{"3201905018432"};
        if (low.contains("sonyliv")) return new String[]{"3201910019388"};
        return new String[]{target};
    }

    private static String httpGetSafe(String urlStr, boolean trustAllTls, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            if (trustAllTls && conn instanceof HttpsURLConnection) {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, TRUST_ALL, RNG);
                HttpsURLConnection hc = (HttpsURLConnection) conn;
                hc.setSSLSocketFactory(ctx.getSocketFactory());
                hc.setHostnameVerifier((h, s) -> true);
            }
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean httpPostSafe(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setFixedLengthStreamingMode(0);
            conn.setDoOutput(true);
            int code = conn.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void sendWsText(String text) throws Exception {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        byte[] mask = new byte[4];
        RNG.nextBytes(mask);
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x81);
        if (payload.length < 126) {
            frame.write(0x80 | payload.length);
        } else {
            frame.write(0x80 | 126);
            frame.write((payload.length >>> 8) & 0xFF);
            frame.write(payload.length & 0xFF);
        }
        frame.write(mask);
        for (int i = 0; i < payload.length; i++) {
            frame.write(payload[i] ^ mask[i & 3]);
        }
        synchronized (writeLock) {
            OutputStream o = this.out;
            if (o != null) {
                o.write(frame.toByteArray());
                o.flush();
            }
        }
    }

    private void sendWsPong(byte[] payload) {
        try {
            byte[] mask = new byte[4];
            RNG.nextBytes(mask);
            int pLen = Math.min(payload.length, 125);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x8A);
            frame.write(0x80 | pLen);
            frame.write(mask);
            for (int i = 0; i < pLen; i++) frame.write(payload[i] ^ mask[i & 3]);
            synchronized (writeLock) {
                OutputStream o = this.out;
                if (o != null) {
                    o.write(frame.toByteArray());
                    o.flush();
                }
            }
        } catch (Exception ignored) {}
    }

    private String readWsText(InputStream in) throws Exception {
        int b1 = in.read();
        if (b1 < 0) return null;
        int opcode = b1 & 0x0F;
        int b2 = in.read();
        if (b2 < 0) return null;
        long len = b2 & 0x7F;
        if (len == 126) {
            len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) len = (len << 8) | (in.read() & 0xFF);
        }
        if (opcode == 8) return null;

        int keep = (int) Math.min(len, 65536);
        byte[] data = new byte[keep];
        int off = 0;
        while (off < keep) {
            int n = in.read(data, off, keep - off);
            if (n < 0) return null;
            off += n;
        }
        long extra = len - keep;
        byte[] sink = new byte[1024];
        while (extra > 0) {
            int n = in.read(sink, 0, (int) Math.min(extra, sink.length));
            if (n < 0) return null;
            extra -= n;
        }
        if (opcode == 9) {
            sendWsPong(data);
            return "";
        }
        return opcode == 1 ? new String(data, StandardCharsets.UTF_8) : "";
    }

    public void disconnect() {
        connected = false;
        moveFlushScheduled.set(false);
        Socket s = socket;
        socket = null;
        out = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    public void shutdown() {
        disconnect();
        exec.shutdownNow();
        restExec.shutdownNow();
    }

    private static String mapKey(int code) {
        switch (code) {
            case RemoteKeyCode.KEYCODE_DPAD_UP: return "KEY_UP";
            case RemoteKeyCode.KEYCODE_DPAD_DOWN: return "KEY_DOWN";
            case RemoteKeyCode.KEYCODE_DPAD_LEFT: return "KEY_LEFT";
            case RemoteKeyCode.KEYCODE_DPAD_RIGHT: return "KEY_RIGHT";
            case RemoteKeyCode.KEYCODE_DPAD_CENTER:
            case RemoteKeyCode.KEYCODE_ENTER: return "KEY_ENTER";
            case RemoteKeyCode.KEYCODE_BACK: return "KEY_RETURN";
            case RemoteKeyCode.KEYCODE_DEL: return "KEY_BACKSPACE";
            case RemoteKeyCode.KEYCODE_HOME: return "KEY_HOME";
            case RemoteKeyCode.KEYCODE_MENU: return "KEY_MENU";
            case RemoteKeyCode.KEYCODE_POWER: return "KEY_POWER";
            case RemoteKeyCode.KEYCODE_VOLUME_UP: return "KEY_VOLUP";
            case RemoteKeyCode.KEYCODE_VOLUME_DOWN: return "KEY_VOLDOWN";
            case RemoteKeyCode.KEYCODE_VOLUME_MUTE: return "KEY_MUTE";
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE:
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY: return "KEY_PLAY";
            case RemoteKeyCode.KEYCODE_MEDIA_PAUSE: return "KEY_PAUSE";
            case RemoteKeyCode.KEYCODE_MEDIA_REWIND: return "KEY_REWIND";
            case RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD: return "KEY_FF";
            case RemoteKeyCode.KEYCODE_TV_INPUT: return "KEY_SOURCE";
            case RemoteKeyCode.KEYCODE_SEARCH: return "KEY_SEARCH";
            default: return null;
        }
    }
}
