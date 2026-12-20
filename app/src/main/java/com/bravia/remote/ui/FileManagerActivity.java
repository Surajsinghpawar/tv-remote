package com.bravia.remote.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.bravia.remote.R;
import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;
import com.bravia.remote.tv.ApkInstaller;
import com.bravia.remote.tv.MediaSaver;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * TV File Manager over ADB with fast binary SYNC upload & download,
 * folder creation, rename, delete, and direct APK/APKS/XAPK/APKM install.
 */
public final class FileManagerActivity extends Activity {
    private static final int REQ_UPLOAD = 5001;
    private static final int FILE_MODE_0644 = 0100644;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private float density;
    private String currentPath = "/sdcard";
    private TextView tvPath;
    private TextView tvStatus;
    private LinearLayout listContainer;

    private static final class Entry {
        final String name;
        final boolean isDir;
        final String meta;

        Entry(String name, boolean isDir, String meta) {
            this.name = name;
            this.isDir = isDir;
            this.meta = meta;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        buildUi();
        loadDirectory(currentPath);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);
        root.setPadding(dp(16), dp(10), dp(16), dp(12));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnBack = new TextView(this);
        btnBack.setText("‹");
        btnBack.setTextColor(Color.WHITE);
        btnBack.setTextSize(26f);
        btnBack.setGravity(Gravity.CENTER);
        btnBack.setBackgroundResource(R.drawable.bg_glass_circle);
        btnBack.setOnClickListener(v -> finish());
        header.addView(btnBack, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(dp(12));

        TextView title = new TextView(this);
        title.setText("File Manager");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18f);
        title.setTypeface(null, Typeface.BOLD);
        titleCol.addView(title);

        tvPath = new TextView(this);
        tvPath.setText(currentPath);
        tvPath.setTextColor(0xFF98989F);
        tvPath.setTextSize(11f);
        tvPath.setSingleLine(true);
        titleCol.addView(tvPath);
        header.addView(titleCol, tlp);

        TextView btnNewFolder = makeTopPill("+ Dir");
        btnNewFolder.setOnClickListener(v -> promptNewFolder());
        header.addView(btnNewFolder, topPillLp(dp(6)));

        TextView btnUpload = makeTopPill("Upload");
        btnUpload.setTextColor(0xFF30D158);
        btnUpload.setOnClickListener(v -> pickFileToUpload());
        header.addView(btnUpload, topPillLp(0));

        root.addView(header);

        // Quick bookmark bar
        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        hscroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, dp(10), 0, dp(8));
        addBookmark(chips, "⬆ Up", () -> navigateUp());
        addBookmark(chips, "/sdcard", () -> loadDirectory("/sdcard"));
        addBookmark(chips, "Download", () -> loadDirectory("/sdcard/Download"));
        addBookmark(chips, "Movies", () -> loadDirectory("/sdcard/Movies"));
        addBookmark(chips, "Pictures", () -> loadDirectory("/sdcard/Pictures"));
        addBookmark(chips, "DCIM", () -> loadDirectory("/sdcard/DCIM"));
        addBookmark(chips, "OBB", () -> loadDirectory("/sdcard/Android/obb"));
        addBookmark(chips, "/tmp", () -> loadDirectory("/data/local/tmp"));
        hscroll.addView(chips);
        root.addView(hscroll);

        tvStatus = new TextView(this);
        tvStatus.setTextColor(0xFF8E8E93);
        tvStatus.setTextSize(11.5f);
        tvStatus.setPadding(dp(4), 0, dp(4), dp(6));
        root.addView(tvStatus);

        ScrollView scroll = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void addBookmark(LinearLayout row, String label, Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(11.5f);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        tv.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        row.addView(tv, lp);
    }

    private void navigateUp() {
        if ("/".equals(currentPath)) return;
        int idx = currentPath.lastIndexOf('/');
        String parent = idx <= 0 ? "/" : currentPath.substring(0, idx);
        loadDirectory(parent);
    }

