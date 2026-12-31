package com.bravia.remote.tv;

import android.content.Context;

import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;
import com.bravia.remote.proto.RemoteKeyCode;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Low-latency Amazon Fire TV driver over ADB-over-TCP (port 5555).
 *
 * Transport priority (auto-detected on connect):
 *   1. `/system/bin/uinput -`  (Fire OS / Android 12+ kernel virtual mouse + keyboard, ~5ms)
 *   2. `/system/bin/hid -`     (Verified live on Fire OS 8.1.8.6 / Android 11 AFTMA08C15:
 *                               mounts real USB HID Mouse + Keyboard + Consumer Control via /dev/uhid,
 *                               ~1-5ms latency AND real native white OS mouse cursor!)
 *   3. `shell:` `input keyevent` fallback (older Fire OS builds without uinput or hid)
 *
 * Mouse movement is coalesced via pendingDx/pendingDy so high-frequency drags/gyro
 * never queue-stall clicks or D-pad presses behind Wi-Fi ADB OKAY round-trips.
 */
public final class FireTvClient {
    // Linux evdev keycodes (for uinput mode)
    private static final int LINUX_KEY_BACKSPACE = 14;
    private static final int LINUX_KEY_ENTER = 28;
    private static final int LINUX_KEY_UP = 103;
    private static final int LINUX_KEY_LEFT = 105;
    private static final int LINUX_KEY_RIGHT = 106;
    private static final int LINUX_KEY_DOWN = 108;
    private static final int LINUX_KEY_MUTE = 113;
    private static final int LINUX_KEY_VOLUMEDOWN = 114;
    private static final int LINUX_KEY_VOLUMEUP = 115;
    private static final int LINUX_KEY_POWER = 116;
    private static final int LINUX_KEY_MENU = 139;
    private static final int LINUX_KEY_BACK = 158;
    private static final int LINUX_KEY_PLAYPAUSE = 164;
    private static final int LINUX_KEY_REWIND = 168;
    private static final int LINUX_KEY_HOMEPAGE = 172;
    private static final int LINUX_KEY_FASTFORWARD = 208;
    private static final int LINUX_KEY_SEARCH = 217;

    // USB HID Keyboard Usage IDs (Page 0x07, Report ID 2)
    private static final int HID_KBD_ENTER = 0x28;
    private static final int HID_KBD_BACKSPACE = 0x2A;
    private static final int HID_KBD_RIGHT = 0x4F;
    private static final int HID_KBD_LEFT = 0x50;
    private static final int HID_KBD_DOWN = 0x51;
    private static final int HID_KBD_UP = 0x52;
    private static final int HID_KBD_MENU = 0x65;
    private static final int HID_KBD_POWER = 0x66;

    // USB HID Consumer Control Usage IDs (Page 0x0C, Report ID 3)
    private static final int HID_CONS_POWER = 0x0030;
    private static final int HID_CONS_MENU = 0x0040;
    private static final int HID_CONS_GUIDE = 0x008D;
    private static final int HID_CONS_FF = 0x00B3;
    private static final int HID_CONS_REWIND = 0x00B4;
    private static final int HID_CONS_PLAYPAUSE = 0x00CD;
    private static final int HID_CONS_MUTE = 0x00E2;
    private static final int HID_CONS_VOL_UP = 0x00E9;
    private static final int HID_CONS_VOL_DOWN = 0x00EA;
    private static final int HID_CONS_SEARCH = 0x0221;
    private static final int HID_CONS_HOME = 0x0223;
    private static final int HID_CONS_BACK = 0x0224;

    private static final int HID_ID = 1;
    private static final int UINPUT_ID = 2;

