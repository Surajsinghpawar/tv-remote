package com.bravia.remote.tv;

import android.os.SystemClock;

import com.bravia.remote.proto.RemoteKeyCode;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-featured zero-auth Roku ECP HTTP REST API client (port 8060):
 * - Navigation, playback, volume, power, InputHDMI1/TV input
 * - Live typing (Lit_*)
 * - Real installed channel list (GET /query/apps) + icon URLs (/query/icon/<id>)
 * - Live Now Playing state & position (GET /query/media-player)
 */
public final class RokuClient {
    public static final int PORT = 8060;

    public static final class RokuApp {
        public final String id;
        public final String name;
        public RokuApp(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    public interface Listener {
        void onState(TvRemoteClient.State state, String detail);
        void onModelDetected(String name);
    }

    public interface AppsCallback {
        void onResult(List<RokuApp> apps);
    }

    public interface MediaCallback {
        void onResult(NowPlayingPoller.MediaInfo info);
    }

    private final Listener listener;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private volatile String host = "";
    private volatile boolean connected = false;

    public RokuClient(Listener listener) {
        this.listener = listener;
    }

    public boolean isConnected() { return connected; }
    public String getHost() { return host; }

    public String getIconUrl(String appId) {
        return "http://" + host + ":" + PORT + "/query/icon/" + appId;
    }

    public void connect(String targetHost) {
        this.host = targetHost == null ? "" : targetHost.trim();
        if (this.host.isEmpty()) {
            listener.onState(TvRemoteClient.State.DISCONNECTED, "No IP set");
            return;
        }
        listener.onState(TvRemoteClient.State.CONNECTING, "Roku · " + this.host);
        exec.execute(() -> {
            try {
                String xml = get("/query/device-info");
                connected = true;
                String model = extractTag(xml, "friendly-device-name");
                if (model.isEmpty()) model = extractTag(xml, "model-name");
                if (!model.isEmpty()) listener.onModelDetected(model);
                listener.onState(TvRemoteClient.State.CONNECTED, "Connected · Roku");
            } catch (Exception e) {
                connected = false;
                listener.onState(TvRemoteClient.State.DISCONNECTED, "Roku unreachable (check port 8060)");
            }
        });
    }

    public void queryApps(AppsCallback cb) {
        exec.execute(() -> {
            List<RokuApp> out = new ArrayList<>();
            try {
                String xml = get("/query/apps");
                Matcher m = Pattern.compile("<app[^>]*id=\"([^\"]+)\"[^>]*>([^<]+)</app>").matcher(xml);
                while (m.find()) {
                    out.add(new RokuApp(m.group(1).trim(), m.group(2).trim()));
                }
            } catch (Exception ignored) {}
            cb.onResult(out);
        });
    }

    public void queryMediaPlayer(MediaCallback cb) {
        exec.execute(() -> {
            try {
                String xml = get("/query/media-player");
                String state = extractAttr(xml, "player", "state").toLowerCase();
                boolean playing = "play".equals(state);
                boolean paused = "pause".equals(state);
                String plugin = extractAttr(xml, "plugin", "name");
                String pluginId = extractAttr(xml, "plugin", "id");
                String posStr = extractTag(xml, "position").replaceAll("[^0-9]", "");
                String durStr = extractTag(xml, "duration").replaceAll("[^0-9]", "");
                long pos = posStr.isEmpty() ? -1 : Long.parseLong(posStr);
                long dur = durStr.isEmpty() ? 0 : Long.parseLong(durStr);
                if (!playing && !paused && plugin.isEmpty()) {
                    cb.onResult(null);
                    return;
                }
                cb.onResult(new NowPlayingPoller.MediaInfo(
                        pluginId.isEmpty() ? plugin : pluginId,
                        plugin.isEmpty() ? "Roku Media" : plugin,
                        playing ? "Playing on Roku" : (paused ? "Paused on Roku" : "Active on Roku"),
                        playing, paused, playing || paused, pos, dur, 1f, SystemClock.elapsedRealtime()
                ));
            } catch (Exception e) {
                cb.onResult(null);
            }
        });
    }

    public void sendKey(int keyCode) {
        String rokuKey = mapKey(keyCode);
        if (rokuKey == null) return;
        exec.execute(() -> {
            try {
                post("/keypress/" + rokuKey);
            } catch (Exception e) {
                connected = false;
                listener.onState(TvRemoteClient.State.DISCONNECTED, "Roku offline");
            }
        });
    }

    public void sendText(String text) {
        if (text == null || text.isEmpty()) return;
        exec.execute(() -> {
            try {
                for (int i = 0; i < text.length(); i++) {
                    char ch = text.charAt(i);
                    if (ch == '\n' || ch == '\r') {
                        post("/keypress/Enter");
                        continue;
                    }
                    String enc = URLEncoder.encode(String.valueOf(ch), "UTF-8").replace("+", "%20");
                    post("/keypress/Lit_" + enc);
                }
            } catch (Exception ignored) {}
        });
    }

    public void launchApp(String linkOrId) {
        String id = linkOrId != null && linkOrId.matches("\\d+") ? linkOrId : mapAppId(linkOrId);
        if (id == null || id.isEmpty()) return;
        exec.execute(() -> {
            try { post("/launch/" + id); } catch (Exception ignored) {}
        });
    }

    public void disconnect() { connected = false; }
    public void shutdown() { disconnect(); exec.shutdownNow(); }

    private String get(String path) throws Exception {
        URL url = new URL("http://" + host + ":" + PORT + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(3500);
        c.setReadTimeout(3500);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } finally {
            c.disconnect();
        }
        return sb.toString();
    }

    private void post(String path) throws Exception {
        URL url = new URL("http://" + host + ":" + PORT + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(3000);
        c.setReadTimeout(3000);
        c.setFixedLengthStreamingMode(0);
        c.setDoOutput(true);
        try { c.getResponseCode(); } finally { c.disconnect(); }
    }

    private static String extractTag(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + ">([^<]+)</" + tag + ">").matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String extractAttr(String xml, String tag, String attr) {
        Matcher m = Pattern.compile("<" + tag + "[^>]*\\b" + attr + "=\"([^\"]+)\"").matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String mapKey(int code) {
        switch (code) {
            case RemoteKeyCode.KEYCODE_DPAD_UP: return "Up";
            case RemoteKeyCode.KEYCODE_DPAD_DOWN: return "Down";
            case RemoteKeyCode.KEYCODE_DPAD_LEFT: return "Left";
            case RemoteKeyCode.KEYCODE_DPAD_RIGHT: return "Right";
            case RemoteKeyCode.KEYCODE_DPAD_CENTER: return "Select";
            case RemoteKeyCode.KEYCODE_BACK: return "Back";
            case RemoteKeyCode.KEYCODE_HOME: return "Home";
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE:
            case RemoteKeyCode.KEYCODE_MEDIA_PLAY:
            case RemoteKeyCode.KEYCODE_MEDIA_PAUSE: return "Play";
            case RemoteKeyCode.KEYCODE_MEDIA_REWIND: return "Rev";
            case RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD: return "Fwd";
            case RemoteKeyCode.KEYCODE_VOLUME_UP: return "VolumeUp";
            case RemoteKeyCode.KEYCODE_VOLUME_DOWN: return "VolumeDown";
            case RemoteKeyCode.KEYCODE_VOLUME_MUTE: return "VolumeMute";
            case RemoteKeyCode.KEYCODE_POWER: return "Power";
            case RemoteKeyCode.KEYCODE_SEARCH: return "Search";
            case RemoteKeyCode.KEYCODE_SETTINGS: return "Info";
            case RemoteKeyCode.KEYCODE_TV_INPUT:
            case RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_1: return "InputHDMI1";
            case RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_2: return "InputHDMI2";
            case RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_3: return "InputHDMI3";
            case RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_4: return "InputHDMI4";
            case RemoteKeyCode.KEYCODE_DEL: return "Backspace";
            case RemoteKeyCode.KEYCODE_ENTER: return "Enter";
            default: return null;
        }
    }

    private static String mapAppId(String link) {
        if (link == null) return null;
        if (link.contains("youtube")) return "837";
        if (link.contains("netflix")) return "12";
        if (link.contains("primevideo")) return "13";
        if (link.contains("hotstar")) return "24683";
        return null;
    }
}
