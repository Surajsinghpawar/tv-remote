package com.bravia.remote.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Saved TV profile supporting multiple smart TV protocols with per-TV isolated state:
 *   android_tv — Google TV / Android TV (Remote v2 ports 6466/6467 + ADB 5555)
 *   fire_tv    — Amazon Fire TV (pure ADB port 5555, no 6467 pairing!)
 *   roku       — Roku TV / Stick (ECP HTTP port 8060, zero auth)
 *   samsung    — Samsung Tizen TV (WebSocket ports 8001/8002 with saved token)
 *   lg         — LG webOS TV (SSAP WebSocket ports 3000/3001 with saved client-key)
 */
public final class TvProfile {
    public static final String TYPE_ANDROID_TV = "android_tv";
    public static final String TYPE_FIRE_TV = "fire_tv";
    public static final String TYPE_ROKU = "roku";
    public static final String TYPE_SAMSUNG = "samsung";
    public static final String TYPE_LG = "lg";

    public final String id;
    public String name;
    public String type;
    public String host;
    public String tailscaleHost;
    public String mac;
    public String samsungToken;
    public String lgClientKey;
    public boolean paired;
    public String linkedVolumeTvId;
    public int lastVolPct;
    public boolean lastVolMuted;
    public String pinnedAppsCsv; // unlimited pinned app IDs/packages (shown first in Apps grid)

    public TvProfile(String id, String name, String type, String host,
                     String tailscaleHost, String mac, String samsungToken, boolean paired) {
        this(id, name, type, host, tailscaleHost, mac, samsungToken, paired, "", -1, false, "");
    }

    public TvProfile(String id, String name, String type, String host,
                     String tailscaleHost, String mac, String samsungToken, boolean paired,
                     String linkedVolumeTvId, int lastVolPct, boolean lastVolMuted, String pinnedAppsCsv) {
        this(id, name, type, host, tailscaleHost, mac, samsungToken, "", paired, linkedVolumeTvId, lastVolPct, lastVolMuted, pinnedAppsCsv);
    }

    public TvProfile(String id, String name, String type, String host,
                     String tailscaleHost, String mac, String samsungToken, String lgClientKey, boolean paired,
                     String linkedVolumeTvId, int lastVolPct, boolean lastVolMuted, String pinnedAppsCsv) {
        this.id = (id == null || id.isEmpty()) ? UUID.randomUUID().toString() : id;
        this.name = (name == null || name.isEmpty()) ? defaultNameForType(type) : name;
        this.type = (type == null || type.isEmpty()) ? TYPE_ANDROID_TV : type;
        this.host = host == null ? "" : host.trim();
        this.tailscaleHost = tailscaleHost == null ? "" : tailscaleHost.trim();
        this.mac = mac == null ? "" : mac.trim();
        this.samsungToken = samsungToken == null ? "" : samsungToken.trim();
        this.lgClientKey = lgClientKey == null ? "" : lgClientKey.trim();
        this.paired = paired;
        this.linkedVolumeTvId = linkedVolumeTvId == null ? "" : linkedVolumeTvId.trim();
        this.lastVolPct = lastVolPct;
        this.lastVolMuted = lastVolMuted;
        this.pinnedAppsCsv = pinnedAppsCsv == null ? "" : pinnedAppsCsv.trim();
    }

    public String getTypeLabel() {
        switch (type) {
            case TYPE_FIRE_TV: return "Fire TV";
            case TYPE_ROKU: return "Roku";
            case TYPE_SAMSUNG: return "Samsung";
            case TYPE_LG: return "LG webOS";
            default: return "Google TV";
        }
    }

    public List<String> getPinnedApps() {
        List<String> out = new ArrayList<>();
        if (pinnedAppsCsv != null && !pinnedAppsCsv.trim().isEmpty()) {
            for (String p : pinnedAppsCsv.split(",")) {
                String t = p.trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        }
        return out;
    }

    public void setPinnedApps(List<String> apps) {
        StringBuilder sb = new StringBuilder();
        for (String a : apps) {
            if (a == null || a.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(a.trim());
        }
        this.pinnedAppsCsv = sb.toString();
    }

    public static String defaultNameForType(String type) {
        switch (type) {
            case TYPE_FIRE_TV: return "Fire TV";
            case TYPE_ROKU: return "Roku TV";
            case TYPE_SAMSUNG: return "Samsung TV";
            case TYPE_LG: return "LG webOS TV";
            default: return "Google TV";
        }
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("type", type);
            o.put("host", host);
            o.put("ts", tailscaleHost);
            o.put("mac", mac);
            o.put("tok", samsungToken);
            o.put("lgKey", lgClientKey);
            o.put("paired", paired);
            o.put("volTv", linkedVolumeTvId);
            o.put("vol", lastVolPct);
            o.put("muted", lastVolMuted);
            o.put("pins", pinnedAppsCsv);
        } catch (Exception ignored) {}
        return o;
    }

    public static TvProfile fromJson(JSONObject o) {
        return new TvProfile(
                o.optString("id"),
                o.optString("name"),
                o.optString("type", TYPE_ANDROID_TV),
                o.optString("host"),
                o.optString("ts"),
                o.optString("mac"),
                o.optString("tok"),
                o.optString("lgKey", ""),
                o.optBoolean("paired", false),
                o.optString("volTv", ""),
                o.optInt("vol", -1),
                o.optBoolean("muted", false),
                o.optString("pins", "")
        );
    }

    public static String toJsonArrayString(List<TvProfile> list) {
        JSONArray arr = new JSONArray();
        for (TvProfile p : list) arr.put(p.toJson());
        return arr.toString();
    }

    public static List<TvProfile> fromJsonArrayString(String raw) {
        List<TvProfile> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                out.add(fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception ignored) {}
        return out;
    }
}
