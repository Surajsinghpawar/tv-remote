package com.bravia.remote.tv;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves raw Android TV package names & DreamService component IDs
 * into crisp, human-readable app and screensaver names.
 */
public final class TvAppLabels {
    private static final Map<String, String> APP_MAP = new HashMap<>();
    private static final Map<String, String> DREAM_MAP = new HashMap<>();

    static {
        // Streaming & Media (Global + India)
        put("com.google.android.youtube.tv", "YouTube");
        put("com.google.android.youtube.tvmusic", "YouTube Music");
        put("com.google.android.youtube.tvkids", "YouTube Kids");
        put("com.liskovsoft.smarttubetv.beta", "SmartTube Beta");
        put("com.liskovsoft.smarttubetv", "SmartTube");
        put("com.teamsmart.videomanager.tv", "SmartTube");
        put("com.netflix.ninja", "Netflix");
        put("com.amazon.amazonvideo.livingroom", "Prime Video");
        put("com.amazon.avod.thirdpartyclient", "Prime Video");
        put("com.amazon.firebat", "Prime Video");
        put("com.amazon.firetv.youtube", "YouTube");
        put("com.amazon.bueller.music", "Amazon Music");
        put("in.startv.hotstar.dplus.tv", "JioHotstar");
        put("in.startv.hotstar", "JioHotstar");
        put("com.jio.media.stb.ondemand", "JioCinema");
        put("com.jio.jioplay.tv", "JioTV+");
        put("com.sonyliv", "SonyLIV");
        put("com.onemainstream.sonyliv.android", "SonyLIV");
        put("com.graymatrix.did", "ZEE5");
        put("com.zee5.amazon", "ZEE5");
        put("org.smarttube.stable", "SmartTube");
        put("com.discoveryplus.tv.fire", "discovery+");
        put("visnkmr.apps.filexplorer", "File Explorer");
        put("com.gxnet.castle.indiatv", "Castle TV");
        put("gamepass.fire.tv", "Xbox / Game Pass");
        put("com.apple.atve.sony.appletv", "Apple TV");
        put("com.apple.atve.androidtv.appletv", "Apple TV");
        put("com.disney.disneyplus", "Disney+");
        put("com.spotify.tv.android", "Spotify");
        put("com.gaana", "Gaana");
        put("com.jio.media.jiobeats", "JioSaavn");
        put("com.mxtech.videoplayer.tv", "MX Player TV");
        put("com.mxtech.videoplayer.television", "MX Player TV");
        put("com.mxtech.videoplayer.ad", "MX Player");
        put("tv.airtel.xstream.tvapp", "Airtel Xstream");
        put("com.suraj.tvdrop", "TV Drop");
        put("com.gathin.tvhome", "TV Home");
        put("com.gathin.btconnect", "BT Connect");
        put("io.github.sumyabazar1.weather", "Weather");
        put("com.lionlev.tv.capacity", "TV Capacity");
        put("com.stremio.one", "Stremio");
        put("com.plexapp.android", "Plex");
        put("org.xbmc.kodi", "Kodi");
        put("org.videolan.vlc", "VLC");
        put("tv.twitch.android.app", "Twitch");
        put("com.crunchyroll.crunchyroid", "Crunchyroll");
        put("com.mubi", "MUBI");
        put("com.erosnow", "Eros Now");
        put("com.viacom18.tv.voot", "Voot");
        put("com.sun.nxt", "Sun NXT");
        put("com.aha.tv", "aha");
        put("com.hoichoi.androidtv", "hoichoi");
        put("com.fancode", "FanCode");
        put("com.discoveryplus.tv.android", "discovery+");
        put("com.lionsgateplay.videoapp", "Lionsgate Play");
        put("com.shemaroo.shemaroome", "ShemarooMe");
        put("com.hungama.myplay.activity", "Hungama Play");
        put("com.tatasky.binge", "Tata Play Binge");
        put("com.airtel.tv", "Airtel Xstream");

        // TV Utilities, Browsers, Launchers & File Tools
        put("com.yablio.sendfilestotv", "Send Files to TV");
        put("com.esaba.downloader", "Downloader");
        put("com.cxinventor.file.explorer", "Cx File Explorer");
        put("com.estrongs.android.pop", "ES File Explorer");
        put("com.lonelycatgames.Xplore", "X-plore");
        put("pl.solidexplorer2", "Solid Explorer");
        put("com.ghisler.android.TotalCommander", "Total Commander");
        put("com.spocky.projengmenu", "Projectivy Launcher");
        put("dxidev.sideloadchannel2", "Sideload Channel");
        put("com.tvbrowser.android", "TV Bro");
        put("com.phlox.tvwebbrowser", "TV Bro");
        put("com.puffin.tv", "Puffin TV");
        put("com.aptoide.tv", "Aptoide TV");
        put("com.aurora.store", "Aurora Store");
        put("org.fdroid.fdroid", "F-Droid");
        put("com.surfshark.vpnclient.android", "Surfshark VPN");
        put("com.nordvpn.android", "NordVPN");
        put("com.expressvpn.vpn", "ExpressVPN");
        put("com.tailscale.ipn", "Tailscale");
        put("com.protonvpn.android", "Proton VPN");
        put("com.wireguard.android", "WireGuard");
        put("com.analiti.fastest.android", "analiti Speed Test");
        put("org.zwanoo.android.speedtest", "Speedtest");
        put("com.ionitech.airscreen", "AirScreen");
        put("com.waxrain.airplayer2", "AirPin");
        put("com.retroarch", "RetroArch");
        put("com.steamlink", "Steam Link");
        put("com.valvesoftware.steamlink", "Steam Link");
        put("com.limelight", "Moonlight");
        put("com.nvidia.geforcenow", "GeForce NOW");
        put("com.aerialviews.app", "Aerial Views");
        put("com.theothernt.aerialviews", "Aerial Views");
        put("com.neilturner.aerialviews", "Aerial Views");
        put("moe.shizuku.privileged.api", "Shizuku");
        put("com.mixplorer.silver", "MiXplorer");
        put("com.github.yuliskov.smartyoutubetv", "SmartTube");
        put("com.wolf.firelauncher", "Wolf Launcher");

        // Google TV & Android Core
        put("com.google.android.apps.tv.launcherx", "Google TV Home");
        put("com.google.android.tvlauncher", "Android TV Home");
        put("com.google.android.apps.tv.dreamx", "Ambient Mode");
        put("com.google.android.backdrop", "Backdrop Screensaver");
        put("com.google.android.apps.mediashell", "Google Cast");
        put("com.google.android.katniss", "Google Assistant");
        put("com.google.android.tv.remote.service", "TV Remote Service");
        put("com.google.android.gms", "Google Play Services");
        put("com.google.android.gsf", "Google Services Framework");
        put("com.android.vending", "Google Play Store");
        put("com.google.android.videos", "Google TV Movies");
        put("com.google.android.apps.photos", "Google Photos");
        put("com.google.android.deskclock", "Clock");
        put("com.google.android.webview", "Android WebView");
        put("com.google.android.tts", "Google Speech");
        put("com.android.tv.settings", "TV Settings");
        put("com.android.tv", "Live TV");
        put("com.realtek.tvmediaplay", "Media Player");
        put("com.sony.dtv.ecodashboard", "Eco Dashboard");
        put("com.sony.dtv.m2.seeds.iot", "Connected Devices");
        put("com.android.settings", "Settings");
        put("com.android.systemui", "System UI");
        put("com.android.dreams.basic", "Basic Screensavers");
        put("com.android.dreams.phototable", "Photo Frame");
        put("com.android.chrome", "Chrome");
        put("com.android.bluetooth", "Bluetooth");
        put("com.android.providers.media", "Media Storage");
        put("com.android.providers.downloads", "Downloads");
        put("com.android.gallery3d", "Gallery");
        put("com.android.packageinstaller", "Package Installer");
        put("com.google.android.packageinstaller", "Package Installer");
        put("com.google.android.permissioncontroller", "Permission Controller");
        put("com.android.intentresolver", "Intent Resolver");

        // Sony BRAVIA System Apps
        put("com.sony.dtv.braviasyncmenu", "BRAVIA Sync");
        put("com.sony.dtv.braviasyncservice", "BRAVIA Sync Service");
        put("com.sony.dtv.livingdecor", "Living Decor");
        put("com.sony.dtv.livingdecor.screensaver", "Living Decor");
        put("com.sony.dtv.tvinput.external", "External Inputs");
        put("com.sony.dtv.tvx", "Sony TV Player");
        put("com.sony.dtv.smarthelp", "Sony Help");
        put("com.sony.dtv.settings", "Sony Settings");
        put("com.sony.dtv.timers", "Timers & Clock");
        put("com.sony.dtv.usbmsgservice", "USB Notification");
        put("com.sony.dtv.osat.video", "Sony Video Player");
        put("com.sony.dtv.osat.music", "Sony Music Player");
        put("com.sony.dtv.osat.album", "Sony Album");
        put("com.sony.dtv.screensaver", "Sony Screensaver");
        put("com.sony.dtv.demoapp", "Demo Mode");

        // DreamService exact component overrides
        DREAM_MAP.put("com.google.android.apps.tv.dreamx/.service.Backdrop", "Ambient Mode (Google TV)");
        DREAM_MAP.put("com.google.android.backdrop/.Backdrop", "Backdrop Photos");
        DREAM_MAP.put("com.android.dreams.basic/.Colors", "Colors (Minimal Gradient)");
        DREAM_MAP.put("com.android.dreams.basic/.WebView", "WebView Dream");
        DREAM_MAP.put("com.android.dreams.phototable/.PhotoTableDream", "Photo Table");
        DREAM_MAP.put("com.android.dreams.phototable/.FlipperDream", "Photo Frame");
    }

