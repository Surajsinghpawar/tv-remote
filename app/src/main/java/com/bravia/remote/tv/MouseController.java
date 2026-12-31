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
 * TRUE OS-level virtual USB mouse for Google TV / Android TV and Fire TV:
 *   1. `/system/bin/uinput -` (verified live on Sony BRAVIA VU31 / Google TV 14)
 *   2. `/system/bin/hid -`    (verified live on Amazon Fire TV AFTMA08C15 / Fire OS 8.1.8.6 / Android 11)
 *   3. `shell:` fallback (`input tap` / `input swipe`) only if neither binary exists.
 *
 * IMPORTANT: teardown only unregisters/closes THIS controller's stream (never runs
 * `pkill -f 'uinput -'`, which previously killed FireTvClient's own HID stream).
 */
public final class MouseController {
    private static final String REGISTER_UINPUT_JSON =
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

    // Standard USB HID mouse descriptor (buttons 1B, dx 1B, dy 1B, wheel 1B)
    private static final String HID_MOUSE_DESCRIPTOR =
            "[5,1,9,2,161,1,9,1,161,0,"
                    + "5,9,25,1,41,3,21,0,37,1,149,3,117,1,129,2,"
                    + "149,1,117,5,129,1,"
                    + "5,1,9,48,9,49,9,56,21,129,37,127,117,8,149,3,129,6,"
                    + "192,192]";

    private static final String REGISTER_HID_JSON =
            "{\"id\":1,\"command\":\"register\",\"name\":\"TV Remote Mouse\","
                    + "\"vid\":6353,\"pid\":20483,\"bus\":\"usb\",\"descriptor\":" + HID_MOUSE_DESCRIPTOR + "}\n"
                    + "{\"id\":1,\"command\":\"delay\",\"duration\":400}\n"
                    + "{\"id\":1,\"command\":\"report\",\"report\":[0,2,2,0]}\n"
                    + "{\"id\":1,\"command\":\"report\",\"report\":[0,254,254,0]}\n";

    private enum Mode { NONE, UINPUT, HID, FALLBACK }

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Context appContext;
    private volatile AdbClient.Stream pointerStream;
    private volatile AdbClient.Stream fallbackShell;
    private volatile Mode mode = Mode.NONE;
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
    public boolean isReady() { return registered && pointerStream != null && !pointerStream.closed; }

