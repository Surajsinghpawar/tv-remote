package com.bravia.remote.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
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
import com.bravia.remote.tv.ClientIdentity;
import com.bravia.remote.tv.FireTvClient;
import com.bravia.remote.tv.LgWebOsClient;
import com.bravia.remote.tv.MediaSaver;
import com.bravia.remote.tv.MouseController;
import com.bravia.remote.tv.NowPlayingPoller;
import com.bravia.remote.tv.PairingClient;
import com.bravia.remote.tv.RemoteSessionHolder;
import com.bravia.remote.tv.RokuClient;
import com.bravia.remote.tv.SamsungClient;
import com.bravia.remote.tv.SamsungDlnaClient;
import com.bravia.remote.tv.SleepTimerReceiver;
import com.bravia.remote.tv.SonyIpControlClient;
import com.bravia.remote.tv.TvAppLabels;
import com.bravia.remote.tv.TvDiscovery;
import com.bravia.remote.tv.TvIconCache;
import com.bravia.remote.tv.TvProfile;
import com.bravia.remote.tv.TvRemoteClient;
import com.bravia.remote.tv.VoiceMicHelper;
import com.bravia.remote.tv.WakeOnLan;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Universal TV Remote — Apple TV OLED Glass Edition
 * Supports Google TV / Android TV, Amazon Fire TV, Roku, and Samsung Tizen.
 */
public final class MainActivity extends Activity implements TvRemoteClient.Listener, SensorEventListener {
    private static final int REQ_PICK_APK = 4101;
    private static final int REQ_MIC = 4102;
    private static final int REQ_PHONE_STATE = 4103;
    private static final int REQ_IMPORT_BACKUP = 4104;
    private static final int REQ_PICK_CAST_MEDIA = 4105;
    private static final int REQ_SPEECH_TO_TEXT = 4106;

    private static final int TAB_REMOTE = 0;
    private static final int TAB_APPS = 1;
    private static final int TAB_TOOLS = 2;
    private static final int TAB_SETTINGS = 3;

    private static final int MODE_TRACKPAD = 0;
    private static final int MODE_DPAD = 1;
    private static final int MODE_MOUSE = 2;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private AppPrefs prefs;
    private RemoteHaptics haptics;
    private TvRemoteClient remoteClient;
    private FireTvClient fireTvClient;
    private RokuClient rokuClient;
    private SamsungClient samsungClient;
    private LgWebOsClient lgClient;
    private TvDiscovery discovery;
    private PairingClient activePairing;
    private TvToolsHelper toolsHelper;
    private MouseController mouseController;
    private final VoiceMicHelper voiceMic = new VoiceMicHelper();

    private SensorManager sensorManager;
    private Sensor gyroSensor;
    private Sensor accelSensor;
    private float density;

    // Tabs & nav
    private View[] tabPages;
    private LinearLayout[] navItems;
    private ImageView[] navIcons;
    private TextView[] navLabels;
    private int currentTab = TAB_REMOTE;

    // Global banners
    private View globalRecBanner;
    private TextView globalRecText;
    private TextView toolsRecSub;
    private TextView toolsSleepSub;

    // Tab 1: Remote
    private View remoteHeader, modeSwitcherRow, coreNavRow, utilityRow, easyVolumeRow, keyboardBar, nowPlayingCard, bottomNav;
    private ImageButton btnFullscreenPad, btnVoiceMic, npPlayPause;
    private ImageView tvBrandLogo, ivHomeIcon;
    private View btnStatusPill;
    private LinearLayout tvQuickBar;
    private TextView btnLiveToggle, tvNameLabel, tvStatusSub, tvVolumeBadge, tvVoiceLabel, btnAppsAdd;
    private TvTheme activeTheme = TvTheme.forType(TvProfile.TYPE_ANDROID_TV);
    private View statusDot, pairingBanner, npDot;
    private TextView npTitle, npTimer, npSub;
    private SeekBar seekVolume;
    private TextView segTrackpad, segDpad, segMouse;
    private TrackpadView trackpadView;
    private DpadView dpadView;
    private View mouseContainer, btnGyroToggle;
    private MousePadView mousePadView;
    private ImageView ivGyro;
    private TextView tvGyroLabel;
    private EditText etKeyboard;

    // Tab 2: Apps Grid
    private static final class AppItem {
        final String id;     // package name or Roku channel ID
        final String label;
        final String sub;
        final boolean isSystem;
        final boolean isRoku;
        AppItem(String id, String label, String sub, boolean isSystem, boolean isRoku) {
            this.id = id;
            this.label = label;
            this.sub = sub;
            this.isSystem = isSystem;
            this.isRoku = isRoku;
        }
    }

    private final List<AppItem> loadedApps = new ArrayList<>();
    private final Map<String, ImageView> visibleIconViews = new HashMap<>();
    private final Map<String, String> appComponents = new HashMap<>();
    private String appsQuery = "";
    private boolean showSystemApps = false;
    private boolean appsLoadedForCurrentTv = false;
    private String appsLoadedTvId = "";
    private TextView appsCountLabel, btnToggleSystem;
    private LinearLayout appsGridContainer;

    // Tab 3: Tools
    private View toolsAdbDot;
    private TextView toolsAdbLabel;

    // Live Media & Timer State
    private NowPlayingPoller.MediaInfo currentMedia;
    private String lastActiveAppPkg = "";
    private String lastAutoSwitchPkg = "";
    private boolean optimisticPlaying = false;
    private boolean hasOptimisticPlay = false;
    private int emptyMediaPollCount = 0;

    // Input & Sensor State
    private int navMode = MODE_TRACKPAD;
    private boolean fullscreenPad = false;
    private boolean liveTypingEnabled = true;
    private boolean ignoreTextWatcher = false;
    private String lastLiveSent = "";
    private boolean userDraggingVol = false;
    private boolean gyroEnabled = false;
    private long lastGyroSendMs = 0;
    private float pendingGyroDx = 0f, pendingGyroDy = 0f;
    private long lastShakeMs = 0;
    private long lastFlipMs = 0;
    private boolean wasFaceDown = false;
    private long lastKeyboardAutoMs = 0;
    private long lastUserInputMs = 0;
    private boolean autoPromptedPairing = false;
    private boolean navigatingToChild = false;
    private boolean isVisible = false;
    private int samsungCursorX = 960, samsungCursorY = 540;
    private Runnable activeRepeat;

    // Call auto-pause state
    private TelephonyManager telephonyManager;
    private boolean pausedByCall = false;
    @SuppressWarnings("deprecation")
    private PhoneStateListener callListener;

    // 1-second real-time playback timer ticker (ZERO extra network/ADB calls!)
    private final Runnable mediaTimerTick = new Runnable() {
        @Override
        public void run() {
            if (isVisible && currentTab == TAB_REMOTE && currentMedia != null && currentMedia.hasContent()) {
                renderNowPlaying(currentMedia);
            }
            if (isVisible) mainHandler.postDelayed(this, 1000);
        }
    };

    private final Runnable recTimerTick = new Runnable() {
        @Override
        public void run() {
            if (AdbManager.isRecording()) {
                long sec = (System.currentTimeMillis() - AdbManager.getRecordStartMs()) / 1000L;
                String t = String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
                globalRecBanner.setVisibility(View.VISIBLE);
                globalRecText.setText("REC  " + t + "  ·  Recording TV");
                if (toolsRecSub != null) toolsRecSub.setText("Recording " + t + " · Tap stop");
                mainHandler.postDelayed(this, 1000);
            } else {
                globalRecBanner.setVisibility(View.GONE);
                if (toolsRecSub != null) toolsRecSub.setText("Record TV screen to MP4");
            }
            updateSleepLabel();
        }
    };

