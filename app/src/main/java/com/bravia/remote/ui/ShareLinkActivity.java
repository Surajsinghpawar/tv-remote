package com.bravia.remote.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.adb.AdbManager;
import com.bravia.remote.tv.RemoteSessionHolder;
import com.bravia.remote.tv.TvProfile;
import com.bravia.remote.tv.TvRemoteClient;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Android Share Sheet handler ("Send to TV").
 * Share any YouTube, Netflix, Prime Video, JioHotstar, or web link from any phone app
 * to open it immediately on your active TV!
 */
public final class ShareLinkActivity extends Activity {
    private static final Pattern URL_PAT = Pattern.compile("(https?://\\S+)");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String shared = intent != null ? intent.getStringExtra(Intent.EXTRA_TEXT) : null;
        if (shared == null || shared.trim().isEmpty()) {
            finish();
            return;
        }
        Matcher m = URL_PAT.matcher(shared);
        final String url = m.find() ? m.group(1) : shared.trim();

        AppPrefs prefs = new AppPrefs(this);
        TvProfile active = prefs.getActiveTv();

        if (TvProfile.TYPE_FIRE_TV.equals(active.type)) {
            Toast.makeText(this, "Opening link on " + active.name + "…", Toast.LENGTH_SHORT).show();
            AdbManager.runAsync(() -> {
                try {
                    AdbManager.shellWithRetry(this,
                            "am start -a android.intent.action.VIEW -d " + AdbManager.shellQuote(url), 5000);
                } catch (Exception ignored) {}
            });
            finish();
            return;
        }

        TvRemoteClient live = RemoteSessionHolder.get();
        if (live != null && live.isConnected()) {
            live.launchApp(url);
            Toast.makeText(this, "Sent to " + active.name, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        // Open main app with pending URL so it connects & launches cleanly
        Intent main = new Intent(this, MainActivity.class)
                .putExtra("launch_url", url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(main);
        finish();
    }
}