    private TvAppLabels() {}

    private static void put(String pkg, String label) {
        APP_MAP.put(pkg, label);
    }

    public static String appName(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "Unknown";
        String exact = APP_MAP.get(pkg);
        if (exact != null) return exact;

        // Strip common reverse-DNS noise prefixes & suffixes
        String s = pkg;
        String[] prefixes = {
                "com.google.android.apps.", "com.google.android.", "com.android.providers.",
                "com.android.", "com.sony.dtv.", "com.sonymobile.", "com.realtek.",
                "com.amazon.", "com.netflix.", "com.", "org.", "net.", "in.", "io.", "tv.", "me.", "app."
        };
        for (String p : prefixes) {
            if (s.startsWith(p)) {
                s = s.substring(p.length());
                break;
            }
        }
        String[] suffixes = {
                ".androidtv", ".leanback", ".livingroom", ".prod", ".release",
                ".overlay", ".service", ".app", ".tv", ".stb", ".android", ".dplus"
        };
        for (String sf : suffixes) {
            if (s.endsWith(sf) && s.length() > sf.length() + 1) {
                s = s.substring(0, s.length() - sf.length());
            }
        }

        String pretty = prettifyToken(s.replace('.', ' ').replace('_', ' ').replace('-', ' '));
        if (pkg.startsWith("com.sony.dtv.") && !pretty.toLowerCase(Locale.US).startsWith("sony")) {
            return "Sony " + pretty;
        }
        return pretty.isEmpty() ? pkg : pretty;
    }