    private void pollNowPlayingOnce() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_ROKU.equals(type) && rokuClient.isConnected()) {
            rokuClient.queryMediaPlayer(info -> mainHandler.post(() -> {
                if (info != null && info.hasContent()) {
                    emptyMediaPollCount = 0;
                    hasOptimisticPlay = false;
                    currentMedia = info;
                    renderNowPlaying(info);
                } else {
                    emptyMediaPollCount++;
                    if (emptyMediaPollCount >= 2) {
                        hasOptimisticPlay = false;
                        currentMedia = null;
                        renderNowPlaying(null);
                    }
                }
            }));
        } else if ((TvProfile.TYPE_ANDROID_TV.equals(type) || TvProfile.TYPE_FIRE_TV.equals(type))
                && AdbManager.isConnected()) {
            AdbManager.ensureConnected(MainActivity.this, new AdbManager.ConnectCallback() {
                @Override public void onAwaitingApproval() {}
                @Override public void onConnected(AdbClient adb) {
                    AdbManager.runAsync(() -> {
                        NowPlayingPoller.FetchResult res = NowPlayingPoller.fetchResult(adb);
                        if (!res.ok) return; // keep last known media on transient ADB hiccup!
                        mainHandler.post(() -> {
                            if (res.info != null && res.info.hasContent()) {
                                emptyMediaPollCount = 0;
                                hasOptimisticPlay = false;
                                currentMedia = res.info;
                                renderNowPlaying(res.info);
                            } else {
                                emptyMediaPollCount++;
                                if (emptyMediaPollCount >= 2) {
                                    hasOptimisticPlay = false;
                                    currentMedia = null;
                                    renderNowPlaying(null);
                                }
                            }
                        });
                    });
                }
                @Override public void onError(String message) {}
            });
        }
    }

    private final Runnable mediaPollTick = new Runnable() {
        @Override
        public void run() {
            String type = prefs.getActiveTvType();
            boolean idle = (System.currentTimeMillis() - lastUserInputMs) > 2500L;
            if (isVisible && currentTab == TAB_REMOTE && idle) {
                pollNowPlayingOnce();
                if (TvProfile.TYPE_SAMSUNG.equals(resolveVolumeTargetTv().type)) {
                    pollSamsungVolume();
                }
            }
            if (isVisible) mainHandler.postDelayed(this, TvProfile.TYPE_FIRE_TV.equals(type) ? 6000 : 3500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;

        prefs = new AppPrefs(this);
        showSystemApps = prefs.isShowSystemApps();
        haptics = new RemoteHaptics(this);
        haptics.setEnabled(prefs.isHapticsEnabled());

        initClients();
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }

        toolsHelper = new TvToolsHelper(this, prefs, new TvToolsHelper.StatusListener() {
            @Override public void onAdbStateChanged(String label, int dotColor) {
                updateToolsAdbBadge(label, dotColor);
            }
            @Override public void onRecordingChanged() {
                mainHandler.removeCallbacks(recTimerTick);
                mainHandler.post(recTimerTick);
            }
        });

        bindGlobalChrome();
        bindRemoteTab();
        buildAppsTab();
        buildToolsTab();
        buildSettingsTab();
        buildBottomNav();

        switchTab(TAB_REMOTE);
        applyEasyMode();
        applyTvCapabilities();
        updateHeaderText();
        updatePairingBanner();
        loadActiveTvVolume();
        registerCallAutoPause();

        handleIncomingLaunchIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIncomingLaunchIntent(intent);
    }

    private void handleIncomingLaunchIntent(Intent intent) {
        if (intent == null) return;
        String url = intent.getStringExtra("launch_url");
        if (url != null && !url.isEmpty()) {
            intent.removeExtra("launch_url");
            mainHandler.postDelayed(() -> {
                launchApp(url);
                toast("Opening shared link on TV");
            }, 1200);
        }
        String sc = intent.getStringExtra("shortcut_action");
        if (sc != null && !sc.isEmpty()) {
            intent.removeExtra("shortcut_action");
            mainHandler.postDelayed(() -> {
                switch (sc) {
                    case "mute":
                        sendVolumeKey(RemoteKeyCode.KEYCODE_VOLUME_MUTE);
                        toast("Toggled TV Mute");
                        break;
                    case "sleep_timer":
                        switchTab(TAB_TOOLS);
                        toolsHelper.showSleepTimerDialog();
                        break;
                    case "movie_night":
                        launchApp(AppPrefs.LINK_NETFLIX);
                        applyAbsoluteVolume(25);
                        toast("Movie Night activated");
                        break;
                    case "voice":
                        switchTab(TAB_REMOTE);
                        if (TvProfile.TYPE_ANDROID_TV.equals(prefs.getActiveTvType())) {
                            sendKey(RemoteKeyCode.KEYCODE_SEARCH, RemoteKeyCode.DIR_SHORT);
                        } else {
                            sendKey(RemoteKeyCode.KEYCODE_SEARCH, RemoteKeyCode.DIR_SHORT);
                        }
                        break;
                }
            }, 700);
        }
    }

    private void initClients() {
        remoteClient = new TvRemoteClient(this, this);
        RemoteSessionHolder.set(remoteClient);
        fireTvClient = new FireTvClient(this, new FireTvClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (TvProfile.TYPE_FIRE_TV.equals(prefs.getActiveTvType())) onStateChanged(state, detail);
            }
            @Override public void onModelDetected(String model) {
                if (TvProfile.TYPE_FIRE_TV.equals(prefs.getActiveTvType())) {
                    mainHandler.post(() -> {
                        TvProfile p = prefs.getActiveTv();
                        p.name = model;
                        prefs.upsertAndActivateTv(p);
                        updateHeaderText();
                    });
                }
            }
        });
        rokuClient = new RokuClient(new RokuClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (TvProfile.TYPE_ROKU.equals(prefs.getActiveTvType())) onStateChanged(state, detail);
            }
            @Override public void onModelDetected(String name) {
                if (TvProfile.TYPE_ROKU.equals(prefs.getActiveTvType())) {
                    mainHandler.post(() -> {
                        TvProfile p = prefs.getActiveTv();
                        p.name = name;
                        prefs.upsertAndActivateTv(p);
                        updateHeaderText();
                    });
                }
            }
        });
        samsungClient = new SamsungClient(new SamsungClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())) onStateChanged(state, detail);
            }
            @Override public void onTokenReceived(String token) {
                prefs.updateSamsungToken(prefs.getActiveTvId(), token);
            }
            @Override public void onModelDetected(String model) {
                if (TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())) {
                    mainHandler.post(() -> {
                        TvProfile p = prefs.getActiveTv();
                        p.name = model;
                        prefs.upsertAndActivateTv(p);
                        updateHeaderText();
                        com.bravia.remote.widget.RemoteWidgetProvider.refreshAll(MainActivity.this);
                    });
                }
            }
            @Override public void onDeviceInfo(SamsungClient.DeviceInfo info) {
                if (info == null || !TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())) return;
                mainHandler.post(() -> {
                    if (info.wifiMac != null && !info.wifiMac.isEmpty()) {
                        TvProfile p = prefs.getActiveTv();
                        if (p.mac == null || p.mac.isEmpty()) {
                            p.mac = info.wifiMac;
                            prefs.upsertAndActivateTv(p);
                        }
                    }
                    pollSamsungVolume();
                });
            }
        });
        lgClient = new LgWebOsClient(new LgWebOsClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (TvProfile.TYPE_LG.equals(prefs.getActiveTvType())) onStateChanged(state, detail);
            }
            @Override public void onClientKeyReceived(String clientKey) {
                prefs.updateLgClientKey(prefs.getActiveTvId(), clientKey);
            }
            @Override public void onVolumeChanged(int volume, boolean muted) {
                if (TvProfile.TYPE_LG.equals(prefs.getActiveTvType())) {
                    mainHandler.post(() -> renderVolume(volume, 100, muted));
                }
            }
        });
        discovery = new TvDiscovery(this);
        mouseController = new MouseController(this);
    }

    @Override
    protected void onStart() {
        super.onStart();
        isVisible = true;
        navigatingToChild = false;
        haptics.setEnabled(prefs.isHapticsEnabled());
        RemoteSessionHolder.set(remoteClient);
        SleepTimerReceiver.refreshNotificationIfActive(this);
        if (!isAnyTvConnected()) connectNow();

        mainHandler.removeCallbacks(recTimerTick);
        mainHandler.post(recTimerTick);
        mainHandler.removeCallbacks(mediaPollTick);
        mainHandler.postDelayed(mediaPollTick, 1200);
        mainHandler.removeCallbacks(mediaTimerTick);
        mainHandler.postDelayed(mediaTimerTick, 1000);
        updateSensors();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sensorManager != null) sensorManager.unregisterListener(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        isVisible = false;
        stopRepeat();
        discovery.stop();
        voiceMic.stop(remoteClient);
        if (sensorManager != null) sensorManager.unregisterListener(this);
        mouseController.close();
        mainHandler.removeCallbacks(recTimerTick);
        mainHandler.removeCallbacks(mediaPollTick);
        mainHandler.removeCallbacks(mediaTimerTick);
        if (!navigatingToChild) disconnectAllClients();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (activePairing != null) activePairing.shutdown();
        unregisterCallAutoPause();
        discovery.stop();
        mouseController.shutdown();
        RemoteSessionHolder.set(null);
        remoteClient.shutdown();
        fireTvClient.shutdown();
        rokuClient.shutdown();
        samsungClient.shutdown();
        lgClient.shutdown();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            toolsHelper.runApkInstall(data.getData());
        } else if (requestCode == REQ_IMPORT_BACKUP && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importBackupFromUri(data.getData());
        } else if (requestCode == REQ_PICK_CAST_MEDIA && resultCode == RESULT_OK && data != null && data.getData() != null) {
            castMediaToSamsung(data.getData());
        } else if (requestCode == REQ_SPEECH_TO_TEXT && resultCode == RESULT_OK && data != null) {
            ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty() && results.get(0) != null && !results.get(0).trim().isEmpty()) {
                String spoken = results.get(0).trim();
                toast("Searching: \"" + spoken + "\"");
                String type = prefs.getActiveTvType();
                if (TvProfile.TYPE_FIRE_TV.equals(type)) {
                    sendKey(RemoteKeyCode.KEYCODE_SEARCH, RemoteKeyCode.DIR_SHORT);
                    mainHandler.postDelayed(() -> sendTextActive(spoken), 900);
                } else if (TvProfile.TYPE_LG.equals(type)) {
                if (!lgClient.isConnected()) lgClient.connect(prefs.getActiveHost(), prefs.getActiveTv().lgClientKey);
                else lgClient.ensurePointerSocket();
                toast("LG Magic Remote Pointer active");
            } else if (TvProfile.TYPE_SAMSUNG.equals(type)) {
                    sendTextActive(spoken);
                    ignoreTextWatcher = true;
                    etKeyboard.setText(spoken);
                    etKeyboard.setSelection(spoken.length());
                    lastLiveSent = spoken;
                    ignoreTextWatcher = false;
                } else {
                    sendTextActive(spoken);
                }
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PHONE_STATE && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            registerCallAutoPause();
            toast("Auto-pause on call enabled");
        } else if (requestCode == 4409 && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            SleepTimerReceiver.refreshNotificationIfActive(this);
        }
    }

    private void bindGlobalChrome() {
        globalRecBanner = findViewById(R.id.globalRecBanner);
        globalRecText = findViewById(R.id.globalRecText);
        globalRecBanner.setOnClickListener(v -> toolsHelper.stopRecordingAndPull());
        tabPages = new View[]{
                findViewById(R.id.tabRemote),
                findViewById(R.id.tabApps),
                findViewById(R.id.tabTools),
                findViewById(R.id.tabSettings)
        };
    }

    // ---- Bottom Navigation Bar ----
    private void buildBottomNav() {
        LinearLayout bar = findViewById(R.id.bottomNav);
        bar.removeAllViews();
        int[] icons = {R.drawable.ic_nav_remote, R.drawable.ic_nav_apps, R.drawable.ic_nav_tools, R.drawable.ic_settings};
        String[] labels = {"Remote", "Apps", "Tools", "Settings"};
        navItems = new LinearLayout[4];
        navIcons = new ImageView[4];
        navLabels = new TextView[4];

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(6), 0, dp(6));

            ImageView iv = new ImageView(this);
            iv.setImageResource(icons[i]);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(23), dp(23));
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(iv, ilp);

            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextSize(10.5f);
            tv.setIncludeFontPadding(false);
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            tv.setSingleLine(true);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(4);
            tlp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(tv, tlp);

            item.setOnClickListener(v -> {
                if (currentTab != idx) {
                    haptics.tick(v);
                    switchTab(idx);
                }
            });
            bar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            navItems[i] = item;
            navIcons[i] = iv;
            navLabels[i] = tv;
        }
    }

    private void switchTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 4; i++) {
            boolean active = (i == idx);
            tabPages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            navItems[i].setBackgroundResource(active ? R.drawable.bg_segment_active : 0);
            int color = active ? activeTheme.accentColor : 0xFF7D7D85;
            navIcons[i].setImageTintList(ColorStateList.valueOf(color));
            navLabels[i].setTextColor(color);
            navLabels[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }
        updateSensors();
        hideMobileKeyboard();
        if (idx == TAB_REMOTE) {
            renderNowPlaying(currentMedia);
            pollNowPlayingOnce();
        }
        if (idx == TAB_APPS) {
            tabPages[TAB_APPS].requestFocus();
            if (!appsLoadedForCurrentTv || !prefs.getActiveTvId().equals(appsLoadedTvId)) {
                loadTvApps();
            } else {
                renderAppsGrid();
            }
        }
        if (idx == TAB_TOOLS) {
            String type = prefs.getActiveTvType();
            if (TvProfile.TYPE_SAMSUNG.equals(type) || TvProfile.TYPE_ROKU.equals(type) || TvProfile.TYPE_LG.equals(type)) {
                updateToolsAdbBadge(prefs.getActiveTv().getTypeLabel() + " (No ADB needed)", activeTheme.accentColor);
            } else if (AdbManager.isConnected()) {
                updateToolsAdbBadge("ADB Ready · " + prefs.getActiveHost(), 0xFF30D158);
            } else {
                connectAdbQuietly();
            }
            updateSleepLabel();
        }
    }

    private void connectAdbQuietly() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type) || TvProfile.TYPE_ROKU.equals(type) || TvProfile.TYPE_LG.equals(type)) return;
        updateToolsAdbBadge("Connecting ADB…", 0xFFFFD60A);
        AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
            @Override public void onAwaitingApproval() {
                mainHandler.post(() -> updateToolsAdbBadge("Tap ALLOW on TV screen!", 0xFFFFD60A));
            }
            @Override public void onConnected(AdbClient adb) {
                mainHandler.post(() -> updateToolsAdbBadge("ADB Ready · " + prefs.getActiveHost(), 0xFF30D158));
            }
            @Override public void onError(String msg) {
                mainHandler.post(() -> updateToolsAdbBadge("ADB offline · Tap to retry", 0xFFFF453A));
            }
        });
    }

    // ---- TAB 1: REMOTE ----
    private void bindRemoteTab() {
        remoteHeader = findViewById(R.id.remoteHeader);
        modeSwitcherRow = findViewById(R.id.modeSwitcherRow);
        coreNavRow = findViewById(R.id.coreNavRow);
        utilityRow = findViewById(R.id.utilityRow);
        easyVolumeRow = findViewById(R.id.easyVolumeRow);
        keyboardBar = findViewById(R.id.keyboardBar);
        nowPlayingCard = findViewById(R.id.nowPlayingCard);
        bottomNav = findViewById(R.id.bottomNav);
        btnFullscreenPad = findViewById(R.id.btnFullscreenPad);
        btnVoiceMic = findViewById(R.id.btnVoiceMic);
        tvVoiceLabel = findViewById(R.id.tvVoiceLabel);
        tvBrandLogo = findViewById(R.id.tvBrandLogo);
        ivHomeIcon = findViewById(R.id.ivHomeIcon);
        btnStatusPill = findViewById(R.id.btnStatusPill);
        tvQuickBar = findViewById(R.id.tvQuickBar);
        btnLiveToggle = findViewById(R.id.btnLiveToggle);
        statusDot = findViewById(R.id.statusDot);
        tvNameLabel = findViewById(R.id.tvNameLabel);
        tvStatusSub = findViewById(R.id.tvStatusSub);
        tvVolumeBadge = findViewById(R.id.tvVolumeBadge);
        seekVolume = findViewById(R.id.seekVolume);
        pairingBanner = findViewById(R.id.pairingBanner);
        segTrackpad = findViewById(R.id.segTrackpad);
        segDpad = findViewById(R.id.segDpad);
        segMouse = findViewById(R.id.segMouse);
        trackpadView = findViewById(R.id.trackpadView);
        dpadView = findViewById(R.id.dpadView);
        mouseContainer = findViewById(R.id.mouseContainer);
        mousePadView = findViewById(R.id.mousePadView);
        btnGyroToggle = findViewById(R.id.btnGyroToggle);
        ivGyro = findViewById(R.id.ivGyro);
        tvGyroLabel = findViewById(R.id.tvGyroLabel);
        etKeyboard = findViewById(R.id.etKeyboard);
        npDot = findViewById(R.id.npDot);
        npTitle = findViewById(R.id.npTitle);
        npTimer = findViewById(R.id.npTimer);
        npSub = findViewById(R.id.npSub);
        npPlayPause = findViewById(R.id.npPlayPause);

        findViewById(R.id.btnEasyMute).setOnClickListener(v -> { haptics.heavy(v); animateTap(v); sendVolumeKey(RemoteKeyCode.KEYCODE_VOLUME_MUTE); });
        findViewById(R.id.btnEasyVolUp).setOnTouchListener((v, ev) -> handleVolumeRepeatTouch(v, ev, RemoteKeyCode.KEYCODE_VOLUME_UP));
        findViewById(R.id.btnEasyVolDown).setOnTouchListener((v, ev) -> handleVolumeRepeatTouch(v, ev, RemoteKeyCode.KEYCODE_VOLUME_DOWN));

        trackpadView.setHaptics(haptics);
        dpadView.setHaptics(haptics);
        mousePadView.setHaptics(haptics);
        trackpadView.setOnKeyListener(this::sendKey);
        dpadView.setOnKeyListener(this::sendKey);

        mouseController.setStatusListener((ready, detail) -> mainHandler.post(() -> {
            if (navMode == MODE_MOUSE && isVisible) toast(detail);
        }));

        mousePadView.setListener(new MousePadView.Listener() {
            @Override public void onMove(float dxNorm, float dyNorm) { performMouseMoveNorm(dxNorm, dyNorm); }
            @Override public void onClick() { performMouseClick(); }
            @Override public void onRightClick() { performMouseBack(); }
            @Override public void onScroll(int wheelSteps) { performMouseScroll(wheelSteps); }
            @Override public void onHome() { sendKey(RemoteKeyCode.KEYCODE_HOME, RemoteKeyCode.DIR_SHORT); }
        });

        btnFullscreenPad.setOnClickListener(v -> { haptics.click(v); setFullscreenPad(!fullscreenPad); });
        btnGyroToggle.setOnClickListener(v -> { haptics.click(v); toggleGyroMouse(); });
        findViewById(R.id.btnGyroSettings).setOnClickListener(v -> { haptics.click(v); toolsHelper.showGyroSettingsDialog(); });
        findViewById(R.id.btnMouseClick).setOnClickListener(v -> { haptics.click(v); animateTap(v); performMouseClick(); });
        findViewById(R.id.btnMouseRightClick).setOnClickListener(v -> { haptics.click(v); performMouseBack(); });
        findViewById(R.id.btnMouseScrollUp).setOnClickListener(v -> { haptics.tick(v); performMouseScroll(3); });
        findViewById(R.id.btnMouseScrollDown).setOnClickListener(v -> { haptics.tick(v); performMouseScroll(-3); });
        findViewById(R.id.btnMouseCenter).setOnClickListener(v -> {
            haptics.tick(v);
            String type = prefs.getActiveTvType();
            if (TvProfile.TYPE_SAMSUNG.equals(type)) {
                samsungCursorX = samsungClient.getScreenWidth() / 2;
                samsungCursorY = samsungClient.getScreenHeight() / 2;
                samsungClient.moveCursor(samsungCursorX, samsungCursorY);
            } else if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.centerMouse()) {
                // Centered via Fire TV's active fast HID/uinput stream
            } else {
                mouseController.center();
            }
            mousePadView.setCursor(0.5f, 0.5f);
        });

        findViewById(R.id.btnStatusPill).setOnClickListener(v -> { haptics.click(v); showTvSwitcherDialog(); });
        findViewById(R.id.btnPower).setOnClickListener(v -> {
            haptics.heavy(v);
            animateTap(v);
            if (isAnyTvConnected()) {
                sendKey(RemoteKeyCode.KEYCODE_POWER, RemoteKeyCode.DIR_SHORT);
                if (TvProfile.TYPE_ANDROID_TV.equals(prefs.getActiveTvType()) && !remoteClient.isTvOn()) sendWolSilently();
            } else {
                String mac = prefs.getActiveTv().mac;
                if (!mac.isEmpty()) {
                    WakeOnLan.sendAsync(mac, prefs.getActiveHost(), (ok, msg) ->
                            mainHandler.post(() -> toast(ok ? "Sent Wake-on-LAN to " + prefs.getActiveTv().name : "WoL: " + msg)));
                }
                connectNow();
            }
        });

        segTrackpad.setOnClickListener(v -> { haptics.tick(v); applyNavMode(MODE_TRACKPAD, true); });
        segDpad.setOnClickListener(v -> { haptics.tick(v); applyNavMode(MODE_DPAD, true); });
        segMouse.setOnClickListener(v -> { haptics.tick(v); applyNavMode(MODE_MOUSE, false); });

        pairingBanner.setOnClickListener(v -> { haptics.click(v); showPairingDialog(prefs.getActiveHost()); });

        // Big thumb-zone Back & Home pills + Inputs + Hold-to-Talk Voice Mic
        findViewById(R.id.btnBack).setOnClickListener(v -> { haptics.click(v); animateTap(v); sendKey(RemoteKeyCode.KEYCODE_BACK, RemoteKeyCode.DIR_SHORT); });
        findViewById(R.id.btnHome).setOnClickListener(v -> { haptics.heavy(v); animateTap(v); sendKey(RemoteKeyCode.KEYCODE_HOME, RemoteKeyCode.DIR_SHORT); });
        findViewById(R.id.btnInput).setOnClickListener(v -> { haptics.click(v); animateTap(v); handleInputsPressed(); });

        btnVoiceMic.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                haptics.heavy(v);
                String type = prefs.getActiveTvType();
                if (TvProfile.TYPE_ANDROID_TV.equals(type) && remoteClient.isConnected()) {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                        return true;
                    }
                    v.setBackgroundResource(R.drawable.bg_glass_power);
                    voiceMic.start(remoteClient,
                            () -> mainHandler.post(() -> toast("Listening… release to search")),
                            () -> mainHandler.post(() -> toast("Voice unavailable on TV")));
                } else {
                    launchPhoneSpeechSearch();
                }
                return true;
            } else if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                v.setBackgroundResource(R.drawable.bg_glass_circle);
                voiceMic.stop(remoteClient);
                return true;
            }
            return false;
        });

        // Volume controls & slider
        findViewById(R.id.btnMute).setOnClickListener(v -> { haptics.click(v); animateTap(v); sendVolumeKey(RemoteKeyCode.KEYCODE_VOLUME_MUTE); });
        findViewById(R.id.btnVolUp).setOnTouchListener((v, ev) -> handleVolumeRepeatTouch(v, ev, RemoteKeyCode.KEYCODE_VOLUME_UP));
        findViewById(R.id.btnVolDown).setOnTouchListener((v, ev) -> handleVolumeRepeatTouch(v, ev, RemoteKeyCode.KEYCODE_VOLUME_DOWN));
        seekVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    tvVolumeBadge.setVisibility(View.VISIBLE);
                    tvVolumeBadge.setText(progress + "%");
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { userDraggingVol = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                userDraggingVol = false;
                applyAbsoluteVolume(sb.getProgress());
            }
        });

        // Brightness & Collapsible Keyboard buttons
        findViewById(R.id.btnBrightness).setOnClickListener(v -> { haptics.click(v); animateTap(v); toolsHelper.showBrightnessDialog(); });
        findViewById(R.id.btnKeyboardToggle).setOnClickListener(v -> {
            haptics.click(v);
            if (keyboardBar.getVisibility() == View.VISIBLE) {
                hideMobileKeyboard();
                keyboardBar.setVisibility(View.GONE);
            } else {
                openMobileKeyboard("");
            }
        });

        // Bottom Now Playing media buttons (optimistic Play/Pause icon flip!)
        npPlayPause.setOnClickListener(v -> {
            haptics.click(v);
            animateTap(v);
            boolean currentlyPlaying = isCurrentlyPlaying();
            optimisticPlaying = !currentlyPlaying;
            hasOptimisticPlay = true;
            npPlayPause.setImageResource(optimisticPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
            sendMediaControl("play-pause", RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE);
        });
        findViewById(R.id.npRewind).setOnClickListener(v -> { haptics.tick(v); animateTap(v); sendMediaControl("rewind", RemoteKeyCode.KEYCODE_MEDIA_REWIND); });
        findViewById(R.id.npNext).setOnClickListener(v -> { haptics.tick(v); animateTap(v); sendMediaControl("fast-forward", RemoteKeyCode.KEYCODE_MEDIA_FAST_FORWARD); });

        // Live Keyboard Bar
        findViewById(R.id.btnKeyPaste).setOnClickListener(v -> {
            haptics.click(v);
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            android.content.ClipData cd = cm != null ? cm.getPrimaryClip() : null;
            if (cd == null || cd.getItemCount() == 0 || cd.getItemAt(0).getText() == null) {
                toast("Phone clipboard is empty");
                return;
            }
            String clip = cd.getItemAt(0).getText().toString();
            if (clip.isEmpty()) { toast("Phone clipboard is empty"); return; }
            if (!isAnyTvConnected()) { toast("Connect to TV first"); return; }
            sendTextActive(clip);
            ignoreTextWatcher = true;
            etKeyboard.setText(clip);
            etKeyboard.setSelection(clip.length());
            lastLiveSent = clip;
            ignoreTextWatcher = false;
            toast("Pasted to TV (" + clip.length() + " chars)");
        });
        btnLiveToggle.setOnClickListener(v -> {
            haptics.tick(v);
            liveTypingEnabled = !liveTypingEnabled;
            btnLiveToggle.setTextColor(liveTypingEnabled ? 0xFF30D158 : 0xFF8E8E93);
            btnLiveToggle.setBackgroundResource(liveTypingEnabled ? R.drawable.bg_segment_active : 0);
            etKeyboard.setHint(liveTypingEnabled ? "Type to TV (live)…" : "Type & press Send");
            lastLiveSent = etKeyboard.getText() == null ? "" : etKeyboard.getText().toString();
        });
        findViewById(R.id.btnKeyDel).setOnClickListener(v -> {
            haptics.tick(v);
            String cur = etKeyboard.getText() == null ? "" : etKeyboard.getText().toString();
            if (!cur.isEmpty()) {
                etKeyboard.setText(cur.substring(0, cur.length() - 1));
                etKeyboard.setSelection(etKeyboard.getText().length());
            } else {
                sendKey(RemoteKeyCode.KEYCODE_DEL, RemoteKeyCode.DIR_SHORT);
            }
        });
        etKeyboard.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (ignoreTextWatcher || !liveTypingEnabled || !isAnyTvConnected()) return;
                String now = s == null ? "" : s.toString();
                if (now.equals(lastLiveSent)) return;
                if (now.startsWith(lastLiveSent)) {
                    String added = now.substring(lastLiveSent.length());
                    if (!added.isEmpty()) sendTextActive(added);
                } else if (lastLiveSent.startsWith(now)) {
                    int delCount = Math.min(20, lastLiveSent.length() - now.length());
                    for (int i = 0; i < delCount; i++) sendKey(RemoteKeyCode.KEYCODE_DEL, RemoteKeyCode.DIR_SHORT);
                } else {
                    int delCount = Math.min(20, lastLiveSent.length());
                    for (int i = 0; i < delCount; i++) sendKey(RemoteKeyCode.KEYCODE_DEL, RemoteKeyCode.DIR_SHORT);
                    if (!now.isEmpty()) sendTextActive(now);
                }
                lastLiveSent = now;
            }
        });
        findViewById(R.id.btnKeySend).setOnClickListener(v -> sendKeyboardText());
        etKeyboard.setOnEditorActionListener((tv, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEND || id == EditorInfo.IME_ACTION_DONE) {
                sendKeyboardText();
                return true;
            }
            return false;
        });
    }

    private boolean isCurrentlyPlaying() {
        if (hasOptimisticPlay) return optimisticPlaying;
        return currentMedia != null && currentMedia.isPlaying;
    }

    private void renderNowPlaying(NowPlayingPoller.MediaInfo info) {
        boolean playing = isCurrentlyPlaying();
        npPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        npPlayPause.setImageTintList(ColorStateList.valueOf(playing ? Color.WHITE : 0xFF30D158));

        if (info != null && info.hasContent()) {
            npDot.setBackgroundTintList(ColorStateList.valueOf(playing ? 0xFF30D158 : 0xFFFFD60A));
            String title = info.title.isEmpty() ? info.appName : info.title;
            npTitle.setText(title);

            // Dedicated non-truncating timer pill so long YouTube titles never cut it off!
            long curPos = info.currentPositionMs();
            if (curPos >= 0) {
                String t = NowPlayingPoller.formatTime(curPos)
                        + (info.durationMs > 0 ? " / " + NowPlayingPoller.formatTime(info.durationMs) : "");
                npTimer.setText(t);
                npTimer.setVisibility(View.VISIBLE);
            } else {
                npTimer.setVisibility(View.GONE);
            }

            StringBuilder sub = new StringBuilder();
            sub.append(playing ? "Playing" : "Paused");
            if (!info.appName.isEmpty() && !info.appName.equals(title)) sub.append(" · ").append(info.appName);
            if (!info.subtitle.isEmpty()) sub.append(" · ").append(info.subtitle);
            npSub.setText(sub.toString());
        } else if (!lastActiveAppPkg.isEmpty()
                && !lastActiveAppPkg.contains("launcher")
                && !lastActiveAppPkg.contains("dreamx")) {
            npDot.setBackgroundTintList(ColorStateList.valueOf(0xFF0A84FF));
            npTitle.setText(TvAppLabels.appName(lastActiveAppPkg));
            npTimer.setVisibility(View.GONE);
            npSub.setText("Active on TV");
        } else {
            npDot.setBackgroundTintList(ColorStateList.valueOf(0xFF6E6E73));
            npTitle.setText("Nothing playing");
            npTimer.setVisibility(View.GONE);
            npSub.setText("Media controls ready");
        }
    }

    private String shortAppLabel(String s) {
        if (s == null) return "";
        if (s.equals("Prime Video")) return "Prime";
        if (s.equals("JioHotstar")) return "Hotstar";
        return s.length() > 10 ? s.substring(0, 9) + "…" : s;
    }

    private int brandIconRes(String pkg) {
        if (pkg == null) return 0;
        switch (pkg) {
            case "com.google.android.youtube.tv": return R.drawable.ic_brand_youtube;
            case "com.google.android.youtube.tvmusic": return R.drawable.ic_brand_ytmusic;
            case "com.android.vending": return R.drawable.ic_brand_playstore;
            case "com.sony.dtv.ecodashboard": return R.drawable.ic_brand_eco;
            case "com.sony.dtv.m2.seeds.iot": return R.drawable.ic_brand_devices;
            case "com.gathin.btconnect": return R.drawable.ic_brand_bt;
            default: return 0;
        }
    }

    private int brandColor(String name) {
        String low = name.toLowerCase(Locale.US);
        if (low.contains("youtube")) return 0xFFFF3B30;
        if (low.contains("netflix")) return 0xFFE50914;
        if (low.contains("prime")) return 0xFF00A8E1;
        if (low.contains("hotstar")) return 0xFF3B82F6;
        if (low.contains("spotify")) return 0xFF1DB954;
        if (low.contains("crunchyroll")) return 0xFFFF6600;
        int[] palette = {0xFF0A84FF, 0xFF30D158, 0xFFFF9F0A, 0xFFBF5AF2, 0xFF64D2FF, 0xFFFF453A};
        return palette[Math.abs(name.hashCode()) % palette.length];
    }

    // ---- TAB 2: APPS (3-Column Grid + Real Cached Icons + Pin 4 + Show System toggle) ----
    private void buildAppsTab() {
        LinearLayout tab = findViewById(R.id.tabApps);
        tab.removeAllViews();

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Apps");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24f);
        title.setTypeface(null, Typeface.BOLD);
        titleCol.addView(title);
        appsCountLabel = new TextView(this);
        appsCountLabel.setText("Tap Apps to load");
        appsCountLabel.setTextColor(0xFF98989F);
        appsCountLabel.setTextSize(11.5f);
        titleCol.addView(appsCountLabel);
        hdr.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnAppsAdd = makeActionPill("+ APK", 0xFF30D158);
        btnAppsAdd.setOnClickListener(v -> {
            haptics.click(v);
            if (TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())) {
                showAddSamsungAppDialog();
            } else {
                pickApkFile();
            }
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        ilp.setMarginEnd(dp(6));
        hdr.addView(btnAppsAdd, ilp);

        TextView btnReload = makeActionPill("↻", Color.WHITE);
        btnReload.setOnClickListener(v -> loadTvApps());
        hdr.addView(btnReload, new LinearLayout.LayoutParams(dp(38), dp(34)));
        tab.addView(hdr);

        // Search + Show System Toggle Row
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        fLp.topMargin = dp(10);
        fLp.bottomMargin = dp(10);

        EditText etSearch = new EditText(this);
        etSearch.setBackgroundResource(R.drawable.bg_input_glass);
        etSearch.setHint("Search apps…");
        etSearch.setHintTextColor(0xFF63636A);
        etSearch.setTextColor(Color.WHITE);
        etSearch.setTextSize(13f);
        etSearch.setSingleLine(true);
        etSearch.setPadding(dp(12), dp(6), dp(12), dp(6));
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                appsQuery = s.toString().trim().toLowerCase(Locale.US);
                renderAppsGrid();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        slp.setMarginEnd(dp(8));
        filterRow.addView(etSearch, slp);

        btnToggleSystem = makeActionPill("System", 0xFF8E8E93);
        updateSystemToggleUi();
        btnToggleSystem.setOnClickListener(v -> {
            haptics.tick(v);
            showSystemApps = !showSystemApps;
            prefs.setShowSystemApps(showSystemApps);
            updateSystemToggleUi();
            renderAppsGrid();
        });
        filterRow.addView(btnToggleSystem, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        tab.addView(filterRow, fLp);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        appsGridContainer = new LinearLayout(this);
        appsGridContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(appsGridContainer);
        tab.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void updateSystemToggleUi() {
        btnToggleSystem.setText(showSystemApps ? "System: ON" : "Show System");
        btnToggleSystem.setTextColor(showSystemApps ? Color.BLACK : 0xFFD1D1D6);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(18));
        gd.setColor(showSystemApps ? 0xFFFFD60A : 0xFF18181D);
        gd.setStroke(dp(1), showSystemApps ? 0xFFFFD60A : 0x2EFFFFFF);
        btnToggleSystem.setBackground(gd);
    }

    private void loadTvApps() {
        appsLoadedForCurrentTv = true;
        appsLoadedTvId = prefs.getActiveTvId();
        String type = prefs.getActiveTvType();

        if (TvProfile.TYPE_ROKU.equals(type)) {
            appsCountLabel.setText("Loading Roku channels…");
            rokuClient.queryApps(list -> mainHandler.post(() -> {
                loadedApps.clear();
                for (RokuClient.RokuApp ra : list) {
                    loadedApps.add(new AppItem(ra.id, ra.name, "Roku Channel", false, true));
                }
                Collections.sort(loadedApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
                renderAppsGrid();
            }));
            return;
        }
        if (TvProfile.TYPE_LG.equals(type)) {
            appsCountLabel.setText("Loading LG webOS apps…");
            lgClient.queryApps(list -> mainHandler.post(() -> {
                loadedApps.clear();
                for (LgWebOsClient.LgApp la : list) {
                    loadedApps.add(new AppItem(la.id, la.title, "LG webOS App", false, false));
                }
                Collections.sort(loadedApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
                renderAppsGrid();
            }));
            return;
        }
        if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            appsCountLabel.setText("Checking installed Samsung apps…");
            samsungClient.queryInstalledKnownApps(prefs.getCustomSamsungApps(), list -> mainHandler.post(() -> {
                loadedApps.clear();
                for (SamsungClient.SamsungApp sa : list) {
                    loadedApps.add(new AppItem(sa.id, sa.name,
                            sa.running ? "Samsung · Running" : "Samsung App", false, false));
                }
                Collections.sort(loadedApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
                renderAppsGrid();
                if (loadedApps.isEmpty()) {
                    appsCountLabel.setText("No Samsung apps detected — tap + App ID");
                }
            }));
            return;
        }

        appsCountLabel.setText("Loading TV apps…");
        toolsHelper.withAdb(adb -> {
            // Query full component names (package/activity) for fast `am start -n` launching!
            String leanbackRaw = adb.shell(
                    "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER 2>/dev/null "
                            + "| grep -E '^[[:space:]]+[a-zA-Z0-9._-]+/' | sed 's/^[[:space:]]*//' | sort -u");
            String userRaw = adb.shell("pm list packages -3");
            String sysRaw = adb.shell("pm list packages -s");
            // Detect currently running/resumed foreground app so the green dot shows on Fire TV & Google TV too!
            String topRaw = adb.shell(
                    "dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity' | head -n 3; "
                            + "dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2", 3000);
            java.util.Set<String> runningPkgs = new java.util.HashSet<>();
            Matcher rm = Pattern.compile("([a-zA-Z0-9._]{3,})/").matcher(topRaw);
            while (rm.find()) runningPkgs.add(rm.group(1));
            if (currentMedia != null && !currentMedia.appPackage.isEmpty()) {
                runningPkgs.add(currentMedia.appPackage);
            }
            if (!lastActiveAppPkg.isEmpty()) {
                runningPkgs.add(lastActiveAppPkg);
            }

            java.util.Set<String> mainPkgs = new java.util.LinkedHashSet<>();
            Map<String, String> compMap = new HashMap<>();
            for (String line : leanbackRaw.split("\\r?\\n")) {
                String comp = line.trim();
                int slash = comp.indexOf('/');
                if (slash > 0) {
                    String pkg = comp.substring(0, slash).trim();
                    if (!pkg.isEmpty() && pkg.contains(".")) {
                        mainPkgs.add(pkg);
                        if (!compMap.containsKey(pkg)) compMap.put(pkg, comp);
                    }
                }
            }
            for (String line : userRaw.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("package:")) mainPkgs.add(t.substring(8).trim());
            }

            List<AppItem> items = new ArrayList<>();
            for (String pkg : mainPkgs) {
                String sub = runningPkgs.contains(pkg) ? "Running · " + pkg : pkg;
                items.add(new AppItem(pkg, TvAppLabels.appName(pkg), sub, false, false));
            }
            for (String line : sysRaw.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("package:")) {
                    String pkg = t.substring(8).trim();
                    if (!mainPkgs.contains(pkg)) {
                        String sub = runningPkgs.contains(pkg) ? "Running · " + pkg : pkg;
                        items.add(new AppItem(pkg, TvAppLabels.appName(pkg), sub, true, false));
                    }
                }
            }
            Collections.sort(items, (a, b) -> a.label.compareToIgnoreCase(b.label));
            mainHandler.post(() -> {
                appComponents.clear();
                appComponents.putAll(compMap);
                loadedApps.clear();
                loadedApps.addAll(items);
                renderAppsGrid();
            });
        });
    }

    private void renderAppsGrid() {
        appsGridContainer.removeAllViews();
        visibleIconViews.clear();
        List<String> pins = prefs.getActivePinnedApps();
        List<AppItem> filtered = new ArrayList<>();
        for (AppItem a : loadedApps) {
            if (a.isSystem && !showSystemApps) continue;
            if (!appsQuery.isEmpty()
                    && !a.label.toLowerCase(Locale.US).contains(appsQuery)
                    && !a.id.toLowerCase(Locale.US).contains(appsQuery)) continue;
            filtered.add(a);
        }
        // Sort PINNED apps straight to the top (preserving pin order), then alphabetical!
        Collections.sort(filtered, (a, b) -> {
            int ia = pins.indexOf(a.id);
            int ib = pins.indexOf(b.id);
            if (ia >= 0 && ib >= 0) return Integer.compare(ia, ib);
            if (ia >= 0) return -1;
            if (ib >= 0) return 1;
            return a.label.compareToIgnoreCase(b.label);
        });
        appsCountLabel.setText(filtered.size() + " apps" + (showSystemApps ? " (incl. system)" : " · long-press to pin to top"));

        final int cols = 3;
        LinearLayout row = null;
        for (int i = 0; i < filtered.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(10);
                appsGridContainer.addView(row, rlp);
            }
            final AppItem item = filtered.get(i);
            final boolean isPinned = pins.contains(item.id);
            row.addView(makeAppGridTile(item, isPinned), gridTileLp(i % cols < cols - 1 ? dp(8) : 0));

            if (i == filtered.size() - 1) {
                int rem = cols - 1 - (i % cols);
                for (int r = 0; r < rem; r++) {
                    View spacer = new View(this);
                    row.addView(spacer, gridTileLp(r < rem - 1 ? dp(8) : 0));
                }
            }
        }
    }

    private LinearLayout.LayoutParams gridTileLp(int endMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(112), 1f);
        lp.setMarginEnd(endMargin);
        return lp;
    }

    private View makeAppGridTile(AppItem item, boolean isPinned) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        if (isPinned) {
            GradientDrawable pinnedBg = new GradientDrawable();
            pinnedBg.setCornerRadius(dp(18));
            pinnedBg.setColor(0xFF141B16);
            pinnedBg.setStroke(dp(1), 0x6630D158);
            card.setBackground(pinnedBg);
        } else {
            card.setBackgroundResource(R.drawable.bg_group_card);
        }
        card.setPadding(dp(8), dp(12), dp(8), dp(10));

        // Top icon box + pin dot overlay
        android.widget.FrameLayout iconFrame = new android.widget.FrameLayout(this);
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);

        String cacheKey = item.isRoku ? "roku_" + item.id : item.id;
        Bitmap cached = TvIconCache.getCached(this, cacheKey);
        int brandFallback = brandIconRes(item.id);
        if (cached != null) {
            icon.setImageBitmap(cached);
        } else if (brandFallback != 0) {
            icon.setImageResource(brandFallback);
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            int c = brandColor(item.label);
            bg.setColor((c & 0x00FFFFFF) | 0x33000000);
            icon.setBackground(bg);
            TextView init = new TextView(this);
            init.setText(item.label.isEmpty() ? "?" : item.label.substring(0, 1).toUpperCase(Locale.US));
            init.setTextColor(c);
            init.setTextSize(20f);
            init.setTypeface(null, Typeface.BOLD);
            init.setGravity(Gravity.CENTER);
            iconFrame.addView(init, new android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
            visibleIconViews.put(item.id, icon);

            if (item.isRoku) {
                TvIconCache.loadRokuIcon(this, rokuClient.getIconUrl(item.id), item.id, (k, bmp) ->
                        mainHandler.post(() -> {
                            ImageView target = visibleIconViews.get(k);
                            if (target != null) {
                                target.setBackground(null);
                                target.setImageBitmap(bmp);
                                if (target.getParent() instanceof ViewGroup) {
                                    ViewGroup p = (ViewGroup) target.getParent();
                                    if (p.getChildCount() > 1 && p.getChildAt(0) instanceof TextView) {
                                        p.getChildAt(0).setVisibility(View.GONE);
                                    }
                                }
                            }
                        }));
            } else {
                TvIconCache.loadAndroidAppIcon(this, item.id, (k, bmp) ->
                        mainHandler.post(() -> {
                            ImageView target = visibleIconViews.get(k);
                            if (target != null) {
                                target.setBackground(null);
                                target.setImageBitmap(bmp);
                                if (target.getParent() instanceof ViewGroup) {
                                    ViewGroup p = (ViewGroup) target.getParent();
                                    if (p.getChildCount() > 1 && p.getChildAt(0) instanceof TextView) {
                                        p.getChildAt(0).setVisibility(View.GONE);
                                    }
                                }
                            }
                        }));
            }
        }
        iconFrame.addView(icon, new android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));

        if (item.sub != null && item.sub.contains("Running")) {
            View runDot = new View(this);
            runDot.setBackgroundResource(R.drawable.dot_status);
            runDot.setBackgroundTintList(ColorStateList.valueOf(0xFF30D158));
            android.widget.FrameLayout.LayoutParams rlp = new android.widget.FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP | Gravity.START);
            iconFrame.addView(runDot, rlp);
        }

        if (isPinned) {
            ImageView pinDot = new ImageView(this);
            pinDot.setImageResource(R.drawable.ic_pin);
            pinDot.setImageTintList(ColorStateList.valueOf(0xFF30D158));
            android.widget.FrameLayout.LayoutParams plp = new android.widget.FrameLayout.LayoutParams(dp(14), dp(14), Gravity.TOP | Gravity.END);
            iconFrame.addView(pinDot, plp);
        }

        card.addView(iconFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        TextView tvLabel = new TextView(this);
        tvLabel.setText(item.label);
        tvLabel.setTextColor(Color.WHITE);
        tvLabel.setTextSize(11.5f);
        tvLabel.setTypeface(null, Typeface.BOLD);
        tvLabel.setGravity(Gravity.CENTER);
        tvLabel.setMaxLines(2);
        tvLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvLabel.setPadding(0, dp(6), 0, 0);
        card.addView(tvLabel);

        card.setOnClickListener(v -> {
            haptics.click(v);
            animateTap(v);
            openAppId(item.id, item.label);
        });
        card.setOnLongClickListener(v -> {
            haptics.heavy(v);
            showAppActions(item);
            return true;
        });
        return card;
    }

    private void openAppId(String id, String label) {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_ROKU.equals(type)) {
            rokuClient.launchApp(id);
            toast("Opening " + label);
            return;
        }
        if (TvProfile.TYPE_LG.equals(type)) {
            lgClient.launchApp(id);
            toast("Opening " + label);
            return;
        }
        if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            samsungClient.launchApp(id);
            toast("Opening " + label);
            return;
        }
        if (TvProfile.TYPE_FIRE_TV.equals(type)) {
            fireTvClient.launchAppComponent(id, appComponents.get(id));
            toast("Opening " + label);
            return;
        }
        toolsHelper.withAdb(adb -> {
            String comp = appComponents.get(id);
            if (comp != null && comp.contains("/")) {
                adb.shell("am start -n " + AdbManager.shellQuote(comp));
            } else {
                adb.shell("monkey -p " + id + " -c android.intent.category.LEANBACK_LAUNCHER 1 "
                        + "|| monkey -p " + id + " -c android.intent.category.LAUNCHER 1 "
                        + "|| monkey -p " + id + " 1");
            }
            mainHandler.post(() -> toast("Opening " + label));
        });
    }

    private void showAppActions(AppItem item) {
        boolean isPinned = prefs.getActivePinnedApps().contains(item.id);
        String pinLabel = isPinned ? "Unpin from Top" : "Pin to Top";
        if (item.isRoku || TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType()) || TvProfile.TYPE_LG.equals(prefs.getActiveTvType())) {
            new AlertDialog.Builder(this, R.style.GlassDialog)
                    .setTitle(item.label)
                    .setItems(new String[]{"Open " + item.label, pinLabel}, (d, i) -> {
                        if (i == 0) openAppId(item.id, item.label);
                        else handleTogglePin(item);
                    }).show();
            return;
        }

        String[] actions = {
                "Open " + item.label,
                pinLabel,
                "Force Stop",
                "Clear Cache",
                "Clear App Data",
                "App Info on TV",
                "Disable App",
                "Enable App",
                "Export APK to Phone",
                "Uninstall"
        };
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle(item.label + "\n" + item.id)
                .setItems(actions, (d, i) -> {
                    switch (i) {
                        case 0: openAppId(item.id, item.label); break;
                        case 1: handleTogglePin(item); break;
                        case 2: execApp("am force-stop " + item.id, "Stopped " + item.label, false); break;
                        case 3: execApp("rm -rf /sdcard/Android/data/" + item.id + "/cache/* 2>/dev/null; pm trim-caches 9999999999", "Cache cleared", false); break;
                        case 4:
                            new AlertDialog.Builder(this, R.style.GlassDialog)
                                    .setTitle("Clear data for " + item.label + "?")
                                    .setMessage("Logins and settings will be reset.")
                                    .setPositiveButton("Clear", (dd, w) -> execApp("pm clear " + item.id, "Cleared " + item.label, false))
                                    .setNegativeButton("Cancel", null).show();
                            break;
                        case 5: execApp("am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:" + item.id, "Opened App Info", false); break;
                        case 6: execApp("pm disable-user --user 0 " + item.id, "Disabled " + item.label, false); break;
                        case 7: execApp("pm enable " + item.id, "Enabled " + item.label, false); break;
                        case 8: exportApk(item.id, item.label); break;
                        case 9:
                            new AlertDialog.Builder(this, R.style.GlassDialog)
                                    .setTitle("Uninstall " + item.label + "?")
                                    .setMessage(item.id)
                                    .setPositiveButton("Uninstall", (dd, w) -> execApp("pm uninstall " + item.id, "Uninstalled " + item.label, true))
                                    .setNegativeButton("Cancel", null).show();
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void handleTogglePin(AppItem item) {
        boolean pinned = prefs.togglePinApp(item.id);
        toast(pinned ? "Pinned " + item.label + " to top" : "Unpinned " + item.label);
        renderAppsGrid();
    }

    private void execApp(String cmd, String msg, boolean reload) {
        toolsHelper.withAdb(adb -> {
            String out = adb.shell(cmd).trim();
            mainHandler.post(() -> {
                toast(out.isEmpty() ? msg : msg + "\n" + out);
                if (reload) loadTvApps();
            });
        });
    }

    private void exportApk(String pkg, String name) {
        toast("Exporting " + name + "…");
        toolsHelper.withAdb(adb -> {
            String pathOut = adb.shell("pm path " + pkg).trim();
            String firstPath = "";
            for (String line : pathOut.split("\\r?\\n")) {
                if (line.startsWith("package:")) { firstPath = line.substring(8).trim(); break; }
            }
            if (firstPath.isEmpty()) throw new Exception("APK path not found");
            final String remoteApk = firstPath;
            final String fname = name.replaceAll("[^a-zA-Z0-9._-]", "_") + ".apk";
            MediaSaver.saveDownload(MainActivity.this, fname,
                    "application/vnd.android.package-archive", out -> adb.pullFile(remoteApk, out, null));
            mainHandler.post(() -> toast("Saved to Downloads/Universal TV Remote/" + fname));
        });
    }

    // ---- TAB 3: TOOLS ----
    private void buildToolsTab() {
        LinearLayout tab = findViewById(R.id.tabTools);
        tab.removeAllViews();

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Tools");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24f);
        title.setTypeface(null, Typeface.BOLD);
        titleCol.addView(title);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setOnClickListener(v -> connectAdbQuietly());
        toolsAdbDot = new View(this);
        toolsAdbDot.setBackgroundResource(R.drawable.dot_status);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.setMarginEnd(dp(6));
        statusRow.addView(toolsAdbDot, dlp);
        toolsAdbLabel = new TextView(this);
        toolsAdbLabel.setText("Ready");
        toolsAdbLabel.setTextColor(0xFF98989F);
        toolsAdbLabel.setTextSize(11.5f);
        statusRow.addView(toolsAdbLabel);
        titleCol.addView(statusRow);
        hdr.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnAdb = makeActionPill("Reconnect", Color.WHITE);
        btnAdb.setOnClickListener(v -> { haptics.tick(v); connectAdbQuietly(); });
        hdr.addView(btnAdb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        tab.addView(hdr);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(8), 0, dp(12));

        addSectionHeader(body, "EVERYDAY TOOLS");
        LinearLayout g0 = makeGroupCard();
        addGroupRow(g0, R.drawable.ic_bolt, 0xFFFF9F0A, "Quick Scenes", "Movie Night · Sports · Good Night", () ->
                toolsHelper.showMacrosDialog(new TvToolsHelper.MacroRunner() {
                    @Override public void runMovieNight() {
                        launchApp(AppPrefs.LINK_NETFLIX);
                        applyAbsoluteVolume(25);
                        toast("Movie Night activated");
                    }
                    @Override public void runMusicMode() {
                        launchApp(AppPrefs.LINK_HOTSTAR);
                        applyAbsoluteVolume(35);
                        toast("Sports Mode activated");
                    }
                    @Override public void runNightMode() {
                        applyAbsoluteVolume(12);
                        toolsHelper.showBrightnessDialog();
                    }
                    @Override public void runGoodNight() {
                        sendKey(RemoteKeyCode.KEYCODE_MEDIA_PAUSE, RemoteKeyCode.DIR_SHORT);
                        sendKey(RemoteKeyCode.KEYCODE_SLEEP, RemoteKeyCode.DIR_SHORT);
                        toast("Good Night — sleeping TV");
                    }
                }), null, true);
        addGroupRow(g0, R.drawable.ic_timer, 0xFF64D2FF, "Sleep Timer", "Turn off TV automatically", toolsHelper::showSleepTimerDialog, tv -> toolsSleepSub = tv, true);
        addGroupRow(g0, R.drawable.ic_tv_input, 0xFF64D2FF, "HDMI & TV Inputs", "Jump straight to HDMI 1–4", this::handleInputsPressed, null, true);
        addGroupRow(g0, R.drawable.ic_brightness, 0xFFFFD60A, "Picture & Room Light", "TV picture menu & light check", toolsHelper::showBrightnessDialog, null, true);
        addGroupRow(g0, R.drawable.ic_bolt, 0xFF30D158, "Boost / Free RAM", "Close idle apps & trim TV cache", toolsHelper::boostRam, null, true);
        addGroupRow(g0, R.drawable.ic_mirror, 0xFF0A84FF, "Cast Photo / Video (DLNA)", "Send phone media to Samsung TV", this::pickCastMedia, null, true);
        addGroupRow(g0, R.drawable.ic_mirror, 0xFF64D2FF, "Mirror Phone Screen", "Show phone screen on TV", toolsHelper::showMirrorDialog, null, true);
        addGroupRow(g0, R.drawable.ic_screenshot, 0xFF64D2FF, "Screenshot", "Save TV photo to phone gallery", toolsHelper::takeScreenshot, null, true);
        addGroupRow(g0, R.drawable.ic_record, 0xFFFF453A, "Record TV", "Save TV video clip (MP4)", toolsHelper::toggleRecording, tv -> toolsRecSub = tv, true);
        addGroupRow(g0, R.drawable.ic_power, 0xFFFF453A, "Power Options", "Sleep, restart or turn off TV", toolsHelper::showPowerDialog, null, true);
        addGroupRow(g0, R.drawable.ic_sparkles, 0xFFAC8E68, "Screensaver", "Start now, pick style & timer", toolsHelper::showScreensaverDialog, null, true);
        addGroupRow(g0, R.drawable.ic_gamepad, 0xFF30D158, "GamePad", "Full-screen game controller", () -> {
            navigatingToChild = true;
            startActivity(new Intent(this, GamePadActivity.class));
        }, null, false);
        body.addView(g0);

        // Collapsible Power User / Advanced section (keeps everyday screen simple for all ages!)
        final boolean advOpen = prefs.isShowAdvancedTools() && !prefs.isEasyModeEnabled();
        LinearLayout advHeader = new LinearLayout(this);
        advHeader.setOrientation(LinearLayout.HORIZONTAL);
        advHeader.setGravity(Gravity.CENTER_VERTICAL);
        advHeader.setPadding(dp(6), dp(16), dp(6), dp(8));

        TextView advLbl = new TextView(this);
        advLbl.setText(advOpen ? "ADVANCED / POWER USER  ▾" : "ADVANCED / POWER USER  ▸");
        advLbl.setTextColor(0xFF98989F);
        advLbl.setTextSize(11.5f);
        advLbl.setTypeface(null, Typeface.BOLD);
        advLbl.setLetterSpacing(0.08f);
        advHeader.addView(advLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView advHint = new TextView(this);
        advHint.setText(advOpen ? "Hide" : "Show");
        advHint.setTextColor(0xFF64D2FF);
        advHint.setTextSize(12f);
        advHeader.addView(advHint);
        body.addView(advHeader);

        LinearLayout gAdv = makeGroupCard();
        gAdv.setVisibility(advOpen ? View.VISIBLE : View.GONE);
        addGroupRow(gAdv, R.drawable.ic_tune, 0xFF30D158, "Gyro Air-Mouse Tuning", "Sensitivity, deadzone, invert & grip", toolsHelper::showGyroSettingsDialog, null, true);
        addGroupRow(gAdv, R.drawable.ic_folder, 0xFFFFD60A, "File Manager", "Browse TV storage & upload files", () -> {
            navigatingToChild = true;
            startActivity(new Intent(this, FileManagerActivity.class));
        }, null, true);
        addGroupRow(gAdv, R.drawable.ic_apk, 0xFFFF9F0A, "Install APK Package", "APK, APKS, XAPK & APKM installer", this::pickApkFile, null, true);
        addGroupRow(gAdv, R.drawable.ic_nav_apps, 0xFFFF453A, "Batch App Cleanup", "Disable or uninstall multiple apps", this::showBatchCleanupDialog, null, true);
        addGroupRow(gAdv, R.drawable.ic_dns, 0xFF30D158, "Ad Blocker & DNS", "AdGuard, Cloudflare, Google, Custom", toolsHelper::showDnsDialog, null, true);
        addGroupRow(gAdv, R.drawable.ic_info, 0xFF8E8E93, "TV Info", "Model, RAM, storage & OS version", () -> {
            if (TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())) {
                toolsHelper.showSamsungInfoDialog(samsungClient.getLastDeviceInfo());
            } else {
                toolsHelper.showTvInfoDialog();
            }
        }, null, true);
        addGroupRow(gAdv, R.drawable.ic_terminal, 0xFFD1D1D6, "TV Terminal (ADB)", "Run shell commands on TV", () -> {
            navigatingToChild = true;
            startActivity(new Intent(this, AdbShellActivity.class));
        }, null, false);
        body.addView(gAdv);

        advHeader.setOnClickListener(v -> {
            haptics.tick(v);
            boolean next = gAdv.getVisibility() != View.VISIBLE;
            gAdv.setVisibility(next ? View.VISIBLE : View.GONE);
            prefs.setShowAdvancedTools(next);
            advLbl.setText(next ? "ADVANCED / POWER USER  ▾" : "ADVANCED / POWER USER  ▸");
            advHint.setText(next ? "Hide" : "Show");
        });

        scroll.addView(body);
        tab.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void updateSleepLabel() {
        if (toolsSleepSub == null) return;
        long at = prefs.getSleepTimerAtMs();
        if (at > System.currentTimeMillis()) {
            long min = Math.max(1, (at - System.currentTimeMillis() + 59_000L) / 60_000L);
            toolsSleepSub.setText("Active · Sleeping TV in " + min + " min");
            toolsSleepSub.setTextColor(0xFF64D2FF);
        } else {
            toolsSleepSub.setText("Auto turn off TV after countdown");
            toolsSleepSub.setTextColor(0xFF8E8E93);
        }
    }

    private interface SubRef { void set(TextView tv); }

    private LinearLayout makeGroupCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_group_card);
        return card;
    }

    private void addGroupRow(LinearLayout card, int iconRes, int accent, String title, String sub,
                             Runnable onClick, SubRef ref, boolean dividerBelow) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(12), dp(11));

        LinearLayout badge = new LinearLayout(this);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor((accent & 0x00FFFFFF) | 0x26000000);
        badge.setBackground(bg);
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        if (iconRes != R.drawable.ic_record) iv.setImageTintList(ColorStateList.valueOf(accent));
        badge.addView(iv, new LinearLayout.LayoutParams(dp(19), dp(19)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
        blp.setMarginEnd(dp(13));
        row.addView(badge, blp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setIncludeFontPadding(false);
        col.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText(sub);
        tvSub.setTextColor(0xFF8E8E93);
        tvSub.setTextSize(11.5f);
        tvSub.setIncludeFontPadding(false);
        tvSub.setPadding(0, dp(3), 0, 0);
        col.addView(tvSub);
        if (ref != null) ref.set(tvSub);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView chev = new ImageView(this);
        chev.setImageResource(R.drawable.ic_chevron_right);
        row.addView(chev, new LinearLayout.LayoutParams(dp(18), dp(18)));

        row.setOnClickListener(v -> { haptics.click(v); onClick.run(); });
        card.addView(row);
        if (dividerBelow) card.addView(makeDivider(dp(63)));
    }

    private View makeDivider(int startMarginPx) {
        View line = new View(this);
        line.setBackgroundColor(0x18FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.75f * density)));
        lp.setMarginStart(startMarginPx);
        line.setLayoutParams(lp);
        return line;
    }

    private void addSectionHeader(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF7D7D85);
        tv.setTextSize(11f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setLetterSpacing(0.08f);
        tv.setPadding(dp(6), dp(12), 0, dp(6));
        parent.addView(tv);
    }

    private void updateToolsAdbBadge(String label, int color) {
        if (toolsAdbLabel != null) toolsAdbLabel.setText(label);
        if (toolsAdbDot != null) toolsAdbDot.setBackgroundTintList(ColorStateList.valueOf(color));
    }

    // ---- TAB 4: SETTINGS ----
    private void buildSettingsTab() {
        LinearLayout tab = findViewById(R.id.tabSettings);
        tab.removeAllViews();

        TextView title = new TextView(this);
        title.setText("Settings");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24f);
        title.setTypeface(null, Typeface.BOLD);
        tab.addView(title);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(0, dp(6), 0, dp(16));

        addSectionHeader(form, "DISPLAY & EASY MODE (ALL AGES)");
        LinearLayout aCard = makeGroupCard();
        aCard.setPadding(dp(14), dp(8), dp(14), dp(10));
        Switch swEasy = addSettingSwitch(aCard, "Easy / Big Button Mode (Seniors & Kids)", prefs.isEasyModeEnabled());
        swEasy.setOnCheckedChangeListener((b, on) -> {
            prefs.setEasyModeEnabled(on);
            applyEasyMode();
            buildToolsTab();
            toast(on ? "Easy Mode enabled" : "Standard Mode enabled");
        });
        TextView easyNote = new TextView(this);
        easyNote.setText("Shows big D-pad & VOL − / VOL + / MUTE buttons and hides complex menus.");
        easyNote.setTextColor(0xFF8E8E93);
        easyNote.setTextSize(11.5f);
        easyNote.setPadding(dp(2), dp(2), dp(2), dp(4));
        aCard.addView(easyNote);
        form.addView(aCard);

        addSectionHeader(form, "ACTIVE TV CONNECTION");
        LinearLayout cCard = makeGroupCard();
        cCard.setPadding(dp(14), dp(8), dp(14), dp(14));
        TvProfile cur = prefs.getActiveTv();
        EditText etHost = addSettingField(cCard, "Local TV IP Address", cur.host, "192.168.1.x", InputType.TYPE_TEXT_VARIATION_URI);
        EditText etTs = addSettingField(cCard, "Remote Access IP (Tailscale, optional)", cur.tailscaleHost, "100.x.y.z", InputType.TYPE_TEXT_VARIATION_URI);
        Switch swTs = addSettingSwitch(cCard, "Prefer Tailscale remote route", prefs.isUseTailscale());
        EditText etMac = addSettingField(cCard, "Turn TV On Over Wi-Fi (MAC Address)", cur.mac, "AA:BB:CC:DD:EE:FF", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);

        LinearLayout quickBtns = new LinearLayout(this);
        quickBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnScan = makeActionPill("Scan Wi-Fi", Color.WHITE);
        btnScan.setOnClickListener(v -> showDiscoveryDialog());
        TextView btnWol = makeActionPill("Wake TV", 0xFF30D158);
        btnWol.setOnClickListener(v -> WakeOnLan.sendAsync(etMac.getText().toString(), etHost.getText().toString(),
                (ok, msg) -> mainHandler.post(() -> toast(msg))));
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, dp(42), 1f); q1.setMarginEnd(dp(8));
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        quickBtns.addView(btnScan, q1);
        quickBtns.addView(btnWol, q2);
        LinearLayout.LayoutParams qWrap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qWrap.topMargin = dp(12);
        cCard.addView(quickBtns, qWrap);
        form.addView(cCard);

        addSectionHeader(form, "SMART & GESTURE FEATURES");
        LinearLayout fCard = makeGroupCard();
        fCard.setPadding(dp(14), dp(6), dp(14), dp(10));
        Switch swAutoKb = addSettingSwitch(fCard, "Auto-open keyboard for TV search", prefs.isAutoKeyboardEnabled());
        Switch swAutoPad = addSettingSwitch(fCard, "Auto-switch pad by TV app (D-pad/Mouse)", prefs.isAutoSwitchPadEnabled());
        swAutoPad.setOnCheckedChangeListener((b, on) -> prefs.setAutoSwitchPadEnabled(on));
        Switch swAutoInput = addSettingSwitch(fCard, "Auto-switch TV input when picking Fire TV", prefs.isAutoSwitchInputEnabled());
        swAutoInput.setOnCheckedChangeListener((b, on) -> prefs.setAutoSwitchInputEnabled(on));
        Switch swPhoneVol = addSettingSwitch(fCard, "Phone volume keys control TV", prefs.isPhoneVolControlsTv());
        Switch swCallPause = addSettingSwitch(fCard, "Auto-pause TV on incoming call", prefs.isPauseOnCallEnabled());
        swCallPause.setOnCheckedChangeListener((b, on) -> {
            prefs.setPauseOnCallEnabled(on);
            if (on && checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, REQ_PHONE_STATE);
            } else {
                registerCallAutoPause();
            }
        });
        Switch swShake = addSettingSwitch(fCard, "Shake phone to Mute TV", prefs.isShakeToMuteEnabled());
        swShake.setOnCheckedChangeListener((b, on) -> { prefs.setShakeToMuteEnabled(on); updateSensors(); });
        Switch swFlip = addSettingSwitch(fCard, "Flip phone face-down to Pause", prefs.isFlipToPauseEnabled());
        swFlip.setOnCheckedChangeListener((b, on) -> { prefs.setFlipToPauseEnabled(on); updateSensors(); });
        Switch swHaptics = addSettingSwitch(fCard, "Button vibration (Haptics)", prefs.isHapticsEnabled());
        Switch swTileMute = addSettingSwitch(fCard, "Notification Shortcut: Mute TV", prefs.isTileMuteMode());

        TextView btnVolRoute = makeActionPill("Volume Target: " + resolveVolumeTargetTv().name, Color.WHITE);
        btnVolRoute.setOnClickListener(v -> {
            List<TvProfile> all = prefs.getSavedTvs();
            String[] names = new String[all.size() + 1];
            names[0] = "Same TV (no link)";
            for (int i = 0; i < all.size(); i++) names[i + 1] = all.get(i).name + " [" + all.get(i).getTypeLabel() + "]";
            new AlertDialog.Builder(this, R.style.GlassDialog)
                    .setTitle("Unified Living Room Volume")
                    .setItems(names, (d, idx) -> {
                        String targetId = idx == 0 ? "" : all.get(idx - 1).id;
                        prefs.setTvLinkedVolumeId(prefs.getActiveTvId(), targetId);
                        btnVolRoute.setText("Volume Target: " + resolveVolumeTargetTv().name);
                        updateHeaderText();
                    }).show();
        });
        LinearLayout.LayoutParams vrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        vrLp.topMargin = dp(8);
        fCard.addView(btnVolRoute, vrLp);
        form.addView(fCard);

        addSectionHeader(form, "APP DATA & BACKUP");
        LinearLayout dCard = makeGroupCard();
        dCard.setPadding(dp(14), dp(10), dp(14), dp(12));
        LinearLayout backupRow = new LinearLayout(this);
        backupRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnExport = makeActionPill("Backup Profiles", 0xFF30D158);
        btnExport.setOnClickListener(v -> exportBackup());
        TextView btnImport = makeActionPill("Restore Backup", 0xFF64D2FF);
        btnImport.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT_BACKUP);
        });
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, dp(42), 1f); b1.setMarginEnd(dp(8));
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        backupRow.addView(btnExport, b1);
        backupRow.addView(btnImport, b2);
        dCard.addView(backupRow);

        TextView btnClearIcons = makeActionPill("Clear Cached App Icons", 0xFFFF9F0A);
        btnClearIcons.setOnClickListener(v -> {
            TvIconCache.clearDiskCache(this);
            toast("Icon cache cleared — reopen Apps to refresh");
            if (currentTab == TAB_APPS) renderAppsGrid();
        });
        LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        ciLp.topMargin = dp(8);
        dCard.addView(btnClearIcons, ciLp);
        form.addView(dCard);

        addSectionHeader(form, "SONY IP CONTROL (OPTIONAL)");
        LinearLayout sCard = makeGroupCard();
        sCard.setPadding(dp(14), dp(8), dp(14), dp(14));
        Switch swSony = addSettingSwitch(sCard, "Enable Sony IP Control", prefs.isSonyIpControlEnabled());
        EditText etSonyPort = addSettingField(sCard, "Port", String.valueOf(prefs.getSonyIpPort()), "80", InputType.TYPE_CLASS_NUMBER);
        EditText etSonyPsk = addSettingField(sCard, "Pre-Shared Key (PSK)", prefs.getSonyIpPsk(), "Optional", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        TextView btnTestSony = makeActionPill("Test Sony IP Control", Color.WHITE);
        btnTestSony.setOnClickListener(v -> {
            String host = swTs.isChecked() && !etTs.getText().toString().trim().isEmpty()
                    ? etTs.getText().toString().trim() : etHost.getText().toString().trim();
            toast("Testing Sony IP Control…");
            SonyIpControlClient.testConnection(host, parseIntSafe(etSonyPort.getText().toString(), 80),
                    etSonyPsk.getText().toString().trim(), (ok, detail) -> mainHandler.post(() -> toast(detail)));
        });
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        tsLp.topMargin = dp(10);
        sCard.addView(btnTestSony, tsLp);
        form.addView(sCard);

        TextView btnRepair = makeActionPill("Reset Google TV Pairing", 0xFFFF453A);
        btnRepair.setOnClickListener(v -> new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Reset TV Pairing?")
                .setMessage("You will need to enter a new 6-digit PIN shown on your TV screen to reconnect.")
                .setPositiveButton("Reset & Re-Pair", (dd, w) -> new Thread(() -> {
                    try {
                        ClientIdentity.reset(this);
                        mainHandler.post(() -> {
                            prefs.setPaired(false, null);
                            updatePairingBanner();
                            showPairingDialog(prefs.getActiveHost());
                        });
                    } catch (Exception e) {
                        mainHandler.post(() -> toast("Reset failed: " + e.getMessage()));
                    }
                }).start())
                .setNegativeButton("Cancel", null)
                .show());
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        rpLp.topMargin = dp(12);
        form.addView(btnRepair, rpLp);

        TextView btnSave = new TextView(this);
        btnSave.setText("Save Settings");
        btnSave.setTextColor(Color.BLACK);
        btnSave.setTextSize(14.5f);
        btnSave.setTypeface(null, Typeface.BOLD);
        btnSave.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(23));
        gd.setColor(0xFF30D158);
        btnSave.setBackground(gd);
        btnSave.setOnClickListener(v -> {
            haptics.click(v);
            TvProfile active = prefs.getActiveTv();
            active.host = etHost.getText().toString().trim();
            active.tailscaleHost = etTs.getText().toString().trim();
            active.mac = etMac.getText().toString().trim();
            if (!active.host.isEmpty()) {
                if ("No TV Added".equals(active.name)) {
                    active.name = TvProfile.defaultNameForType(active.type);
                }
                prefs.upsertAndActivateTv(active);
            }
            prefs.setUseTailscale(swTs.isChecked());
            prefs.setAutoKeyboardEnabled(swAutoKb.isChecked());
            prefs.setPhoneVolControlsTv(swPhoneVol.isChecked());
            prefs.setHapticsEnabled(swHaptics.isChecked());
            haptics.setEnabled(swHaptics.isChecked());
            prefs.setTileMuteMode(swTileMute.isChecked());
            prefs.setSonyIpControlEnabled(swSony.isChecked());
            prefs.setSonyIpPort(parseIntSafe(etSonyPort.getText().toString(), 80));
            prefs.setSonyIpPsk(etSonyPsk.getText().toString());
            updateHeaderText();
            connectNow();
            toast("Settings saved");
        });
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        svLp.topMargin = dp(14);
        form.addView(btnSave, svLp);

        scroll.addView(form);
        tab.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    // ---- Sensors: Gyro Air Mouse + Shake-to-Mute + Flip-to-Pause ----
    private void updateSensors() {
        if (sensorManager == null) return;
        sensorManager.unregisterListener(this);
        if (gyroEnabled && navMode == MODE_MOUSE && currentTab == TAB_REMOTE && gyroSensor != null) {
            sensorManager.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME);
        }
        if ((prefs.isShakeToMuteEnabled() || prefs.isFlipToPauseEnabled()) && isVisible && accelSensor != null) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI);
        }
    }

    private void toggleGyroMouse() {
        if (gyroSensor == null) { toast("No gyroscope on this phone"); return; }
        gyroEnabled = !gyroEnabled;
        mousePadView.setGyroActive(gyroEnabled);
        if (gyroEnabled) {
            tvGyroLabel.setText("Gyro ON");
            tvGyroLabel.setTextColor(0xFF30D158);
            ivGyro.setImageTintList(ColorStateList.valueOf(0xFF30D158));
            btnGyroToggle.setBackgroundResource(R.drawable.bg_segment_active);
            toast("Gyro active · tap ⚙ to tune");
        } else {
            tvGyroLabel.setText("Gyro");
            tvGyroLabel.setTextColor(Color.WHITE);
            ivGyro.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            btnGyroToggle.setBackgroundResource(R.drawable.bg_glass_pill);
        }
        updateSensors();
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            if (!gyroEnabled || navMode != MODE_MOUSE || currentTab != TAB_REMOTE) return;
            float pitch = event.values[0];
            float yawY = event.values[1];
            float yawZ = event.values[2];
            String grip = prefs.getGyroGrip();
            float yaw = "flat".equals(grip) ? yawZ : ("upright".equals(grip) ? yawY : (Math.abs(yawZ) > Math.abs(yawY) ? yawZ : yawY));

            float dz = prefs.getGyroDeadzonePct() / 1000f;
            float gain = 0.042f * (prefs.getGyroSensitivityPct() / 100f);
            float sx = prefs.isGyroInvertX() ? 1f : -1f;
            float sy = prefs.isGyroInvertY() ? 1f : -1f;

            float dx = Math.abs(yaw) > dz ? sx * yaw * gain : 0f;
            float dy = Math.abs(pitch) > dz ? sy * pitch * gain : 0f;
            if (dx == 0f && dy == 0f) return;

            mousePadView.setCursor(getActiveCursorNormX() + pendingGyroDx + dx, getActiveCursorNormY() + pendingGyroDy + dy);
            pendingGyroDx += dx;
            pendingGyroDy += dy;
            long now = System.currentTimeMillis();
            if (now - lastGyroSendMs >= 28) {
                lastGyroSendMs = now;
                int px = Math.round(pendingGyroDx * 1450f);
                int py = Math.round(pendingGyroDy * 860f);
                if (px != 0 || py != 0) {
                    performMouseMovePixels(px, py);
                    pendingGyroDx = 0f;
                    pendingGyroDy = 0f;
                }
            }
        } else if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            long now = System.currentTimeMillis();
            float x = event.values[0], y = event.values[1], z = event.values[2];
            double mag = Math.sqrt(x * x + y * y + z * z);

            if (prefs.isShakeToMuteEnabled() && mag > 22.5 && now - lastShakeMs > 1800) {
                lastShakeMs = now;
                haptics.heavy(null);
                sendVolumeKey(RemoteKeyCode.KEYCODE_VOLUME_MUTE);
                toast("Shake → Mute");
            }
            if (prefs.isFlipToPauseEnabled()) {
                boolean faceDown = z < -8.2 && Math.abs(x) < 4.5 && Math.abs(y) < 4.5;
                if (faceDown && !wasFaceDown && now - lastFlipMs > 1500) {
                    lastFlipMs = now;
                    sendKey(RemoteKeyCode.KEYCODE_MEDIA_PAUSE, RemoteKeyCode.DIR_SHORT);
                    toast("Face-down → Paused");
                }
                wasFaceDown = faceDown;
            }
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    // ---- Auto-Pause on Incoming Call ----
    @SuppressWarnings("deprecation")
    private void registerCallAutoPause() {
        unregisterCallAutoPause();
        if (!prefs.isPauseOnCallEnabled()) return;
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return;
        telephonyManager = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (telephonyManager == null) return;
        callListener = new PhoneStateListener() {
            @Override public void onCallStateChanged(int state, String phoneNumber) {
                if (state == TelephonyManager.CALL_STATE_RINGING) {
                    if (isAnyTvConnected() && !pausedByCall && isCurrentlyPlaying()) {
                        pausedByCall = true;
                        sendKey(RemoteKeyCode.KEYCODE_MEDIA_PAUSE, RemoteKeyCode.DIR_SHORT);
                        toast("TV paused for incoming call");
                    }
                } else if (state == TelephonyManager.CALL_STATE_IDLE && pausedByCall) {
                    pausedByCall = false;
                    if (isAnyTvConnected()) {
                        sendKey(RemoteKeyCode.KEYCODE_MEDIA_PLAY, RemoteKeyCode.DIR_SHORT);
                        toast("Call ended — resuming TV");
                    }
                }
            }
        };
        telephonyManager.listen(callListener, PhoneStateListener.LISTEN_CALL_STATE);
    }

    @SuppressWarnings("deprecation")
    private void unregisterCallAutoPause() {
        if (telephonyManager != null && callListener != null) {
            telephonyManager.listen(callListener, PhoneStateListener.LISTEN_NONE);
        }
        callListener = null;
    }

    // ---- Nav Mode & Fullscreen ----
    private void applyNavMode(int mode, boolean save) {
        navMode = mode;
        if (save && mode != MODE_MOUSE) prefs.setTrackpadDefault(mode == MODE_TRACKPAD);
        trackpadView.setVisibility(mode == MODE_TRACKPAD ? View.VISIBLE : View.GONE);
        dpadView.setVisibility(mode == MODE_DPAD ? View.VISIBLE : View.GONE);
        mouseContainer.setVisibility(mode == MODE_MOUSE ? View.VISIBLE : View.GONE);
        styleSeg(segTrackpad, mode == MODE_TRACKPAD);
        styleSeg(segDpad, mode == MODE_DPAD);
        styleSeg(segMouse, mode == MODE_MOUSE);

        if (mode == MODE_MOUSE) {
            String type = prefs.getActiveTvType();
            if (TvProfile.TYPE_ANDROID_TV.equals(type)) {
                mouseController.warmUp();
                if (!AdbManager.isConnected()) connectAdbQuietly();
            } else if (TvProfile.TYPE_FIRE_TV.equals(type)) {
                if (fireTvClient.isConnected() && !fireTvClient.isUsingFastInput()) {
                    mouseController.warmUp();
                } else {
                    toast("Fire TV pointer works in cursor apps (e.g. Silk Browser, Downloader)");
                }
            } else if (TvProfile.TYPE_LG.equals(type)) {
                if (!lgClient.isConnected()) lgClient.connect(prefs.getActiveHost(), prefs.getActiveTv().lgClientKey);
                else lgClient.ensurePointerSocket();
                toast("LG Magic Remote Pointer active");
            } else if (TvProfile.TYPE_SAMSUNG.equals(type)) {
                if (!samsungClient.isConnected()) {
                    samsungClient.connect(prefs.getActiveHost(), prefs.getActiveTv().samsungToken);
                }
                toast("Samsung pointer works inside supported apps (e.g. Browser)");
            }
        } else {
            mouseController.close();
        }
        updateSensors();
    }

    private void applyEasyMode() {
        boolean easy = prefs.isEasyModeEnabled();
        if (modeSwitcherRow != null) modeSwitcherRow.setVisibility(easy ? View.GONE : View.VISIBLE);
        if (utilityRow != null) utilityRow.setVisibility(easy ? View.GONE : View.VISIBLE);
        if (easyVolumeRow != null) easyVolumeRow.setVisibility(easy ? View.VISIBLE : View.GONE);
        if (easy) {
            applyNavMode(MODE_DPAD, false);
        } else {
            applyNavMode(prefs.isTrackpadDefault() ? MODE_TRACKPAD : MODE_DPAD, false);
        }
    }

    private void setFullscreenPad(boolean full) {
        fullscreenPad = full;
        int vis = full ? View.GONE : View.VISIBLE;
        remoteHeader.setVisibility(vis);
        coreNavRow.setVisibility(vis);
        utilityRow.setVisibility(full || prefs.isEasyModeEnabled() ? View.GONE : View.VISIBLE);
        easyVolumeRow.setVisibility(!full && prefs.isEasyModeEnabled() ? View.VISIBLE : View.GONE);
        nowPlayingCard.setVisibility(vis);
        bottomNav.setVisibility(vis);
        if (full) {
            keyboardBar.setVisibility(View.GONE);
            pairingBanner.setVisibility(View.GONE);
        } else {
            updatePairingBanner();
        }
        btnFullscreenPad.setImageResource(full ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (fullscreenPad) { setFullscreenPad(false); return; }
        super.onBackPressed();
    }

    // ---- TV Capabilities & Dynamic Per-TV Brand Theme ----
    private void applyTvCapabilities() {
        String type = prefs.getActiveTvType();
        boolean supportsMouse = !TvProfile.TYPE_ROKU.equals(type);
        segMouse.setVisibility(supportsMouse ? View.VISIBLE : View.GONE);
        if (!supportsMouse && navMode == MODE_MOUSE) applyNavMode(MODE_TRACKPAD, false);
        btnVoiceMic.setVisibility(View.VISIBLE);
        if (tvVoiceLabel != null) tvVoiceLabel.setVisibility(View.VISIBLE);
        if (btnAppsAdd != null) {
            btnAppsAdd.setText(TvProfile.TYPE_SAMSUNG.equals(type) ? "+ App ID" : "+ APK");
        }
        applyTvTheme(type);
        rebuildTvQuickBar(type);
    }

    private void applyTvTheme(String type) {
        activeTheme = TvTheme.forProfile(prefs.getActiveTv());
        if (tvBrandLogo != null) tvBrandLogo.setImageResource(activeTheme.logoRes);
        if (ivHomeIcon != null) ivHomeIcon.setImageTintList(ColorStateList.valueOf(activeTheme.accentColor));
        if (btnStatusPill != null) {
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(dp(21));
            pill.setColor(0xFF141418);
            pill.setStroke(Math.max(1, dp(1)), activeTheme.accentBorder);
            btnStatusPill.setBackground(pill);
        }
        if (seekVolume != null) {
            seekVolume.setProgressTintList(ColorStateList.valueOf(activeTheme.accentColor));
            seekVolume.setThumbTintList(ColorStateList.valueOf(activeTheme.accentColor));
        }
        if (tabPages != null && tabPages[TAB_REMOTE] != null) {
            GradientDrawable glow = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{activeTheme.padTopColor, 0xFF000000, 0xFF000000});
            tabPages[TAB_REMOTE].setBackground(glow);
        }
        if (navIcons != null && navLabels != null) {
            for (int i = 0; i < navIcons.length; i++) {
                boolean act = (i == currentTab);
                int c = act ? activeTheme.accentColor : 0xFF7D7D85;
                navIcons[i].setImageTintList(ColorStateList.valueOf(c));
                navLabels[i].setTextColor(c);
            }
        }
    }

    private void rebuildTvQuickBar(String type) {
        if (tvQuickBar == null) return;
        tvQuickBar.removeAllViews();
        if (TvProfile.TYPE_FIRE_TV.equals(type)) {
            tvQuickBar.setVisibility(View.VISIBLE);
            addQuickKey(tvQuickBar, "Menu", RemoteKeyCode.KEYCODE_MENU, false);
            TextView btnBoost = makeActionPill("Boost RAM", activeTheme.accentColor);
            btnBoost.setTextSize(11f);
            btnBoost.setOnClickListener(v -> {
                haptics.tick(v);
                animateTap(v);
                toolsHelper.boostRam();
            });
            tvQuickBar.addView(btnBoost, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        } else if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            tvQuickBar.setVisibility(View.VISIBLE);
            addQuickKey(tvQuickBar, "Menu", RemoteKeyCode.KEYCODE_MENU, false);
            addQuickKey(tvQuickBar, "Source", RemoteKeyCode.KEYCODE_TV_INPUT, true);
        } else if (TvProfile.TYPE_LG.equals(type)) {
            tvQuickBar.setVisibility(View.VISIBLE);
            addQuickKey(tvQuickBar, "Menu", RemoteKeyCode.KEYCODE_MENU, false);
            addQuickKey(tvQuickBar, "Guide", RemoteKeyCode.KEYCODE_GUIDE, true);
        } else {
            tvQuickBar.setVisibility(View.GONE);
        }
    }

    private void addQuickKey(LinearLayout bar, String label, int keyCode, boolean last) {
        TextView tv = makeActionPill(label, activeTheme.accentColor);
        tv.setTextSize(11f);
        tv.setOnClickListener(v -> {
            haptics.tick(v);
            animateTap(v);
            sendKey(keyCode, RemoteKeyCode.DIR_SHORT);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (!last) lp.setMarginEnd(dp(6));
        bar.addView(tv, lp);
    }

    private float getActiveCursorNormX() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            return samsungCursorX / (float) Math.max(1, samsungClient.getScreenWidth());
        }
        if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.isUsingFastInput()) {
            return fireTvClient.getNormX();
        }
        return mouseController.getNormX();
    }

    private float getActiveCursorNormY() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            return samsungCursorY / (float) Math.max(1, samsungClient.getScreenHeight());
        }
        if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.isUsingFastInput()) {
            return fireTvClient.getNormY();
        }
        return mouseController.getNormY();
    }

    private void performMouseMoveNorm(float dxNorm, float dyNorm) {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            int sw = samsungClient.getScreenWidth();
            int sh = samsungClient.getScreenHeight();
            samsungCursorX = Math.max(0, Math.min(sw, samsungCursorX + Math.round(dxNorm * sw * 0.75f)));
            samsungCursorY = Math.max(0, Math.min(sh, samsungCursorY + Math.round(dyNorm * sh * 0.75f)));
            samsungClient.moveCursor(samsungCursorX, samsungCursorY);
            return;
        }
        if (TvProfile.TYPE_LG.equals(type)) {
            lgClient.movePointer(Math.round(dxNorm * 1450f), Math.round(dyNorm * 860f));
            return;
        }
        if (TvProfile.TYPE_FIRE_TV.equals(type)) {
            int dx = Math.round(dxNorm * 1450f);
            int dy = Math.round(dyNorm * 860f);
            if (dx == 0 && Math.abs(dxNorm) > 0.0005f) dx = dxNorm > 0 ? 1 : -1;
            if (dy == 0 && Math.abs(dyNorm) > 0.0005f) dy = dyNorm > 0 ? 1 : -1;
            if (fireTvClient.moveMouse(dx, dy)) return;
        }
        mouseController.moveByNorm(dxNorm, dyNorm);
    }

    private void performMouseMovePixels(int dx, int dy) {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) {
            int sw = samsungClient.getScreenWidth();
            int sh = samsungClient.getScreenHeight();
            samsungCursorX = Math.max(0, Math.min(sw, samsungCursorX + dx));
            samsungCursorY = Math.max(0, Math.min(sh, samsungCursorY + dy));
            samsungClient.moveCursor(samsungCursorX, samsungCursorY);
            return;
        }
        if (TvProfile.TYPE_LG.equals(type)) {
            lgClient.movePointer(dx, dy);
            return;
        }
        if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.moveMouse(dx, dy)) return;
        mouseController.moveByPixels(dx, dy);
    }

    private void performMouseClick() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) { samsungClient.leftClick(); return; }
        if (TvProfile.TYPE_LG.equals(type)) { lgClient.clickPointer(); return; }
        if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.mouseLeftClick()) return;
        mouseController.leftClick();
    }

    private void performMouseBack() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) { samsungClient.rightClick(); return; }
        if (TvProfile.TYPE_LG.equals(type)) { lgClient.sendKey(RemoteKeyCode.KEYCODE_BACK); return; }
        if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.mouseRightClick()) return;
        mouseController.rightClick();
    }

    private void performMouseScroll(int wheelSteps) {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_SAMSUNG.equals(type)) { samsungClient.scroll(wheelSteps); return; }
        if (TvProfile.TYPE_LG.equals(type)) { lgClient.scrollPointer(wheelSteps); return; }
        // YouTube TV, Netflix, Prime Video & JioHotstar ignore mouse REL_WHEEL — send D-pad scroll!
        String pkg = lastActiveAppPkg == null ? "" : lastActiveAppPkg.toLowerCase(Locale.US);
        if (pkg.contains("youtube") || pkg.contains("netflix") || pkg.contains("amazonvideo")
                || pkg.contains("hotstar") || pkg.contains("sonyliv") || pkg.contains("dreamx")
                || pkg.contains("launcher") || pkg.contains("firebat") || pkg.contains("zee5")) {
            int key = wheelSteps > 0 ? RemoteKeyCode.KEYCODE_DPAD_UP : RemoteKeyCode.KEYCODE_DPAD_DOWN;
            int count = Math.min(3, Math.max(1, Math.abs(wheelSteps)));
            for (int i = 0; i < count; i++) sendKey(key, RemoteKeyCode.DIR_SHORT);
            return;
        }
        if (TvProfile.TYPE_FIRE_TV.equals(type) && fireTvClient.mouseScroll(wheelSteps)) return;
        mouseController.scroll(wheelSteps);
    }

    private TvProfile resolveVolumeTargetTv() {
        TvProfile active = prefs.getActiveTv();
        if (active.linkedVolumeTvId != null && !active.linkedVolumeTvId.isEmpty()) {
            TvProfile chosen = prefs.findTvById(active.linkedVolumeTvId);
            if (chosen != null) return chosen;
        }
        return active;
    }

    private void sendVolumeKey(int keyCode) {
        TvProfile target = resolveVolumeTargetTv();
        if (!target.id.equals(prefs.getActiveTvId())) {
            if (TvProfile.TYPE_SAMSUNG.equals(target.type)) {
                if (!samsungClient.isConnected()) samsungClient.connect(target.host, target.samsungToken);
                samsungClient.sendKey(keyCode);
                mainHandler.postDelayed(this::pollSamsungVolume, 450);
                return;
            } else if (TvProfile.TYPE_ROKU.equals(target.type)) {
                if (!rokuClient.isConnected()) rokuClient.connect(target.host);
                rokuClient.sendKey(keyCode);
                return;
            }
        }
        sendKey(keyCode, RemoteKeyCode.DIR_SHORT);
        if (TvProfile.TYPE_SAMSUNG.equals(target.type)) {
            mainHandler.postDelayed(this::pollSamsungVolume, 450);
        }
    }

    private void pollSamsungVolume() {
        TvProfile target = resolveVolumeTargetTv();
        if (!TvProfile.TYPE_SAMSUNG.equals(target.type) || target.host.isEmpty()) return;
        SamsungDlnaClient.getVolumeAndMute(target.host, (ok, vol, muted) -> {
            if (ok) mainHandler.post(() -> renderVolume(vol, 100, muted));
        });
    }

    private void applyAbsoluteVolume(int pct) {
        TvProfile target = resolveVolumeTargetTv();
        if (TvProfile.TYPE_SAMSUNG.equals(target.type) && !target.host.isEmpty()) {
            SamsungDlnaClient.setVolume(target.host, pct, (ok, detail) -> {
                if (ok) mainHandler.post(() -> renderVolume(pct, 100, false));
            });
            prefs.updateTvVolume(target.id, pct, false);
            return;
        }
        if (TvProfile.TYPE_LG.equals(target.type)) {
            lgClient.setVolume(pct);
            prefs.updateTvVolume(target.id, pct, false);
            return;
        }
        if (prefs.isSonyIpControlEnabled() && TvProfile.TYPE_ANDROID_TV.equals(target.type)) {
            SonyIpControlClient.setVolume(target.host, prefs.getSonyIpPort(), prefs.getSonyIpPsk(), pct, null);
            return;
        }
        if (TvProfile.TYPE_ANDROID_TV.equals(target.type) && AdbManager.isConnected()) {
            AdbManager.runAsync(() -> {
                try {
                    String out = AdbManager.shellWithRetry(this, "cmd media_session volume --stream 3 --get", 2500);
                    int max = 100;
                    Matcher m = Pattern.compile("range=\\[\\d+\\.\\.(\\d+)\\]").matcher(out);
                    if (m.find()) max = Math.max(1, Integer.parseInt(m.group(1)));
                    int idx = Math.round((pct * max) / 100f);
                    AdbManager.shellWithRetry(this, "cmd media_session volume --stream 3 --set " + idx + " --show", 2500);
                } catch (Exception ignored) {}
            });
        } else {
            int cur = Math.max(0, target.lastVolPct);
            int diff = pct - cur;
            int steps = Math.min(8, Math.max(1, Math.abs(diff) / 4));
            int key = diff >= 0 ? RemoteKeyCode.KEYCODE_VOLUME_UP : RemoteKeyCode.KEYCODE_VOLUME_DOWN;
            for (int i = 0; i < steps; i++) sendVolumeKey(key);
        }
        prefs.updateTvVolume(target.id, pct, false);
    }

    private boolean handleVolumeRepeatTouch(View view, MotionEvent event, int keyCode) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                view.setPressed(true);
                haptics.tick(view);
                sendVolumeKey(keyCode);
                startRepeat(() -> { haptics.tick(view); sendVolumeKey(keyCode); }, 140);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                view.setPressed(false);
                stopRepeat();
                return true;
            default: return false;
        }
    }

    private void startRepeat(Runnable action, long intervalMs) {
        stopRepeat();
        activeRepeat = new Runnable() {
            @Override public void run() { action.run(); mainHandler.postDelayed(this, intervalMs); }
        };
        mainHandler.postDelayed(activeRepeat, 360);
    }

    private void stopRepeat() {
        if (activeRepeat != null) { mainHandler.removeCallbacks(activeRepeat); activeRepeat = null; }
    }

    private void sendMediaControl(String mediaCmd, int keyCode) {
        sendKey(keyCode, RemoteKeyCode.DIR_SHORT);
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_ROKU.equals(type)) {
            mainHandler.postDelayed(() -> rokuClient.queryMediaPlayer(info -> mainHandler.post(() -> {
                hasOptimisticPlay = false;
                currentMedia = info;
                renderNowPlaying(info);
            })), 500);
        } else if (AdbManager.isConnected() && (TvProfile.TYPE_ANDROID_TV.equals(type) || TvProfile.TYPE_FIRE_TV.equals(type))) {
            mainHandler.postDelayed(() -> AdbManager.ensureConnected(this, new AdbManager.ConnectCallback() {
                @Override public void onAwaitingApproval() {}
                @Override public void onConnected(AdbClient adb) {
                    AdbManager.runAsync(() -> {
                        NowPlayingPoller.MediaInfo info = NowPlayingPoller.fetch(adb);
                        mainHandler.post(() -> {
                            hasOptimisticPlay = false;
                            currentMedia = info;
                            renderNowPlaying(info);
                        });
                    });
                }
                @Override public void onError(String message) {}
            }), 550);
        }
    }

    private boolean isAnyTvConnected() {
        switch (prefs.getActiveTvType()) {
            case TvProfile.TYPE_FIRE_TV: return fireTvClient.isConnected();
            case TvProfile.TYPE_ROKU: return rokuClient.isConnected();
            case TvProfile.TYPE_SAMSUNG: return samsungClient.isConnected();
            case TvProfile.TYPE_LG: return lgClient.isConnected();
            default: return remoteClient.isConnected();
        }
    }

    private void disconnectAllClients() {
        remoteClient.disconnect();
        fireTvClient.disconnect();
        rokuClient.disconnect();
        samsungClient.disconnect();
        lgClient.disconnect();
    }

    private void sendTextActive(String text) {
        switch (prefs.getActiveTvType()) {
            case TvProfile.TYPE_FIRE_TV: fireTvClient.sendText(text); break;
            case TvProfile.TYPE_ROKU: rokuClient.sendText(text); break;
            case TvProfile.TYPE_SAMSUNG: samsungClient.sendText(text); break;
            case TvProfile.TYPE_LG: lgClient.sendText(text); break;
            default: remoteClient.sendText(text); break;
        }
    }

    private void sendKey(int keyCode, int direction) {
        lastUserInputMs = System.currentTimeMillis();
        switch (prefs.getActiveTvType()) {
            case TvProfile.TYPE_FIRE_TV:
                if (!fireTvClient.isConnected()) { fireTvClient.connect(prefs.getActiveHost()); return; }
                fireTvClient.sendKey(keyCode);
                return;
            case TvProfile.TYPE_ROKU:
                if (!rokuClient.isConnected()) { rokuClient.connect(prefs.getActiveHost()); return; }
                rokuClient.sendKey(keyCode);
                return;
            case TvProfile.TYPE_SAMSUNG:
                if (!samsungClient.isConnected()) { samsungClient.connect(prefs.getActiveHost(), prefs.getActiveTv().samsungToken); return; }
                samsungClient.sendKey(keyCode);
                return;
            case TvProfile.TYPE_LG:
                if (!lgClient.isConnected()) { lgClient.connect(prefs.getActiveHost(), prefs.getActiveTv().lgClientKey); return; }
                lgClient.sendKey(keyCode);
                return;
            default:
                if (!remoteClient.isConnected()) {
                    if (!prefs.getActiveTv().paired) showPairingDialog(prefs.getActiveHost());
                    else { toast("Connecting to TV…"); connectNow(); }
                    return;
                }
                remoteClient.sendKey(keyCode, direction);
        }
    }

    private void launchApp(String link) {
        if (!isAnyTvConnected()) { toast("Connect to TV first"); connectNow(); return; }
        switch (prefs.getActiveTvType()) {
            case TvProfile.TYPE_FIRE_TV: fireTvClient.launchApp(link); break;
            case TvProfile.TYPE_ROKU: rokuClient.launchApp(link); break;
            case TvProfile.TYPE_SAMSUNG: samsungClient.launchApp(link); break;
            case TvProfile.TYPE_LG: lgClient.launchApp(link); break;
            default: remoteClient.launchApp(link); break;
        }
    }

    private void sendKeyboardText() {
        String text = etKeyboard.getText() == null ? "" : etKeyboard.getText().toString();
        if (!isAnyTvConnected()) { toast("Not connected to TV"); return; }
        haptics.click(etKeyboard);
        if (!liveTypingEnabled && !text.isEmpty()) sendTextActive(text);
        sendKey(RemoteKeyCode.KEYCODE_ENTER, RemoteKeyCode.DIR_SHORT);
        ignoreTextWatcher = true;
        etKeyboard.setText("");
        lastLiveSent = "";
        ignoreTextWatcher = false;
        lastKeyboardAutoMs = System.currentTimeMillis();
        hideMobileKeyboard();
    }

    private void openMobileKeyboard(String currentText) {
        if (fullscreenPad) setFullscreenPad(false);
        if (currentTab != TAB_REMOTE) switchTab(TAB_REMOTE);
        keyboardBar.setVisibility(View.VISIBLE);
        if (etKeyboard.getText() == null || etKeyboard.getText().length() == 0) {
            if (currentText != null && !currentText.isEmpty()) {
                ignoreTextWatcher = true;
                etKeyboard.setText(currentText);
                etKeyboard.setSelection(currentText.length());
                lastLiveSent = currentText;
                ignoreTextWatcher = false;
            }
        }
        etKeyboard.requestFocus();
        etKeyboard.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(etKeyboard, InputMethodManager.SHOW_IMPLICIT);
        }, 120);
    }

    private void hideMobileKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(etKeyboard.getWindowToken(), 0);
        etKeyboard.clearFocus();
    }

    private void handleInputsPressed() {
        String type = prefs.getActiveTvType();
        if (TvProfile.TYPE_LG.equals(type)) {
            lgClient.queryInputs(inputs -> mainHandler.post(() -> {
                if (inputs.isEmpty()) { toast("No external inputs reported by LG TV"); return; }
                String[] names = new String[inputs.size()];
                for (int i = 0; i < inputs.size(); i++) names[i] = inputs.get(i).label;
                new AlertDialog.Builder(this, R.style.GlassDialog)
                        .setTitle("Switch LG Input")
                        .setItems(names, (d, which) -> {
                            lgClient.switchInput(inputs.get(which).id);
                            toast("Switching to " + names[which]);
                        }).show();
            }));
            return;
        }
        if (TvProfile.TYPE_SAMSUNG.equals(type) || TvProfile.TYPE_FIRE_TV.equals(type)) {
            sendKey(RemoteKeyCode.KEYCODE_TV_INPUT, RemoteKeyCode.DIR_SHORT);
            return;
        }
        String[] items = {"TV Input Menu", "HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4"};
        int[] codes = {
                RemoteKeyCode.KEYCODE_TV_INPUT,
                RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_1,
                RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_2,
                RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_3,
                RemoteKeyCode.KEYCODE_TV_INPUT_HDMI_4
        };
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Switch Input")
                .setItems(items, (d, which) -> {
                    if (which >= 1 && prefs.isSonyIpControlEnabled() && TvProfile.TYPE_ANDROID_TV.equals(type)) {
                        SonyIpControlClient.switchHdmi(prefs.getActiveHost(), prefs.getSonyIpPort(),
                                prefs.getSonyIpPsk(), which,
                                (ok, msg) -> mainHandler.post(() -> toast(ok ? msg : "HDMI failed: " + msg)));
                    } else {
                        sendKey(codes[which], RemoteKeyCode.DIR_SHORT);
                        toast("Switching to " + items[which]);
                    }
                }).show();
    }

    private void connectNow() {
        TvProfile tv = prefs.getActiveTv();
        String primary = prefs.getActiveHost();
        String fallback = prefs.isUseTailscale() ? tv.host : tv.tailscaleHost;
        updateHeaderText();
        applyTvCapabilities();
        loadActiveTvVolume();
        emptyMediaPollCount = 0;
        currentMedia = null;
        lastActiveAppPkg = "";
        hasOptimisticPlay = false;
        renderNowPlaying(null);
        disconnectAllClients();
        if (primary.isEmpty()) { setStatusDot(0xFF6E6E73); tvStatusSub.setText("Tap to add or scan TV"); return; }

        // Keep linked volume TV connected (Unified Living Room mode)
        TvProfile volTarget = resolveVolumeTargetTv();
        if (!volTarget.id.equals(tv.id) && TvProfile.TYPE_SAMSUNG.equals(volTarget.type)) {
            samsungClient.connect(volTarget.host, volTarget.samsungToken);
        }

        switch (tv.type) {
            case TvProfile.TYPE_FIRE_TV:
                pairingBanner.setVisibility(View.GONE);
                fireTvClient.connect(primary);
                if (prefs.isAutoSwitchInputEnabled()) autoSwitchHostInputForFireTv();
                maybePromptFireTvVolumeLink(tv);
                com.bravia.remote.widget.RemoteWidgetProvider.refreshAll(this);
                return;
            case TvProfile.TYPE_ROKU:
                pairingBanner.setVisibility(View.GONE);
                rokuClient.connect(primary);
                com.bravia.remote.widget.RemoteWidgetProvider.refreshAll(this);
                return;
            case TvProfile.TYPE_SAMSUNG:
                pairingBanner.setVisibility(View.GONE);
                samsungClient.connect(primary, tv.samsungToken);
                pollSamsungVolume();
                com.bravia.remote.widget.RemoteWidgetProvider.refreshAll(this);
                return;
            case TvProfile.TYPE_LG:
                pairingBanner.setVisibility(View.GONE);
                lgClient.connect(primary, tv.lgClientKey);
                com.bravia.remote.widget.RemoteWidgetProvider.refreshAll(this);
                return;
            default:
                if (!tv.paired) {
                    setStatusDot(0xFFFFD60A);
                    tvStatusSub.setText(primary + " · Ready to pair");
                    updatePairingBanner();
                    return;
                }
                remoteClient.connect(primary, fallback);
        }
    }

    private void loadActiveTvVolume() {
        TvProfile tv = resolveVolumeTargetTv();
        if (tv.lastVolPct >= 0) {
            tvVolumeBadge.setVisibility(View.VISIBLE);
            tvVolumeBadge.setText(tv.lastVolMuted ? "MUTED" : tv.lastVolPct + "%");
            tvVolumeBadge.setTextColor(tv.lastVolMuted ? 0xFFFF453A : 0xFFB0B0B8);
            if (!userDraggingVol) seekVolume.setProgress(tv.lastVolPct);
        } else {
            tvVolumeBadge.setVisibility(View.GONE);
        }
    }

    private void updateHeaderText() {
        TvProfile active = prefs.getActiveTv();
        TvProfile vol = resolveVolumeTargetTv();
        String label = active.name;
        if (!vol.id.equals(active.id)) label += " + " + vol.getTypeLabel();
        tvNameLabel.setText(label);
    }

    private void updatePairingBanner() {
        boolean show = TvProfile.TYPE_ANDROID_TV.equals(prefs.getActiveTvType())
                && !prefs.getActiveHost().isEmpty()
                && !prefs.getActiveTv().paired;
        pairingBanner.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void setStatusDot(int color) { statusDot.setBackgroundTintList(ColorStateList.valueOf(color)); }

    private void renderVolume(int level, int max, boolean muted) {
        if (max <= 0) max = 100;
        int pct = Math.round((level * 100f) / max);
        tvVolumeBadge.setVisibility(View.VISIBLE);
        tvVolumeBadge.setText(muted ? "MUTED" : pct + "%");
        tvVolumeBadge.setTextColor(muted ? 0xFFFF453A : 0xFFB0B0B8);
        if (!userDraggingVol && seekVolume != null) seekVolume.setProgress(pct);
        prefs.updateTvVolume(prefs.getActiveTvId(), pct, muted);
    }

    private void pollSonyVolume() {
        if (!prefs.isSonyIpControlEnabled()) return;
        SonyIpControlClient.getVolume(prefs.getActiveHost(), prefs.getSonyIpPort(), prefs.getSonyIpPsk(),
                (ok, vol, max, muted, err) -> { if (ok) mainHandler.post(() -> renderVolume(vol, max, muted)); });
    }

    private void sendWolSilently() {
        String mac = prefs.getActiveTv().mac;
        if (!mac.isEmpty()) WakeOnLan.sendAsync(mac, prefs.getActiveHost(), null);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (isAnyTvConnected() && !(getCurrentFocus() instanceof EditText)) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (navMode == MODE_MOUSE && currentTab == TAB_REMOTE) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) { haptics.click(null); performMouseClick(); }
                        else { haptics.tick(null); performMouseBack(); }
                    }
                    return true;
                }
                if (prefs.isPhoneVolControlsTv()) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        haptics.tick(null);
                        sendVolumeKey(code == KeyEvent.KEYCODE_VOLUME_UP
                                ? RemoteKeyCode.KEYCODE_VOLUME_UP : RemoteKeyCode.KEYCODE_VOLUME_DOWN);
                    } else if (event.getAction() == KeyEvent.ACTION_UP && prefs.isSonyIpControlEnabled()) {
                        mainHandler.postDelayed(this::pollSonyVolume, 250);
                    }
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ---- TvRemoteClient.Listener ----
    @Override
    public void onStateChanged(TvRemoteClient.State state, String detail) {
        mainHandler.post(() -> {
            switch (state) {
                case CONNECTED:
                    setStatusDot(0xFF30D158);
                    String route = prefs.isUseTailscale() && !prefs.getActiveTv().tailscaleHost.isEmpty() ? "Tailscale" : prefs.getActiveHost();
                    tvStatusSub.setText(detail != null && detail.startsWith("Connected") ? detail : "Connected · " + route);
                    pairingBanner.setVisibility(View.GONE);
                    if (TvProfile.TYPE_ANDROID_TV.equals(prefs.getActiveTvType())) {
                        TvProfile connectedTv = prefs.getActiveTv();
                        if (!connectedTv.paired) {
                            connectedTv.paired = true;
                            prefs.setPaired(true, prefs.getActiveHost());
                            prefs.upsertAndActivateTv(connectedTv);
                        }
                    }
                    if (prefs.isSonyIpControlEnabled()) pollSonyVolume();
                    break;
                case CONNECTING:
                    setStatusDot(0xFFFFD60A);
                    tvStatusSub.setText("Connecting to " + detail + "…");
                    break;
                case AUTH_REQUIRED:
                    setStatusDot(0xFFFF453A);
                    tvStatusSub.setText("Pairing required");
                    TvProfile cur = prefs.getActiveTv();
                    cur.paired = false;
                    prefs.upsertAndActivateTv(cur);
                    updatePairingBanner();
                    if (!autoPromptedPairing) { autoPromptedPairing = true; showPairingDialog(prefs.getActiveHost()); }
                    break;
                case DISCONNECTED:
                    setStatusDot(0xFF6E6E73);
                    tvStatusSub.setText(detail == null || detail.isEmpty() ? "Offline" : detail);
                    break;
            }
        });
    }

    @Override
    public void onDeviceInfo(String vendor, String model) {
        mainHandler.post(() -> {
            if (model != null && !model.isEmpty() && TvProfile.TYPE_ANDROID_TV.equals(prefs.getActiveTvType())) {
                TvProfile cur = prefs.getActiveTv();
                cur.name = model;
                prefs.upsertAndActivateTv(cur);
                updateHeaderText();
            }
        });
    }

    @Override
    public void onPowerChanged(boolean isOn) {
        mainHandler.post(() -> {
            if (remoteClient.isConnected()) {
                String route = prefs.isUseTailscale() && !prefs.getActiveTv().tailscaleHost.isEmpty() ? "Tailscale" : prefs.getActiveHost();
                tvStatusSub.setText((isOn ? "On · " : "Standby · ") + route);
            }
        });
    }

    @Override
    public void onVolumeChanged(int level, int max, boolean muted) {
        mainHandler.post(() -> renderVolume(level, max, muted));
    }

    private void maybeAutoSwitchPad(String appPkg) {
        if (!prefs.isAutoSwitchPadEnabled() || prefs.isEasyModeEnabled() || currentTab != TAB_REMOTE) return;
        if (appPkg == null || appPkg.isEmpty() || appPkg.equals(lastAutoSwitchPkg)) return;
        lastAutoSwitchPkg = appPkg;
        String low = appPkg.toLowerCase(Locale.US);
        boolean supportsMouse = !TvProfile.TYPE_ROKU.equals(prefs.getActiveTvType());
        if (supportsMouse && (low.contains("browser") || low.contains("chrome") || low.contains("puffin")
                || low.contains("tvbro") || low.contains("phlox") || low.contains("downloader")
                || low.contains("cloud9") || low.contains("slate")
                || low.contains("xplore") || low.contains("explorer") || low.contains("commander"))) {
            if (navMode != MODE_MOUSE) {
                applyNavMode(MODE_MOUSE, false);
                toast("Auto-switched to Mouse");
            }
        } else if (low.contains("youtube") || low.contains("netflix") || low.contains("amazonvideo")
                || low.contains("hotstar") || low.contains("sonyliv") || low.contains("crunchyroll")
                || low.contains("graymatrix") || low.contains("spotify") || low.contains("launcher")
                || low.contains("dreamx")) {
            if (navMode == MODE_MOUSE) {
                applyNavMode(MODE_DPAD, false);
                toast("Auto-switched to D-pad");
            }
        }
    }

    @Override
    public void onCurrentAppChanged(String appPackage) {
        lastActiveAppPkg = appPackage == null ? "" : appPackage;
        mainHandler.post(() -> {
            maybeAutoSwitchPad(lastActiveAppPkg);
            if (currentMedia == null || !currentMedia.hasContent()) {
                renderNowPlaying(null);
            }
            pollNowPlayingOnce();
        });
    }

    @Override
    public void onImeRequested(String currentText) {
        mainHandler.post(() -> {
            if (!isVisible || !prefs.isAutoKeyboardEnabled()) return;
            long now = System.currentTimeMillis();
            if (now - lastKeyboardAutoMs < 2200) return;
            lastKeyboardAutoMs = now;
            haptics.tick(etKeyboard);
            openMobileKeyboard(currentText);
        });
    }

    // ---- Saved TVs Switcher (with parallel live reachability ping!) ----
    private void showTvSwitcherDialog() {
        List<TvProfile> saved = prefs.getSavedTvs();
        String activeId = prefs.getActiveTvId();
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(18), dp(12), dp(18), dp(6));

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Your TVs")
                .setView(list)
                .setPositiveButton("+ Add TV", (d, w) -> showAddTvManualDialog())
                .setNeutralButton("Scan Wi-Fi", (d, w) -> showDiscoveryDialog())
                .setNegativeButton("Close", null)
                .create();

        ExecutorService pingExec = Executors.newCachedThreadPool();
        if (saved.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No TVs saved yet.\nTap Scan Wi-Fi or + Add TV below to connect your TV.");
            empty.setTextColor(0xFF98989F);
            empty.setTextSize(13f);
            empty.setPadding(dp(4), dp(8), dp(4), dp(12));
            list.addView(empty);
        }
        for (TvProfile p : saved) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_glass_pill);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));

            View dot = new View(this);
            dot.setBackgroundResource(R.drawable.dot_status);
            dot.setBackgroundTintList(ColorStateList.valueOf(0xFF6E6E73));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
            dlp.setMarginEnd(dp(10));
            row.addView(dot, dlp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tvN = new TextView(this);
            tvN.setText(p.name + "  [" + p.getTypeLabel() + "]");
            tvN.setTextColor(p.id.equals(activeId) ? 0xFF30D158 : Color.WHITE);
            tvN.setTextSize(13.5f);
            tvN.setTypeface(null, Typeface.BOLD);
            col.addView(tvN);
            TextView tvH = new TextView(this);
            tvH.setText(p.host + (p.id.equals(activeId) ? " · Active" : ""));
            tvH.setTextColor(0xFF8E8E93);
            tvH.setTextSize(11f);
            col.addView(tvH);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(7);
            row.setOnClickListener(v -> {
                prefs.setActiveTvId(p.id);
                prefs.syncLegacyFields(p);
                appsLoadedForCurrentTv = false;
                dialog.dismiss();
                buildSettingsTab();
                connectNow();
                toast("Switched to " + p.name);
            });
            list.addView(row, rlp);

            // Parallel 250ms live ping dot!
            final int probePort = TvProfile.TYPE_FIRE_TV.equals(p.type) ? 5555
                    : (TvProfile.TYPE_ROKU.equals(p.type) ? 8060
                    : (TvProfile.TYPE_SAMSUNG.equals(p.type) ? 8002
                    : (TvProfile.TYPE_LG.equals(p.type) ? 3001 : 6466)));
            pingExec.execute(() -> {
                boolean up = false;
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(p.host, probePort), 850);
                    up = true;
                } catch (Exception ignored) {}
                final boolean online = up;
                mainHandler.post(() -> dot.setBackgroundTintList(ColorStateList.valueOf(online ? 0xFF30D158 : 0xFFFF453A)));
            });
        }
        dialog.setOnDismissListener(d -> pingExec.shutdownNow());
        dialog.show();
    }

    private void showAddTvManualDialog() {
        String[] types = {
                "Google TV / Android TV (Sony, TCL, Mi, Shield)",
                "Amazon Fire TV (ADB port 5555)",
                "Roku TV / Stick (ECP port 8060)",
                "Samsung Tizen TV (WS 8001/8002)",
                "LG webOS TV (SSAP 3000/3001)"
        };
        String[] typeIds = {TvProfile.TYPE_ANDROID_TV, TvProfile.TYPE_FIRE_TV, TvProfile.TYPE_ROKU, TvProfile.TYPE_SAMSUNG, TvProfile.TYPE_LG};
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Choose TV Type")
                .setItems(types, (d, idx) -> {
                    String chosenType = typeIds[idx];
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setPadding(dp(20), dp(10), dp(20), dp(4));
                    EditText etName = addSettingField(box, "TV Name", "", TvProfile.defaultNameForType(chosenType), InputType.TYPE_CLASS_TEXT);
                    EditText etIp = addSettingField(box, "TV IP Address", "", "e.g. 192.168.1.25", InputType.TYPE_TEXT_VARIATION_URI);
                    EditText etMac = addSettingField(box, "MAC (optional Wake-on-LAN)", "", "AA:BB:CC:DD:EE:FF", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
                    new AlertDialog.Builder(this, R.style.GlassDialog)
                            .setTitle("Add " + TvProfile.defaultNameForType(chosenType))
                            .setView(box)
                            .setPositiveButton("Connect", (dd, ww) -> {
                                String ip = etIp.getText().toString().trim();
                                if (ip.isEmpty()) { toast("Enter TV IP"); return; }
                                String nm = etName.getText().toString().trim();
                                if (nm.isEmpty()) nm = TvProfile.defaultNameForType(chosenType);
                                TvProfile p = new TvProfile(null, nm, chosenType, ip, "", etMac.getText().toString().trim(), "", false);
                                prefs.upsertAndActivateTv(p);
                                appsLoadedForCurrentTv = false;
                                buildSettingsTab();
                                connectNow();
                            })
                            .setNegativeButton("Cancel", null).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void showDiscoveryDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_discovery, null);
        TextView tvStatus = view.findViewById(R.id.tvScanStatus);
        LinearLayout list = view.findViewById(R.id.foundTvList);
        tvStatus.setText("Scanning Wi-Fi for Google TV, Sony, Fire TV, LG, Roku & Samsung…");
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialog)
                .setView(view)
                .setPositiveButton("+ Add Manually", (d, w) -> showAddTvManualDialog())
                .setNeutralButton("Settings", (d, w) -> switchTab(TAB_SETTINGS))
                .setNegativeButton("Close", null).create();
        dialog.setOnDismissListener(d -> discovery.stop());
        dialog.show();
        discovery.start(new TvDiscovery.Listener() {
            @Override public void onTvFound(TvDiscovery.FoundTv tv) {
                tvStatus.setText("Tap a TV to connect:");
                TextView row = new TextView(MainActivity.this);
                row.setBackgroundResource(R.drawable.bg_glass_pill);
                row.setTextColor(Color.WHITE);
                row.setTextSize(13.5f);
                row.setPadding(dp(16), dp(11), dp(16), dp(11));
                row.setText(tv.name + "  [" + tv.getTypeLabel() + "]\n" + tv.host);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(8);
                row.setOnClickListener(v -> {
                    TvProfile p = new TvProfile(null, tv.name, tv.type, tv.host, "", "", "", false);
                    prefs.upsertAndActivateTv(p);
                    appsLoadedForCurrentTv = false;
                    buildSettingsTab();
                    dialog.dismiss();
                    if (TvProfile.TYPE_ANDROID_TV.equals(tv.type) && !prefs.getActiveTv().paired) showPairingDialog(tv.host);
                    else connectNow();
                });
                list.addView(row, lp);
            }
            @Override public void onError(String message) { tvStatus.setText(message); }
        });
    }

    private void showPairingDialog(String host) {
        if (host == null || host.trim().isEmpty()) { switchTab(TAB_SETTINGS); return; }
        if (activePairing != null) activePairing.shutdown();
        activePairing = new PairingClient(this);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_pairing, null);
        TextView subtitle = view.findViewById(R.id.pairSubtitle);
        EditText etPin = view.findViewById(R.id.etPairPin);
        TextView tvErr = view.findViewById(R.id.tvPairError);
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialog)
                .setView(view).setCancelable(true)
                .setPositiveButton("Pair", null)
                .setNegativeButton("Cancel", (d, w) -> { if (activePairing != null) activePairing.close(); })
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                tvErr.setVisibility(View.GONE);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                subtitle.setText("Verifying PIN with TV…");
                activePairing.submitPin(etPin.getText().toString(), new PairingClient.Listener() {
                    @Override public void onPinRequired(String serverName) {}
                    @Override public void onPaired(String serverName) {
                        mainHandler.post(() -> {
                            prefs.setPaired(true, host);
                            TvProfile cur = prefs.getActiveTv();
                            cur.paired = true;
                            if (serverName != null && !serverName.isEmpty()) cur.name = serverName;
                            prefs.upsertAndActivateTv(cur);
                            updateHeaderText(); updatePairingBanner();
                            toast("Paired with " + cur.name + "!");
                            dialog.dismiss(); connectNow();
                        });
                    }
                    @Override public void onError(String message) {
                        mainHandler.post(() -> {
                            tvErr.setText(message); tvErr.setVisibility(View.VISIBLE);
                            subtitle.setText("Enter the 6-character code shown on your TV.");
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                        });
                    }
                });
            });
        });
        dialog.setOnDismissListener(d -> { if (activePairing != null) activePairing.close(); });
        dialog.show();
        activePairing.startPairing(host, "Universal TV Remote", new PairingClient.Listener() {
            @Override public void onPinRequired(String serverName) {
                mainHandler.post(() -> {
                    subtitle.setText("Enter the 6-character code shown on " + (serverName == null || serverName.isEmpty() ? host : serverName) + ":");
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    etPin.requestFocus();
                });
            }
            @Override public void onPaired(String serverName) {}
            @Override public void onError(String message) {
                mainHandler.post(() -> { tvErr.setText(message); tvErr.setVisibility(View.VISIBLE); });
            }
        });
    }

    // ---- Shared UI Helpers ----
    private void exportBackup() {
        AdbManager.runAsync(() -> {
            try {
                final String json = prefs.exportBackupJson();
                final byte[] bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                final String fname = "Universal_TV_Remote_Backup.json";
                MediaSaver.saveDownload(MainActivity.this, fname, "application/json", out -> out.write(bytes));
                mainHandler.post(() -> toast("Saved Downloads/Universal TV Remote/" + fname));
            } catch (Exception e) {
                mainHandler.post(() -> toast("Backup failed: " + e.getMessage()));
            }
        });
    }

    private void importBackupFromUri(android.net.Uri uri) {
        AdbManager.runAsync(() -> {
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new Exception("Unable to open file");
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
                int restored = prefs.importBackupJson(bos.toString("UTF-8"));
                mainHandler.post(() -> {
                    appsLoadedForCurrentTv = false;
                    applyEasyMode();
                    buildToolsTab();
                    buildSettingsTab();
                    updateHeaderText();
                    connectNow();
                    toast("Restored " + restored + " TV profile(s) & settings");
                });
            } catch (Exception e) {
                mainHandler.post(() -> toast("Restore failed: " + e.getMessage()));
            }
        });
    }

    private void showBatchCleanupDialog() {
        if (TvProfile.TYPE_ROKU.equals(prefs.getActiveTvType()) || TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType()) || TvProfile.TYPE_LG.equals(prefs.getActiveTvType())) {
            toast("Batch cleanup works on Google TV & Fire TV");
            return;
        }
        toast("Loading installed user apps…");
        toolsHelper.withAdb(adb -> {
            String raw = adb.shell("pm list packages -3");
            List<String> pkgs = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for (String line : raw.split("\\r?\\n")) {
                String t = line.trim();
                if (t.startsWith("package:")) {
                    String pkg = t.substring(8).trim();
                    pkgs.add(pkg);
                    labels.add(TvAppLabels.appName(pkg) + " (" + pkg + ")");
                }
            }
            if (pkgs.isEmpty()) {
                mainHandler.post(() -> toast("No user-installed apps found"));
                return;
            }
            final boolean[] checked = new boolean[pkgs.size()];
            final String[] labelArr = labels.toArray(new String[0]);
            mainHandler.post(() -> new AlertDialog.Builder(this, R.style.GlassDialog)
                    .setTitle("Batch App Cleanup")
                    .setMultiChoiceItems(labelArr, checked, (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("Uninstall Selected", (d, w) -> runBatchPkgAction(pkgs, checked, true))
                    .setNeutralButton("Disable Selected", (d, w) -> runBatchPkgAction(pkgs, checked, false))
                    .setNegativeButton("Cancel", null)
                    .show());
        });
    }

    private void runBatchPkgAction(List<String> pkgs, boolean[] checked, boolean uninstall) {
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < pkgs.size(); i++) if (checked[i]) targets.add(pkgs.get(i));
        if (targets.isEmpty()) { toast("No apps selected"); return; }
        String verb = uninstall ? "Uninstall" : "Disable";
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle(verb + " " + targets.size() + " app(s)?")
                .setMessage(android.text.TextUtils.join("\n", targets))
                .setPositiveButton(verb, (d, w) -> toolsHelper.withAdb(adb -> {
                    int okCount = 0;
                    for (String pkg : targets) {
                        String cmd = uninstall ? "pm uninstall " + pkg : "pm disable-user --user 0 " + pkg;
                        String out = adb.shell(cmd).trim();
                        if (out.toLowerCase(Locale.US).contains("success") || out.toLowerCase(Locale.US).contains("disabled")) {
                            okCount++;
                        }
                    }
                    final int done = okCount;
                    mainHandler.post(() -> {
                        toast(verb + " complete: " + done + "/" + targets.size());
                        appsLoadedForCurrentTv = false;
                        loadTvApps();
                    });
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void launchPhoneSpeechSearch() {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search on " + prefs.getActiveTv().name);
            startActivityForResult(i, REQ_SPEECH_TO_TEXT);
        } catch (Exception e) {
            sendKey(RemoteKeyCode.KEYCODE_SEARCH, RemoteKeyCode.DIR_SHORT);
        }
    }

    private void pickCastMedia() {
        TvProfile target = TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())
                ? prefs.getActiveTv()
                : prefs.findFirstTvOfType(TvProfile.TYPE_SAMSUNG);
        if (target == null || target.host.isEmpty()) {
            toast("Add a Samsung TV first to cast via DLNA");
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*", "audio/*"});
        startActivityForResult(i, REQ_PICK_CAST_MEDIA);
    }

    private void castMediaToSamsung(android.net.Uri uri) {
        TvProfile target = TvProfile.TYPE_SAMSUNG.equals(prefs.getActiveTvType())
                ? prefs.getActiveTv()
                : prefs.findFirstTvOfType(TvProfile.TYPE_SAMSUNG);
        if (target == null || target.host.isEmpty()) {
            toast("No Samsung TV configured");
            return;
        }
        toast("Casting media to " + target.name + "…");
        SamsungDlnaClient.castMedia(this, target.host, uri, getContentResolver().getType(uri),
                (ok, detail) -> mainHandler.post(() -> toast(detail)));
    }

    private void showAddSamsungAppDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(4));
        EditText etId = addSettingField(box, "Samsung App ID", "", "e.g. 3201907018807", InputType.TYPE_CLASS_TEXT);
        EditText etName = addSettingField(box, "App Name", "", "e.g. JioHotstar", InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this, R.style.GlassDialog)
                .setTitle("Add Custom Samsung App")
                .setView(box)
                .setPositiveButton("Add & Check", (d, w) -> {
                    String id = etId.getText().toString().trim();
                    String nm = etName.getText().toString().trim();
                    if (id.isEmpty()) { toast("Enter App ID"); return; }
                    prefs.addCustomSamsungApp(id, nm);
                    loadTvApps();
                    toast("Added " + (nm.isEmpty() ? id : nm));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void maybePromptFireTvVolumeLink(TvProfile fireTv) {
        if (fireTv.linkedVolumeTvId != null && !fireTv.linkedVolumeTvId.isEmpty()) return;
        if (prefs.isVolumeLinkPrompted(fireTv.id)) return;
        TvProfile samsung = prefs.findFirstTvOfType(TvProfile.TYPE_SAMSUNG);
        if (samsung == null || samsung.host.isEmpty()) return;
        prefs.setVolumeLinkPrompted(fireTv.id);
        mainHandler.postDelayed(() -> {
            if (!isVisible) return;
            new AlertDialog.Builder(this, R.style.GlassDialog)
                    .setTitle("Link Fire TV Volume?")
                    .setMessage("Route Fire TV volume & mute buttons directly to " + samsung.name + "?")
                    .setPositiveButton("Link", (d, w) -> {
                        prefs.setTvLinkedVolumeId(fireTv.id, samsung.id);
                        updateHeaderText();
                        samsungClient.connect(samsung.host, samsung.samsungToken);
                        pollSamsungVolume();
                        toast("Fire TV volume linked to " + samsung.name);
                    })
                    .setNegativeButton("Not Now", null)
                    .show();
        }, 1200);
    }

    private void autoSwitchHostInputForFireTv() {
        TvProfile hostTv = resolveVolumeTargetTv();
        if (hostTv != null && TvProfile.TYPE_SAMSUNG.equals(hostTv.type) && !hostTv.host.isEmpty()) {
            if (!samsungClient.isConnected()) samsungClient.connect(hostTv.host, hostTv.samsungToken);
            mainHandler.postDelayed(() -> samsungClient.sendKey(RemoteKeyCode.KEYCODE_TV_INPUT), 400);
        }
    }

    private void pickApkFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PICK_APK);
    }

    private void styleSeg(TextView tv, boolean active) {
        tv.setBackgroundResource(active ? R.drawable.bg_segment_active : 0);
        tv.setTextColor(active ? Color.WHITE : 0xFF98989F);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    }

    private EditText addSettingField(LinearLayout parent, String label, String value, String hint, int inputType) {
        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(0xFF98989F);
        lbl.setTextSize(11.5f);
        lbl.setPadding(dp(2), dp(8), 0, dp(3));
        parent.addView(lbl);
        EditText et = new EditText(this);
        et.setBackgroundResource(R.drawable.bg_input_glass);
        et.setText(value);
        et.setHint(hint);
        et.setHintTextColor(0xFF63636A);
        et.setTextColor(Color.WHITE);
        et.setTextSize(13.5f);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setPadding(dp(12), dp(9), dp(12), dp(9));
        parent.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        return et;
    }

    private Switch addSettingSwitch(LinearLayout parent, String label, boolean checked) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(Color.WHITE);
        sw.setTextSize(13.5f);
        sw.setChecked(checked);
        sw.setPadding(dp(2), dp(9), dp(2), dp(9));
        int[][] states = new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{0xFF30D158, 0xFF8E8E93}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{0x6630D158, 0xFF2C2C32}));
        parent.addView(sw, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sw;
    }

    private TextView makeActionPill(String label, int color) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(color);
        tv.setTextSize(11.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setIncludeFontPadding(false);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(R.drawable.bg_glass_pill);
        tv.setPadding(dp(12), 0, dp(12), 0);
        return tv;
    }

    private void animateTap(View v) {
        v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(60)
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()).start();
    }

    private int parseIntSafe(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private int dp(int v) { return Math.round(v * density); }
    private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }
}
