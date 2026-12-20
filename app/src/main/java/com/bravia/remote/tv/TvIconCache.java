package com.bravia.remote.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts and caches REAL TV app launcher icons locally on the phone!
 *   - Google TV / Fire TV: fetches APK path via `pm path`, pulls briefly to cache only if
 *     not yet cached, extracts the largest PNG icon (`ic_launcher`/`banner`/`icon`), deletes APK.
 *   - Roku: downloads crisp official channel icon from `http://<ip>:8060/query/icon/<id>`.
 * Memory + disk cached so the Apps Grid renders instantaneously after the first visit!
 */
public final class TvIconCache {
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final ConcurrentHashMap<String, Bitmap> MEM_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> IN_FLIGHT = new ConcurrentHashMap<>();

    public interface Callback {
        void onIconLoaded(String key, Bitmap bmp);
    }

    private TvIconCache() {}

    public static Bitmap getCached(Context context, String cacheKey) {
        Bitmap mem = MEM_CACHE.get(cacheKey);
        if (mem != null) return mem;
        File f = iconFile(context, cacheKey);
        if (f.exists() && f.length() > 64) {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) {
                MEM_CACHE.put(cacheKey, b);
                return b;
            }
        }
        return null;
    }

    public static void loadRokuIcon(Context context, String iconUrl, String appId, Callback cb) {
        String key = "roku_" + appId;
        Bitmap cached = getCached(context, key);
        if (cached != null) {
            cb.onIconLoaded(appId, cached);
            return;
        }
        if (IN_FLIGHT.putIfAbsent(key, true) != null) return;
        final Context appCtx = context.getApplicationContext();
        EXEC.execute(() -> {
            try {
                URL url = new URL(iconUrl);
                HttpURLConnection c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(3000);
                c.setReadTimeout(3000);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
                } finally {
                    c.disconnect();
                }
                byte[] bytes = bos.toByteArray();
                Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bmp != null) {
                    savePng(appCtx, key, bmp);
                    MEM_CACHE.put(key, bmp);
                    cb.onIconLoaded(appId, bmp);
                }
            } catch (Exception ignored) {
            } finally {
                IN_FLIGHT.remove(key);
            }
        });
    }

    private static final long MAX_ICON_BYTES = 450_000L;

    public static void loadAndroidAppIcon(Context context, String pkg, Callback cb) {
        if (pkg == null || pkg.isEmpty()) return;
        Bitmap cached = getCached(context, pkg);
        if (cached != null) {
            cb.onIconLoaded(pkg, cached);
            return;
        }
        if (IN_FLIGHT.putIfAbsent(pkg, true) != null) return;
        final Context appCtx = context.getApplicationContext();
        EXEC.execute(() -> {
            File tmpApk = new File(appCtx.getCacheDir(), "ico_" + Math.abs(pkg.hashCode()) + ".apk");
            try {
                if (!AdbManager.isConnected()) return;
                String pmPath = AdbManager.shellWithRetry(appCtx, "pm path " + pkg, 3500);
                String remoteApk = "";
                for (String line : pmPath.split("\\r?\\n")) {
                    String t = line.trim();
                    if (t.startsWith("package:") && (remoteApk.isEmpty() || t.contains("base.apk"))) {
                        remoteApk = t.substring(8).trim();
                        if (t.contains("base.apk")) break;
                    }
                }
                if (remoteApk.isEmpty()) return;

                Bitmap bmp = null;

                // Fast path: list & extract ONLY the tiny PNG/WebP icon on-TV via unzip + base64
                // (avoids pulling 40–100 MB APKs over Wi-Fi!)
                String listing = AdbManager.shellWithRetry(appCtx,
                        "unzip -l " + AdbManager.shellQuote(remoteApk) + " 2>/dev/null", 4500);
                if (listing != null && !listing.isEmpty()) {
                    String bestEntry = pickBestEntryFromUnzipList(listing);
                    if (bestEntry != null) {
                        String b64 = AdbManager.shellWithRetry(appCtx,
                                "unzip -p " + AdbManager.shellQuote(remoteApk) + " "
                                        + AdbManager.shellQuote(bestEntry) + " 2>/dev/null | base64",
                                6000);
                        if (b64 != null && b64.length() > 80) {
                            byte[] raw = Base64.decode(b64.replaceAll("\\s+", ""), Base64.DEFAULT);
                            bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                        }
                    }
                }

                // Fallback for older TVs without /system/bin/unzip: pull only if APK <= 28 MB
                if (bmp == null && (listing == null || listing.isEmpty())) {
                    String sizeOut = AdbManager.shellWithRetry(appCtx, "wc -c < " + AdbManager.shellQuote(remoteApk), 2500)
                            .trim().replaceAll("[^0-9]", "");
                    long size = sizeOut.isEmpty() ? 0 : Long.parseLong(sizeOut);
                    if (size > 0 && size <= 28L * 1024L * 1024L) {
                        final String targetApk = remoteApk;
                        final boolean[] ok = {false};
                        final CountDownLatch latch = new CountDownLatch(1);
                        AdbManager.ensureConnected(appCtx, new AdbManager.ConnectCallback() {
                            @Override public void onAwaitingApproval() {}
                            @Override public void onConnected(AdbClient adb) {
                                AdbManager.runAsync(() -> {
                                    try (FileOutputStream fos = new FileOutputStream(tmpApk)) {
                                        adb.pullFile(targetApk, fos, null);
                                        ok[0] = true;
                                    } catch (Exception ignored) {
                                    } finally {
                                        latch.countDown();
                                    }
                                });
                            }
                            @Override public void onError(String message) {
                                latch.countDown();
                            }
                        });
                        latch.await(9000, TimeUnit.MILLISECONDS);
                        if (ok[0] && tmpApk.exists()) {
                            bmp = extractBestIcon(tmpApk);
                        }
                    }
                }

                if (bmp != null) {
                    int maxDim = Math.max(bmp.getWidth(), bmp.getHeight());
                    Bitmap scaled = maxDim > 144
                            ? Bitmap.createScaledBitmap(bmp,
                                    Math.max(1, Math.round(bmp.getWidth() * 144f / maxDim)),
                                    Math.max(1, Math.round(bmp.getHeight() * 144f / maxDim)), true)
                            : bmp;
                    savePng(appCtx, pkg, scaled);
                    MEM_CACHE.put(pkg, scaled);
                    cb.onIconLoaded(pkg, scaled);
                }
            } catch (Exception ignored) {
            } finally {
                if (tmpApk.exists()) tmpApk.delete();
                IN_FLIGHT.remove(pkg);
            }
        });
    }

    private static String pickBestEntryFromUnzipList(String listing) {
        String best = null;
        int bestScore = -1;
        for (String line : listing.split("\\r?\\n")) {
            String t = line.trim();
            // unzip -l format: "   10382  1981-01-01 01:01   res/mipmap-xxhdpi-v4/ic_launcher.webp"
            String[] parts = t.split("\\s+", 4);
            if (parts.length < 4) continue;
            long size;
            try {
                size = Long.parseLong(parts[0]);
            } catch (NumberFormatException e) {
                continue;
            }
            if (size <= 300 || size >= MAX_ICON_BYTES) continue;
            String entry = parts[3].trim();
            int score = scoreIconEntry(entry);
            if (score > 15 && score > bestScore) {
                bestScore = score;
                best = entry;
            }
        }
        return best;
    }

    private static int scoreIconEntry(String rawName) {
        String n = rawName.toLowerCase();
        if ((!n.endsWith(".png") && !n.endsWith(".webp")) || n.contains(".9.png")) return -1;
        int score = 0;
        if (n.contains("ic_launcher")) score += 40;
        if (n.contains("app_icon")) score += 38;
        if (n.contains("tv_icon") || n.contains("icon.")) score += 25;
        if (n.contains("banner")) score += 16; // fallback banner if square icon absent
        if (n.contains("xxxhdpi")) score += 15;
        else if (n.contains("xxhdpi")) score += 12;
        else if (n.contains("xhdpi")) score += 9;
        else if (n.contains("hdpi")) score += 6;
        if (n.contains("round")) score += 3;
        if (n.contains("background") || n.contains("foreground") || n.contains("monochrome")
                || n.contains("placeholder")) score -= 30;
        return score;
    }

    private static Bitmap extractBestIcon(File apkFile) {
        try (ZipFile zip = new ZipFile(apkFile)) {
            ZipEntry best = null;
            int bestScore = -1;
            java.util.Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.getSize() <= 300 || e.getSize() >= MAX_ICON_BYTES) continue;
                int score = scoreIconEntry(e.getName());
                if (score > 15 && score > bestScore) {
                    bestScore = score;
                    best = e;
                }
            }
            if (best == null) return null;
            try (InputStream is = zip.getInputStream(best)) {
                return BitmapFactory.decodeStream(is);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void savePng(Context context, String key, Bitmap bmp) {
        try (FileOutputStream fos = new FileOutputStream(iconFile(context, key))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 90, fos);
        } catch (Exception ignored) {}
    }

    private static File iconFile(Context context, String key) {
        File dir = new File(context.getCacheDir(), "tv_icons");
        if (!dir.exists()) dir.mkdirs();
        String safe = key.replaceAll("[^a-zA-Z0-9._-]", "_");
        return new File(dir, safe + ".png");
    }

    public static void clearDiskCache(Context context) {
        MEM_CACHE.clear();
        File dir = new File(context.getCacheDir(), "tv_icons");
        if (dir.exists() && dir.isDirectory()) {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
        }
    }
}
