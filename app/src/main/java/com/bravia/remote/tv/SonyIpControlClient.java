package com.bravia.remote.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Optional Sony BRAVIA IP Control (JSON-RPC) hook.
 * Disabled by default because Sony VU31 did not expose port 80 out of the box.
 * When enabled in TV Settings > Network > Home network setup > IP control,
 * this unlocks exact volume percentage reads/writes and direct HDMI 1-4 switching.
 */
public final class SonyIpControlClient {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    public interface VolumeCallback {
        void onResult(boolean ok, int volume, int max, boolean muted, String error);
    }

    public interface ResultCallback {
        void onResult(boolean ok, String detail);
    }

    private SonyIpControlClient() {}

    public static void testConnection(String host, int port, String psk, ResultCallback cb) {
        EXEC.execute(() -> {
            try {
                JSONObject res = postJson(host, port, psk, "/sony/system",
                        "getSystemInformation", "1.0", new JSONArray());
                JSONObject info = res.getJSONArray("result").getJSONObject(0);
                String model = info.optString("model", "BRAVIA");
                cb.onResult(true, "Connected to " + model);
            } catch (Exception e) {
                cb.onResult(false, e.getMessage() == null ? "Unreachable" : e.getMessage());
            }
        });
    }

    public static void getVolume(String host, int port, String psk, VolumeCallback cb) {
        EXEC.execute(() -> {
            try {
                JSONObject res = postJson(host, port, psk, "/sony/audio",
                        "getVolumeInformation", "1.0", new JSONArray());
                JSONArray list = res.getJSONArray("result").getJSONArray(0);
                JSONObject target = list.getJSONObject(0);
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.getJSONObject(i);
                    if ("speaker".equalsIgnoreCase(item.optString("target"))) {
                        target = item;
                        break;
                    }
                }
                cb.onResult(true,
                        target.optInt("volume", 0),
                        Math.max(1, target.optInt("maxVolume", 100)),
                        target.optBoolean("mute", false),
                        null);
            } catch (Exception e) {
                cb.onResult(false, 0, 100, false, e.getMessage());
            }
        });
    }

    public static void setVolume(String host, int port, String psk, int volume, ResultCallback cb) {
        EXEC.execute(() -> {
            try {
                JSONObject param = new JSONObject();
                param.put("target", "speaker");
                param.put("volume", String.valueOf(Math.max(0, Math.min(100, volume))));
                JSONArray params = new JSONArray().put(param);
                postJson(host, port, psk, "/sony/audio", "setAudioVolume", "1.0", params);
                if (cb != null) cb.onResult(true, "Volume set to " + volume);
            } catch (Exception e) {
                if (cb != null) cb.onResult(false, e.getMessage());
            }
        });
    }

    public static void switchHdmi(String host, int port, String psk, int hdmiPort, ResultCallback cb) {
        EXEC.execute(() -> {
            try {
                JSONObject param = new JSONObject();
                param.put("uri", "extInput:hdmi?port=" + hdmiPort);
                JSONArray params = new JSONArray().put(param);
                postJson(host, port, psk, "/sony/avContent", "setPlayContent", "1.0", params);
                if (cb != null) cb.onResult(true, "Switched to HDMI " + hdmiPort);
            } catch (Exception e) {
                if (cb != null) cb.onResult(false, e.getMessage());
            }
        });
    }

    private static JSONObject postJson(String host, int port, String psk, String path,
                                       String method, String version, JSONArray params) throws Exception {
        URL url = new URL("http://" + host.trim() + ":" + port + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        if (psk != null && !psk.isEmpty()) {
            conn.setRequestProperty("X-Auth-PSK", psk);
        }

        JSONObject body = new JSONObject();
        body.put("method", method);
        body.put("id", 1);
        body.put("params", params);
        body.put("version", version);

        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(payload);
        }

        int code = conn.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (stream != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();

        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + (code == 403 ? " (check PSK)" : ""));
        }
        JSONObject json = new JSONObject(sb.toString());
        if (json.has("error")) {
            throw new Exception(json.getJSONArray("error").toString());
        }
        return json;
    }
}
