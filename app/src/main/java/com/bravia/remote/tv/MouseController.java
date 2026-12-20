package com.bravia.remote.tv;

import android.content.Context;

import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TRUE OS-level virtual USB mouse for Sony BRAVIA VU31 (Google TV 14, Realtek SoC).
 * Verified live against /system/bin/uinput on BRAVIA_VU31:
 *   - Uses `exec:uinput -` (raw stdin, no PTY mangling)
 *   - Registers numeric UI_SET_EVBIT(100), UI_SET_KEYBIT(101), UI_SET_RELBIT(102)
 *   - Android InputManager mounts a real CURSOR device -> native white mouse arrow!
 *   - Smooth relative glide (REL_X/REL_Y), Left Click (BTN_LEFT), Right Click (BTN_RIGHT),
 *     and native Scroll Wheel (REL_WHEEL).
 */
public final class MouseController {
    private static final String REGISTER_JSON =
            "{\"id\":1,\"command\":\"register\",\"name\":\"BRAVIA Remote Mouse\","
                    + "\"vid\":6353,\"pid\":20479,\"bus\":\"usb\","
                    + "\"configuration\":["
                    + "{\"type\":100,\"data\":[1,2]},"
                    + "{\"type\":102,\"data\":[0,1,8]},"
                    + "{\"type\":101,\"data\":[272,273]}"
                    + "]}\n"
                    + "{\"id\":1,\"command\":\"delay\",\"duration\":450}\n"
                    + "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,2,2,1,2,0,0,0]}\n"
                    + "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,-2,2,1,-2,0,0,0]}\n";

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Context appContext;
    private volatile AdbClient.Stream uinputStream;
    private volatile AdbClient.Stream fallbackShell;
    private volatile boolean useFallback = false;
    private volatile boolean registered = false;
    private volatile boolean connecting = false;
    private volatile float normX = 0.5f;
    private volatile float normY = 0.5f;
    private final AtomicInteger pendingDx = new AtomicInteger(0);
    private final AtomicInteger pendingDy = new AtomicInteger(0);
    private final AtomicBoolean moveFlushScheduled = new AtomicBoolean(false);

    public interface StatusListener {
        void onMouseStatus(boolean ready, String detail);
    }

    private StatusListener statusListener;

