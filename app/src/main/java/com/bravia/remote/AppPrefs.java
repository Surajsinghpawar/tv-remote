package com.bravia.remote;

import android.content.Context;
import android.content.SharedPreferences;

import com.bravia.remote.tv.TvProfile;

import java.util.List;

public final class AppPrefs {
    private static final String PREFS_NAME = "bravia_remote_prefs";

    private static final String KEY_HOST = "tv_host";
    private static final String KEY_TV_NAME = "tv_name";
    private static final String KEY_TAILSCALE_HOST = "tailscale_host";
    private static final String KEY_USE_TAILSCALE = "use_tailscale";
    private static final String KEY_MAC = "tv_mac";
    private static final String KEY_PAIRED = "is_paired";
    private static final String KEY_PAIRED_HOST = "paired_host";
    private static final String KEY_LAYOUT = "nav_layout"; // "trackpad" | "dpad" | "mouse"
    private static final String KEY_HAPTICS = "haptics_enabled";
    private static final String KEY_VOL_KEYS = "phone_vol_controls_tv";
    private static final String KEY_AUTO_KEYBOARD = "auto_open_keyboard";
    private static final String KEY_TILE_MODE = "tile_mode"; // "open" | "mute"
    private static final String KEY_SONY_IP_ENABLED = "sony_ip_enabled";
    private static final String KEY_SONY_IP_PORT = "sony_ip_port";
    private static final String KEY_SONY_IP_PSK = "sony_ip_psk";
    private static final String KEY_LAST_VOL_LEVEL = "last_vol_level";
    private static final String KEY_LAST_VOL_MAX = "last_vol_max";
    private static final String KEY_LAST_VOL_MUTED = "last_vol_muted";
    private static final String KEY_SAVED_TVS = "saved_tvs_json";
    private static final String KEY_ACTIVE_TV_ID = "active_tv_id";
    private static final String KEY_VOLUME_TV_ID = "volume_target_tv_id";
    private static final String KEY_GYRO_SENS = "gyro_sensitivity";
    private static final String KEY_GYRO_DEADZONE = "gyro_deadzone";
    private static final String KEY_GYRO_INVERT_X = "gyro_invert_x";
    private static final String KEY_GYRO_INVERT_Y = "gyro_invert_y";
    private static final String KEY_GYRO_GRIP = "gyro_grip"; // "auto" | "flat" | "upright"
    private static final String KEY_PAUSE_ON_CALL = "pause_on_call";
    private static final String KEY_SHAKE_MUTE = "shake_to_mute";
    private static final String KEY_FLIP_PAUSE = "flip_to_pause";
    private static final String KEY_SLEEP_AT_MS = "sleep_timer_at_ms";
    private static final String KEY_SHOW_SYSTEM_APPS = "show_system_apps";
    private static final String KEY_EASY_MODE = "easy_mode";
    private static final String KEY_SHOW_ADVANCED_TOOLS = "show_advanced_tools";
    private static final String KEY_AUTO_SWITCH_PAD = "auto_switch_pad";
    private static final String KEY_AUTO_SWITCH_INPUT = "auto_switch_input_firetv";
    private static final String KEY_CUSTOM_SAMSUNG_APPS = "custom_samsung_apps";
    private static final String KEY_VOL_LINK_PROMPTED_PREFIX = "vol_link_prompted_";

    // App dock customizable deep links
    public static final String LINK_YOUTUBE = "https://www.youtube.com";
    public static final String LINK_NETFLIX = "https://www.netflix.com/title";
    public static final String LINK_PRIME = "https://app.primevideo.com";
    public static final String LINK_HOTSTAR = "market://launch?id=in.startv.hotstar.dplus.tv";

    public static final String DEFAULT_HOST = "";
    public static final String DEFAULT_TV_NAME = "No TV Added";
    public static final String DEFAULT_MAC = "";

    private final SharedPreferences prefs;

