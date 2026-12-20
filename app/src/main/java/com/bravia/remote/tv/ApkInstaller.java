package com.bravia.remote.tv;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Installs ALL Android TV package formats straight from the phone via ADB:
 * - Single .apk
 * - Split APK bundles: .apks, .xapk, .apkm (including automatic .obb extraction!)
 */
public final class ApkInstaller {
    private static final int FILE_MODE_0644 = 0100644;

    public interface Callback {
        void onStatus(String status);
        void onComplete(boolean success, String message);
    }

    private ApkInstaller() {}

    public static String queryDisplayName(Context context, Uri uri) {
        String name = "package.apk";
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String s = c.getString(idx);
                    if (s != null && !s.isEmpty()) name = s;
                }
            }
        } catch (Exception ignored) {}
        return name;
    }

    public static long querySize(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {}
        return -1;
    }

    public static void installFromUri(Context context, AdbClient adb, Uri uri, Callback cb) {
        ContentResolver cr = context.getContentResolver();
        String displayName = queryDisplayName(context, uri);
        String lower = displayName.toLowerCase(Locale.US);
        String tmpDir = "/data/local/tmp/bravia_inst_" + System.currentTimeMillis();

        try {
            if (lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".apkm") || lower.endsWith(".zip")) {
                installBundle(cr, adb, uri, displayName, tmpDir, cb);
            } else {
                installSingleApk(cr, adb, uri, displayName, tmpDir, cb);
            }
        } catch (Exception e) {
            cleanupTemp(adb, tmpDir);
            cb.onComplete(false, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    public static void installRemoteFile(AdbClient adb, String remotePath, Callback cb) {
        String lower = remotePath.toLowerCase(Locale.US);
        try {
            cb.onStatus("Installing " + basename(remotePath) + " on TV…");
            if (lower.endsWith(".apk")) {
                String out = adb.shell("pm install -r -d -g " + AdbManager.shellQuote(remotePath), 120000);
                boolean ok = out.contains("Success");
                cb.onComplete(ok, out.trim());
            } else {
                // Bundle already on TV: unzip to tmp dir on TV and install splits via install-create/write/commit
                String tmpDir = "/data/local/tmp/bravia_inst_" + System.currentTimeMillis();
                adb.shell("mkdir -p " + tmpDir + " && unzip -o " + AdbManager.shellQuote(remotePath) + " -d " + tmpDir, 120000);
                String list = adb.shell("find " + tmpDir + " -maxdepth 3 -name '*.apk'").trim();
                if (list.isEmpty()) {
                    cleanupTemp(adb, tmpDir);
                    cb.onComplete(false, "No .apk files found inside bundle (try installing from phone picker).");
                    return;
                }
                List<String> apkPaths = new ArrayList<>();
                for (String line : list.split("\\r?\\n")) {
                    String p = line.trim();
                    if (!p.isEmpty()) apkPaths.add(p);
                }
                String result = installSplitPathsOnTv(adb, apkPaths, cb);
                cleanupTemp(adb, tmpDir);
                cb.onComplete(result.contains("Success"), result);
            }
        } catch (Exception e) {
            cb.onComplete(false, e.getMessage() == null ? "Install failed" : e.getMessage());
        }
    }

    private static void installSingleApk(ContentResolver cr, AdbClient adb, Uri uri,
                                         String displayName, String tmpDir, Callback cb) throws Exception {
        String safeName = displayName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!safeName.toLowerCase(Locale.US).endsWith(".apk")) safeName += ".apk";
        String remotePath = tmpDir + "/" + safeName;
        long total = -1;
        try {
            try (android.content.res.AssetFileDescriptor afd = cr.openAssetFileDescriptor(uri, "r")) {
                if (afd != null) total = afd.getLength();
            }
        } catch (Exception ignored) {}

        adb.shell("mkdir -p " + tmpDir);
        cb.onStatus("Uploading " + displayName + "…");
        final long finalTotal = total;
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) throw new Exception("Cannot open selected file");
            adb.pushFile(is, finalTotal, remotePath, FILE_MODE_0644, (done, tot) -> {
                if (tot > 0) {
                    int pct = (int) Math.min(100, (done * 100L) / tot);
                    cb.onStatus("Uploading " + displayName + " (" + pct + "%)");
                } else {
                    cb.onStatus("Uploading " + displayName + " (" + (done / 1024) + " KB)");
                }
            });
        }

        cb.onStatus("Installing APK on TV…");
        String out = adb.shell("pm install -r -d -g " + AdbManager.shellQuote(remotePath), 180000).trim();
        if (out.contains("INSTALL_FAILED_VERIFICATION_FAILURE") || out.toLowerCase(Locale.US).contains("bad option")) {
            out = adb.shell("pm install -r -d " + AdbManager.shellQuote(remotePath), 180000).trim();
        }
        cleanupTemp(adb, tmpDir);
        cb.onComplete(out.contains("Success"), out.isEmpty() ? "No response from package manager" : out);
    }

    private static void installBundle(ContentResolver cr, AdbClient adb, Uri uri,
                                      String displayName, String tmpDir, Callback cb) throws Exception {
        adb.shell("mkdir -p " + tmpDir);
        List<String> remoteApks = new ArrayList<>();
        int obbCount = 0;

        cb.onStatus("Unpacking " + displayName + "…");
        try (InputStream is = cr.openInputStream(uri);
             ZipInputStream zis = new ZipInputStream(is)) {
            if (is == null) throw new Exception("Cannot open bundle file");
            ZipEntry entry;
            int idx = 0;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String entryName = entry.getName();
                String entryLower = entryName.toLowerCase(Locale.US);

                if (entryLower.endsWith(".apk")) {
                    idx++;
                    String base = basename(entryName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    String remotePath = tmpDir + "/split_" + idx + "_" + base;
                    byte[] bytes = readEntry(zis);
                    cb.onStatus("Uploading split " + idx + ": " + base + " (" + (bytes.length / 1024) + " KB)");
                    adb.pushFile(new ByteArrayInputStream(bytes), bytes.length, remotePath, FILE_MODE_0644, null);
                    remoteApks.add(remotePath);
                } else if (entryLower.endsWith(".obb")) {
                    // XAPK OBB path usually looks like Android/obb/<package>/<file>.obb
                    String relObb = entryName;
                    int obbIdx = relObb.indexOf("Android/obb/");
                    if (obbIdx >= 0) {
                        relObb = "/sdcard/" + relObb.substring(obbIdx);
                    } else {
                        relObb = "/sdcard/Download/" + basename(entryName);
                    }
                    String parentDir = relObb.substring(0, relObb.lastIndexOf('/'));
                    adb.shell("mkdir -p " + AdbManager.shellQuote(parentDir));
                    byte[] bytes = readEntry(zis);
                    cb.onStatus("Uploading OBB: " + basename(relObb) + "…");
                    adb.pushFile(new ByteArrayInputStream(bytes), bytes.length, relObb, FILE_MODE_0644, null);
                    obbCount++;
                }
                zis.closeEntry();
            }
        }

        if (remoteApks.isEmpty()) {
            cleanupTemp(adb, tmpDir);
            cb.onComplete(false, "No .apk files found inside " + displayName);
            return;
        }

        String result = installSplitPathsOnTv(adb, remoteApks, cb);
        cleanupTemp(adb, tmpDir);
        boolean ok = result.contains("Success");
        if (ok && obbCount > 0) {
            result += " (+" + obbCount + " OBB)";
        }
        cb.onComplete(ok, result);
    }

    private static String installSplitPathsOnTv(AdbClient adb, List<String> remoteApks, Callback cb) throws Exception {
        if (remoteApks.size() == 1) {
            cb.onStatus("Installing APK on TV…");
            return adb.shell("pm install -r -d " + AdbManager.shellQuote(remoteApks.get(0)), 180000).trim();
        }

        cb.onStatus("Creating split install session (" + remoteApks.size() + " APKs)…");
        String createOut = adb.shell("pm install-create -r -d", 30000).trim();
        Matcher m = Pattern.compile("\\[(\\d+)]").matcher(createOut);
        if (!m.find()) {
            return "install-create failed: " + createOut;
        }
        String sessionId = m.group(1);

        try {
            for (int i = 0; i < remoteApks.size(); i++) {
                String path = remoteApks.get(i);
                String sizeStr = adb.shell("wc -c < " + AdbManager.shellQuote(path)).trim().replaceAll("[^0-9]", "");
                cb.onStatus("Writing split " + (i + 1) + "/" + remoteApks.size() + "…");
                String wOut = adb.shell("pm install-write -S " + sizeStr + " " + sessionId + " split_" + i + " "
                        + AdbManager.shellQuote(path), 120000).trim();
                if (!wOut.toLowerCase(Locale.US).contains("success")) {
                    adb.shell("pm install-abandon " + sessionId);
                    return "install-write failed: " + wOut;
                }
            }
            cb.onStatus("Committing install session…");
            return adb.shell("pm install-commit " + sessionId, 180000).trim();
        } catch (Exception e) {
            try { adb.shell("pm install-abandon " + sessionId); } catch (Exception ignored) {}
            throw e;
        }
    }

    private static void cleanupTemp(AdbClient adb, String tmpDir) {
        try { adb.shell("rm -rf " + tmpDir); } catch (Exception ignored) {}
    }

    private static byte[] readEntry(ZipInputStream zis) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = zis.read(buf)) >= 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String basename(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
