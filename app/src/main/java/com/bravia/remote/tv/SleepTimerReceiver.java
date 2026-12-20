package com.bravia.remote.tv;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.R;
import com.bravia.remote.proto.RemoteKeyCode;
import com.bravia.remote.ui.MainActivity;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Sleeps / turns off the active TV automatically when the user's Sleep Timer expires.
 * Posts a zero-battery ongoing notification with a native real-time chronometer countdown
 * (`MM:SS` ticking live in the notification shade) and a 1-tap Cancel action button.
 */
public final class SleepTimerReceiver extends BroadcastReceiver {
    public static final String ACTION_SLEEP_TV = "com.bravia.remote.ACTION_SLEEP_TV";
    public static final String ACTION_CANCEL_SLEEP = "com.bravia.remote.ACTION_CANCEL_SLEEP";
    private static final String CHANNEL_ID = "sleep_timer";
    private static final int NOTIF_ID = 7702;
    private static final java.util.concurrent.ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final int REQ_CODE = 7701;
    private static final int REQ_CANCEL = 7703;
    private static final int REQ_OPEN = 7704;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (ACTION_CANCEL_SLEEP.equals(action)) {
            cancel(context);
            return;
        }
        if (!ACTION_SLEEP_TV.equals(action)) return;

        final Context appCtx = context.getApplicationContext();
        AppPrefs prefs = new AppPrefs(appCtx);
        String tvName = prefs.getActiveTv().name;
        prefs.setSleepTimerAtMs(0L);
        dismissNotification(appCtx);

        final PendingResult pr = goAsync();
        EXEC.execute(() -> {
            try {
                boolean sent = UniversalOneShot.sendKeyToActiveTv(appCtx, RemoteKeyCode.KEYCODE_SLEEP);
                if (!sent) {
                    sent = UniversalOneShot.sendKeyToActiveTv(appCtx, RemoteKeyCode.KEYCODE_POWER);
                }
                showFinishedNotification(appCtx, tvName, sent);
            } finally {
                pr.finish();
            }
        });
    }

    public static void schedule(Context context, int minutes) {
        long atMs = System.currentTimeMillis() + minutes * 60_000L;
        AppPrefs prefs = new AppPrefs(context);
        prefs.setSleepTimerAtMs(atMs);
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            PendingIntent pi = pending(context);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, atMs, pi);
            }
        }
        showCountdownNotification(context, prefs.getActiveTv().name, atMs);
    }

    public static void cancel(Context context) {
        new AppPrefs(context).setSleepTimerAtMs(0L);
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pending(context));
        dismissNotification(context);
    }

    public static void refreshNotificationIfActive(Context context) {
        AppPrefs prefs = new AppPrefs(context);
        long atMs = prefs.getSleepTimerAtMs();
        if (atMs > System.currentTimeMillis()) {
            showCountdownNotification(context, prefs.getActiveTv().name, atMs);
        } else {
            dismissNotification(context);
        }
    }

    private static void ensureChannel(Context context, NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "TV Sleep Timer", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Live countdown until your TV turns off");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
    }

    @SuppressWarnings("deprecation")
    private static void showCountdownNotification(Context context, String tvName, long atMs) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(context, nm);

            String endClock = new SimpleDateFormat("h:mm a", Locale.US).format(new Date(atMs));
            Intent openIntent = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent openPi = PendingIntent.getActivity(context, REQ_OPEN, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Intent cancelIntent = new Intent(context, SleepTimerReceiver.class).setAction(ACTION_CANCEL_SLEEP);
            PendingIntent cancelPi = PendingIntent.getBroadcast(context, REQ_CANCEL, cancelIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);

            b.setSmallIcon(R.drawable.ic_timer)
                    .setContentTitle("Sleep Timer · " + tvName)
                    .setContentText("Turns off TV at " + endClock)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setWhen(atMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setContentIntent(openPi)
                    .addAction(0, "Cancel Timer", cancelPi);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                b.setChronometerCountDown(true);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
            }
            nm.notify(NOTIF_ID, b.build());
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS not granted yet on Android 13+
        }
    }

    @SuppressWarnings("deprecation")
    private static void showFinishedNotification(Context context, String tvName, boolean sent) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(context, nm);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(context, CHANNEL_ID)
                    : new Notification.Builder(context);
            b.setSmallIcon(R.drawable.ic_timer)
                    .setContentTitle(sent ? "Good Night · " + tvName : "Sleep Timer · " + tvName)
                    .setContentText(sent ? "Sleep command sent to TV" : "TV was unreachable")
                    .setAutoCancel(true);
            nm.notify(NOTIF_ID, b.build());
        } catch (SecurityException ignored) {}
    }

    public static void dismissNotification(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF_ID);
    }

    private static PendingIntent pending(Context context) {
        Intent i = new Intent(context, SleepTimerReceiver.class).setAction(ACTION_SLEEP_TV);
        return PendingIntent.getBroadcast(context, REQ_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