    // Composite USB HID descriptor:
    //   Report ID 1: Mouse (buttons 1B, dx 1B, dy 1B, wheel 1B)
    //   Report ID 2: Keyboard (modifier 1B, reserved 1B, 6 keys 6B)
    //   Report ID 3: Consumer Control (16-bit usage 2B)
    public static final String HID_COMPOSITE_DESCRIPTOR =
            "["
                    // Mouse (Report ID 1)
                    + "5,1,9,2,161,1,133,1,9,1,161,0,"
                    + "5,9,25,1,41,3,21,0,37,1,149,3,117,1,129,2,"
                    + "149,1,117,5,129,1,"
                    + "5,1,9,48,9,49,9,56,21,129,37,127,117,8,149,3,129,6,"
                    + "192,192,"
                    // Keyboard (Report ID 2)
                    + "5,1,9,6,161,1,133,2,"
                    + "5,7,25,224,41,231,21,0,37,1,117,1,149,8,129,2,"
                    + "149,1,117,8,129,1,"
                    + "149,6,117,8,21,0,37,255,5,7,25,0,41,255,129,0,"
                    + "192,"
                    // Consumer Control (Report ID 3)
                    + "5,12,9,1,161,1,133,3,"
                    + "25,0,42,255,3,21,0,38,255,3,117,16,149,1,129,0,"
                    + "192"
                    + "]";

    private static final String REGISTER_HID_JSON =
            "{\"id\":" + HID_ID + ",\"command\":\"register\",\"name\":\"Universal Fire TV Remote\","
                    + "\"vid\":6353,\"pid\":20481,\"bus\":\"usb\",\"descriptor\":" + HID_COMPOSITE_DESCRIPTOR + "}\n"
                    + "{\"id\":" + HID_ID + ",\"command\":\"delay\",\"duration\":400}\n"
                    // Tiny relative nudge so Fire OS immediately wakes the white cursor
                    + "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,0,2,2,0]}\n"
                    + "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,0,254,254,0]}\n";

    private static final String REGISTER_UINPUT_JSON =
            "{\"id\":" + UINPUT_ID + ",\"command\":\"register\",\"name\":\"Universal Fire TV Remote\","
                    + "\"vid\":6353,\"pid\":20480,\"bus\":\"usb\","
                    + "\"configuration\":["
                    + "{\"type\":100,\"data\":[1,2]},"
                    + "{\"type\":102,\"data\":[0,1,8]},"
                    + "{\"type\":101,\"data\":[272,273,1,14,28,103,105,106,108,113,114,115,116,139,158,164,168,172,208,217]}"
                    + "]}\n"
                    + "{\"id\":" + UINPUT_ID + ",\"command\":\"delay\",\"duration\":400}\n"
                    + "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[2,0,2,2,1,2,0,0,0]}\n"
                    + "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[2,0,-2,2,1,-2,0,0,0]}\n";

    private enum Transport { NONE, UINPUT, HID, SHELL }

    public interface Listener {
        void onState(TvRemoteClient.State state, String detail);
        void onModelDetected(String model);
    }

    private final Context appContext;
    private final Listener listener;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private volatile AdbClient.Stream fastStream;
    private volatile AdbClient.Stream shellStream;
    private volatile Transport transport = Transport.NONE;
    private volatile boolean connected = false;
    private volatile String activeHost = "";

    // Move coalescing to prevent Wi-Fi ADB OKAY backlog
    private final AtomicInteger pendingDx = new AtomicInteger(0);
    private final AtomicInteger pendingDy = new AtomicInteger(0);
    private final AtomicBoolean moveFlushScheduled = new AtomicBoolean(false);
    private volatile float normX = 0.5f;
    private volatile float normY = 0.5f;

    public FireTvClient(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected && AdbManager.isConnected();
    }

    public boolean isUsingUinput() {
        return transport == Transport.UINPUT && fastStream != null && !fastStream.closed;
    }

    public boolean isUsingHid() {
        return transport == Transport.HID && fastStream != null && !fastStream.closed;
    }

