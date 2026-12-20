package com.bravia.remote.tv;

import android.content.Context;

import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;
import com.bravia.remote.proto.RemoteKeyCode;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ultra-fast Amazon Fire TV driver over pure ADB-over-TCP (port 5555).
 *
 * Key speed upgrade:
 *   Previously each key press ran `input keyevent` (spawning a full JVM ~400ms lag!).
 *   Now uses a persistent kernel-level `exec:uinput -` virtual Keyboard + Mouse stream
 *   so key presses are ~5ms INSTANT with zero lag, and automatically falls back to
 *   `input keyevent` on older Fire OS builds without /system/bin/uinput.
 */
public final class FireTvClient {
    // Linux evdev keycodes (for instant uinput keyboard injection)
    private static final int LINUX_KEY_ESC = 1;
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

    private static final String REGISTER_COMBO_JSON =
            "{\"id\":2,\"command\":\"register\",\"name\":\"Universal Fire TV Remote\","
                    + "\"vid\":6353,\"pid\":20480,\"bus\":\"usb\","
                    + "\"configuration\":["
                    + "{\"type\":100,\"data\":[1,2]}," // EV_KEY, EV_REL
                    + "{\"type\":102,\"data\":[0,1,8]}," // REL_X, REL_Y, REL_WHEEL
                    + "{\"type\":101,\"data\":[272,273,1,14,28,103,105,106,108,113,114,115,116,139,158,164,168,172,208,217]}"
                    + "]}\n"
                    + "{\"id\":2,\"command\":\"delay\",\"duration\":400}\n";

    public interface Listener {
        void onState(TvRemoteClient.State state, String detail);
        void onModelDetected(String model);
    }

    private final Context appContext;
    private final Listener listener;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private volatile AdbClient.Stream uinputStream;
    private volatile AdbClient.Stream shellStream;
    private volatile boolean useUinput = false;
    private volatile boolean connected = false;
    private volatile String activeHost = "";

    public FireTvClient(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected && AdbManager.isConnected();
    }

    public boolean isUsingUinput() {
        return useUinput && uinputStream != null;
    }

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
                        // Detect if /system/bin/uinput is available for 5ms zero-lag keys + mouse
                        String chk = adb.shell("test -x /system/bin/uinput && echo YES || echo NO", 2500).trim();
                        if (chk.contains("YES")) {
                            try {
                                AdbClient.Stream ui = adb.openStream("exec:uinput -");
                                ui.write(REGISTER_COMBO_JSON.getBytes(StandardCharsets.UTF_8));
                                Thread.sleep(500);
                                if (!ui.closed) {
                                    uinputStream = ui;
                                    useUinput = true;
                                } else {
                                    useUinput = false;
                                }
                            } catch (Exception ignored) {
                                useUinput = false;
                            }
                        } else {
                            useUinput = false;
                        }
                        shellStream = adb.openStream("shell:");
                        connected = true;
                        listener.onState(TvRemoteClient.State.CONNECTED,
                                useUinput ? "Connected · Fire TV (Fast HID)" : "Connected · Fire TV (Shell)");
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