    public static String dreamName(String component) {
        if (component == null || component.isEmpty() || "null".equals(component)) {
            return "Default (Ambient Mode)";
        }
        String exact = DREAM_MAP.get(component);
        if (exact != null) return exact;

        int slash = component.indexOf('/');
        String pkg = slash > 0 ? component.substring(0, slash) : component;
        String cls = slash > 0 ? component.substring(slash + 1) : "";
        int lastDot = cls.lastIndexOf('.');
        String shortCls = lastDot >= 0 ? cls.substring(lastDot + 1) : cls;

        String lowerPkg = pkg.toLowerCase(Locale.US);
        if (lowerPkg.contains("dreamx")) return "Ambient Mode (Google TV)";
        if (lowerPkg.contains("backdrop")) return "Backdrop Photos";
        if (lowerPkg.contains("aerialviews")) return "Aerial Views (4K)";
        if (lowerPkg.contains("livingdecor")) return "Sony Living Decor";
        if (shortCls.equalsIgnoreCase("Colors")) return "Colors";
        if (shortCls.equalsIgnoreCase("PhotoTableDream")) return "Photo Table";
        if (shortCls.equalsIgnoreCase("FlipperDream")) return "Photo Frame";

        String app = appName(pkg);
        String cleanedCls = shortCls
                .replace("DreamService", "")
                .replace("ScreenSaver", "")
                .replace("Screensaver", "")
                .replace("Service", "")
                .replace("Dream", "")
                .trim();
        String prettyCls = prettifyToken(splitCamelCase(cleanedCls));
        if (prettyCls.isEmpty() || prettyCls.equalsIgnoreCase(app)) {
            return app;
        }
        return app + " · " + prettyCls;
    }

    private static String splitCamelCase(String s) {
        return s.replaceAll("([a-z])([A-Z])", "$1 $2")
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2")
                .replace('_', ' ')
                .trim();
    }

    private static String prettifyToken(String raw) {
        String[] parts = raw.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            if (p.length() <= 3 && (p.equalsIgnoreCase("tv") || p.equalsIgnoreCase("hd")
                    || p.equalsIgnoreCase("4k") || p.equalsIgnoreCase("ui") || p.equalsIgnoreCase("dns")
                    || p.equalsIgnoreCase("adb") || p.equalsIgnoreCase("vpn") || p.equalsIgnoreCase("usb")
                    || p.equalsIgnoreCase("mx") || p.equalsIgnoreCase("vlc") || p.equalsIgnoreCase("ott"))) {
                sb.append(p.toUpperCase(Locale.US));
            } else {
                sb.append(Character.toUpperCase(p.charAt(0)));
                if (p.length() > 1) sb.append(p.substring(1));
            }
        }
        return sb.toString();
    }
}
