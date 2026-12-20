package com.bravia.remote.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.bravia.remote.R;
import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;
import com.bravia.remote.tv.MediaSaver;
import com.bravia.remote.tv.TvAppLabels;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Full App Control for Sony BRAVIA TV over ADB:
 * Filter User/System/All, Search, Launch, Force Stop, Clear Cache, Clear Data,
 * App Info, Enable/Disable, Export APK to Phone, and Uninstall.
 */
public final class AppControlActivity extends Activity {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private float density;
    private String filterMode = "user"; // user | sys | all
    private String searchQuery = "";
    private final List<String> packages = new ArrayList<>();
    private LinearLayout listContainer;
    private TextView tvCount;
    private TextView pillUser, pillSys, pillAll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        buildUi();
        loadPackages();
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
        title.setText("App Control");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18f);
        title.setTypeface(null, Typeface.BOLD);
        titleCol.addView(title);
        tvCount = new TextView(this);
        tvCount.setText("Loading TV apps…");
        tvCount.setTextColor(0xFF98989F);
        tvCount.setTextSize(11f);
        titleCol.addView(tvCount);
        header.addView(titleCol, tlp);

        TextView btnRefresh = new TextView(this);
        btnRefresh.setText("↻");
        btnRefresh.setTextColor(Color.WHITE);
        btnRefresh.setTextSize(18f);
        btnRefresh.setGravity(Gravity.CENTER);
        btnRefresh.setBackgroundResource(R.drawable.bg_glass_circle);
        btnRefresh.setOnClickListener(v -> loadPackages());
        header.addView(btnRefresh, new LinearLayout.LayoutParams(dp(40), dp(40)));
        root.addView(header);

        // Search input
        EditText etSearch = new EditText(this);
        etSearch.setBackgroundResource(R.drawable.bg_input_glass);
        etSearch.setHint("Filter packages…");
        etSearch.setHintTextColor(0xFF63636A);
        etSearch.setTextColor(Color.WHITE);
        etSearch.setTextSize(13.5f);
        etSearch.setSingleLine(true);
        etSearch.setPadding(dp(14), dp(10), dp(14), dp(10));
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                searchQuery = s.toString().trim().toLowerCase(Locale.US);
                renderList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        root.addView(etSearch, slp);

        // Filter pills
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackgroundResource(R.drawable.bg_segment_container);
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        fLp.topMargin = dp(10);
        fLp.bottomMargin = dp(10);
        pillUser = makeSeg("User", () -> switchFilter("user"));
        pillSys = makeSeg("System", () -> switchFilter("sys"));
        pillAll = makeSeg("All", () -> switchFilter("all"));
        seg.addView(pillUser, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        seg.addView(pillSys, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        seg.addView(pillAll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(seg, fLp);
        updateSegUi();

        ScrollView scroll = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private TextView makeSeg(String text, Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private void switchFilter(String mode) {
        filterMode = mode;
        updateSegUi();
        loadPackages();
    }

    private void updateSegUi() {
        styleSeg(pillUser, "user".equals(filterMode));
        styleSeg(pillSys, "sys".equals(filterMode));
        styleSeg(pillAll, "all".equals(filterMode));
    }

    private void styleSeg(TextView tv, boolean active) {
        tv.setBackgroundResource(active ? R.drawable.bg_segment_active : 0);
        tv.setTextColor(active ? Color.WHITE : 0xFF98989F);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void loadPackages() {
        tvCount.setText("Loading…");
        listContainer.removeAllViews();
        String flag = "user".equals(filterMode) ? "-3" : ("sys".equals(filterMode) ? "-s" : "");
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {
                mainHandler.post(() -> tvCount.setText("Tap ALLOW on TV screen…"));
            }
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        String raw = adb.shell("pm list packages " + flag);
                        List<String> list = new ArrayList<>();
                        for (String line : raw.split("\\r?\\n")) {
                            String t = line.trim();
                            if (t.startsWith("package:")) list.add(t.substring(8).trim());
                        }
                        Collections.sort(list, String::compareToIgnoreCase);
                        mainHandler.post(() -> {
                            packages.clear();
                            packages.addAll(list);
                            renderList();
                        });
                    } catch (Exception e) {
                        mainHandler.post(() -> tvCount.setText("Error: " + e.getMessage()));
                    }
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> tvCount.setText("ADB error: " + message));
            }
        });
    }

    private void renderList() {
        listContainer.removeAllViews();
        List<String> sorted = new ArrayList<>();
        for (String pkg : packages) {
            String label = TvAppLabels.appName(pkg);
            if (!searchQuery.isEmpty()
                    && !label.toLowerCase(Locale.US).contains(searchQuery)
                    && !pkg.toLowerCase(Locale.US).contains(searchQuery)) continue;
            sorted.add(pkg);
        }
        Collections.sort(sorted, (a, b) -> TvAppLabels.appName(a).compareToIgnoreCase(TvAppLabels.appName(b)));

        for (String pkg : sorted) {
            String label = TvAppLabels.appName(pkg);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_glass_pill);
            row.setPadding(dp(15), dp(10), dp(12), dp(10));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tvName = new TextView(this);
            tvName.setText(label);
            tvName.setTextColor(Color.WHITE);
            tvName.setTextSize(14f);
            tvName.setTypeface(null, Typeface.BOLD);
            tvName.setSingleLine(true);
            col.addView(tvName);

            TextView tvPkg = new TextView(this);
            tvPkg.setText(pkg);
            tvPkg.setTextColor(0xFF7A7A82);
            tvPkg.setTextSize(10.5f);
            tvPkg.setSingleLine(true);
            col.addView(tvPkg);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView more = new TextView(this);
            more.setText("⋮");
            more.setTextColor(0xFF98989F);
            more.setTextSize(18f);
            more.setPadding(dp(10), 0, dp(4), 0);
            row.addView(more);

            row.setOnClickListener(v -> showAppActions(pkg));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            listContainer.addView(row, lp);
        }
        tvCount.setText(sorted.size() + " apps");
    }

    private void showAppActions(String pkg) {
        String[] actions = {
                "Launch App",
                "Force Stop",
                "Clear Cache",
                "Clear App Data",
                "Open App Info on TV",
                "Disable App",
                "Enable App",
                "Export APK to Phone",
                "Uninstall"
        };
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle(TvAppLabels.appName(pkg) + "\n" + pkg)
                .setItems(actions, (d, i) -> {
                    switch (i) {
                        case 0: execApp("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 || monkey -p " + pkg + " 1", "Launched " + pkg); break;
                        case 1: execApp("am force-stop " + pkg, "Force stopped " + pkg); break;
                        case 2: execApp("rm -rf /sdcard/Android/data/" + pkg + "/cache/* 2>/dev/null; pm trim-caches 9999999999", "Cache cleared"); break;
                        case 3:
                            confirm("Clear Data?", "All data and logins for " + pkg + " will be erased.", () ->
                                    execApp("pm clear " + pkg, "Cleared data for " + pkg));
                            break;
                        case 4: execApp("am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:" + pkg, "Opened App Info"); break;
                        case 5: execApp("pm disable-user --user 0 " + pkg, "Disabled " + pkg); break;
                        case 6: execApp("pm enable " + pkg, "Enabled " + pkg); break;
                        case 7: exportApk(pkg); break;
                        case 8:
                            confirm("Uninstall?", "Remove " + pkg + " from the TV?", () ->
                                    execApp("pm uninstall " + pkg, "Uninstalled " + pkg, true));
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void execApp(String cmd, String okMsg) {
        execApp(cmd, okMsg, false);
    }

    private void execApp(String cmd, String okMsg, boolean reload) {
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {}
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        String out = adb.shell(cmd).trim();
                        mainHandler.post(() -> {
                            toast(out.isEmpty() ? okMsg : okMsg + "\n" + out);
                            if (reload) loadPackages();
                        });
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

    private void exportApk(String pkg) {
        toast("Exporting " + pkg + "…");
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {}
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        String pathOut = adb.shell("pm path " + pkg).trim();
                        String firstPath = "";
                        for (String line : pathOut.split("\\r?\\n")) {
                            if (line.startsWith("package:")) {
                                firstPath = line.substring(8).trim();
                                break;
                            }
                        }
                        if (firstPath.isEmpty()) throw new Exception("APK path not found");
                        final String remoteApk = firstPath;
                        final String fname = pkg + ".apk";
                        MediaSaver.saveDownload(AppControlActivity.this, fname,
                                "application/vnd.android.package-archive",
                                out -> adb.pullFile(remoteApk, out, null));
                        mainHandler.post(() -> toast("Exported to Downloads/Universal TV Remote/" + fname));
                    } catch (Exception e) {
                        mainHandler.post(() -> toast("Export failed: " + e.getMessage()));
                    }
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> toast("ADB error: " + message));
            }
        });
    }

    private void confirm(String title, String msg, Runnable yes) {
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("Confirm", (d, w) -> yes.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
