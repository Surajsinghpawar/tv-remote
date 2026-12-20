package com.bravia.remote.tv;

import android.util.Base64;

import com.bravia.remote.proto.RemoteKeyCode;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Zero-dependency RFC 6455 WebSocket remote client for Samsung Tizen TVs (2016+).
 * Connects to wss://<ip>:8002 (preferred, token auth) with ws://<ip>:8001 fallback.
 */
public final class SamsungClient {
    public interface Listener {
        void onState(TvRemoteClient.State state, String detail);
        void onTokenReceived(String token);
    }

    private final Listener listener;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Object writeLock = new Object();
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile boolean connected = false;

    public SamsungClient(Listener listener) {
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected && socket != null && !socket.isClosed();
    }

    public void connect(String host, String savedToken) {
        disconnect();
        if (host == null || host.trim().isEmpty()) {
            listener.onState(TvRemoteClient.State.DISCONNECTED, "No IP set");
            return;
        }
        listener.onState(TvRemoteClient.State.CONNECTING, "Samsung · " + host);
        exec.execute(() -> {
            String appNameB64 = Base64.encodeToString("Universal TV Remote".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String path = "/api/v2/channels/samsung.remote.control?name=" + appNameB64
                    + (savedToken != null && !savedToken.isEmpty() ? "&token=" + savedToken : "");
            try {
                openWs(host.trim(), 8002, true, path);
            } catch (Exception e1) {
                try {
                    openWs(host.trim(), 8001, false, path);
                } catch (Exception e2) {
                    connected = false;
                    listener.onState(TvRemoteClient.State.DISCONNECTED, "Samsung TV unreachable");
                }
            }
        });
    }

    private void openWs(String host, int port, boolean tls, String path) throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), 4500);
        raw.setSoTimeout(30000);
        Socket s = raw;
        if (tls) {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, new SecureRandom());
            SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
            ssl.startHandshake();
            s = ssl;
        }

        byte[] keyBytes = new byte[16];
        new SecureRandom().nextBytes(keyBytes);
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
        int prev = -1, cur;
        int state = 0;
        while ((cur = in.read()) >= 0) {
            hdr.write(cur);
            if (state == 0 && cur == '\r') state = 1;
            else if (state == 1 && cur == '\n') state = 2;
            else if (state == 2 && cur == '\r') state = 3;
            else if (state == 3 && cur == '\n') break;
            else state = 0;
            prev = cur;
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

        // Read loop to capture Samsung pairing token & detect disconnects
        Thread reader = new Thread(() -> {
            try {
                while (connected && this.socket == activeSock) {
                    String msg = readWsText(in);
                    if (msg == null) break;
                    if (msg.contains("\"token\"")) {
                        try {
                            JSONObject j = new JSONObject(msg);
                            String tok = j.optJSONObject("data") != null ? j.getJSONObject("data").optString("token") : "";
                            if (!tok.isEmpty()) listener.onTokenReceived(tok);
                        } catch (Exception ignored) {}
                    }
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

    private volatile boolean assumePlaying = true;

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

    /** Sends Samsung Tizen mouse/pointer move command (supported on Tizen models with cursor API). */
    public void moveCursor(int x, int y) {
        exec.execute(() -> {
            try {
                String json = "{\"method\":\"ms.remote.control\",\"params\":{"
                        + "\"Cmd\":\"Move\",\"Position\":{\"x\":" + x + ",\"y\":" + y + ",\"Time\":\"" + System.currentTimeMillis() + "\"},"
                        + "\"TypeOfRemote\":\"ProcessInputDevice\"}}";
                sendWsText(json);
            } catch (Exception ignored) {}
        });
    }

    public void leftClick() {
        exec.execute(() -> {
            try {
                String json = "{\"method\":\"ms.remote.control\",\"params\":{"
                        + "\"Cmd\":\"LeftClick\",\"TypeOfRemote\":\"ProcessInputDevice\"}}";
                sendWsText(json);
            } catch (Exception ignored) {}
        });
    }

    public void rightClick() {
        sendKey(RemoteKeyCode.KEYCODE_BACK);
    }

    public void scroll(int wheelSteps) {
        if (wheelSteps == 0) return;
        sendKey(wheelSteps > 0 ? RemoteKeyCode.KEYCODE_DPAD_UP : RemoteKeyCode.KEYCODE_DPAD_DOWN);
    }

    private void sendWsText(String text) throws Exception {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x81); // FIN + text frame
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
            new SecureRandom().nextBytes(mask);
            int pLen = Math.min(payload.length, 125);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x8A); // FIN + PONG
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
        if (opcode == 8) return null; // close

        int keep = (int) Math.min(len, 65536);
        byte[] data = new byte[keep];
        int off = 0;
        while (off < keep) {
            int n = in.read(data, off, keep - off);
            if (n < 0) return null;
            off += n;
        }
        // Drain any remaining bytes beyond 64KB so the WebSocket stream stays aligned
        long extra = len - keep;
        byte[] sink = new byte[1024];
        while (extra > 0) {
            int n = in.read(sink, 0, (int) Math.min(extra, sink.length));
            if (n < 0) return null;
            extra -= n;
        }
        if (opcode == 9) { // PING -> respond PONG
            sendWsPong(data);
            return "";
        }
        return opcode == 1 ? new String(data, StandardCharsets.UTF_8) : "";
    }

    public void disconnect() {
        connected = false;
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
    }

    private static String mapKey(int code) {
        switch (code) {
            case RemoteKeyCode.KEYCODE_DPAD_UP: return "KEY_UP";
            case RemoteKeyCode.KEYCODE_DPAD_DOWN: return "KEY_DOWN";
            case RemoteKeyCode.KEYCODE_DPAD_LEFT: return "KEY_LEFT";
            case RemoteKeyCode.KEYCODE_DPAD_RIGHT: return "KEY_RIGHT";
            case RemoteKeyCode.KEYCODE_DPAD_CENTER: return "KEY_ENTER";
            case RemoteKeyCode.KEYCODE_BACK: return "KEY_RETURN";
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