    /** True when either kernel `uinput` or USB `hid` stream is active (zero-lag keys + real cursor). */
    public boolean isUsingFastInput() {
        return (transport == Transport.UINPUT || transport == Transport.HID)
                && fastStream != null && !fastStream.closed;
    }

    public float getNormX() { return normX; }
    public float getNormY() { return normY; }

    public void connect(String host) {
        this.activeHost = host == null ? "" : host.trim();
        if (this.activeHost.isEmpty()) {
            listener.onState(TvRemoteClient.State.DISCONNECTED, "No IP set");
            return;
        }
        listener.onState(TvRemoteClient.State.CONNECTING, "Fire TV · " + activeHost);
        AdbManager.ensureConnected(appContext, new AdbManager.ConnectCallback() {
            @Override
            public void onAwaitingApproval() {
                listener.onState(TvRemoteClient.State.CONNECTING, "Tap ALLOW on Fire TV screen!");
            }

            @Override
            public void onConnected(AdbClient adb) {
                exec.execute(() -> {
                    try {
                        closeStreams();
                        String probe = adb.shell(
                                "test -x /system/bin/uinput && echo UINPUT || true; "
                                        + "test -x /system/bin/hid && echo HID || true", 3000);

                        if (probe.contains("UINPUT")) {
                            if (tryOpenFastStream(adb, "exec:/system/bin/uinput -", REGISTER_UINPUT_JSON, Transport.UINPUT)) {
                                // Ready via uinput
                            }
                        }
                        if (transport == Transport.NONE && probe.contains("HID")) {
                            // Clean up any orphaned hid process from a dropped prior session
                            try { adb.shell("pkill -9 -f '[c]om.android.commands.hid.Hid' 2>/dev/null || true", 1500); } catch (Exception ignored) {}
                            tryOpenFastStream(adb, "exec:/system/bin/hid -", REGISTER_HID_JSON, Transport.HID);
                        }

                        shellStream = adb.openStream("shell:");
                        if (transport == Transport.NONE) {
                            transport = Transport.SHELL;
                        }
                        connected = true;
                        String modeLabel = transport == Transport.HID
                                ? "Connected · Fire TV (Fast HID)"
                                : (transport == Transport.UINPUT
                                ? "Connected · Fire TV (Fast UInput)"
                                : "Connected · Fire TV (Shell)");
                        listener.onState(TvRemoteClient.State.CONNECTED, modeLabel);
                        try {
                            String model = adb.shell("getprop ro.product.model", 3000).trim();
                            if (!model.isEmpty()) listener.onModelDetected(model);
                        } catch (Exception ignored) {}
                    } catch (Exception e) {
                        connected = false;
                        listener.onState(TvRemoteClient.State.DISCONNECTED, friendlyErr(e.getMessage()));
                    }
                });
            }

            @Override
            public void onError(String message) {
                connected = false;
                listener.onState(TvRemoteClient.State.DISCONNECTED, friendlyErr(message));
            }
        });
    }

    private boolean tryOpenFastStream(AdbClient adb, String dest, String registerJson, Transport target) {
        AdbClient.Stream st = null;
        try {
            st = adb.openStream(dest);
            st.write(registerJson.getBytes(StandardCharsets.UTF_8));
            Thread.sleep(500);
            if (!st.closed) {
                fastStream = st;
                transport = target;
                return true;
            }
            // Drain diagnostic stderr/stdout cleanly if it exited early
            try { st.readAll(200); } catch (Exception ignored) {}
            st.close();
        } catch (Exception ignored) {
            if (st != null) {
                try { st.close(); } catch (Exception ignored2) {}
            }
        }
        return false;
    }

