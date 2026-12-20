package com.bravia.remote.tv;

import android.content.Context;

import com.bravia.remote.proto.ProtoCodec;
import com.bravia.remote.proto.RemoteKeyCode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Persistent TLS client for Android TV Remote Protocol v2 (port 6466).
 * Handles configuration handshake, keep-alive pings, key injection, IME text,
 * app deep-link launch, volume/power telemetry, and graceful reconnect.
 */
public final class TvRemoteClient {
    public static final int REMOTE_PORT = 6466;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 18000;

    // Feature bitmask (matches tronikos/androidtvremote2 Feature IntFlag)
    private static final int FEAT_PING = 1;
    private static final int FEAT_KEY = 2;
    private static final int FEAT_IME = 4;
    private static final int FEAT_VOICE = 8;
    private static final int FEAT_POWER = 32;
    private static final int FEAT_VOLUME = 64;
    private static final int FEAT_APP_LINK = 512;
    private static final int WANTED_FEATURES = FEAT_PING | FEAT_KEY | FEAT_IME | FEAT_VOICE | FEAT_POWER | FEAT_VOLUME | FEAT_APP_LINK;

    public interface VoiceSessionCallback {
        void onVoiceReady(int sessionId);
    }

    private volatile VoiceSessionCallback voiceCallback;
    private volatile int activeVoiceSessionId = -1;

    public enum State {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        AUTH_REQUIRED
    }

    public interface Listener {
        void onStateChanged(State state, String detail);
        void onDeviceInfo(String vendor, String model);
        void onPowerChanged(boolean isOn);
        void onVolumeChanged(int level, int max, boolean muted);
        void onCurrentAppChanged(String appPackage);
        void onImeRequested(String currentText);
    }

    private final Context appContext;
    private final Listener listener;
    private final ExecutorService writeExec = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService reconnectExec = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean keepAlive = new AtomicBoolean(false);
    private final Object writeLock = new Object();

    private volatile String host = "";
    private volatile String fallbackHost = "";
    private volatile boolean triedFallback = false;
    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile Thread readerThread;
    private volatile ScheduledFuture<?> reconnectFuture;

    private volatile int activeFeatures = WANTED_FEATURES;
    private volatile int imeCounter = 0;
    private volatile int imeFieldCounter = 0;
    private volatile boolean hasImeCounter = false;
    private volatile boolean hasImeFieldCounter = false;
    private volatile State currentState = State.DISCONNECTED;
    private volatile boolean tvIsOn = false;
    private int reconnectAttempt = 0;

