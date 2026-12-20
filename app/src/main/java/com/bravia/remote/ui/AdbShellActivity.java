package com.bravia.remote.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.bravia.remote.R;
import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;

/**
 * Pitch-black monospace ADB Shell terminal running live commands straight on the TV.
 */
public final class AdbShellActivity extends Activity {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private float density;
    private TextView tvOutput;
    private ScrollView scroll;
    private EditText etCmd;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        buildUi();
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

        TextView title = new TextView(this);
        title.setText("ADB Shell");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18f);
        title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(dp(12));
        header.addView(title, tlp);

        TextView btnCopy = makePill("Copy");
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ADB", tvOutput.getText()));
            Toast.makeText(this, "Copied output", Toast.LENGTH_SHORT).show();
        });
        header.addView(btnCopy, pillLp(dp(6)));

        TextView btnClear = makePill("Clear");
        btnClear.setOnClickListener(v -> tvOutput.setText(""));
        header.addView(btnClear, pillLp(0));
        root.addView(header);

        // Quick preset chips
        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        hscroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, dp(10), 0, dp(8));
        addPreset(chips, "Model", "getprop ro.product.model");
        addPreset(chips, "Apps (-3)", "pm list packages -3");
        addPreset(chips, "RAM", "free -m");
        addPreset(chips, "Storage", "df -h /data");
        addPreset(chips, "IP", "ip addr show wlan0");
        addPreset(chips, "Display", "wm size; wm density");
        addPreset(chips, "Uptime", "uptime");
        hscroll.addView(chips);
        root.addView(hscroll);

        // Terminal output console
        scroll = new ScrollView(this);
        scroll.setBackgroundResource(R.drawable.bg_input_glass);
        scroll.setPadding(dp(12), dp(12), dp(12), dp(12));
        tvOutput = new TextView(this);
        tvOutput.setTextColor(0xFF30D158);
        tvOutput.setTextSize(11.5f);
        tvOutput.setTypeface(Typeface.MONOSPACE);
        tvOutput.setTextIsSelectable(true);
        tvOutput.setText("Sony BRAVIA ADB Shell ready.\nTap a preset or enter any command below.\n");
        scroll.addView(tvOutput);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.bottomMargin = dp(10);
        root.addView(scroll, slp);

        // Input row
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundResource(R.drawable.bg_glass_pill);
        inputRow.setPadding(dp(14), dp(4), dp(6), dp(4));

        etCmd = new EditText(this);
        etCmd.setBackgroundColor(Color.TRANSPARENT);
        etCmd.setHint("shell command…");
        etCmd.setHintTextColor(0xFF63636A);
        etCmd.setTextColor(Color.WHITE);
        etCmd.setTypeface(Typeface.MONOSPACE);
        etCmd.setTextSize(13f);
        etCmd.setSingleLine(true);
        etCmd.setImeOptions(EditorInfo.IME_ACTION_SEND);
        etCmd.setOnEditorActionListener((tv, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEND || id == EditorInfo.IME_ACTION_DONE) {
                runCommand(etCmd.getText().toString().trim());
                return true;
            }
            return false;
        });
        inputRow.addView(etCmd, new LinearLayout.LayoutParams(0, dp(40), 1f));

        TextView btnRun = new TextView(this);
        btnRun.setText("RUN");
        btnRun.setTextColor(Color.BLACK);
        btnRun.setTextSize(11.5f);
        btnRun.setTypeface(null, Typeface.BOLD);
        btnRun.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setCornerRadius(dp(18));
        gd.setColor(0xFF30D158);
        btnRun.setBackground(gd);
        btnRun.setPadding(dp(14), 0, dp(14), 0);
        btnRun.setOnClickListener(v -> runCommand(etCmd.getText().toString().trim()));
        inputRow.addView(btnRun, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));

        root.addView(inputRow);
        setContentView(root);
    }

    private void addPreset(LinearLayout row, String label, String cmd) {
        TextView tv = makePill(label);
        tv.setOnClickListener(v -> runCommand(cmd));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        lp.setMarginEnd(dp(6));
        row.addView(tv, lp);
    }

    private void runCommand(String cmd) {
        if (cmd.isEmpty()) return;
        etCmd.setText("");
        append("$ " + cmd + "\n");
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {
                mainHandler.post(() -> append("[Waiting for ALLOW on TV screen…]\n"));
            }
            @Override public void onConnected(AdbClient adb) {
                AdbManager.runAsync(() -> {
                    try {
                        String out = adb.shell(cmd, 30000);
                        mainHandler.post(() -> append((out.isEmpty() ? "(no output)" : out.trim()) + "\n\n"));
                    } catch (Exception e) {
                        mainHandler.post(() -> append("[error: " + e.getMessage() + "]\n\n"));
                    }
                });
            }
            @Override public void onError(String message) {
                mainHandler.post(() -> append("[ADB offline: " + message + "]\n\n"));
            }
        });
    }

    private void append(String s) {
        tvOutput.append(s);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private TextView makePill(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(11.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        tv.setPadding(dp(12), 0, dp(12), 0);
        return tv;
    }

    private LinearLayout.LayoutParams pillLp(int end) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        lp.setMarginEnd(end);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