    public AppPrefs(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getHost() {
        return prefs.getString(KEY_HOST, DEFAULT_HOST).trim();
    }

    public void setHost(String host) {
        prefs.edit().putString(KEY_HOST, host == null ? "" : host.trim()).apply();
    }

    public String getTailscaleHost() {
        return prefs.getString(KEY_TAILSCALE_HOST, "").trim();
    }

    public void setTailscaleHost(String host) {
        prefs.edit().putString(KEY_TAILSCALE_HOST, host == null ? "" : host.trim()).apply();
    }

    public boolean isUseTailscale() {
        return prefs.getBoolean(KEY_USE_TAILSCALE, false);
    }

    public void setUseTailscale(boolean enabled) {
        prefs.edit().putBoolean(KEY_USE_TAILSCALE, enabled).apply();
    }

    public String getActiveHost() {
        if (isUseTailscale()) {
            String ts = getTailscaleHost();
            if (!ts.isEmpty()) return ts;
        }
        return getHost();
    }

    public String getTvName() {
        return prefs.getString(KEY_TV_NAME, DEFAULT_TV_NAME);
    }

    public void setTvName(String name) {
        prefs.edit().putString(KEY_TV_NAME, name == null || name.isEmpty() ? DEFAULT_TV_NAME : name).apply();
    }

    public String getMac() {
        return prefs.getString(KEY_MAC, DEFAULT_MAC).trim();
    }

    public void setMac(String mac) {
        prefs.edit().putString(KEY_MAC, mac == null ? "" : mac.trim()).apply();
    }

    public boolean isPaired() {
        return prefs.getBoolean(KEY_PAIRED, false);
    }

    public void setPaired(boolean paired, String host) {
        SharedPreferences.Editor e = prefs.edit().putBoolean(KEY_PAIRED, paired);
        if (host != null) {
            e.putString(KEY_PAIRED_HOST, host.trim());
        }
        e.apply();
    }

    public String getPairedHost() {
        return prefs.getString(KEY_PAIRED_HOST, "");
    }

    public boolean isTrackpadDefault() {
        return !"dpad".equals(prefs.getString(KEY_LAYOUT, "trackpad"));
    }

    public void setTrackpadDefault(boolean trackpad) {
        prefs.edit().putString(KEY_LAYOUT, trackpad ? "trackpad" : "dpad").apply();
    }

    public boolean isAutoKeyboardEnabled() {
        return prefs.getBoolean(KEY_AUTO_KEYBOARD, true);
    }

    public void setAutoKeyboardEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_KEYBOARD, enabled).apply();
    }

    public boolean isHapticsEnabled() {
        return prefs.getBoolean(KEY_HAPTICS, true);
    }

    public void setHapticsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply();
    }

    public boolean isPhoneVolControlsTv() {
        return prefs.getBoolean(KEY_VOL_KEYS, true);
    }

    public void setPhoneVolControlsTv(boolean enabled) {
        prefs.edit().putBoolean(KEY_VOL_KEYS, enabled).apply();
    }

    public boolean isTileMuteMode() {
        return "mute".equals(prefs.getString(KEY_TILE_MODE, "open"));
    }

    public void setTileMuteMode(boolean muteMode) {
        prefs.edit().putString(KEY_TILE_MODE, muteMode ? "mute" : "open").apply();
    }

    public boolean isSonyIpControlEnabled() {
        return prefs.getBoolean(KEY_SONY_IP_ENABLED, false);
    }

    public void setSonyIpControlEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_SONY_IP_ENABLED, enabled).apply();
    }

    public int getSonyIpPort() {
        return prefs.getInt(KEY_SONY_IP_PORT, 80);
    }

    public void setSonyIpPort(int port) {
        prefs.edit().putInt(KEY_SONY_IP_PORT, port > 0 && port < 65536 ? port : 80).apply();
    }

    public String getSonyIpPsk() {
        return prefs.getString(KEY_SONY_IP_PSK, "").trim();
    }

    public void setSonyIpPsk(String psk) {
        prefs.edit().putString(KEY_SONY_IP_PSK, psk == null ? "" : psk.trim()).apply();
    }

    public void saveVolumeState(int level, int max, boolean muted) {
        prefs.edit()
                .putInt(KEY_LAST_VOL_LEVEL, level)
                .putInt(KEY_LAST_VOL_MAX, max)
                .putBoolean(KEY_LAST_VOL_MUTED, muted)
                .apply();
    }

    public int getLastVolLevel() {
        return prefs.getInt(KEY_LAST_VOL_LEVEL, -1);
    }

    public int getLastVolMax() {
        return prefs.getInt(KEY_LAST_VOL_MAX, 100);
    }

    public boolean isLastVolMuted() {
        return prefs.getBoolean(KEY_LAST_VOL_MUTED, false);
    }

    // ---- Multi-TV Profile Management (Google TV / Fire TV / Roku / Samsung) ----

    public List<TvProfile> getSavedTvs() {
        String raw = prefs.getString(KEY_SAVED_TVS, "");
        List<TvProfile> list = TvProfile.fromJsonArrayString(raw);
        if (list.isEmpty()) {
            // Only migrate if the user actually had a legacy TV configured on an older app version.
            String legacyHost = getHost();
            if (!legacyHost.isEmpty() || isPaired()) {
                TvProfile migrated = new TvProfile(
                        "legacy_tv",
                        getTvName(),
                        TvProfile.TYPE_ANDROID_TV,
                        legacyHost,
                        getTailscaleHost(),
                        getMac(),
                        "",
                        isPaired()
                );
                list.add(migrated);
                saveTvs(list);
                setActiveTvId(migrated.id);
            }
        }
        return list;
    }

    public void saveTvs(List<TvProfile> list) {
        prefs.edit().putString(KEY_SAVED_TVS, TvProfile.toJsonArrayString(list)).apply();
    }

    public String getActiveTvId() {
        return prefs.getString(KEY_ACTIVE_TV_ID, "");
    }

    public void setActiveTvId(String id) {
        prefs.edit().putString(KEY_ACTIVE_TV_ID, id).apply();
    }

    public TvProfile getActiveTv() {
        List<TvProfile> list = getSavedTvs();
        if (list.isEmpty()) {
            return new TvProfile("", "No TV Added", TvProfile.TYPE_ANDROID_TV, "", "", "", "", false);
        }
        String activeId = getActiveTvId();
        for (TvProfile p : list) {
            if (p.id.equals(activeId)) return p;
        }
        return list.get(0);
    }

    public String getActiveTvType() {
        return getActiveTv().type;
    }

    public TvProfile upsertAndActivateTv(TvProfile profile) {
        List<TvProfile> list = getSavedTvs();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            TvProfile cur = list.get(i);
            if (cur.id.equals(profile.id) || (!profile.host.isEmpty() && profile.host.equals(cur.host) && cur.type.equals(profile.type))) {
                cur.name = profile.name;
                cur.type = profile.type;
                cur.host = profile.host;
                cur.paired = profile.paired;
                if (!profile.tailscaleHost.isEmpty()) cur.tailscaleHost = profile.tailscaleHost;
                if (!profile.mac.isEmpty()) cur.mac = profile.mac;
                if (!profile.samsungToken.isEmpty()) cur.samsungToken = profile.samsungToken;
                if (!profile.lgClientKey.isEmpty()) cur.lgClientKey = profile.lgClientKey;
                if (profile.linkedVolumeTvId != null && !profile.linkedVolumeTvId.isEmpty()) {
                    cur.linkedVolumeTvId = profile.linkedVolumeTvId;
                }
                if (profile.lastVolPct >= 0) cur.lastVolPct = profile.lastVolPct;
                if (profile.pinnedAppsCsv != null && !profile.pinnedAppsCsv.isEmpty()) {
                    cur.pinnedAppsCsv = profile.pinnedAppsCsv;
                }
                profile = cur;
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(profile);
        saveTvs(list);
        setActiveTvId(profile.id);
        syncLegacyFields(profile);
        return profile;
    }

    public void deleteTv(String id) {
        List<TvProfile> list = getSavedTvs();
        if (list.size() <= 1) return;
        list.removeIf(p -> p.id.equals(id));
        saveTvs(list);
        if (getActiveTvId().equals(id)) {
            TvProfile first = list.get(0);
            setActiveTvId(first.id);
            syncLegacyFields(first);
        }
    }

    public void updateSamsungToken(String tvId, String token) {
        List<TvProfile> list = getSavedTvs();
        for (TvProfile p : list) {
            if (p.id.equals(tvId)) {
                p.samsungToken = token;
                saveTvs(list);
                return;
            }
        }
    }

    public void updateLgClientKey(String tvId, String clientKey) {
        List<TvProfile> list = getSavedTvs();
        for (TvProfile p : list) {
            if (p.id.equals(tvId)) {
                p.lgClientKey = clientKey;
                saveTvs(list);
                return;
            }
        }
    }

    /** Optional linked TV for Volume/Mute (e.g. route Fire TV Stick volume to Samsung TV). */
    public String getVolumeTargetTvId() {
        return prefs.getString(KEY_VOLUME_TV_ID, "");
    }

    public void setVolumeTargetTvId(String id) {
        prefs.edit().putString(KEY_VOLUME_TV_ID, id == null ? "" : id).apply();
    }

    public TvProfile findTvById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (TvProfile p : getSavedTvs()) {
            if (p.id.equals(id)) return p;
        }
        return null;
    }

    public TvProfile findFirstTvOfType(String type) {
        for (TvProfile p : getSavedTvs()) {
            if (type.equals(p.type)) return p;
        }
        return null;
    }

    public void updateTvVolume(String tvId, int pct, boolean muted) {
        List<TvProfile> list = getSavedTvs();
        for (TvProfile p : list) {
            if (p.id.equals(tvId)) {
                p.lastVolPct = pct;
                p.lastVolMuted = muted;
                saveTvs(list);
                break;
            }
        }
        saveVolumeState(pct, 100, muted);
    }

    public void setTvLinkedVolumeId(String tvId, String targetId) {
        List<TvProfile> list = getSavedTvs();
        for (TvProfile p : list) {
            if (p.id.equals(tvId)) {
                p.linkedVolumeTvId = targetId == null ? "" : targetId;
                saveTvs(list);
                return;
            }
        }
    }

    public List<String> getActivePinnedApps() {
        return getActiveTv().getPinnedApps();
    }

    public void setActivePinnedApps(List<String> pins) {
        List<TvProfile> list = getSavedTvs();
        String activeId = getActiveTvId();
        for (TvProfile p : list) {
            if (p.id.equals(activeId)) {
                p.setPinnedApps(pins);
                saveTvs(list);
                return;
            }
        }
    }

    public boolean togglePinApp(String appIdOrPkg) {
        List<String> pins = getActivePinnedApps();
        if (pins.contains(appIdOrPkg)) {
            pins.remove(appIdOrPkg);
            setActivePinnedApps(pins);
            return false;
        }
        pins.add(appIdOrPkg);
        setActivePinnedApps(pins);
        return true;
    }

    // ---- Gyro Settings ----
    public int getGyroSensitivityPct() { return prefs.getInt(KEY_GYRO_SENS, 100); }
    public void setGyroSensitivityPct(int pct) { prefs.edit().putInt(KEY_GYRO_SENS, Math.max(30, Math.min(250, pct))).apply(); }

    public int getGyroDeadzonePct() { return prefs.getInt(KEY_GYRO_DEADZONE, 40); } // 40 -> 0.04 rad/s
    public void setGyroDeadzonePct(int pct) { prefs.edit().putInt(KEY_GYRO_DEADZONE, Math.max(10, Math.min(150, pct))).apply(); }

    public boolean isGyroInvertX() { return prefs.getBoolean(KEY_GYRO_INVERT_X, false); }
    public void setGyroInvertX(boolean v) { prefs.edit().putBoolean(KEY_GYRO_INVERT_X, v).apply(); }

    public boolean isGyroInvertY() { return prefs.getBoolean(KEY_GYRO_INVERT_Y, false); }
    public void setGyroInvertY(boolean v) { prefs.edit().putBoolean(KEY_GYRO_INVERT_Y, v).apply(); }

    public String getGyroGrip() { return prefs.getString(KEY_GYRO_GRIP, "auto"); }
    public void setGyroGrip(String mode) { prefs.edit().putString(KEY_GYRO_GRIP, mode).apply(); }

    // ---- Smart & Crazy Feature Toggles ----
    public boolean isPauseOnCallEnabled() { return prefs.getBoolean(KEY_PAUSE_ON_CALL, false); }
    public void setPauseOnCallEnabled(boolean v) { prefs.edit().putBoolean(KEY_PAUSE_ON_CALL, v).apply(); }

    public boolean isShakeToMuteEnabled() { return prefs.getBoolean(KEY_SHAKE_MUTE, false); }
    public void setShakeToMuteEnabled(boolean v) { prefs.edit().putBoolean(KEY_SHAKE_MUTE, v).apply(); }

    public boolean isFlipToPauseEnabled() { return prefs.getBoolean(KEY_FLIP_PAUSE, false); }
    public void setFlipToPauseEnabled(boolean v) { prefs.edit().putBoolean(KEY_FLIP_PAUSE, v).apply(); }

    public long getSleepTimerAtMs() { return prefs.getLong(KEY_SLEEP_AT_MS, 0L); }
    public void setSleepTimerAtMs(long atMs) { prefs.edit().putLong(KEY_SLEEP_AT_MS, atMs).apply(); }

    public boolean isShowSystemApps() { return prefs.getBoolean(KEY_SHOW_SYSTEM_APPS, false); }
    public void setShowSystemApps(boolean v) { prefs.edit().putBoolean(KEY_SHOW_SYSTEM_APPS, v).apply(); }

    public boolean isEasyModeEnabled() { return prefs.getBoolean(KEY_EASY_MODE, false); }
    public void setEasyModeEnabled(boolean v) { prefs.edit().putBoolean(KEY_EASY_MODE, v).apply(); }

    public boolean isShowAdvancedTools() { return prefs.getBoolean(KEY_SHOW_ADVANCED_TOOLS, false); }
    public void setShowAdvancedTools(boolean v) { prefs.edit().putBoolean(KEY_SHOW_ADVANCED_TOOLS, v).apply(); }

    public boolean isAutoSwitchPadEnabled() { return prefs.getBoolean(KEY_AUTO_SWITCH_PAD, false); }
    public void setAutoSwitchPadEnabled(boolean v) { prefs.edit().putBoolean(KEY_AUTO_SWITCH_PAD, v).apply(); }

    public boolean isAutoSwitchInputEnabled() { return prefs.getBoolean(KEY_AUTO_SWITCH_INPUT, false); }
    public void setAutoSwitchInputEnabled(boolean v) { prefs.edit().putBoolean(KEY_AUTO_SWITCH_INPUT, v).apply(); }

    public boolean isVolumeLinkPrompted(String tvId) { return prefs.getBoolean(KEY_VOL_LINK_PROMPTED_PREFIX + tvId, false); }
    public void setVolumeLinkPrompted(String tvId) { prefs.edit().putBoolean(KEY_VOL_LINK_PROMPTED_PREFIX + tvId, true).apply(); }

    /** Custom user-added Samsung Tizen apps stored as "appId=Name;appId2=Name2". */
    public java.util.List<String[]> getCustomSamsungApps() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        String raw = prefs.getString(KEY_CUSTOM_SAMSUNG_APPS, "");
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String item : raw.split(";")) {
            String[] parts = item.split("=", 2);
            if (parts.length == 2 && !parts[0].trim().isEmpty()) {
                out.add(new String[]{parts[0].trim(), parts[1].trim().isEmpty() ? parts[0].trim() : parts[1].trim()});
            }
        }
        return out;
    }

    public void addCustomSamsungApp(String appId, String name) {
        String id = appId == null ? "" : appId.trim().replace(";", "").replace("=", "");
        String nm = (name == null || name.trim().isEmpty()) ? id : name.trim().replace(";", "").replace("=", "");
        if (id.isEmpty()) return;
        java.util.List<String[]> cur = getCustomSamsungApps();
        for (String[] e : cur) {
            if (e[0].equals(id)) return;
        }
        cur.add(new String[]{id, nm});
        StringBuilder sb = new StringBuilder();
        for (String[] e : cur) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e[0]).append('=').append(e[1]);
        }
        prefs.edit().putString(KEY_CUSTOM_SAMSUNG_APPS, sb.toString()).apply();
    }

    public void syncLegacyFields(TvProfile p) {
        prefs.edit()
                .putString(KEY_HOST, p.host)
                .putString(KEY_TV_NAME, p.name)
                .putString(KEY_TAILSCALE_HOST, p.tailscaleHost)
                .putString(KEY_MAC, p.mac)
                .putBoolean(KEY_PAIRED, p.paired)
                .apply();
    }

    public String exportBackupJson() throws Exception {
        org.json.JSONObject root = new org.json.JSONObject();
        root.put("version", 1);
        root.put("activeTvId", getActiveTvId());
        root.put("easyMode", isEasyModeEnabled());
        root.put("autoSwitchPad", isAutoSwitchPadEnabled());
        root.put("autoKeyboard", isAutoKeyboardEnabled());
        root.put("phoneVolControlsTv", isPhoneVolControlsTv());
        root.put("haptics", isHapticsEnabled());
        root.put("tileMute", isTileMuteMode());
        root.put("shakeToMute", isShakeToMuteEnabled());
        root.put("flipToPause", isFlipToPauseEnabled());
        root.put("gyroSens", getGyroSensitivityPct());
        root.put("gyroDeadzone", getGyroDeadzonePct());
        root.put("gyroInvertX", isGyroInvertX());
        root.put("gyroInvertY", isGyroInvertY());
        root.put("gyroGrip", getGyroGrip());
        org.json.JSONArray arr = new org.json.JSONArray();
        for (TvProfile p : getSavedTvs()) arr.put(p.toJson());
        root.put("tvs", arr);
        return root.toString(2);
    }

    public int importBackupJson(String json) throws Exception {
        org.json.JSONObject root = new org.json.JSONObject(json);
        org.json.JSONArray arr = root.optJSONArray("tvs");
        int count = 0;
        if (arr != null && arr.length() > 0) {
            java.util.List<TvProfile> restored = new java.util.ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    restored.add(TvProfile.fromJson(o));
                    count++;
                }
            }
            if (!restored.isEmpty()) {
                saveTvs(restored);
                String activeId = root.optString("activeTvId", restored.get(0).id);
                setActiveTvId(activeId);
                syncLegacyFields(getActiveTv());
            }
        }
        if (root.has("easyMode")) setEasyModeEnabled(root.getBoolean("easyMode"));
        if (root.has("autoSwitchPad")) setAutoSwitchPadEnabled(root.getBoolean("autoSwitchPad"));
        if (root.has("autoKeyboard")) setAutoKeyboardEnabled(root.getBoolean("autoKeyboard"));
        if (root.has("phoneVolControlsTv")) setPhoneVolControlsTv(root.getBoolean("phoneVolControlsTv"));
        if (root.has("haptics")) setHapticsEnabled(root.getBoolean("haptics"));
        if (root.has("tileMute")) setTileMuteMode(root.getBoolean("tileMute"));
        if (root.has("shakeToMute")) setShakeToMuteEnabled(root.getBoolean("shakeToMute"));
        if (root.has("flipToPause")) setFlipToPauseEnabled(root.getBoolean("flipToPause"));
        if (root.has("gyroSens")) setGyroSensitivityPct(root.getInt("gyroSens"));
        if (root.has("gyroDeadzone")) setGyroDeadzonePct(root.getInt("gyroDeadzone"));
        if (root.has("gyroInvertX")) setGyroInvertX(root.getBoolean("gyroInvertX"));
        if (root.has("gyroInvertY")) setGyroInvertY(root.getBoolean("gyroInvertY"));
        if (root.has("gyroGrip")) setGyroGrip(root.getString("gyroGrip"));
        return count;
    }
}
