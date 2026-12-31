package com.bravia.remote.tv;

import android.content.Context;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.adb.AdbClient;
import com.bravia.remote.adb.AdbManager;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Multi-TV one-shot command dispatcher used by Home Screen Widget, Quick Settings Tile,
 * and Sleep Timer receiver. Works across Google TV, Fire TV, Roku, and Samsung!
 */
public final class UniversalOneShot {
    private UniversalOneShot() {}

    public static boolean sendKeyToActiveTv(Context context, int keyCode) {
        AppPrefs prefs = new AppPrefs(context);
        TvProfile tv = prefs.getActiveTv();
        String host = prefs.getActiveHost();
        if (host.isEmpty()) return false;

        switch (tv.type) {
            case TvProfile.TYPE_FIRE_TV:
                return sendAdbKey(context, keyCode);

            case TvProfile.TYPE_ROKU:
                return sendRokuKey(host, keyCode);

            case TvProfile.TYPE_SAMSUNG:
                return sendSamsungKey(host, tv.samsungToken, keyCode);

            case TvProfile.TYPE_LG:
                return sendLgKey(host, tv.lgClientKey, keyCode);

            default:
                return TvRemoteClient.sendOneShotKey(context.getApplicationContext(), host, keyCode);
        }
    }

    private static boolean sendAdbKey(Context context, int keyCode) {
        try {
            AdbManager.shellWithRetry(context, "input keyevent " + keyCode, 4000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean sendRokuKey(String host, int keyCode) {
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        RokuClient r = new RokuClient(new RokuClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (state == TvRemoteClient.State.CONNECTED) ok[0] = true;
                if (state != TvRemoteClient.State.CONNECTING) latch.countDown();
            }
            @Override public void onModelDetected(String name) {}
        });
        r.connect(host);
        try { latch.await(3, TimeUnit.SECONDS); } catch (Exception ignored) {}
        if (ok[0]) {
            r.sendKey(keyCode);
            try { Thread.sleep(250); } catch (Exception ignored) {}
        }
        r.shutdown();
        return ok[0];
    }

    private static boolean sendSamsungKey(String host, String token, int keyCode) {
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        SamsungClient s = new SamsungClient(new SamsungClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (state == TvRemoteClient.State.CONNECTED) ok[0] = true;
                if (state != TvRemoteClient.State.CONNECTING) latch.countDown();
            }
            @Override public void onTokenReceived(String t) {}
        });
        s.connect(host, token);
        try { latch.await(3500, TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
        if (ok[0]) {
            s.sendKey(keyCode);
            try { Thread.sleep(250); } catch (Exception ignored) {}
        }
        s.shutdown();
        return ok[0];
    }

    private static boolean sendLgKey(String host, String clientKey, int keyCode) {
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        LgWebOsClient lg = new LgWebOsClient(new LgWebOsClient.Listener() {
            @Override public void onState(TvRemoteClient.State state, String detail) {
                if (state == TvRemoteClient.State.CONNECTED) ok[0] = true;
                if (state != TvRemoteClient.State.CONNECTING) latch.countDown();
            }
            @Override public void onClientKeyReceived(String k) {}
        });
        lg.connect(host, clientKey);
        try { latch.await(4000, TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
        if (ok[0]) {
            lg.sendKey(keyCode);
            try { Thread.sleep(250); } catch (Exception ignored) {}
        }
        lg.shutdown();
        return ok[0];
    }
}