    private void loadDirectory(String path) {
        currentPath = path;
        tvPath.setText(path);
        tvStatus.setText("Loading…");
        listContainer.removeAllViews();

        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override
            public void onAwaitingApproval() {
                mainHandler.post(() -> tvStatus.setText("Tap ALLOW on your TV screen…"));
            }

            @Override
            public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        // Reliable directory listing using POSIX ls -la
                        String out = adb.shell("ls -la " + AdbManager.shellQuote(path) + " 2>&1");
                        List<Entry> entries = parseLs(out);
                        mainHandler.post(() -> renderEntries(entries));
                    } catch (Exception e) {
                        mainHandler.post(() -> tvStatus.setText("Error: " + e.getMessage()));
                    }
                });
            }

            @Override
            public void onError(String message) {
                mainHandler.post(() -> tvStatus.setText("ADB error: " + message));
            }
        });
    }

    private List<Entry> parseLs(String out) {
        List<Entry> dirs = new ArrayList<>();
        List<Entry> files = new ArrayList<>();
        for (String raw : out.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("total ")) continue;
            if (!(line.startsWith("d") || line.startsWith("-") || line.startsWith("l"))) continue;
            boolean isDir = line.startsWith("d");
            // Standard toybox ls -la: perms links owner group size date time name...
            String[] parts = line.split("\\s+", 8);
            if (parts.length < 8) continue;
            String size = parts[4];
            String name = parts[7];
            if (line.startsWith("l") && name.contains(" -> ")) {
                String[] sp = name.split(" -> ", 2);
                name = sp[0];
                isDir = true;
            }
            if (".".equals(name) || "..".equals(name)) continue;
            String meta = isDir ? "Folder" : formatBytes(size) + "  ·  " + parts[5] + " " + parts[6];
            if (isDir) dirs.add(new Entry(name, true, meta));
            else files.add(new Entry(name, false, meta));
        }
        Collections.sort(dirs, (a, b) -> a.name.compareToIgnoreCase(b.name));
        Collections.sort(files, (a, b) -> a.name.compareToIgnoreCase(b.name));
        dirs.addAll(files);
        return dirs;
    }

    private void renderEntries(List<Entry> entries) {
        listContainer.removeAllViews();
        tvStatus.setText(entries.size() + " items");
        for (Entry e : entries) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_glass_pill);
            row.setPadding(dp(14), dp(11), dp(12), dp(11));

            TextView icon = new TextView(this);
            String lower = e.name.toLowerCase(Locale.US);
            if (e.isDir) icon.setText("📁");
            else if (lower.endsWith(".apk") || lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".apkm"))
                icon.setText("📦");
            else if (lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm"))
                icon.setText("🎬");
            else if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg"))
                icon.setText("🖼");
            else icon.setText("📄");
            icon.setTextSize(17f);
            row.addView(icon);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.setMarginStart(dp(10));

            TextView name = new TextView(this);
            name.setText(e.name);
            name.setTextColor(Color.WHITE);
            name.setTextSize(13.5f);
            name.setSingleLine(true);
            col.addView(name);

            TextView meta = new TextView(this);
            meta.setText(e.meta);
            meta.setTextColor(0xFF8E8E93);
            meta.setTextSize(11f);
            col.addView(meta);
            row.addView(col, clp);

            TextView more = new TextView(this);
            more.setText("⋮");
            more.setTextColor(0xFF98989F);
            more.setTextSize(19f);
            more.setPadding(dp(10), 0, dp(4), 0);
            more.setOnClickListener(v -> showEntryMenu(e));
            row.addView(more);

            String fullPath = "/".equals(currentPath) ? "/" + e.name : currentPath + "/" + e.name;
            row.setOnClickListener(v -> {
                if (e.isDir) {
                    loadDirectory(fullPath);
                } else {
                    showEntryMenu(e);
                }
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(7);
            listContainer.addView(row, rlp);
        }
    }

    private void showEntryMenu(Entry e) {
        String fullPath = "/".equals(currentPath) ? "/" + e.name : currentPath + "/" + e.name;
        String lower = e.name.toLowerCase(Locale.US);
        boolean isPkg = !e.isDir && (lower.endsWith(".apk") || lower.endsWith(".apks")
                || lower.endsWith(".xapk") || lower.endsWith(".apkm"));

        List<String> opts = new ArrayList<>();
        if (isPkg) opts.add("Install on TV");
        if (!e.isDir) opts.add("Download to Phone");
        opts.add("Rename");
        opts.add("Delete");

        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle(e.name)
                .setItems(opts.toArray(new String[0]), (d, i) -> {
                    String act = opts.get(i);
                    if ("Install on TV".equals(act)) {
                        installRemote(fullPath, e.name);
                    } else if ("Download to Phone".equals(act)) {
                        downloadFile(fullPath, e.name);
                    } else if ("Rename".equals(act)) {
                        promptRename(fullPath, e.name);
                    } else if ("Delete".equals(act)) {
                        confirmDelete(fullPath, e.name, e.isDir);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void installRemote(String path, String name) {
        TextView tv = new TextView(this);
        tv.setTextColor(Color.WHITE);
        tv.setPadding(dp(20), dp(14), dp(20), dp(14));
        tv.setText("Installing " + name + "…");
        AlertDialog dlg = new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Install Package")
                .setView(tv)
                .setCancelable(false)
                .setPositiveButton("Close", null)
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);

        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {}
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> ApkInstaller.installRemoteFile(adb, path, new ApkInstaller.Callback() {
                    @Override public void onStatus(String status) {
                        mainHandler.post(() -> tv.setText(status));
                    }
                    @Override public void onComplete(boolean success, String message) {
                        mainHandler.post(() -> {
                            tv.setText((success ? "✓ Installed!\n\n" : "✕ Failed:\n\n") + message);
                            dlg.setCancelable(true);
                            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                        });
                    }
                }));
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> {
                    tv.setText("ADB error: " + message);
                    dlg.setCancelable(true);
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                });
            }
        });
    }

    private void downloadFile(String remotePath, String name) {
        toast("Downloading " + name + "…");
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {}
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        MediaSaver.saveDownload(FileManagerActivity.this, name, "application/octet-stream",
                                out -> adb.pullFile(remotePath, out, null));
                        mainHandler.post(() -> toast("Saved to Downloads/Universal TV Remote/" + name));
                    } catch (Exception ex) {
                        mainHandler.post(() -> toast("Download failed: " + ex.getMessage()));
                    }
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> toast("ADB error: " + message));
            }
        });
    }

    private void promptNewFolder() {
        EditText et = makeInput("Folder name");
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("New Folder")
                .setView(wrap(et))
                .setPositiveButton("Create", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) return;
                    String target = "/".equals(currentPath) ? "/" + name : currentPath + "/" + name;
                    runShellAndReload("mkdir -p " + AdbManager.shellQuote(target));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void promptRename(String fullPath, String oldName) {
        EditText et = makeInput("New name");
        et.setText(oldName);
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Rename")
                .setView(wrap(et))
                .setPositiveButton("Rename", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty() || name.equals(oldName)) return;
                    String target = "/".equals(currentPath) ? "/" + name : currentPath + "/" + name;
                    runShellAndReload("mv " + AdbManager.shellQuote(fullPath) + " " + AdbManager.shellQuote(target));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmDelete(String fullPath, String name, boolean isDir) {
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Delete " + (isDir ? "Folder?" : "File?"))
                .setMessage(name)
                .setPositiveButton("Delete", (d, w) ->
                        runShellAndReload("rm -rf " + AdbManager.shellQuote(fullPath)))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void runShellAndReload(String cmd) {
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {}
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        adb.shell(cmd);
                        mainHandler.post(() -> loadDirectory(currentPath));
                    } catch (Exception e) {
                        mainHandler.post(() -> toast("Failed: " + e.getMessage()));
                    }
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> toast("ADB error: " + message));
            }
        });
    }

    private void pickFileToUpload() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_UPLOAD);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_UPLOAD && resultCode == RESULT_OK && data != null && data.getData() != null) {
            uploadUri(data.getData());
        }
    }

    private void uploadUri(Uri uri) {
        String name = ApkInstaller.queryDisplayName(this, uri);
        long size = ApkInstaller.querySize(this, uri);
        String target = "/".equals(currentPath) ? "/" + name : currentPath + "/" + name;
        tvStatus.setText("Uploading " + name + "…");

        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {}
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try (InputStream is = getContentResolver().openInputStream(uri)) {
                        if (is == null) throw new Exception("Cannot open file");
                        adb.pushFile(is, size, target, FILE_MODE_0644, (done, tot) -> {
                            String txt = tot > 0
                                    ? "Uploading " + name + " (" + ((done * 100L) / tot) + "%)"
                                    : "Uploading " + name + " (" + (done / 1024) + " KB)";
                            mainHandler.post(() -> tvStatus.setText(txt));
                        });
                        mainHandler.post(() -> {
                            toast("Uploaded " + name);
                            loadDirectory(currentPath);
                        });
                    } catch (Exception e) {
                        mainHandler.post(() -> {
                            toast("Upload failed: " + e.getMessage());
                            tvStatus.setText("Upload failed");
                        });
                    }
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> toast("ADB error: " + message));
            }
        });
    }

    private TextView makeTopPill(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        tv.setPadding(dp(12), 0, dp(12), 0);
        return tv;
    }

    private LinearLayout.LayoutParams topPillLp(int endMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMarginEnd(endMargin);
        return lp;
    }

    private EditText makeInput(String hint) {
        EditText et = new EditText(this);
        et.setBackgroundResource(R.drawable.bg_input_glass);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(0xFF63636A);
        et.setHint(hint);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        return et;
    }

    private LinearLayout wrap(View v) {
        LinearLayout w = new LinearLayout(this);
        w.setPadding(dp(20), dp(12), dp(20), dp(4));
        w.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return w;
    }

    private String formatBytes(String raw) {
        try {
            long b = Long.parseLong(raw);
            if (b < 1024) return b + " B";
            if (b < 1024 * 1024) return (b / 1024) + " KB";
            return String.format(Locale.US, "%.1f MB", b / (1024f * 1024f));
        } catch (Exception e) {
            return raw;
        }
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