    public void warmUp() {
        exec.execute(this::ensurePointer);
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
        if (mode == Mode.FALLBACK) return; // Fallback uses virtual pad cursor + tap coordinates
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
            if (!ensurePointer()) return;
            AdbClient.Stream s = pointerStream;
            if (s != null && !s.closed) {
                if (mode == Mode.HID) {
                    s.write(buildHidMoveJson(dx, dy).getBytes(StandardCharsets.UTF_8));
                } else if (mode == Mode.UINPUT) {
                    String json = "{\"id\":1,\"command\":\"inject\",\"events\":[2,0," + dx + ",2,1," + dy + ",0,0,0]}\n";
                    s.write(json.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            close();
            notifyStatus(false, "Mouse disconnected — retrying…");
        }
    }

    public void leftClick() {
        if (mode == Mode.FALLBACK) {
            int px = Math.round(normX * 1920f);
            int py = Math.round(normY * 1080f);
            sendFallback("input tap " + px + " " + py + "\n");
            return;
        }
        exec.execute(() -> {
            try {
                if (!ensurePointer()) return;
                AdbClient.Stream s = pointerStream;
                if (s == null || s.closed) return;
                if (mode == Mode.HID) {
                    s.write(("{\"id\":1,\"command\":\"report\",\"report\":[1,0,0,0]}\n"
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":60}\n"
                            + "{\"id\":1,\"command\":\"report\",\"report\":[0,0,0,0]}\n").getBytes(StandardCharsets.UTF_8));
                } else if (mode == Mode.UINPUT) {
                    s.write(("{\"id\":1,\"command\":\"inject\",\"events\":[1,272,1,0,0,0]}\n"
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":80}\n"
                            + "{\"id\":1,\"command\":\"inject\",\"events\":[1,272,0,0,0,0]}\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                close();
                notifyStatus(false, "Mouse disconnected — retrying…");
            }
        });
    }

    public void rightClick() {
        if (mode == Mode.FALLBACK) {
            sendFallback("input keyevent 4\n");
            return;
        }
        exec.execute(() -> {
            try {
                if (!ensurePointer()) return;
                AdbClient.Stream s = pointerStream;
                if (s == null || s.closed) return;
                if (mode == Mode.HID) {
                    s.write(("{\"id\":1,\"command\":\"report\",\"report\":[2,0,0,0]}\n"
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":60}\n"
                            + "{\"id\":1,\"command\":\"report\",\"report\":[0,0,0,0]}\n").getBytes(StandardCharsets.UTF_8));
                } else if (mode == Mode.UINPUT) {
                    s.write(("{\"id\":1,\"command\":\"inject\",\"events\":[1,273,1,0,0,0]}\n"
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":70}\n"
                            + "{\"id\":1,\"command\":\"inject\",\"events\":[1,273,0,0,0,0]}\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                close();
                notifyStatus(false, "Mouse disconnected — retrying…");
            }
        });
    }

    public void scroll(int wheelSteps) {
        if (wheelSteps == 0) return;
        if (mode == Mode.FALLBACK) {
            int y1 = 540;
            int y2 = Math.max(120, Math.min(960, y1 + wheelSteps * 90));
            sendFallback("input touchscreen swipe 960 " + y1 + " 960 " + y2 + " 180\n");
            return;
        }
        exec.execute(() -> {
            try {
                if (!ensurePointer()) return;
                AdbClient.Stream s = pointerStream;
                if (s == null || s.closed) return;
                if (mode == Mode.HID) {
                    int w = Math.max(-127, Math.min(127, wheelSteps)) & 0xFF;
                    s.write(("{\"id\":1,\"command\":\"report\",\"report\":[0,0,0," + w + "]}\n").getBytes(StandardCharsets.UTF_8));
                } else if (mode == Mode.UINPUT) {
                    s.write(("{\"id\":1,\"command\":\"inject\",\"events\":[2,8," + wheelSteps + ",0,0,0]}\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                close();
                notifyStatus(false, "Mouse disconnected — retrying…");
            }
        });
    }

    public void center() {
        normX = 0.5f;
        normY = 0.5f;
        exec.execute(() -> {
            try {
                if (!ensurePointer()) return;
                AdbClient.Stream s = pointerStream;
                if (s == null || s.closed) return;
                if (mode == Mode.HID) {
                    String json = buildHidMoveJson(-2500, -1600)
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":30}\n"
                            + buildHidMoveJson(960, 540);
                    s.write(json.getBytes(StandardCharsets.UTF_8));
                } else if (mode == Mode.UINPUT) {
                    String json = "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,-2500,2,1,-1600,0,0,0]}\n"
                            + "{\"id\":1,\"command\":\"delay\",\"duration\":30}\n"
                            + "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,960,2,1,540,0,0,0]}\n";
                    s.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                close();
            }
        });
    }

    public void close() {
        final Mode prevMode = mode;
        registered = false;
        mode = Mode.NONE;
        pendingDx.set(0);
        pendingDy.set(0);
        moveFlushScheduled.set(false);
        final AdbClient.Stream s = pointerStream;
        pointerStream = null;
        final AdbClient.Stream f = fallbackShell;
        fallbackShell = null;
        if (s != null) {
            exec.execute(() -> {
                try {
                    String teardown;
                    if (prevMode == Mode.HID) {
                        teardown = buildHidMoveJson(3000, 2000)
                                + "{\"id\":1,\"command\":\"delay\",\"duration\":20}\n"
                                + "{\"id\":1,\"command\":\"unregister\"}\n";
                    } else {
                        teardown = "{\"id\":1,\"command\":\"inject\",\"events\":[2,0,3000,2,1,2000,0,0,0]}\n"
                                + "{\"id\":1,\"command\":\"delay\",\"duration\":20}\n"
                                + "{\"id\":1,\"command\":\"unregister\"}\n";
                    }
                    s.write(teardown.getBytes(StandardCharsets.UTF_8));
                    Thread.sleep(60);
                } catch (Exception ignored) {}
                try { s.close(); } catch (Exception ignored) {}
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
                if (!ensurePointer()) return;
                AdbClient.Stream f = fallbackShell;
                if (f != null) f.write(cmd.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                close();
            }
        });
    }

    private boolean ensurePointer() {
        if (registered && (pointerStream != null && !pointerStream.closed || mode == Mode.FALLBACK)) return true;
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

            String probe = holder[0].shell(
                    "test -x /system/bin/uinput && echo UINPUT || true; "
                            + "test -x /system/bin/hid && echo HID || true", 2500);

            if (probe.contains("UINPUT")) {
                if (tryOpen(holder[0], "exec:/system/bin/uinput -", REGISTER_UINPUT_JSON, Mode.UINPUT)) {
                    notifyStatus(true, "Virtual TV Mouse Active");
                    return true;
                }
            }
            if (probe.contains("HID")) {
                if (tryOpen(holder[0], "exec:/system/bin/hid -", REGISTER_HID_JSON, Mode.HID)) {
                    notifyStatus(true, "Virtual TV Mouse Active (HID)");
                    return true;
                }
            }

            // Fallback only if neither /system/bin/uinput nor /system/bin/hid works
            fallbackShell = holder[0].openStream("shell:");
            mode = Mode.FALLBACK;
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

    private boolean tryOpen(AdbClient adb, String dest, String registerJson, Mode target) {
        AdbClient.Stream st = null;
        try {
            st = adb.openStream(dest);
            st.write(registerJson.getBytes(StandardCharsets.UTF_8));
            Thread.sleep(450);
            if (!st.closed) {
                pointerStream = st;
                mode = target;
                registered = true;
                return true;
            }
            st.close();
        } catch (Exception ignored) {
            if (st != null) {
                try { st.close(); } catch (Exception ignored2) {}
            }
        }
        return false;
    }

    private static String buildHidMoveJson(int totalDx, int totalDy) {
        StringBuilder sb = new StringBuilder();
        int remX = totalDx;
        int remY = totalDy;
        int guard = 0;
        while ((remX != 0 || remY != 0) && guard++ < 24) {
            int sx = Math.max(-127, Math.min(127, remX));
            int sy = Math.max(-127, Math.min(127, remY));
            remX -= sx;
            remY -= sy;
            sb.append("{\"id\":1,\"command\":\"report\",\"report\":[0,")
                    .append(sx & 0xFF).append(',').append(sy & 0xFF).append(",0]}\n");
        }
        return sb.toString();
    }

    private void notifyStatus(boolean ready, String detail) {
        if (statusListener != null) statusListener.onMouseStatus(ready, detail);
    }
}