    public void sendKey(int androidKeyCode) {
        exec.execute(() -> {
            try {
                if (!AdbManager.isConnected()) {
                    connect(activeHost);
                    return;
                }
                AdbClient.Stream fs = fastStream;
                if (transport == Transport.HID && fs != null && !fs.closed) {
                    String hidJson = buildHidKeyJson(androidKeyCode);
                    if (hidJson != null) {
                        fs.write(hidJson.getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                } else if (transport == Transport.UINPUT && fs != null && !fs.closed) {
                    int linuxCode = mapAndroidToLinuxKey(androidKeyCode);
                    if (linuxCode > 0) {
                        String json = "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[1," + linuxCode + ",1,0,0,0]}\n"
                                + "{\"id\":" + UINPUT_ID + ",\"command\":\"delay\",\"duration\":20}\n"
                                + "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[1," + linuxCode + ",0,0,0,0]}\n";
                        fs.write(json.getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                }
                AdbClient.Stream sh = shellStream;
                if (sh != null && !sh.closed) {
                    sh.write(("input keyevent " + androidKeyCode + " >/dev/null 2>&1 &\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                closeStreams();
                connected = false;
                listener.onState(TvRemoteClient.State.DISCONNECTED, "Fire TV disconnected");
            }
        });
    }

    public void sendText(String text) {
        if (text == null || text.isEmpty()) return;
        exec.execute(() -> {
            try {
                AdbClient.Stream sh = shellStream;
                if (sh == null || sh.closed || !AdbManager.isConnected()) return;
                String escaped = text
                        .replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("'", "\\'")
                        .replace(" ", "%s")
                        .replace("&", "\\&")
                        .replace("<", "\\<")
                        .replace(">", "\\>")
                        .replace("(", "\\(")
                        .replace(")", "\\)")
                        .replace(";", "\\;");
                sh.write(("input text " + escaped + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                closeStreams();
            }
        });
    }

    public void launchApp(String target) {
        launchAppComponent(target, null);
    }

    public void launchAppComponent(String target, String component) {
        exec.execute(() -> {
            try {
                if (component != null && !component.isEmpty() && component.contains("/")) {
                    AdbManager.shellWithRetry(appContext,
                            "am start -n " + AdbManager.shellQuote(component), 6000);
                    return;
                }
                String pkg = mapFireAppPackage(target);
                if (pkg.isEmpty()) return;
                String cmd;
                if ("com.amazon.firebat".equals(pkg)) {
                    cmd = "am start -n com.amazon.firebat/com.amazon.pyrocore.IgnitionActivity "
                            + "|| monkey -p com.amazon.avod -c android.intent.category.LEANBACK_LAUNCHER 1";
                } else {
                    cmd = "monkey -p " + pkg + " -c android.intent.category.LEANBACK_LAUNCHER 1 "
                            + "|| monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 "
                            + "|| monkey -p " + pkg + " 1";
                }
                AdbManager.shellWithRetry(appContext, cmd, 6000);
            } catch (Exception ignored) {}
        });
    }

    public static String mapFireAppPackage(String link) {
        if (link == null) return "";
        if (link.contains("youtube")) return "com.amazon.firetv.youtube";
        if (link.contains("netflix")) return "com.netflix.ninja";
        if (link.contains("primevideo")) return "com.amazon.firebat";
        if (link.contains("hotstar")) return "in.startv.hotstar";
        if (link.contains("sonyliv")) return "com.onemainstream.sonyliv.android";
        if (link.contains("zee5")) return "com.zee5.amazon";
        if (link.startsWith("market://launch?id=")) {
            String raw = link.substring("market://launch?id=".length());
            if ("in.startv.hotstar.dplus.tv".equals(raw)) return "in.startv.hotstar";
            return raw;
        }
        return link;
    }

    /** Direct coalesced mouse move sharing Fire TV's already-open fast uinput/hid stream. */
    public boolean moveMouse(int dx, int dy) {
        if (!isUsingFastInput()) return false;
        if (dx == 0 && dy == 0) return true;
        normX = Math.max(0f, Math.min(1f, normX + (dx / 1450f)));
        normY = Math.max(0f, Math.min(1f, normY + (dy / 860f)));
        pendingDx.addAndGet(dx);
        pendingDy.addAndGet(dy);
        if (moveFlushScheduled.compareAndSet(false, true)) {
            exec.execute(this::flushPendingMoves);
        }
        return true;
    }

    private void flushPendingMoves() {
        moveFlushScheduled.set(false);
        int dx = pendingDx.getAndSet(0);
        int dy = pendingDy.getAndSet(0);
        if (dx == 0 && dy == 0) return;
        AdbClient.Stream fs = fastStream;
        if (fs == null || fs.closed) return;
        try {
            if (transport == Transport.HID) {
                String json = buildHidMouseMoveJson(dx, dy);
                fs.write(json.getBytes(StandardCharsets.UTF_8));
            } else if (transport == Transport.UINPUT) {
                String json = "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[2,0," + dx + ",2,1," + dy + ",0,0,0]}\n";
                fs.write(json.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    public boolean mouseLeftClick() {
        if (!isUsingFastInput()) return false;
        exec.execute(() -> {
            AdbClient.Stream fs = fastStream;
            if (fs == null || fs.closed) return;
            try {
                String json;
                if (transport == Transport.HID) {
                    json = "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,1,0,0,0]}\n"
                            + "{\"id\":" + HID_ID + ",\"command\":\"delay\",\"duration\":35}\n"
                            + "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,0,0,0,0]}\n";
                } else {
                    json = "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[1,272,1,0,0,0]}\n"
                            + "{\"id\":" + UINPUT_ID + ",\"command\":\"delay\",\"duration\":35}\n"
                            + "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[1,272,0,0,0,0]}\n";
                }
                fs.write(json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        });
        return true;
    }

    public boolean mouseRightClick() {
        if (!isUsingFastInput()) return false;
        exec.execute(() -> {
            AdbClient.Stream fs = fastStream;
            if (fs == null || fs.closed) return;
            try {
                String json;
                if (transport == Transport.HID) {
                    json = "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,2,0,0,0]}\n"
                            + "{\"id\":" + HID_ID + ",\"command\":\"delay\",\"duration\":35}\n"
                            + "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,0,0,0,0]}\n";
                } else {
                    json = "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[1,273,1,0,0,0]}\n"
                            + "{\"id\":" + UINPUT_ID + ",\"command\":\"delay\",\"duration\":35}\n"
                            + "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[1,273,0,0,0,0]}\n";
                }
                fs.write(json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        });
        return true;
    }

    public boolean mouseScroll(int wheelSteps) {
        if (!isUsingFastInput()) return false;
        if (wheelSteps == 0) return true;
        exec.execute(() -> {
            AdbClient.Stream fs = fastStream;
            if (fs == null || fs.closed) return;
            try {
                String json;
                if (transport == Transport.HID) {
                    int w = Math.max(-127, Math.min(127, wheelSteps)) & 0xFF;
                    json = "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[1,0,0,0," + w + "]}\n";
                } else {
                    json = "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[2,8," + wheelSteps + ",0,0,0]}\n";
                }
                fs.write(json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        });
        return true;
    }

    public boolean centerMouse() {
        normX = 0.5f;
        normY = 0.5f;
        if (!isUsingFastInput()) return false;
        exec.execute(() -> {
            AdbClient.Stream fs = fastStream;
            if (fs == null || fs.closed) return;
            try {
                if (transport == Transport.HID) {
                    String json = buildHidMouseMoveJson(-2500, -1600)
                            + "{\"id\":" + HID_ID + ",\"command\":\"delay\",\"duration\":30}\n"
                            + buildHidMouseMoveJson(960, 540);
                    fs.write(json.getBytes(StandardCharsets.UTF_8));
                } else {
                    String json = "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[2,0,-2500,2,1,-1600,0,0,0]}\n"
                            + "{\"id\":" + UINPUT_ID + ",\"command\":\"delay\",\"duration\":30}\n"
                            + "{\"id\":" + UINPUT_ID + ",\"command\":\"inject\",\"events\":[2,0,960,2,1,540,0,0,0]}\n";
                    fs.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {}
        });
        return true;
    }

    public void disconnect() {
        connected = false;
        closeStreams();
    }

    public void shutdown() {
        disconnect();
        exec.shutdownNow();
    }

    private void closeStreams() {
        Transport prev = transport;
        transport = Transport.NONE;
        pendingDx.set(0);
        pendingDy.set(0);
        moveFlushScheduled.set(false);
        AdbClient.Stream f = fastStream;
        fastStream = null;
        if (f != null) {
            try {
                int id = prev == Transport.HID ? HID_ID : UINPUT_ID;
                if (!f.closed) {
                    f.write(("{\"id\":" + id + ",\"command\":\"unregister\"}\n").getBytes(StandardCharsets.UTF_8));
                    Thread.sleep(60);
                }
            } catch (Exception ignored) {}
            try { f.close(); } catch (Exception ignored) {}
        }
        AdbClient.Stream s = shellStream;
        shellStream = null;
        if (s != null) { try { s.close(); } catch (Exception ignored) {} }
    }

    private static String buildHidMouseMoveJson(int totalDx, int totalDy) {
        StringBuilder sb = new StringBuilder();
        int remX = totalDx;
        int remY = totalDy;
        int guard = 0;
        while ((remX != 0 || remY != 0) && guard++ < 24) {
            int sx = Math.max(-127, Math.min(127, remX));
            int sy = Math.max(-127, Math.min(127, remY));
            remX -= sx;
            remY -= sy;
            sb.append("{\"id\":").append(HID_ID)
                    .append(",\"command\":\"report\",\"report\":[1,0,")
                    .append(sx & 0xFF).append(',').append(sy & 0xFF).append(",0]}\n");
        }
        return sb.toString();
    }

    private static String buildHidKeyJson(int androidKeyCode) {
        int kbd = mapAndroidToHidKeyboard(androidKeyCode);
        if (kbd > 0) {
            return "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[2,0,0," + kbd + ",0,0,0,0,0]}\n"
                    + "{\"id\":" + HID_ID + ",\"command\":\"delay\",\"duration\":25}\n"
                    + "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[2,0,0,0,0,0,0,0,0]}\n";
        }
        int cons = mapAndroidToHidConsumer(androidKeyCode);
        if (cons > 0) {
            int lo = cons & 0xFF;
            int hi = (cons >>> 8) & 0xFF;
            return "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[3," + lo + "," + hi + "]}\n"
                    + "{\"id\":" + HID_ID + ",\"command\":\"delay\",\"duration\":25}\n"
                    + "{\"id\":" + HID_ID + ",\"command\":\"report\",\"report\":[3,0,0]}\n";
        }
        return null;
    }

    private static int mapAndroidToHidKeyboard(int k) {
        switch (k) {
            case RemoteKeyCode.KEYCODE_DPAD_UP: return HID_KBD_UP;
            case RemoteKeyCode.KEYCODE_DPAD_DOWN: return HID_KBD_DOWN;
            case RemoteKeyCode.KEYCODE_DPAD_LEFT: return HID_KBD_LEFT;
            case RemoteKeyCode.KEYCODE_DPAD_RIGHT: return HID_KBD_RIGHT;
            case RemoteKeyCode.KEYCODE_DPAD_CENTER:
            case RemoteKeyCode.KEYCODE_ENTER: return HID_KBD_ENTER;
            case RemoteKeyCode.KEYCODE_DEL: return HID_KBD_BACKSPACE;
            case RemoteKeyCode.KEYCODE_MENU: return HID_KBD_MENU;
            case RemoteKeyCode.KEYCODE_POWER:
            case RemoteKeyCode.KEYCODE_SLEEP: return HID_KBD_POWER;
            default: return -1;
        }
    }

    private static int mapAndroidToHidConsumer(int k) {
        switch (k) {
            case RemoteKeyCode.KEYCODE_HOME: return HID_CONS_HOME;
            case RemoteKeyCode.KEYCODE_BACK: return HID_CONS_BACK;
            case RemoteKeyCode.KEYCODE_SEARCH: return HID_CONS_SEARCH;
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE:
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY:
            case RemoteKeyCode.KEYCODE_MEDIA_PAUSE: return HID_CONS_PLAYPAUSE;
            case RemoteKeyCode.KEYCODE_MEDIA_REWIND: return HID_CONS_REWIND;
            case RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD: return HID_CONS_FF;
            case RemoteKeyCode.KEYCODE_VOLUME_UP: return HID_CONS_VOL_UP;
            case RemoteKeyCode.KEYCODE_VOLUME_DOWN: return HID_CONS_VOL_DOWN;
            case RemoteKeyCode.KEYCODE_VOLUME_MUTE: return HID_CONS_MUTE;
            case RemoteKeyCode.KEYCODE_MENU: return HID_CONS_MENU;
            case RemoteKeyCode.KEYCODE_GUIDE:
            case RemoteKeyCode.KEYCODE_TV: return HID_CONS_GUIDE;
            case RemoteKeyCode.KEYCODE_POWER: return HID_CONS_POWER;
            default: return -1;
        }
    }

    private static int mapAndroidToLinuxKey(int k) {
        switch (k) {
            case RemoteKeyCode.KEYCODE_DPAD_UP: return LINUX_KEY_UP;
            case RemoteKeyCode.KEYCODE_DPAD_DOWN: return LINUX_KEY_DOWN;
            case RemoteKeyCode.KEYCODE_DPAD_LEFT: return LINUX_KEY_LEFT;
            case RemoteKeyCode.KEYCODE_DPAD_RIGHT: return LINUX_KEY_RIGHT;
            case RemoteKeyCode.KEYCODE_DPAD_CENTER:
            case RemoteKeyCode.KEYCODE_ENTER: return LINUX_KEY_ENTER;
            case RemoteKeyCode.KEYCODE_BACK: return LINUX_KEY_BACK;
            case RemoteKeyCode.KEYCODE_HOME: return LINUX_KEY_HOMEPAGE;
            case RemoteKeyCode.KEYCODE_MENU: return LINUX_KEY_MENU;
            case RemoteKeyCode.KEYCODE_DEL: return LINUX_KEY_BACKSPACE;
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE:
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY:
            case RemoteKeyCode.KEYCODE_MEDIA_PAUSE: return LINUX_KEY_PLAYPAUSE;
            case RemoteKeyCode.KEYCODE_MEDIA_REWIND: return LINUX_KEY_REWIND;
            case RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD: return LINUX_KEY_FASTFORWARD;
            case RemoteKeyCode.KEYCODE_VOLUME_UP: return LINUX_KEY_VOLUMEUP;
            case RemoteKeyCode.KEYCODE_VOLUME_DOWN: return LINUX_KEY_VOLUMEDOWN;
            case RemoteKeyCode.KEYCODE_VOLUME_MUTE: return LINUX_KEY_MUTE;
            case RemoteKeyCode.KEYCODE_POWER:
            case RemoteKeyCode.KEYCODE_SLEEP: return LINUX_KEY_POWER;
            case RemoteKeyCode.KEYCODE_SEARCH: return LINUX_KEY_SEARCH;
            default: return -1;
        }
    }

    private static String friendlyErr(String raw) {
        if (raw == null || raw.isEmpty()) return "Fire TV unreachable";
        String low = raw.toLowerCase();
        if (low.contains("ehostunreach") || low.contains("econnrefused") || low.contains("timed out")) {
            return "Enable ADB Debugging on Fire TV (port 5555)";
        }
        return raw;
    }
}