    public TvRemoteClient(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public State getState() {
        return currentState;
    }

    public boolean isConnected() {
        return currentState == State.CONNECTED;
    }

    public boolean isTvOn() {
        return tvIsOn;
    }

    public void connect(String primaryHost, String optionalFallbackHost) {
        this.host = primaryHost == null ? "" : primaryHost.trim();
        this.fallbackHost = optionalFallbackHost == null ? "" : optionalFallbackHost.trim();
        this.triedFallback = false;
        this.reconnectAttempt = 0;
        if (this.host.isEmpty()) {
            setState(State.DISCONNECTED, "No TV address set");
            return;
        }
        keepAlive.set(true);
        cancelReconnect();
        openSocket(this.host);
    }

    public void disconnect() {
        keepAlive.set(false);
        cancelReconnect();
        closeSocket();
        setState(State.DISCONNECTED, "Disconnected");
    }

    public void shutdown() {
        disconnect();
        writeExec.shutdownNow();
        reconnectExec.shutdownNow();
    }

    public void sendKey(int keyCode) {
        sendKey(keyCode, RemoteKeyCode.DIR_SHORT);
    }

    public void sendKey(int keyCode, int direction) {
        byte[] msg = new ProtoCodec.Writer()
                .writeMessage(10, new ProtoCodec.Writer()
                        .writeVarint(1, keyCode)
                        .writeVarint(2, direction))
                .toByteArray();
        sendAsync(msg);
    }

    public void sendText(String text) {
        if (text == null || text.isEmpty()) return;
        ProtoCodec.Writer imeObj = new ProtoCodec.Writer()
                .writeVarint(1, text.length())
                .writeVarint(2, text.length())
                .writeString(3, text);
        ProtoCodec.Writer editInfo = new ProtoCodec.Writer()
                .writeVarint(1, 1)
                .writeMessage(2, imeObj);
        ProtoCodec.Writer batch = new ProtoCodec.Writer()
                .writeVarint(1, imeCounter)
                .writeVarint(2, imeFieldCounter)
                .writeMessage(3, editInfo);
        byte[] msg = new ProtoCodec.Writer().writeMessage(21, batch).toByteArray();
        sendAsync(msg);
    }

    public void launchApp(String appLink) {
        if (appLink == null || appLink.isEmpty()) return;
        byte[] msg = new ProtoCodec.Writer()
                .writeMessage(90, new ProtoCodec.Writer().writeString(1, appLink))
                .toByteArray();
        sendAsync(msg);
    }

    // ---- Google TV Protocol v2 Voice Mic Streaming (8kHz 16-bit PCM mono) ----
    public void beginVoiceSearch(VoiceSessionCallback cb) {
        this.voiceCallback = cb;
        sendKey(RemoteKeyCode.KEYCODE_SEARCH, RemoteKeyCode.DIR_SHORT);
    }

    public void sendVoiceChunk(int sessionId, byte[] pcmBytes) {
        if (pcmBytes == null || pcmBytes.length == 0 || socket == null) return;
        int minChunk = 8 * 1024;
        int maxChunk = 20 * 1024;
        for (int off = 0; off < pcmBytes.length; off += maxChunk) {
            int len = Math.min(maxChunk, pcmBytes.length - off);
            byte[] slice = new byte[Math.max(minChunk, len)];
            System.arraycopy(pcmBytes, off, slice, 0, len);
            byte[] msg = new ProtoCodec.Writer()
                    .writeMessage(31, new ProtoCodec.Writer()
                            .writeVarint(1, sessionId)
                            .writeBytes(2, slice))
                    .toByteArray();
            sendAsync(msg);
        }
    }

    public void endVoiceSearch(int sessionId) {
        this.voiceCallback = null;
        if (sessionId < 0) sessionId = activeVoiceSessionId;
        activeVoiceSessionId = -1;
        if (sessionId < 0) return;
        byte[] msg = new ProtoCodec.Writer()
                .writeMessage(32, new ProtoCodec.Writer().writeVarint(1, sessionId))
                .toByteArray();
        sendAsync(msg);
    }

    private void openSocket(String targetHost) {
        closeSocket();
        setState(State.CONNECTING, targetHost);
        readerThread = new Thread(() -> runSession(targetHost), "bravia-remote-io");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void runSession(String targetHost) {
        try {
            SSLContext sslCtx = ClientIdentity.createSslContext(appContext);
            Socket raw = new Socket();
            raw.connect(new InetSocketAddress(targetHost, REMOTE_PORT), CONNECT_TIMEOUT_MS);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(READ_TIMEOUT_MS);

            SSLSocket ssl = (SSLSocket) sslCtx.getSocketFactory().createSocket(raw, targetHost, REMOTE_PORT, true);
            ssl.setUseClientMode(true);
            ssl.startHandshake();

            this.socket = ssl;
            this.out = ssl.getOutputStream();
            InputStream in = ssl.getInputStream();
            this.reconnectAttempt = 0;

            while (keepAlive.get() && this.socket == ssl) {
                byte[] frame = ProtoCodec.readFramed(in);
                handleFrame(frame);
            }
        } catch (SSLException e) {
            if (!keepAlive.get()) return;
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (m.contains("certificate") || m.contains("alert") || m.contains("handshake")
                    || m.contains("rejected") || m.contains("failure in ssl") || m.contains("protocol error")) {
                keepAlive.set(false);
                closeSocket();
                setState(State.AUTH_REQUIRED, "Pairing required");
                return;
            }
            handleDrop(targetHost, e);
        } catch (Exception e) {
            if (!keepAlive.get()) return;
            handleDrop(targetHost, e);
        }
    }

    private void handleDrop(String failedHost, Exception e) {
        closeSocket();
        if (!triedFallback && !fallbackHost.isEmpty() && !fallbackHost.equalsIgnoreCase(failedHost)) {
            triedFallback = true;
            setState(State.CONNECTING, "Trying " + fallbackHost + "…");
            openSocket(fallbackHost);
            return;
        }
        String reason = e.getMessage() == null ? "Offline" : e.getMessage();
        String lower = reason.toLowerCase();
        if (lower.contains("econnrefused") || lower.contains("timeout") || lower.contains("timed out")
                || lower.contains("ehostunreach") || lower.contains("enetunreach")) {
            reason = "TV unreachable (check power & Wi-Fi)";
        } else if (lower.contains("ssl=")) {
            reason = "Reconnect failed — tap to pair";
        }
        setState(State.DISCONNECTED, reason);
        scheduleReconnect();
    }

    private void handleFrame(byte[] data) throws IOException {
        ProtoCodec.Reader r = new ProtoCodec.Reader(data);
        while (r.hasNext()) {
            int tag = r.readTag();
            int fn = ProtoCodec.Reader.fieldNumber(tag);
            int wt = ProtoCodec.Reader.wireType(tag);
            switch (fn) {
                case 1: // remote_configure
                    handleConfigure(r.readNested());
                    break;
                case 2: // remote_set_active
                    r.skip(wt);
                    sendNow(new ProtoCodec.Writer()
                            .writeMessage(2, new ProtoCodec.Writer().writeVarint(1, activeFeatures))
                            .toByteArray());
                    break;
                case 3: // remote_error
                    r.skip(wt);
                    break;
                case 8: // remote_ping_request
                    handlePing(r.readNested());
                    break;
                case 20: // remote_ime_key_inject
                    handleImeKeyInject(r.readNested());
                    break;
                case 21: // remote_ime_batch_edit
                    handleImeBatchEdit(r.readNested());
                    break;
                case 22: // remote_ime_show_request
                    handleImeShow(r.readNested());
                    break;
                case 30: // remote_voice_begin
                    handleVoiceBegin(r.readNested());
                    break;
                case 40: // remote_start
                    handleStart(r.readNested());
                    break;
                case 50: // remote_set_volume_level
                    handleVolume(r.readNested());
                    break;
                default:
                    r.skip(wt);
                    break;
            }
        }
    }

    private void handleConfigure(ProtoCodec.Reader r) throws IOException {
        int serverFeatures = WANTED_FEATURES;
        String vendor = "";
        String model = "";
        while (r.hasNext()) {
            int tag = r.readTag();
            int fn = ProtoCodec.Reader.fieldNumber(tag);
            switch (fn) {
                case 1:
                    serverFeatures = (int) r.readVarint();
                    break;
                case 2: {
                    ProtoCodec.Reader info = r.readNested();
                    while (info.hasNext()) {
                        int it = info.readTag();
                        int ifn = ProtoCodec.Reader.fieldNumber(it);
                        if (ifn == 1) model = info.readString();
                        else if (ifn == 2) vendor = info.readString();
                        else info.skip(ProtoCodec.Reader.wireType(it));
                    }
                    break;
                }
                default:
                    r.skip(ProtoCodec.Reader.wireType(tag));
                    break;
            }
        }
        activeFeatures = WANTED_FEATURES & serverFeatures;
        if (activeFeatures == 0) activeFeatures = WANTED_FEATURES;
        listener.onDeviceInfo(vendor, model);

        ProtoCodec.Writer devInfo = new ProtoCodec.Writer()
                .writeVarint(3, 1)
                .writeString(4, "1")
                .writeString(5, "atvremote")
                .writeString(6, "1.0.0");
        byte[] reply = new ProtoCodec.Writer()
                .writeMessage(1, new ProtoCodec.Writer()
                        .writeVarint(1, activeFeatures)
                        .writeMessage(2, devInfo))
                .toByteArray();
        sendNow(reply);
    }

    private void handlePing(ProtoCodec.Reader r) throws IOException {
        long val1 = 0;
        while (r.hasNext()) {
            int tag = r.readTag();
            if (ProtoCodec.Reader.fieldNumber(tag) == 1) {
                val1 = r.readVarint();
            } else {
                r.skip(ProtoCodec.Reader.wireType(tag));
            }
        }
        byte[] pong = new ProtoCodec.Writer()
                .writeMessage(9, new ProtoCodec.Writer().writeVarint(1, val1))
                .toByteArray();
        sendNow(pong);
    }

    private void handleStart(ProtoCodec.Reader r) throws IOException {
        boolean started = false;
        while (r.hasNext()) {
            int tag = r.readTag();
            if (ProtoCodec.Reader.fieldNumber(tag) == 1) {
                started = r.readVarint() != 0;
            } else {
                r.skip(ProtoCodec.Reader.wireType(tag));
            }
        }
        tvIsOn = started;
        if (currentState != State.CONNECTED) {
            setState(State.CONNECTED, "Connected");
        }
        listener.onPowerChanged(started);
    }

    private void handleVolume(ProtoCodec.Reader r) throws IOException {
        int max = 100;
        int level = 0;
        boolean muted = false;
        while (r.hasNext()) {
            int tag = r.readTag();
            int fn = ProtoCodec.Reader.fieldNumber(tag);
            if (fn == 6) max = (int) r.readVarint();
            else if (fn == 7) level = (int) r.readVarint();
            else if (fn == 8) muted = r.readVarint() != 0;
            else r.skip(ProtoCodec.Reader.wireType(tag));
        }
        listener.onVolumeChanged(level, Math.max(1, max), muted);
    }

    private void handleImeKeyInject(ProtoCodec.Reader r) throws IOException {
        while (r.hasNext()) {
            int tag = r.readTag();
            int fn = ProtoCodec.Reader.fieldNumber(tag);
            if (fn == 1) {
                ProtoCodec.Reader app = r.readNested();
                while (app.hasNext()) {
                    int at = app.readTag();
                    int afn = ProtoCodec.Reader.fieldNumber(at);
                    if (afn == 1) {
                        imeCounter = (int) app.readVarint();
                        hasImeCounter = imeCounter != 0;
                    } else if (afn == 12) {
                        listener.onCurrentAppChanged(app.readString());
                    } else {
                        app.skip(ProtoCodec.Reader.wireType(at));
                    }
                }
            } else if (fn == 2) {
                ProtoCodec.Reader status = r.readNested();
                while (status.hasNext()) {
                    int st = status.readTag();
                    if (ProtoCodec.Reader.fieldNumber(st) == 1) {
                        imeFieldCounter = (int) status.readVarint();
                        hasImeFieldCounter = imeFieldCounter != 0;
                    } else {
                        status.skip(ProtoCodec.Reader.wireType(st));
                    }
                }
            } else {
                r.skip(ProtoCodec.Reader.wireType(tag));
            }
        }
    }

    private void handleImeBatchEdit(ProtoCodec.Reader r) throws IOException {
        while (r.hasNext()) {
            int tag = r.readTag();
            int fn = ProtoCodec.Reader.fieldNumber(tag);
            if (fn == 1 && !hasImeCounter) imeCounter = (int) r.readVarint();
            else if (fn == 2 && !hasImeFieldCounter) imeFieldCounter = (int) r.readVarint();
            else r.skip(ProtoCodec.Reader.wireType(tag));
        }
    }

    private void handleImeShow(ProtoCodec.Reader r) throws IOException {
        String value = "";
        while (r.hasNext()) {
            int tag = r.readTag();
            if (ProtoCodec.Reader.fieldNumber(tag) == 2) {
                ProtoCodec.Reader status = r.readNested();
                while (status.hasNext()) {
                    int st = status.readTag();
                    int sfn = ProtoCodec.Reader.fieldNumber(st);
                    if (sfn == 1) {
                        imeFieldCounter = (int) status.readVarint();
                        hasImeFieldCounter = true;
                    } else if (sfn == 2) {
                        value = status.readString();
                    } else {
                        status.skip(ProtoCodec.Reader.wireType(st));
                    }
                }
            } else {
                r.skip(ProtoCodec.Reader.wireType(tag));
            }
        }
        listener.onImeRequested(value);
    }

    private void handleVoiceBegin(ProtoCodec.Reader r) throws IOException {
        int sessionId = -1;
        while (r.hasNext()) {
            int tag = r.readTag();
            if (ProtoCodec.Reader.fieldNumber(tag) == 1) {
                sessionId = (int) r.readVarint();
            } else {
                r.skip(ProtoCodec.Reader.wireType(tag));
            }
        }
        if (sessionId >= 0) {
            activeVoiceSessionId = sessionId;
            // Reply RemoteVoiceBegin with same session_id as required by protocol v2
            byte[] ack = new ProtoCodec.Writer()
                    .writeMessage(30, new ProtoCodec.Writer().writeVarint(1, sessionId))
                    .toByteArray();
            sendNow(ack);
            VoiceSessionCallback cb = this.voiceCallback;
            if (cb != null) cb.onVoiceReady(sessionId);
        }
    }

    private void sendAsync(byte[] payload) {
        if (socket == null) return;
        writeExec.execute(() -> {
            try {
                sendNow(payload);
            } catch (Exception ignored) {}
        });
    }

    private void sendNow(byte[] payload) throws IOException {
        synchronized (writeLock) {
            OutputStream o = this.out;
            if (o != null) {
                ProtoCodec.writeFramed(o, payload);
            }
        }
    }

    private void scheduleReconnect() {
        if (!keepAlive.get()) return;
        cancelReconnect();
        long delaySec = Math.min(12, 2 + reconnectAttempt * 2L);
        reconnectAttempt++;
        reconnectFuture = reconnectExec.schedule(() -> {
            if (keepAlive.get() && !host.isEmpty()) {
                triedFallback = false;
                openSocket(host);
            }
        }, delaySec, TimeUnit.SECONDS);
    }

    private void cancelReconnect() {
        ScheduledFuture<?> f = reconnectFuture;
        if (f != null) f.cancel(false);
        reconnectFuture = null;
    }

    private void closeSocket() {
        SSLSocket s = socket;
        socket = null;
        out = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {}
        }
    }

    private void setState(State state, String detail) {
        this.currentState = state;
        listener.onStateChanged(state, detail);
    }

    /**
     * Quick one-shot key injection used by the Home Screen Widget and Quick Settings Tile.
     * Completes TLS handshake + RemoteConfigure + key send, then cleanly closes.
     */
    public static boolean sendOneShotKey(Context context, String host, int keyCode) {
        if (host == null || host.trim().isEmpty()) return false;
        SSLSocket ssl = null;
        try {
            SSLContext sslCtx = ClientIdentity.createSslContext(context);
            Socket raw = new Socket();
            raw.connect(new InetSocketAddress(host.trim(), REMOTE_PORT), 3500);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(3500);

            ssl = (SSLSocket) sslCtx.getSocketFactory().createSocket(raw, host.trim(), REMOTE_PORT, true);
            ssl.setUseClientMode(true);
            ssl.startHandshake();

            InputStream in = ssl.getInputStream();
            OutputStream o = ssl.getOutputStream();

            long deadline = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < deadline) {
                byte[] frame = ProtoCodec.readFramed(in);
                ProtoCodec.Reader r = new ProtoCodec.Reader(frame);
                while (r.hasNext()) {
                    int tag = r.readTag();
                    int fn = ProtoCodec.Reader.fieldNumber(tag);
                    int wt = ProtoCodec.Reader.wireType(tag);
                    if (fn == 1) {
                        r.skip(wt);
                        ProtoCodec.Writer devInfo = new ProtoCodec.Writer()
                                .writeVarint(3, 1)
                                .writeString(4, "1")
                                .writeString(5, "atvremote")
                                .writeString(6, "1.0.0");
                        ProtoCodec.writeFramed(o, new ProtoCodec.Writer()
                                .writeMessage(1, new ProtoCodec.Writer()
                                        .writeVarint(1, WANTED_FEATURES)
                                        .writeMessage(2, devInfo))
                                .toByteArray());
                    } else if (fn == 2) {
                        r.skip(wt);
                        ProtoCodec.writeFramed(o, new ProtoCodec.Writer()
                                .writeMessage(2, new ProtoCodec.Writer().writeVarint(1, WANTED_FEATURES))
                                .toByteArray());
                    } else if (fn == 40) {
                        r.skip(wt);
                        byte[] keyMsg = new ProtoCodec.Writer()
                                .writeMessage(10, new ProtoCodec.Writer()
                                        .writeVarint(1, keyCode)
                                        .writeVarint(2, RemoteKeyCode.DIR_SHORT))
                                .toByteArray();
                        ProtoCodec.writeFramed(o, keyMsg);
                        Thread.sleep(60);
                        return true;
                    } else {
                        r.skip(wt);
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        } finally {
            if (ssl != null) {
                try { ssl.close(); } catch (Exception ignored) {}
            }
        }
    }
}
