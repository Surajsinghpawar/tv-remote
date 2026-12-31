package com.bravia.remote.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.R;
import com.bravia.remote.proto.RemoteKeyCode;
import com.bravia.remote.tv.TvProfile;
import com.bravia.remote.tv.UniversalOneShot;
import com.bravia.remote.tv.WakeOnLan;
import com.bravia.remote.ui.TvTheme;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Compact pitch-black glass Home Screen Widget with built-in TV switcher & brand accent theming.
 */
public final class RemoteWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_WIDGET_CMD = "com.bravia.remote.WIDGET_CMD";
    public static final String ACTION_WIDGET_SWITCH_TV = "com.bravia.remote.WIDGET_SWITCH_TV";
    private static final String EXTRA_KEY_CODE = "key_code";
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        AppPrefs prefs = new AppPrefs(context);
        TvProfile active = prefs.getActiveTv();
        TvTheme theme = TvTheme.forProfile(active);
        String shortName = active.host.isEmpty() ? "TV" : shortLabel(active.name, active.getTypeLabel());

        for (int widgetId : appWidgetIds) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_remote);
            bind(context, views, R.id.wBtnPower, RemoteKeyCode.KEYCODE_POWER, 100);
            bind(context, views, R.id.wBtnMute, RemoteKeyCode.KEYCODE_VOLUME_MUTE, 101);
            bind(context, views, R.id.wBtnBack, RemoteKeyCode.KEYCODE_BACK, 102);
            bind(context, views, R.id.wBtnHome, RemoteKeyCode.KEYCODE_HOME, 103);
            bind(context, views, R.id.wBtnUp, RemoteKeyCode.KEYCODE_DPAD_UP, 104);
            bind(context, views, R.id.wBtnDown, RemoteKeyCode.KEYCODE_DPAD_DOWN, 105);
            bind(context, views, R.id.wBtnLeft, RemoteKeyCode.KEYCODE_DPAD_LEFT, 106);
            bind(context, views, R.id.wBtnRight, RemoteKeyCode.KEYCODE_DPAD_RIGHT, 107);
            bind(context, views, R.id.wBtnOk, RemoteKeyCode.KEYCODE_DPAD_CENTER, 108);
            bind(context, views, R.id.wBtnVolUp, RemoteKeyCode.KEYCODE_VOLUME_UP, 109);
            bind(context, views, R.id.wBtnVolDown, RemoteKeyCode.KEYCODE_VOLUME_DOWN, 110);
            bind(context, views, R.id.wBtnPlayPause, RemoteKeyCode.KEYCODE_MEDIA_PLAY_PAUSE, 111);

            views.setTextViewText(R.id.wBtnSwitchTv, "⇄ " + shortName);
            views.setTextColor(R.id.wBtnSwitchTv, theme.accentColor);
            views.setTextColor(R.id.wBtnHome, theme.accentColor);

            Intent switchIntent = new Intent(context, RemoteWidgetProvider.class);
            switchIntent.setAction(ACTION_WIDGET_SWITCH_TV);
            PendingIntent switchPi = PendingIntent.getBroadcast(context, 113, switchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.wBtnSwitchTv, switchPi);

            appWidgetManager.updateAppWidget(widgetId, views);
        }
    }

    public static void refreshAll(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, RemoteWidgetProvider.class));
        if (ids != null && ids.length > 0) {
            new RemoteWidgetProvider().onUpdate(context, mgr, ids);
        }
    }

    private static String shortLabel(String name, String fallback) {
        String s = (name == null || name.trim().isEmpty()) ? fallback : name.trim();
        if (s.length() > 7) return fallback.length() > 7 ? s.substring(0, 7) : fallback;
        return s;
    }

    private static void bind(Context context, RemoteViews views, int viewId, int keyCode, int requestCode) {
        Intent intent = new Intent(context, RemoteWidgetProvider.class);
        intent.setAction(ACTION_WIDGET_CMD);
        intent.putExtra(EXTRA_KEY_CODE, keyCode);
        PendingIntent pi = PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(viewId, pi);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (ACTION_WIDGET_SWITCH_TV.equals(action)) {
            AppPrefs prefs = new AppPrefs(context);
            List<TvProfile> tvs = prefs.getSavedTvs();
            if (tvs.size() > 1) {
                String curId = prefs.getActiveTvId();
                int idx = 0;
                for (int i = 0; i < tvs.size(); i++) {
                    if (tvs.get(i).id.equals(curId)) { idx = i; break; }
                }
                TvProfile next = tvs.get((idx + 1) % tvs.size());
                prefs.setActiveTvId(next.id);
                prefs.syncLegacyFields(next);
            }
            refreshAll(context);
            return;
        }
        if (!ACTION_WIDGET_CMD.equals(action)) return;
        int keyCode = intent.getIntExtra(EXTRA_KEY_CODE, -1);
        if (keyCode <= 0) return;

        final PendingResult pr = goAsync();
        final AppPrefs prefs = new AppPrefs(context);
        EXEC.execute(() -> {
            try {
                boolean sent = UniversalOneShot.sendKeyToActiveTv(context.getApplicationContext(), keyCode);
                if (!sent && keyCode == RemoteKeyCode.KEYCODE_POWER && !prefs.getActiveTv().mac.isEmpty()) {
                    WakeOnLan.sendAsync(prefs.getActiveTv().mac, prefs.getActiveHost(), null);
                }
            } finally {
                pr.finish();
            }
        });
    }
}
