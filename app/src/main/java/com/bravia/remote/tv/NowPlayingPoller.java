package com.bravia.remote.tv;

import android.os.SystemClock;

import com.bravia.remote.adb.AdbClient;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Android TV 14 (Google TV) `dumpsys media_session` verbatim and supports
 * smooth 1-second real-time playback timer interpolation with zero extra ADB traffic.
 */
public final class NowPlayingPoller {
    public static final class MediaInfo {
        public final String appPackage;
        public final String appName;
        public final String title;
        public final String subtitle;
        public final boolean isPlaying;
        public final boolean isPaused;
        public final boolean active;
        public final long positionMs;
        public final long durationMs;
        public final float speed;
        public final long fetchedAtElapsedMs;

        public MediaInfo(String appPackage, String title, String subtitle,
                         boolean isPlaying, boolean isPaused, boolean active,
                         long positionMs, long durationMs, float speed, long fetchedAtElapsedMs) {
            this.appPackage = appPackage == null ? "" : appPackage;
            this.appName = TvAppLabels.appName(this.appPackage);
            this.title = title == null ? "" : title.trim();
            this.subtitle = subtitle == null ? "" : subtitle.trim();
            this.isPlaying = isPlaying;
            this.isPaused = isPaused;
            this.active = active;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.speed = speed <= 0f ? 1f : speed;
            this.fetchedAtElapsedMs = fetchedAtElapsedMs;
        }

        public boolean hasContent() {
            return !title.isEmpty() || !appPackage.isEmpty() || isPlaying || isPaused;
        }

        /** Smooth real-time position estimate computed locally between polls. */
        public long currentPositionMs() {
            if (positionMs < 0) return -1;
            if (!isPlaying) return positionMs;
            long delta = Math.max(0L, SystemClock.elapsedRealtime() - fetchedAtElapsedMs);
            long est = positionMs + Math.round(delta * speed);
            if (durationMs > 0 && est > durationMs) est = durationMs;
            return est;
        }
    }

    private static final Pattern PKG_PAT = Pattern.compile("package=([a-zA-Z0-9._]+)");
    private static final Pattern ACTIVE_PAT = Pattern.compile("active=(true|false)");
    private static final Pattern STATE_PAT = Pattern.compile(
            "PlaybackState\\s*\\{[^}]*state=(?:[A-Z_]+\\()?(\\d+)\\)?[^}]*?position=(-?\\d+)(?:[^}]*?speed=([0-9.]+))?");
    private static final Pattern DESC_PAT = Pattern.compile("description=([^\\r\\n]+)");
    private static final Pattern DUR_PAT = Pattern.compile("duration=(-?\\d+)");
    private static final Pattern AUDIO_PKG_PAT = Pattern.compile("Audio playback[\\s\\S]*?packages=([a-zA-Z0-9._]+)");

    public static final class FetchResult {
        public final boolean ok;
        public final MediaInfo info;
        public FetchResult(boolean ok, MediaInfo info) {
            this.ok = ok;
            this.info = info;
        }
    }

    private NowPlayingPoller() {}

    public static MediaInfo fetch(AdbClient adb) {
        return fetchResult(adb).info;
    }