    public void sendKey(int androidKeyCode) {
        exec.execute(() -> {
            try {
                if (!AdbManager.isConnected()) {
                    connect(activeHost);
                    return;
                }
                int linuxCode = mapAndroidToLinuxKey(androidKeyCode);
                if (useUinput && uinputStream != null && linuxCode > 0) {
                    // ~5ms kernel-level HID keystroke — ZERO JVM spawn delay!
                    String json = "{\"id\":2,\"command\":\"inject\",\"events\":[1," + linuxCode + ",1,0,0,0]}\n"
                            + "{\"id\":2,\"command\":\"inject\",\"events\":[1," + linuxCode + ",0,0,0,0]}\n";
                    uinputStream.write(json.getBytes(StandardCharsets.UTF_8));
                    return;
                }
                if (shellStream != null) {
                    // Backgrounding avoids blocking rapid consecutive D-pad taps in sh
                    shellStream.write(("input keyevent " + androidKeyCode + " >/dev/null 2>&1 &\n").getBytes(StandardCharsets.UTF_8));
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
                if (shellStream == null || !AdbManager.isConnected()) return;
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
                shellStream.write(("input text " + escaped + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                closeStreams();
            }
        });
    }

    public void launchApp(String target) {
        exec.execute(() -> {
            try {
                String pkg = mapFireAppPackage(target);
                if (pkg.isEmpty()) return;
                AdbManager.shellWithRetry(appContext,
                        "monkey -p " + pkg + " -c android.intent.category.LEANBACK_LAUNCHER 1 "
                                + "|| monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 "
                                + "|| monkey -p " + pkg + " 1", 6000);
            } catch (Exception ignored) {}
        });
    }

    public static String mapFireAppPackage(String link) {
        if (link == null) return "";
        if (link.contains("youtube")) return "com.amazon.firetv.youtube";
        if (link.contains("netflix")) return "com.netflix.ninja";
        if (link.contains("primevideo")) return "com.amazon.avod";
        if (link.contains("hotstar")) return "in.startv.hotstar.dplus.tv";
        if (link.startsWith("market://launch?id=")) return link.substring("market://launch?id=".length());
        return link;
    }

    /** Direct mouse move sharing Fire TV's already-open fast uinput stream (zero contention). */
    public boolean moveMouse(int dx, int dy) {
        if (!useUinput || uinputStream == null || uinputStream.closed) return false;
        exec.execute(() -> {
            try {
                AdbClient.Stream ui = uinputStream;
                if (ui != null && !ui.closed) {
                    String json = "{\"id\":2,\"command\":\"inject\",\"events\":[2,0," + dx + ",2,1," + dy + ",0,0,0]}\n";
                    ui.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {}
        });
        return true;
    }

    public boolean mouseLeftClick() {
        if (!useUinput || uinputStream == null || uinputStream.closed) return false;
        exec.execute(() -> {
            try {
                AdbClient.Stream ui = uinputStream;
                if (ui != null && !ui.closed) {
                    String json = "{\"id\":2,\"command\":\"inject\",\"events\":[1,272,1,0,0,0]}\n"
                            + "{\"id\":2,\"command\":\"delay\",\"duration\":30}\n"
                            + "{\"id\":2,\"command\":\"inject\",\"events\":[1,272,0,0,0,0]}\n";
                    ui.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {}
        });
        return true;
    }

    public boolean mouseRightClick() {
        if (!useUinput || uinputStream == null || uinputStream.closed) return false;
        exec.execute(() -> {
            try {
                AdbClient.Stream ui = uinputStream;
                if (ui != null && !ui.closed) {
                    String json = "{\"id\":2,\"command\":\"inject\",\"events\":[1,273,1,0,0,0]}\n"
                            + "{\"id\":2,\"command\":\"delay\",\"duration\":30}\n"
                            + "{\"id\":2,\"command\":\"inject\",\"events\":[1,273,0,0,0,0]}\n";
                    ui.write(json.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {}
        });
        return true;
    }

    public boolean mouseScroll(int wheelSteps) {
        if (!useUinput || uinputStream == null || uinputStream.closed) return false;
        exec.execute(() -> {
            try {
                AdbClient.Stream ui = uinputStream;
                if (ui != null && !ui.closed) {
                    String json = "{\"id\":2,\"command\":\"inject\",\"events\":[2,8," + wheelSteps + ",0,0,0]}\n";
                    ui.write(json.getBytes(StandardCharsets.UTF_8));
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
        useUinput = false;
        AdbClient.Stream u = uinputStream;
        uinputStream = null;
        if (u != null) { try { u.close(); } catch (Exception ignored) {} }
        AdbClient.Stream s = shellStream;
        shellStream = null;
        if (s != null) { try { s.close(); } catch (Exception ignored) {} }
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
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE: return LINUX_KEY_PLAYPAUSE;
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
