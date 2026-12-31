package com.bravia.remote.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.R;
import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;
import com.bravia.remote.proto.RemoteKeyCode;
import com.bravia.remote.tv.ApkInstaller;
import com.bravia.remote.tv.MediaSaver;
import com.bravia.remote.tv.RemoteSessionHolder;
import com.bravia.remote.tv.SleepTimerReceiver;
import com.bravia.remote.tv.TvAppLabels;
import com.bravia.remote.tv.WakeOnLan;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reusable OLED glass dialogs for all Sony BRAVIA VU31 power tools:
 * Mirror Screen, Power Options, Screenshot, Record TV, Screensaver Manager,
 * DNS Switcher, TV Info, and All-Type APK Install.
 */
public final class TvToolsHelper {
    public interface StatusListener {
        void onAdbStateChanged(String label, int dotColor);
        void onRecordingChanged();
    }

    public interface AdbAction {
        void run(AdbClient adb) throws Exception;
    }

    private final Activity activity;
    private final AppPrefs prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final StatusListener statusListener;
    private final float density;

    public TvToolsHelper(Activity activity, AppPrefs prefs, StatusListener statusListener) {
        this.activity = activity;
        this.prefs = prefs;
        this.statusListener = statusListener;
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    public void withAdb(AdbAction action) {
        AdbManager.ensureConnected(activity, new AdbManager.ConnectCallback() {
            @Override
            public void onAwaitingApproval() {
                mainHandler.post(() -> {
                    if (statusListener != null) {
                        statusListener.onAdbStateChanged("Tap ALLOW on TV screen!", 0xFFFFD60A);
                    }
                    toast("Accept 'Allow USB debugging' on " + prefs.getActiveTv().name);
                });
            }

            @Override
            public void onConnected(AdbClient adb) {
                mainHandler.post(() -> {
                    if (statusListener != null) {
                        statusListener.onAdbStateChanged("ADB Ready", 0xFF30D158);
                    }
                });
                AdbManager.runAsync(() -> {
                    try {
                        action.run(adb);
                    } catch (Exception e) {
                        mainHandler.post(() -> toast("Error: " + e.getMessage()));
                    }
                });
            }

            @Override
            public void onError(String message) {
                mainHandler.post(() -> {
                    if (statusListener != null) {
                        statusListener.onAdbStateChanged("ADB offline", 0xFFFF453A);
                    }
                    toast("ADB: " + message);
                });
            }
        });
    }

    public void showBrightnessDialog() {
        withAdb(adb -> {
            String curRaw = adb.shell("settings get system screen_brightness").trim();
            String modeRaw = adb.shell("settings get system screen_brightness_mode").trim();
            int cur = 180;
            try { cur = Math.max(0, Math.min(255, Integer.parseInt(curRaw))); } catch (Exception ignored) {}
            boolean isAuto = "1".equals(modeRaw);
            final int initVal = cur;
            mainHandler.post(() -> renderBrightnessDialog(initVal, isAuto));
        });
    }

    private void renderBrightnessDialog(int initVal, boolean isAuto) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        TextView tvVal = new TextView(activity);
        tvVal.setText(Math.round((initVal * 100f) / 255f) + "%  (" + initVal + "/255)");
        tvVal.setTextColor(Color.WHITE);
        tvVal.setTextSize(16f);
        tvVal.setTypeface(null, Typeface.BOLD);
        tvVal.setGravity(Gravity.CENTER);
        box.addView(tvVal, marginBottom(dp(12)));

        SeekBar sb = new SeekBar(activity);
        sb.setMax(255);
        sb.setProgress(initVal);
        final long[] lastSend = {0};
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvVal.setText(Math.round((progress * 100f) / 255f) + "%  (" + progress + "/255)");
                if (fromUser && System.currentTimeMillis() - lastSend[0] > 140) {
                    lastSend[0] = System.currentTimeMillis();
                    applyBrightness(progress);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                applyBrightness(seekBar.getProgress());
            }
        });
        box.addView(sb, marginBottom(dp(14)));

        LinearLayout presets = new LinearLayout(activity);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        int[] pcts = {25, 50, 75, 100};
        for (int i = 0; i < pcts.length; i++) {
            final int p = pcts[i];
            final int raw = Math.round((p * 255f) / 100f);
            TextView pill = makeDialogPill(p + "%", Color.WHITE);
            pill.setOnClickListener(v -> {
                sb.setProgress(raw);
                applyBrightness(raw);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i < pcts.length - 1) lp.setMarginEnd(dp(6));
            presets.addView(pill, lp);
        }
        box.addView(presets, marginBottom(dp(12)));

        Switch swAuto = new Switch(activity);
        swAuto.setText("Auto-brightness (light sensor)");
        swAuto.setTextColor(Color.WHITE);
        swAuto.setChecked(isAuto);
        swAuto.setOnCheckedChangeListener((b, on) -> withAdb(adb ->
                adb.shell("settings put system screen_brightness_mode " + (on ? "1" : "0"))));
        box.addView(swAuto, marginBottom(dp(10)));

        TextView tvNote = new TextView(activity);
        tvNote.setText("Sony VU31 disconnects Android's brightness API from its LED backlight (mBacklight=null).\nUse Picture Settings below to change real TV panel brightness.");
        tvNote.setTextColor(0xFFFFD60A);
        tvNote.setTextSize(11f);
        tvNote.setGravity(Gravity.CENTER);
        box.addView(tvNote, marginBottom(dp(10)));

        TextView btnAmbient = makeDialogPill("Read Phone Ambient Light (Sync Mode)", 0xFF64D2FF);
        btnAmbient.setOnClickListener(v -> readAmbientLight(sb, tvNote));
        box.addView(btnAmbient, marginBottom(dp(8)));

        TextView btnPic = makeDialogPill("Open Real TV Picture / Display Settings", 0xFF30D158);
        btnPic.setOnClickListener(v -> withAdb(adb ->
                adb.shell("am start -n com.realtek.advancesetting/.activity.MainActivity "
                        + "|| am start -a android.settings.DISPLAY_SETTINGS "
                        + "|| am start -a com.android.tv.action.OPEN_DISPLAY_SOUND_SETTINGS")));
        box.addView(btnPic, marginBottom(dp(8)));

        TextView btnEco = makeDialogPill("Open Sony Eco Dashboard (Power/Backlight)", 0xFFD1D1D6);
        btnEco.setOnClickListener(v -> withAdb(adb ->
                adb.shell("am start -n com.sony.dtv.ecodashboard/.presentation.activity.EcoDashboardActivity "
                        + "|| monkey -p com.sony.dtv.ecodashboard 1")));
        box.addView(btnEco);

        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("TV Brightness & Ambient")
                .setView(box)
                .setNegativeButton("Done", null)
                .show();
    }

    private void readAmbientLight(SeekBar sb, TextView tvNote) {
        SensorManager sm = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
        Sensor light = sm != null ? sm.getDefaultSensor(Sensor.TYPE_LIGHT) : null;
        if (light == null) {
            toast("No light sensor on this phone");
            return;
        }
        SensorEventListener[] holder = new SensorEventListener[1];
        holder[0] = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent event) {
                sm.unregisterListener(holder[0]);
                float lux = event.values[0];
                int suggested;
                String scene;
                if (lux < 20f) { suggested = 45; scene = "Night / Dark Room"; }
                else if (lux < 120f) { suggested = 115; scene = "Cinema / Cozy"; }
                else { suggested = 225; scene = "Daylight / Bright"; }
                final int pct = Math.round((suggested * 100f) / 255f);
                mainHandler.post(() -> {
                    sb.setProgress(suggested);
                    applyBrightness(suggested);
                    tvNote.setText(String.format(Locale.US, "Room: %.0f lux → %s (%d%%)", lux, scene, pct));
                    toast(scene + " (" + pct + "%)");
                });
            }
            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        sm.registerListener(holder[0], light, SensorManager.SENSOR_DELAY_UI);
    }

    public void showGyroSettingsDialog() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView lblSens = new TextView(activity);
        lblSens.setText("Sensitivity: " + prefs.getGyroSensitivityPct() + "%");
        lblSens.setTextColor(Color.WHITE);
        lblSens.setTextSize(13f);
        box.addView(lblSens);
        SeekBar sbSens = new SeekBar(activity);
        sbSens.setMax(220); // 30..250
        sbSens.setProgress(Math.max(0, prefs.getGyroSensitivityPct() - 30));
        sbSens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                int val = p + 30;
                lblSens.setText("Sensitivity: " + val + "%");
                if (u) prefs.setGyroSensitivityPct(val);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sbSens, marginBottom(dp(12)));

        TextView lblDz = new TextView(activity);
        lblDz.setText("Deadzone (drift filter): " + String.format(Locale.US, "%.2f", prefs.getGyroDeadzonePct() / 1000f));
        lblDz.setTextColor(Color.WHITE);
        lblDz.setTextSize(13f);
        box.addView(lblDz);
        SeekBar sbDz = new SeekBar(activity);
        sbDz.setMax(140); // 10..150
        sbDz.setProgress(Math.max(0, prefs.getGyroDeadzonePct() - 10));
        sbDz.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                int val = p + 10;
                lblDz.setText("Deadzone (drift filter): " + String.format(Locale.US, "%.2f", val / 1000f));
                if (u) prefs.setGyroDeadzonePct(val);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sbDz, marginBottom(dp(12)));

        Switch swInvX = new Switch(activity);
        swInvX.setText("Invert Horizontal (X)");
        swInvX.setTextColor(Color.WHITE);
        swInvX.setChecked(prefs.isGyroInvertX());
        swInvX.setOnCheckedChangeListener((b, c) -> prefs.setGyroInvertX(c));
        box.addView(swInvX, marginBottom(dp(4)));

        Switch swInvY = new Switch(activity);
        swInvY.setText("Invert Vertical (Y)");
        swInvY.setTextColor(Color.WHITE);
        swInvY.setChecked(prefs.isGyroInvertY());
        swInvY.setOnCheckedChangeListener((b, c) -> prefs.setGyroInvertY(c));
        box.addView(swInvY, marginBottom(dp(10)));

        TextView btnGrip = makeDialogPill("Grip Mode: " + prefs.getGyroGrip().toUpperCase(Locale.US), Color.WHITE);
        btnGrip.setOnClickListener(v -> {
            String[] modes = {"auto", "flat", "upright"};
            String[] labels = {"Auto (Flat Twist or Upright)", "Flat Remote Twist", "Upright Tilt / Aim"};
            new AlertDialog.Builder(activity, R.style.GlassDialog)
                    .setTitle("Gyro Grip Axis")
                    .setItems(labels, (d, i) -> {
                        prefs.setGyroGrip(modes[i]);
                        btnGrip.setText("Grip Mode: " + modes[i].toUpperCase(Locale.US));
                    }).show();
        });
        box.addView(btnGrip, marginBottom(dp(6)));

        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Gyro Air-Mouse Settings")
                .setView(box)
                .setPositiveButton("Done", null)
                .setNeutralButton("Reset", (d, w) -> {
                    prefs.setGyroSensitivityPct(100);
                    prefs.setGyroDeadzonePct(40);
                    prefs.setGyroInvertX(false);
                    prefs.setGyroInvertY(false);
                    prefs.setGyroGrip("auto");
                    toast("Gyro settings reset");
                })
                .show();
    }

    public void showSleepTimerDialog() {
        long at = prefs.getSleepTimerAtMs();
        long remMin = at > System.currentTimeMillis() ? Math.max(1, (at - System.currentTimeMillis()) / 60_000L) : 0;
        String header = remMin > 0 ? "Sleep Timer (" + remMin + " min left)" : "Sleep Timer";
        String[] labels = {"15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "120 minutes", "Cancel Timer"};
        int[] mins = {15, 30, 45, 60, 90, 120, 0};
        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle(header)
                .setItems(labels, (d, i) -> {
                    if (mins[i] == 0) {
                        SleepTimerReceiver.cancel(activity);
                        toast("Sleep timer cancelled");
                    } else {
                        if (android.os.Build.VERSION.SDK_INT >= 33
                                && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 4409);
                        }
                        SleepTimerReceiver.schedule(activity, mins[i]);
                        toast("TV will sleep in " + mins[i] + " min (countdown in notification)");
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    public interface MacroRunner {
        void runMovieNight();
        void runNightMode();
        void runMusicMode();
        void runGoodNight();
    }

    public void showMacrosDialog(MacroRunner runner) {
        String[] labels = {
                "Movie Night  (Netflix · Vol 25% · Dim)",
                "Sports / Cricket  (JioHotstar · Vol 35%)",
                "Late Night  (Vol 12% · Night Dim)",
                "Good Night  (Pause & Sleep TV)"
        };
        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Quick Scenes & Macros")
                .setItems(labels, (d, i) -> {
                    if (i == 0) runner.runMovieNight();
                    else if (i == 1) runner.runMusicMode();
                    else if (i == 2) runner.runNightMode();
                    else runner.runGoodNight();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void applyBrightness(int val255) {
        int clamped = Math.max(1, Math.min(255, val255));
        float norm = clamped / 255f;
        withAdb(adb -> adb.shell("settings put system screen_brightness_mode 0; "
                + "settings put system screen_brightness " + clamped + "; "
                + "cmd display set-brightness " + String.format(Locale.US, "%.2f", norm) + " 2>/dev/null || true"));
    }

    public void showMirrorDialog() {
        String[] options = {
                "Motorola Smart Connect (Miracast / Ready For)",
                "Phone Wireless Display / Cast Settings",
                "Google Home (Cast to " + prefs.getActiveTv().name + ")"
        };
        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Mirror Phone Screen")
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        if (!launchPkg("com.motorola.mobiledesktop") && !launchPkg("com.motorola.mobiledesktop.core")) {
                            toast("Smart Connect not found — opening Cast settings");
                            openCastSettings();
                        }
                    } else if (which == 1) {
                        openCastSettings();
                    } else {
                        if (!launchPkg("com.google.android.apps.chromecast.app")) {
                            toast("Google Home not found — opening Cast settings");
                            openCastSettings();
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private boolean launchPkg(String pkg) {
        Intent i = activity.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(i);
        return true;
    }

    private void openCastSettings() {
        try {
            activity.startActivity(new Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            toast("Cast settings unavailable");
        }
    }

    public void showPowerDialog() {
        String[] items = {
                "Sleep / Standby",
                "Power Button Toggle",
                "Wake TV (Wake-on-LAN)",
                "Restart Google TV Home",
                "Reboot TV",
                "Reboot to Recovery",
                "Reboot to Bootloader",
                "Shut Down TV"
        };
        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Power Options")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            if (!RemoteSessionHolder.sendKey(RemoteKeyCode.KEYCODE_SLEEP)) {
                                withAdb(adb -> adb.shell("input keyevent 223"));
                            }
                            toast("Sleeping TV…");
                            break;
                        case 1:
                            if (!RemoteSessionHolder.sendKey(RemoteKeyCode.KEYCODE_POWER)) {
                                withAdb(adb -> adb.shell("input keyevent 26"));
                            }
                            break;
                        case 2:
                            WakeOnLan.sendAsync(prefs.getMac(), prefs.getHost(), (ok, msg) ->
                                    mainHandler.post(() -> toast(msg)));
                            break;
                        case 3:
                            withAdb(adb -> {
                                adb.shell("am force-stop com.google.android.apps.tv.launcherx; input keyevent 3");
                                mainHandler.post(() -> toast("Google TV Home restarted"));
                            });
                            break;
                        case 4:
                            confirm("Reboot TV?", "The TV will restart now.", () ->
                                    withAdb(adb -> adb.shell("svc power reboot || reboot")));
                            break;
                        case 5:
                            confirm("Reboot to Recovery?", "TV will enter recovery mode.", () ->
                                    withAdb(adb -> adb.shell("reboot recovery")));
                            break;
                        case 6:
                            confirm("Reboot to Bootloader?", "TV will enter fastboot/bootloader.", () ->
                                    withAdb(adb -> adb.shell("reboot bootloader")));
                            break;
                        case 7:
                            confirm("Shut Down TV?", "Use Wake-on-LAN or remote to turn back on.", () ->
                                    withAdb(adb -> adb.shell("svc power shutdown || reboot -p")));
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    public void takeScreenshot() {
        toast("Capturing TV screen…");
        withAdb(adb -> {
            byte[] png = adb.execRaw("screencap -p", 15000);
            Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) throw new Exception("Empty screenshot (DRM video blocks screencap)");
            String fname = "TV_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".png";
            mainHandler.post(() -> showScreenshotPreview(bmp, png, fname));
        });
    }

    private void showScreenshotPreview(Bitmap bmp, byte[] png, String fileName) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(8));

        ImageView iv = new ImageView(activity);
        iv.setAdjustViewBounds(true);
        iv.setImageBitmap(bmp);
        box.addView(iv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView meta = new TextView(activity);
        meta.setText(bmp.getWidth() + "×" + bmp.getHeight() + "  ·  " + (png.length / 1024) + " KB");
        meta.setTextColor(0xFF98989F);
        meta.setTextSize(11.5f);
        meta.setPadding(0, dp(8), 0, 0);
        box.addView(meta);

        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("TV Screenshot")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> AdbManager.runAsync(() -> {
                    try {
                        MediaSaver.saveScreenshot(activity, png, fileName);
                        mainHandler.post(() -> toast("Saved to Pictures/Universal TV Remote"));
                    } catch (Exception e) {
                        mainHandler.post(() -> toast("Save failed: " + e.getMessage()));
                    }
                }))
                .setNeutralButton("Share", (d, w) -> AdbManager.runAsync(() -> {
                    try {
                        Uri uri = MediaSaver.saveScreenshot(activity, png, fileName);
                        mainHandler.post(() -> {
                            Intent share = new Intent(Intent.ACTION_SEND);
                            share.setType("image/png");
                            share.putExtra(Intent.EXTRA_STREAM, uri);
                            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            activity.startActivity(Intent.createChooser(share, "Share TV Screenshot"));
                        });
                    } catch (Exception e) {
                        mainHandler.post(() -> toast("Share failed: " + e.getMessage()));
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    public void toggleRecording() {
        if (AdbManager.isRecording()) {
            stopRecordingAndPull();
            return;
        }
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String remotePath = "/sdcard/Movies/tv_rec_" + ts + ".mp4";
        withAdb(adb -> {
            // Works even on TVs without `nohup`
            adb.shell("mkdir -p /sdcard/Movies; (screenrecord --bit-rate 8000000 --time-limit 180 "
                    + AdbManager.shellQuote(remotePath) + " </dev/null >/dev/null 2>&1 &)");
            Thread.sleep(450);
            String pid = adb.shell("pidof screenrecord 2>/dev/null || true").trim();
            if (pid.isEmpty()) {
                throw new Exception("Could not start screenrecord on TV");
            }
            AdbManager.setRecording(true, remotePath);
            mainHandler.post(() -> {
                if (statusListener != null) statusListener.onRecordingChanged();
                toast("Recording started (max 3 min)");
            });
        });
    }

    public void stopRecordingAndPull() {
        final String remotePath = AdbManager.getActiveRecordPath();
        AdbManager.setRecording(false, "");
        if (statusListener != null) statusListener.onRecordingChanged();
        toast("Finalizing & saving recording…");

        withAdb(adb -> {
            adb.shell("pkill -INT screenrecord 2>/dev/null || killall -2 screenrecord 2>/dev/null || true");
            // Wait up to 3.5s for screenrecord to finish writing the MP4 moov atom
            for (int i = 0; i < 7; i++) {
                Thread.sleep(500);
                if (adb.shell("pidof screenrecord 2>/dev/null || true").trim().isEmpty()) break;
            }
            String fileName = "TV_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
            Uri videoUri = MediaSaver.createVideoEntry(activity, fileName);
            long bytes;
            try (OutputStream out = activity.getContentResolver().openOutputStream(videoUri)) {
                if (out == null) throw new Exception("Unable to open video output");
                bytes = adb.pullFile(remotePath, out, null);
            }
            MediaSaver.finalizeVideoEntry(activity, videoUri);
            adb.shell("rm -f " + AdbManager.shellQuote(remotePath));
            final long kb = Math.max(1, bytes / 1024);
            mainHandler.post(() -> toast("Saved (" + (kb > 1024 ? String.format(Locale.US, "%.1f MB", kb / 1024f) : kb + " KB") + ") to Movies/Universal TV Remote"));
        });
    }

    public void runApkInstall(Uri uri) {
        TextView status = new TextView(activity);
        status.setTextColor(Color.WHITE);
        status.setTextSize(13.5f);
        status.setPadding(dp(20), dp(14), dp(20), dp(14));
        status.setText("Connecting to TV via ADB…");

        AlertDialog dlg = new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Installing Package")
                .setView(status)
                .setCancelable(false)
                .setPositiveButton("Close", null)
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);

        withAdb(adb -> ApkInstaller.installFromUri(activity, adb, uri, new ApkInstaller.Callback() {
            @Override public void onStatus(String s) {
                mainHandler.post(() -> status.setText(s));
            }
            @Override public void onComplete(boolean success, String message) {
                mainHandler.post(() -> {
                    status.setText((success ? "✓ Installed!\n\n" : "✕ Failed:\n\n") + message);
                    dlg.setCancelable(true);
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                });
            }
        }));
    }

    public void showScreensaverDialog() {
        withAdb(adb -> {
            String enabled = adb.shell("settings get secure screensaver_enabled").trim();
            String current = adb.shell("settings get secure screensaver_components").trim();
            String timeout = adb.shell("settings get system screen_off_timeout").trim();
            String dreamsRaw = adb.shell("pm query-services --brief -a android.service.dreams.DreamService");

            // Map friendly label -> exact component string
            Map<String, String> dreams = new LinkedHashMap<>();
            for (String line : dreamsRaw.split("\\r?\\n")) {
                String t = line.trim();
                if (t.contains("/") && !t.startsWith("Service") && !t.startsWith("priority")) {
                    String label = TvAppLabels.dreamName(t);
                    if (dreams.containsKey(label)) {
                        label = label + " (" + t.substring(t.lastIndexOf('.') + 1) + ")";
                    }
                    dreams.put(label, t);
                }
            }
            mainHandler.post(() -> renderScreensaverDialog("1".equals(enabled), current, timeout, dreams));
        });
    }

    private void renderScreensaverDialog(boolean isEnabled, String current, String timeoutMs, Map<String, String> dreams) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        TextView btnStart = makeDialogPill("Start Screensaver Now", 0xFF30D158);
        btnStart.setOnClickListener(v -> withAdb(adb -> {
            adb.shell("cmd dreams start-dreaming || am start -n com.android.systemui/.Somnambulator");
            mainHandler.post(() -> toast("Screensaver started"));
        }));
        box.addView(btnStart, marginBottom(dp(10)));

        Switch swEn = new Switch(activity);
        swEn.setText("Screensaver Enabled");
        swEn.setTextColor(Color.WHITE);
        swEn.setChecked(isEnabled);
        swEn.setOnCheckedChangeListener((b, on) -> withAdb(adb ->
                adb.shell("settings put secure screensaver_enabled " + (on ? "1" : "0"))));
        box.addView(swEn, marginBottom(dp(8)));

        TextView tvCur = new TextView(activity);
        tvCur.setText("Current: " + TvAppLabels.dreamName(current));
        tvCur.setTextColor(Color.WHITE);
        tvCur.setTextSize(13f);
        box.addView(tvCur);

        TextView tvCurPkg = new TextView(activity);
        tvCurPkg.setText(current.isEmpty() || "null".equals(current) ? "System default" : current);
        tvCurPkg.setTextColor(0xFF63636A);
        tvCurPkg.setTextSize(10.5f);
        box.addView(tvCurPkg, marginBottom(dp(10)));

        TextView btnPickDream = makeDialogPill("Choose Screensaver (" + dreams.size() + ")", Color.WHITE);
        btnPickDream.setOnClickListener(v -> {
            if (dreams.isEmpty()) {
                toast("No screensavers found on TV");
                return;
            }
            String[] labels = dreams.keySet().toArray(new String[0]);
            new AlertDialog.Builder(activity, R.style.GlassDialog)
                    .setTitle("Select Screensaver")
                    .setItems(labels, (d, i) -> {
                        String chosenLabel = labels[i];
                        String comp = dreams.get(chosenLabel);
                        withAdb(adb -> {
                            adb.shell("settings put secure screensaver_components " + AdbManager.shellQuote(comp));
                            mainHandler.post(() -> {
                                tvCur.setText("Current: " + chosenLabel);
                                tvCurPkg.setText(comp);
                                toast("Screensaver set to " + chosenLabel);
                            });
                        });
                    })
                    .show();
        });
        box.addView(btnPickDream, marginBottom(dp(8)));

        TextView btnTimeout = makeDialogPill("Idle Timeout · " + formatTimeout(timeoutMs), Color.WHITE);
        btnTimeout.setOnClickListener(v -> {
            String[] labels = {"1 minute", "5 minutes", "10 minutes", "15 minutes", "30 minutes", "1 hour", "Never (24h)"};
            long[] vals = {60000L, 300000L, 600000L, 900000L, 1800000L, 3600000L, 86400000L};
            new AlertDialog.Builder(activity, R.style.GlassDialog)
                    .setTitle("Screen Timeout")
                    .setItems(labels, (d, i) -> withAdb(adb -> {
                        adb.shell("settings put system screen_off_timeout " + vals[i]);
                        mainHandler.post(() -> {
                            btnTimeout.setText("Idle Timeout · " + labels[i]);
                            toast("Timeout set to " + labels[i]);
                        });
                    }))
                    .show();
        });
        box.addView(btnTimeout, marginBottom(dp(8)));

        TextView btnTvSettings = makeDialogPill("Open TV Screensaver Settings", 0xFFD1D1D6);
        btnTvSettings.setOnClickListener(v -> withAdb(adb ->
                adb.shell("am start -a android.settings.DREAM_SETTINGS")));
        box.addView(btnTvSettings);

        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Screensaver Manager")
                .setView(box)
                .setNegativeButton("Close", null)
                .show();
    }

    public void showDnsDialog() {
        withAdb(adb -> {
            String mode = adb.shell("settings get global private_dns_mode").trim();
            String spec = adb.shell("settings get global private_dns_specifier").trim();
            mainHandler.post(() -> renderDnsDialog(mode, spec));
        });
    }

    private void renderDnsDialog(String mode, String spec) {
        String current = (mode.isEmpty() || "null".equals(mode) ? "opportunistic" : mode)
                + ("hostname".equals(mode) && !spec.isEmpty() && !"null".equals(spec) ? " · " + spec : "");
        String[] labels = {
                "Off (ISP default)",
                "Automatic (opportunistic)",
                "AdGuard DNS (Ad-blocking)",
                "Cloudflare (1.1.1.1)",
                "Google DNS (dns.google)",
                "Quad9 (Security)",
                "Custom hostname…",
                "Test DNS Resolution"
        };
        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("DNS Switcher (" + current + ")")
                .setItems(labels, (d, which) -> {
                    switch (which) {
                        case 0: setDns("off", null); break;
                        case 1: setDns("opportunistic", null); break;
                        case 2: setDns("hostname", "dns.adguard-dns.com"); break;
                        case 3: setDns("hostname", "1dot1dot1dot1.cloudflare-dns.com"); break;
                        case 4: setDns("hostname", "dns.google"); break;
                        case 5: setDns("hostname", "dns.quad9.net"); break;
                        case 6: promptCustomDns(spec); break;
                        case 7:
                            withAdb(adb -> {
                                String out = adb.shell("ping -c 1 -W 2 google.com 2>&1 || true");
                                mainHandler.post(() -> showTextDialog("DNS Test Result", out.trim()));
                            });
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void setDns(String mode, String host) {
        withAdb(adb -> {
            adb.shell("settings put global private_dns_mode " + mode);
            if (host != null && !host.isEmpty()) {
                adb.shell("settings put global private_dns_specifier " + AdbManager.shellQuote(host));
            }
            mainHandler.post(() -> toast("DNS set to " + (host != null ? host : mode)));
        });
    }

    private void promptCustomDns(String existing) {
        EditText et = new EditText(activity);
        et.setBackgroundResource(R.drawable.bg_input_glass);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(0xFF63636A);
        et.setHint("e.g. abc123.dns.nextdns.io");
        if (existing != null && !"null".equals(existing)) et.setText(existing);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout wrap = new LinearLayout(activity);
        wrap.setPadding(dp(20), dp(12), dp(20), dp(4));
        wrap.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle("Custom Private DNS")
                .setView(wrap)
                .setPositiveButton("Apply", (d, w) -> {
                    String h = et.getText().toString().trim();
                    if (!h.isEmpty()) setDns("hostname", h);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    public void boostRam() {
        toast("Boosting TV RAM & clearing caches…");
        withAdb(adb -> {
            String beforeRaw = adb.shell("grep -E 'MemTotal|MemAvailable|MemFree' /proc/meminfo", 3000);
            long availBefore = parseMemKb(beforeRaw, "MemAvailable");
            long totalKb = parseMemKb(beforeRaw, "MemTotal");
            long freeBefore = parseMemKb(beforeRaw, "MemFree");

            String top = adb.shell("dumpsys window | grep -E 'mCurrentFocus' | head -n 1", 3000);
            String curPkg = "";
            Matcher m = Pattern.compile("([a-zA-Z0-9._]+)/").matcher(top);
            if (m.find()) curPkg = m.group(1);

            String[] candidates = {
                    "com.netflix.ninja", "com.amazon.firetv.youtube", "com.google.android.youtube.tv",
                    "com.amazon.firebat", "in.startv.hotstar", "in.startv.hotstar.dplus.tv",
                    "com.onemainstream.sonyliv.android", "com.sonyliv", "com.zee5.amazon",
                    "com.graymatrix.did", "com.discoveryplus.tv.fire", "org.smarttube.stable",
                    "com.gxnet.castle.indiatv", "com.jio.media.stb.ondemand", "com.spotify.tv.android"
            };
            StringBuilder stopCmd = new StringBuilder();
            int stopped = 0;
            for (String pkg : candidates) {
                if (!pkg.equals(curPkg)) {
                    stopCmd.append("am force-stop ").append(pkg).append(" 2>/dev/null; ");
                    stopped++;
                }
            }
            stopCmd.append("pm trim-caches 9999999999 2>/dev/null || true");
            adb.shell(stopCmd.toString(), 9000);
            Thread.sleep(350);

            String afterRaw = adb.shell("grep -E 'MemAvailable|MemFree' /proc/meminfo", 3000);
            long availAfter = parseMemKb(afterRaw, "MemAvailable");
            long freeAfter = parseMemKb(afterRaw, "MemFree");

            long gainMb = Math.max(0L, (availAfter - availBefore) / 1024L);
            String report = "Stopped " + stopped + " background streaming apps & trimmed caches.\n\n"
                    + "Total RAM: " + (totalKb / 1024L) + " MB\n"
                    + "Available: " + (availBefore / 1024L) + " MB  →  " + (availAfter / 1024L) + " MB\n"
                    + "Free: " + (freeBefore / 1024L) + " MB  →  " + (freeAfter / 1024L) + " MB\n"
                    + "Recovered: +" + gainMb + " MB\n"
                    + (curPkg.isEmpty() ? "" : "\nKept running: " + TvAppLabels.appName(curPkg));
            mainHandler.post(() -> showTextDialog("TV RAM Boost", report));
        });
    }

    private static long parseMemKb(String raw, String key) {
        Matcher m = Pattern.compile(key + ":\\s*(\\d+)").matcher(raw == null ? "" : raw);
        if (m.find()) {
            try { return Long.parseLong(m.group(1)); } catch (Exception ignored) {}
        }
        return 0L;
    }

    public void showSamsungInfoDialog(com.bravia.remote.tv.SamsungClient.DeviceInfo info) {
        if (info == null) {
            toast("Connect to Samsung TV first to read info");
            return;
        }
        String report = "Name: " + info.friendlyName + "\n"
                + "Model: " + info.modelName + "\n"
                + "OS: " + info.os + "\n"
                + "Resolution: " + info.resolution + "\n"
                + "IP: " + prefs.getActiveHost() + "\n"
                + "Wi-Fi MAC: " + info.wifiMac + "\n\n"
                + "Capabilities:\n"
                + "  • Voice Control: " + (info.voiceSupport ? "Yes" : "No") + "\n"
                + "  • GamePad Support: " + (info.gamePadSupport ? "Yes" : "No") + "\n"
                + "  • Keyboard Sync (IME): " + (info.imeSynced ? "Yes" : "No") + "\n"
                + "  • Mouse Wheel: " + (info.mouseWheel ? "Yes" : "No") + "\n"
                + "  • DLNA Volume / Cast (:9197): Supported\n"
                + "  • App REST API (:8001): Supported";
        showTextDialog("Samsung TV Info", report);
    }

    public void showTvInfoDialog() {
        toast("Reading TV diagnostics…");
        withAdb(adb -> {
            String model = adb.shell("getprop ro.product.model").trim();
            String brand = adb.shell("getprop ro.product.manufacturer").trim();
            String board = adb.shell("getprop ro.board.platform").trim();
            String androidVer = adb.shell("getprop ro.build.version.release").trim();
            String sdk = adb.shell("getprop ro.build.version.sdk").trim();
            String patch = adb.shell("getprop ro.build.version.security_patch").trim();
            String display = adb.shell("wm size; wm density").trim().replaceAll("\\s+", " ");
            String mem = adb.shell("free -m | head -n 2").trim();
            String storage = adb.shell("df -h /data | tail -n 1").trim();
            String uptime = adb.shell("uptime").trim();
            String dnsMode = adb.shell("settings get global private_dns_mode").trim();
            String dnsSpec = adb.shell("settings get global private_dns_specifier").trim();
            String top = adb.shell("dumpsys window | grep -E 'mCurrentFocus' | head -n 1").trim();
            Matcher m = Pattern.compile("([a-zA-Z0-9._]+)/([a-zA-Z0-9._$]+)").matcher(top);
            String topApp = m.find() ? TvAppLabels.appName(m.group(1)) + " (" + m.group(1) + ")" : "—";

            String report = "Model: " + brand + " " + model + "\n"
                    + "SoC / Platform: " + board + "\n"
                    + "Android: " + androidVer + " (API " + sdk + ")\n"
                    + "Security Patch: " + patch + "\n"
                    + "IP: " + prefs.getActiveHost() + "\n"
                    + "MAC: " + prefs.getMac() + "\n"
                    + "Display: " + display + "\n\n"
                    + "RAM (MB):\n" + mem + "\n\n"
                    + "Storage (/data):\n" + storage + "\n\n"
                    + "Uptime: " + uptime + "\n"
                    + "Foreground: " + topApp + "\n"
                    + "Private DNS: " + dnsMode + ("hostname".equals(dnsMode) ? " (" + dnsSpec + ")" : "");
            mainHandler.post(() -> showTextDialog("TV Info", report));
        });
    }

    public void showTextDialog(String title, String body) {
        TextView tv = new TextView(activity);
        tv.setText(body);
        tv.setTextColor(0xFFE5E5EA);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(20), dp(12), dp(20), dp(12));
        tv.setTextIsSelectable(true);

        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);

        new AlertDialog.Builder(activity, R.style.GlassDialog)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("Copy", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(title, body));
                    toast("Copied");
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private String formatTimeout(String msStr) {
        try {
            long min = Long.parseLong(msStr) / 60000L;
            return min >= 60 ? (min / 60) + "h" : min + "m";
        } catch (Exception e) {
            return "Default";
        }
    }

    private TextView makeDialogPill(String text, int color) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(13f);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        tv.setPadding(dp(14), dp(11), dp(14), dp(11));
        return tv;
    }

    private LinearLayout.LayoutParams marginBottom(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px;
        return lp;
    }

    private void confirm(String title, String msg, Runnable yes) {
        new AlertDialog.Builder(activity, R.style.GlassDialog)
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
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
    }
}