    public static FetchResult fetchResult(AdbClient adb) {
        try {
            String dump = adb.shell("dumpsys media_session", 4000);
            if (dump == null || dump.trim().isEmpty() || !dump.contains("Sessions Stack")) {
                return new FetchResult(false, null);
            }

            long nowElapsed = SystemClock.elapsedRealtime();
            String[] lines = dump.split("\\r?\\n");
            MediaInfo bestActivePlaying = null;
            MediaInfo bestActivePaused = null;
            MediaInfo bestFallbackPlaying = null;
            MediaInfo bestFallbackPaused = null;

            StringBuilder block = new StringBuilder();
            boolean inSessions = false;
            for (String line : lines) {
                if (line.contains("Sessions Stack")) {
                    inSessions = true;
                    continue;
                }
                if (inSessions && (line.startsWith("Audio playback") || line.startsWith("Media session config"))) {
                    if (block.length() > 0) {
                        MediaInfo m = parseBlock(block.toString(), nowElapsed);
                        if (m != null) {
                            if (m.active && m.isPlaying && bestActivePlaying == null) bestActivePlaying = m;
                            else if (m.active && m.isPaused && bestActivePaused == null) bestActivePaused = m;
                            else if (m.isPlaying && bestFallbackPlaying == null) bestFallbackPlaying = m;
                            else if (m.isPaused && bestFallbackPaused == null) bestFallbackPaused = m;
                        }
                        block.setLength(0);
                    }
                    inSessions = false;
                    continue;
                }
                if (!inSessions) continue;

                if (line.startsWith("    ") && !line.startsWith("      ") && line.contains("/")) {
                    if (block.length() > 0) {
                        MediaInfo m = parseBlock(block.toString(), nowElapsed);
                        if (m != null) {
                            if (m.active && m.isPlaying && bestActivePlaying == null) bestActivePlaying = m;
                            else if (m.active && m.isPaused && bestActivePaused == null) bestActivePaused = m;
                            else if (m.isPlaying && bestFallbackPlaying == null) bestFallbackPlaying = m;
                            else if (m.isPaused && bestFallbackPaused == null) bestFallbackPaused = m;
                        }
                        block.setLength(0);
                    }
                }
                block.append(line).append('\n');
            }
            if (block.length() > 0) {
                MediaInfo m = parseBlock(block.toString(), nowElapsed);
                if (m != null) {
                    if (m.active && m.isPlaying && bestActivePlaying == null) bestActivePlaying = m;
                    else if (m.active && m.isPaused && bestActivePaused == null) bestActivePaused = m;
                    else if (m.isPlaying && bestFallbackPlaying == null) bestFallbackPlaying = m;
                    else if (m.isPaused && bestFallbackPaused == null) bestFallbackPaused = m;
                }
            }

            if (bestActivePlaying != null) return new FetchResult(true, bestActivePlaying);
            if (bestActivePaused != null) return new FetchResult(true, bestActivePaused);

            Matcher am = AUDIO_PKG_PAT.matcher(dump);
            if (am.find()) {
                String audioPkg = am.group(1).trim();
                if (!audioPkg.isEmpty() && !"com.android.tv".equals(audioPkg) && !"com.android.bluetooth".equals(audioPkg)) {
                    return new FetchResult(true, new MediaInfo(audioPkg, TvAppLabels.appName(audioPkg), "Recent media",
                            true, false, false, -1, 0, 1f, nowElapsed));
                }
            }

            if (bestFallbackPlaying != null) return new FetchResult(true, bestFallbackPlaying);
            return new FetchResult(true, bestFallbackPaused);
        } catch (Exception e) {
            return new FetchResult(false, null);
        }
    }

    private static MediaInfo parseBlock(String b, long nowElapsed) {
        if (!b.contains("PlaybackState")) return null;
        Matcher sm = STATE_PAT.matcher(b);
        if (!sm.find()) return null;
        int state;
        try { state = Integer.parseInt(sm.group(1)); } catch (Exception e) { return null; }
        if (state == 7 || state == 0 || state == 1) return null;

        long pos = -1;
        try {
            long p = Long.parseLong(sm.group(2));
            if (p >= 0) pos = p;
        } catch (Exception ignored) {}

        float speed = 1f;
        if (sm.group(3) != null) {
            try { speed = Float.parseFloat(sm.group(3)); } catch (Exception ignored) {}
        }

        long dur = 0;
        Matcher durM = DUR_PAT.matcher(b);
        if (durM.find()) {
            try {
                long d = Long.parseLong(durM.group(1));
                if (d > 0) dur = d;
            } catch (Exception ignored) {}
        }

        boolean isPlaying = (state == 3 || state == 6);
        boolean isPaused = (state == 2);
        if (!isPlaying && !isPaused) return null;

        boolean active = false;
        Matcher actM = ACTIVE_PAT.matcher(b);
        if (actM.find()) active = "true".equals(actM.group(1));

        String pkg = "";
        Matcher pm = PKG_PAT.matcher(b);
        if (pm.find()) pkg = pm.group(1).trim();
        if ("com.android.bluetooth".equals(pkg) && !active) return null;

        String title = "";
        String subtitle = "";
        Matcher dm = DESC_PAT.matcher(b);
        if (dm.find()) {
            String desc = dm.group(1).trim();
            if (!"null".equalsIgnoreCase(desc)) {
                String[] parts = desc.split(",\\s*", 3);
                if (parts.length > 0) title = cleanPart(parts[0]);
                if (parts.length > 1) subtitle = cleanPart(parts[1]);
                if (subtitle.isEmpty() && parts.length > 2) subtitle = cleanPart(parts[2]);
            }
        }
        return new MediaInfo(pkg, title, subtitle, isPlaying, isPaused, active, pos, dur, speed, nowElapsed);
    }

    private static String cleanPart(String s) {
        if (s == null) return "";
        String t = s.trim();
        return ("null".equalsIgnoreCase(t) || t.isEmpty()) ? "" : t;
    }

    public static String formatTime(long ms) {
        if (ms < 0) return "";
        long sec = ms / 1000L;
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%d:%02d", m, s);
    }
}
