package com.bravia.remote.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.R;
import com.bravia.remote.proto.RemoteKeyCode;
import com.bravia.remote.tv.UniversalOneShot;
import com.bravia.remote.tv.WakeOnLan;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Compact pitch-black glass Home Screen Widget (Power, Mute, Back, Home, D-pad, OK, Vol+/-).
 * Executes commands via one-shot TLS Remote Protocol v2 in the background.
 */
public final class RemoteWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_WIDGET_CMD = "com.bravia.remote.WIDGET_CMD";
    private static final String EXTRA_KEY_CODE = "key_code";
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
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
            Intent openApp = new Intent(context, com.bravia.remote.ui.MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(context, 112, openApp,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.wBtnOpenApp, openPi);
            appWidgetManager.updateAppWidget(widgetId, views);
        }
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
        if (!ACTION_WIDGET_CMD.equals(intent.getAction())) return;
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
