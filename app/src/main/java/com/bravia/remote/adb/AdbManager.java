package com.bravia.remote.adb;

import android.content.Context;

import com.bravia.remote.AppPrefs;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Process-wide singleton managing the lazy ADB-over-TCP session to the TV.
 * Never blocks the UI thread while handshaking or awaiting TV authorization.
 */
public final class AdbManager {
    private static final ExecutorService EXEC = Executors.newCachedThreadPool();
    private static final Object CONNECT_LOCK = new Object();

    private static volatile AdbClient client = new AdbClient();
    private static volatile String connectedHost = "";
    private static volatile AdbKey cachedKey;
    private static volatile boolean recordingActive = false;
    private static volatile String activeRecordPath = "";
    private static volatile long recordStartMs = 0;

    public interface ConnectCallback {
        void onAwaitingApproval();
        void onConnected(AdbClient adb);
        void onError(String message);
    }

    private AdbManager() {}

    /** Lock-free check safe to call on the main/UI thread at any time. */
    public static boolean isConnected() {
        AdbClient c = client;
        return c != null && c.isConnected();
    }

    public static boolean isRecording() {
        return recordingActive;
    }

    public static String getActiveRecordPath() {
        return activeRecordPath;
    }

    public static long getRecordStartMs() {
        return recordStartMs;
    }

    public static void setRecording(boolean active, String path) {
        recordingActive = active;
        activeRecordPath = path == null ? "" : path;
        recordStartMs = active ? System.currentTimeMillis() : 0;
    }

    public static void runAsync(Runnable r) {
        EXEC.execute(r);
    }

    public static void ensureConnected(Context context, ConnectCallback cb) {
        final Context appCtx = context.getApplicationContext();
        final String host = new AppPrefs(appCtx).getActiveHost();
        if (host.isEmpty()) {
            cb.onError("No TV IP configured");
            return;
        }
        EXEC.execute(() -> {
            try {
                AdbClient c;
                synchronized (CONNECT_LOCK) {
                    AdbClient cur = client;
                    if (cur != null && cur.isConnected() && host.equals(connectedHost)) {
                        c = cur;
                    } else {
                        if (cur != null) cur.close();
                        if (cachedKey == null) cachedKey = AdbKey.loadOrCreate(appCtx);
                        AdbClient next = new AdbClient();
                        client = next;
                        next.connect(host, AdbClient.DEFAULT_PORT, cachedKey, cb::onAwaitingApproval);
                        connectedHost = host;
                        c = next;
                    }
                }
                cb.onConnected(c);
            } catch (Exception e) {
                AdbClient cur = client;
                if (cur != null) cur.close();
                connectedHost = "";
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                cb.onError(msg);
            }
        });
    }

    public static void disconnect() {
        AdbClient cur = client;
        if (cur != null) cur.close();
        connectedHost = "";
    }

    /** Runs a shell command with one automatic reconnect if the socket went stale. */
    public static String shellWithRetry(Context context, String command, long timeoutMs) throws Exception {
        final Context appCtx = context.getApplicationContext();
        final String host = new AppPrefs(appCtx).getActiveHost();
        for (int attempt = 0; attempt < 2; attempt++) {
            AdbClient c;
            synchronized (CONNECT_LOCK) {
                AdbClient cur = client;
                if (cur != null && cur.isConnected() && host.equals(connectedHost)) {
                    c = cur;
                } else {
                    if (cur != null) cur.close();
                    if (cachedKey == null) cachedKey = AdbKey.loadOrCreate(appCtx);
                    AdbClient next = new AdbClient();
                    client = next;
                    next.connect(host, AdbClient.DEFAULT_PORT, cachedKey, null);
                    connectedHost = host;
                    c = next;
                }
            }
            try {
                return c.shell(command, timeoutMs);
            } catch (Exception e) {
                if (attempt == 0) {
                    disconnect();
                    continue;
                }
                throw e;
            }
        }
        throw new Exception("ADB unavailable");
    }

    public static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