    public MouseController(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void setStatusListener(StatusListener listener) {
        this.statusListener = listener;
    }

    public float getNormX() { return normX; }
    public float getNormY() { return normY; }
    public boolean isReady() { return registered && uinputStream != null; }

    public void warmUp() {
        exec.execute(this::ensureUinput);
    }

    public void moveByNorm(float dxNorm, float dyNorm) {
        normX = Math.max(0f, Math.min(1f, normX + dxNorm));
        normY = Math.max(0f, Math.min(1f, normY + dyNorm));
        int dx = Math.round(dxNorm * 1450f);
        int dy = Math.round(dyNorm * 860f);
        if (dx == 0 && Math.abs(dxNorm) > 0.0005f) dx = dxNorm > 0 ? 1 : -1;
        if (dy == 0 && Math.abs(dyNorm) > 0.0005f) dy = dyNorm > 0 ? 1 : -1;
        if (dx == 0 && dy == 0) return;
        moveByPixels(dx, dy);
    }

    public void moveByPixels(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        normX = Math.max(0f, Math.min(1f, normX + (dx / 1450f)));
        normY = Math.max(0f, Math.min(1f, normY + (dy / 860f)));
        if (useFallback) return; // Fallback uses virtual pad cursor + tap coordinates
        // Coalesce high-frequency finger moves so Wi-Fi round-trips never queue-stall clicks!
        pendingDx.addAndGet(dx);
        pendingDy.addAndGet(dy);
        if (moveFlushScheduled.compareAndSet(false, true)) {
            exec.execute(this::flushPendingMoves);
        }
    }

    private void flushPendingMoves() {
        moveFlushScheduled.set(false);
        int dx = pendingDx.getAndSet(0);
        int dy = pendingDy.getAndSet(0);
        if (dx == 0 && dy == 0) return;
        try {
            if (!ensureUinput()) return;
            AdbClient.Stream s = uinputStream;
            if (s != null) {
                String json = "{\"id\":1,\"command\":\"inject\",\"events\":[2,0," + dx + ",2,1," + dy + ",0,0,0]}\n";
                s.write(json.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            close();
            notifyStatus(false, "Mouse disconnected — retrying…");
        }
    }

    public void leftClick() {
        if (useFallback) {
            int px = Math.round(normX * 1920f);
            int py = Math.round(normY * 1080f);
            sendFallback("input tap " + px + " " + py + "\n");
            return;
        }
        sendJson("{\"id\":1,\"command\":\"inject\",\"events\":[1,272,1,0,0,0]}\n"
                + "{\"id\":1,\"command\":\"delay\",\"duration\":80}\n"
                + "{\"id\":1,\"command\":\"inject\",\"events\":[1,272,0,0,0,0]}\n");
    }

    public void rightClick() {
        if (useFallback) {
            sendFallback("input keyevent 4\n");
            return;
        }
        sendJson("{\"id\":1,\"command\":\"inject\",\"events\":[1,273,1,0,0,0]}\n"
                + "{\"id\":1,\"command\":\"delay\",\"duration\":70}\n"
                + "{\"id\":1,\"command\":\"inject\",\"events\":[1,273,0,0,0,0]}\n");
    }

    public void scroll(int wheelSteps) {
        if (wheelSteps == 0) return;
        if (useFallback) {
            int y1 = 540;
            int y2 = Math.max(120, Math.min(960, y1 + wheelSteps * 90));
            sendFallback("input touchscreen swipe 960 " + y1 + " 960 " + y2 + " 180\n");
            return;
        }
        sendJson("{\"id\":1,\"command\":\"inject\",\"events\":[2,8," + wheelSteps + ",0,0,0]}\n");
    }

    public void center() {
        normX = 0.5f;
        normY = 0.5f;
        // Slam to top-left corner, then glide back to center of 1920x1080
        sendJson("{\"id\":1,\"command\":\"inject\",\"events\":[2,0,-2500,2,1,-1600,0,0,0]}\n"
                + "{\"id\":1,\"command\":\"delay\",\"duration\":30}\n"
                + "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,960,2,1,540,0,0,0]}\n");
    }

    public void close() {
        registered = false;
        useFallback = false;
        pendingDx.set(0);
        pendingDy.set(0);
        moveFlushScheduled.set(false);
        final AdbClient.Stream s = uinputStream;
        uinputStream = null;
        final AdbClient.Stream f = fallbackShell;
        fallbackShell = null;
        if (s != null) {
            // Park cursor off-screen, unregister uinput device, and close stream on background thread
            // so the white TV arrow vanishes immediately when switching back to D-pad / Trackpad.
            exec.execute(() -> {
                try {
                    String teardown = "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,3000,2,1,2000,0,0,0]}\n"
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":20}\n"
                            + "{\"id\":1,\"command\":\"unregister\"}\n";
                    s.write(teardown.getBytes(StandardCharsets.UTF_8));
                    Thread.sleep(60);
                } catch (Exception ignored) {}
                try { s.close(); } catch (Exception ignored) {}
                try {
                    AdbManager.shellWithRetry(appContext, "pkill -f 'uinput -' 2>/dev/null || true", 1500);
                } catch (Exception ignored) {}
            });
        }
        if (f != null) {
            exec.execute(() -> { try { f.close(); } catch (Exception ignored) {} });
        }
    }

    public void shutdown() {
        close();
        exec.shutdownNow();
    }

    private void sendFallback(String cmd) {
        exec.execute(() -> {
            try {
                if (!ensureUinput()) return;
                AdbClient.Stream f = fallbackShell;
                if (f != null) f.write(cmd.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                close();
            }
        });
    }

    private void sendJson(String json) {
        exec.execute(() -> {
            try {
                if (!ensureUinput()) return;
                AdbClient.Stream s = uinputStream;
                if (s != null) {
                    s.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                close();
                notifyStatus(false, "Mouse disconnected — retrying…");
            }
        });
    }

    private boolean ensureUinput() {
        if (registered && uinputStream != null) return true;
        if (connecting) return false;
        connecting = true;
        try {
            final Object lock = new Object();
            final AdbClient[] holder = {null};
            final String[] err = {null};

            AdbManager.ensureConnected(appContext, new AdbManager.ConnectCallback() {
                @Override public void onAwaitingApproval() {
                    err[0] = "Tap ALLOW on TV screen";
                    synchronized (lock) { lock.notifyAll(); }
                }
                @Override public void onConnected(AdbClient adb) {
                    holder[0] = adb;
                    synchronized (lock) { lock.notifyAll(); }
                }
                @Override public void onError(String message) {
                    err[0] = message;
                    synchronized (lock) { lock.notifyAll(); }
                }
            });
            synchronized (lock) {
                if (holder[0] == null && err[0] == null) lock.wait(3500);
            }
            if (holder[0] == null) {
                notifyStatus(false, err[0] == null ? "ADB unavailable" : err[0]);
                return false;
            }

            String hasUinput = holder[0].shell("test -x /system/bin/uinput && echo YES || echo NO", 2500).trim();
            if (hasUinput.contains("YES")) {
                try {
                    AdbClient.Stream st = holder[0].openStream("exec:uinput -");
                    st.write(REGISTER_JSON.getBytes(StandardCharsets.UTF_8));
                    uinputStream = st;
                    useFallback = false;
                    registered = true;
                    notifyStatus(true, "Virtual TV Mouse Active");
                    return true;
                } catch (Exception ignored) {}
            }
            // Fallback for older Fire OS builds without /system/bin/uinput
            fallbackShell = holder[0].openStream("shell:");
            useFallback = true;
            registered = true;
            notifyStatus(true, "Touch Pointer Mode (tap pad to click)");
            return true;
        } catch (Exception e) {
            close();
            notifyStatus(false, "Mouse init failed: " + e.getMessage());
            return false;
        } finally {
            connecting = false;
        }
    }

    private void notifyStatus(boolean ready, String detail) {
        if (statusListener != null) statusListener.onMouseStatus(ready, detail);
    }
}
