package com.bravia.remote.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.R;
import com.bravia.remote.proto.RemoteKeyCode;
import com.bravia.remote.tv.RemoteSessionHolder;

/**
 * Full-screen landscape OLED glass GamePad controller over Android TV Remote Protocol v2.
 * Supports simultaneous hold/release (DIR_START_LONG / DIR_END_LONG) for responsive play:
 * L2/L1/R1/R2 shoulders, circular D-pad, A/B/X/Y color-accented face buttons, Select/Start/Home.
 */
public final class GamePadActivity extends Activity {
    private RemoteHaptics haptics;
    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        haptics = new RemoteHaptics(this);
        haptics.setEnabled(new AppPrefs(this).isHapticsEnabled());

        if (RemoteSessionHolder.get() == null || !RemoteSessionHolder.get().isConnected()) {
            Toast.makeText(this, "Connect to TV on the main remote first", Toast.LENGTH_SHORT).show();
        }

        setContentView(buildGamePadUi());
    }

    private View buildGamePadUi() {
        RelativeLayout root = new RelativeLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(dp(24), dp(16), dp(24), dp(16));

        // Top Shoulders Row: L2 L1  [EXIT]  R1 R2
        LinearLayout top = new LinearLayout(this);
        top.setId(View.generateViewId());
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        top.addView(shoulderBtn("L2", RemoteKeyCode.KEYCODE_BUTTON_L2), shoulderLp(dp(8)));
        top.addView(shoulderBtn("L1", RemoteKeyCode.KEYCODE_BUTTON_L1), shoulderLp(0));

        View spacer1 = new View(this);
        top.addView(spacer1, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnExit = new TextView(this);
        btnExit.setText("×  EXIT");
        btnExit.setTextColor(0xFF98989F);
        btnExit.setTextSize(11.5f);
        btnExit.setTypeface(null, Typeface.BOLD);
        btnExit.setGravity(Gravity.CENTER);
        btnExit.setBackgroundResource(R.drawable.bg_glass_pill);
        btnExit.setPadding(dp(16), dp(8), dp(16), dp(8));
        btnExit.setOnClickListener(v -> finish());
        top.addView(btnExit);

        View spacer2 = new View(this);
        top.addView(spacer2, new LinearLayout.LayoutParams(0, 1, 1f));

        top.addView(shoulderBtn("R1", RemoteKeyCode.KEYCODE_BUTTON_R1), shoulderLp(dp(8)));
        top.addView(shoulderBtn("R2", RemoteKeyCode.KEYCODE_BUTTON_R2), shoulderLp(0));

        RelativeLayout.LayoutParams topLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        root.addView(top, topLp);

        // Left: Large D-pad
        DpadView dpad = new DpadView(this);
        dpad.setHaptics(haptics);
        dpad.setOnKeyListener(RemoteSessionHolder::sendKey);
        RelativeLayout.LayoutParams dpadLp = new RelativeLayout.LayoutParams(dp(236), dp(236));
        dpadLp.addRule(RelativeLayout.ALIGN_PARENT_START);
        dpadLp.addRule(RelativeLayout.CENTER_VERTICAL);
        dpadLp.topMargin = dp(28);
        root.addView(dpad, dpadLp);

        // Center: SELECT / HOME / START
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.CENTER);
        mid.addView(pillBtn("SELECT", RemoteKeyCode.KEYCODE_BUTTON_SELECT, 0xFFD1D1D6), midLp());
        mid.addView(pillBtn("HOME", RemoteKeyCode.KEYCODE_HOME, Color.WHITE), midLp());
        mid.addView(pillBtn("START", RemoteKeyCode.KEYCODE_BUTTON_START, 0xFFD1D1D6), midLp());

        RelativeLayout.LayoutParams midLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        midLp.addRule(RelativeLayout.CENTER_IN_PARENT);
        midLp.topMargin = dp(48);
        root.addView(mid, midLp);

        // Bottom Center: BACK & MENU
        LinearLayout botMid = new LinearLayout(this);
        botMid.setOrientation(LinearLayout.HORIZONTAL);
        botMid.setGravity(Gravity.CENTER);
        botMid.addView(pillBtn("BACK", RemoteKeyCode.KEYCODE_BACK, 0xFF98989F), midLp());
        botMid.addView(pillBtn("MENU", RemoteKeyCode.KEYCODE_MENU, 0xFF98989F), midLp());

        RelativeLayout.LayoutParams bmLp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bmLp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        bmLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        root.addView(botMid, bmLp);

        // Right: Classic A / B / X / Y diamond
        FrameLayout abxy = new FrameLayout(this);
        int padSize = dp(236);
        int btnSz = dp(66);

        // Y (top)
        abxy.addView(faceBtn("Y", RemoteKeyCode.KEYCODE_BUTTON_Y, 0xFFFFD60A),
                diamondLp(btnSz, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(8), 0, 0));
        // A (bottom)
        abxy.addView(faceBtn("A", RemoteKeyCode.KEYCODE_BUTTON_A, 0xFF30D158),
                diamondLp(btnSz, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, dp(8)));
        // X (left)
        abxy.addView(faceBtn("X", RemoteKeyCode.KEYCODE_BUTTON_X, 0xFF0A84FF),
                diamondLp(btnSz, Gravity.START | Gravity.CENTER_VERTICAL, dp(8), 0, 0, 0));
        // B (right)
        abxy.addView(faceBtn("B", RemoteKeyCode.KEYCODE_BUTTON_B, 0xFFFF453A),
                diamondLp(btnSz, Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, dp(8), 0));

        RelativeLayout.LayoutParams abxyLp = new RelativeLayout.LayoutParams(padSize, padSize);
        abxyLp.addRule(RelativeLayout.ALIGN_PARENT_END);
        abxyLp.addRule(RelativeLayout.CENTER_VERTICAL);
        abxyLp.topMargin = dp(28);
        root.addView(abxy, abxyLp);

        return root;
    }

    private TextView faceBtn(String label, int keyCode, int accentColor) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(accentColor);
        tv.setTextSize(20f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_circle);
        bindHoldKey(tv, keyCode);
        return tv;
    }

    private TextView shoulderBtn(String label, int keyCode) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        bindHoldKey(tv, keyCode);
        return tv;
    }

    private TextView pillBtn(String label, int keyCode, int color) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(color);
        tv.setTextSize(10.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setOnClickListener(v -> {
            haptics.tick(v);
            RemoteSessionHolder.sendKey(keyCode, RemoteKeyCode.DIR_SHORT);
        });
        return tv;
    }

    private void bindHoldKey(View v, int keyCode) {
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(45).start();
                    haptics.click(view);
                    RemoteSessionHolder.sendKey(keyCode, RemoteKeyCode.DIR_START_LONG);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(70).start();
                    RemoteSessionHolder.sendKey(keyCode, RemoteKeyCode.DIR_END_LONG);
                    return true;
                default:
                    return false;
            }
        });
    }

    private LinearLayout.LayoutParams shoulderLp(int endMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(92), dp(42));
        lp.setMarginEnd(endMargin);
        return lp;
    }

    private LinearLayout.LayoutParams midLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMargins(dp(5), 0, dp(5), 0);
        return lp;
    }

    private FrameLayout.LayoutParams diamondLp(int sz, int gravity, int l, int t, int r, int b) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sz, sz, gravity);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
