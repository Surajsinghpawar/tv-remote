package com.bravia.remote.tile;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.bravia.remote.AppPrefs;
import com.bravia.remote.proto.RemoteKeyCode;
import com.bravia.remote.tv.UniversalOneShot;
import com.bravia.remote.ui.MainActivity;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings tile:
 * - Default mode: opens BRAVIA Remote immediately.
 * - Mute mode (toggle in Settings): sends a quick one-shot MUTE command to the TV.
 */
public final class RemoteQuickTileService extends TileService {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile == null) return;
        AppPrefs prefs = new AppPrefs(this);
        tile.setLabel(prefs.isTileMuteMode() ? "Mute TV" : "TV Remote");
        tile.setState(prefs.getActiveHost().isEmpty() ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        tile.updateTile();
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @SuppressWarnings("deprecation")
    @Override
    public void onClick() {
        super.onClick();
        AppPrefs prefs = new AppPrefs(this);
        if (prefs.isTileMuteMode() && !prefs.getActiveHost().isEmpty()) {
            EXEC.execute(() -> {
                boolean ok = UniversalOneShot.sendKeyToActiveTv(getApplicationContext(), RemoteKeyCode.KEYCODE_VOLUME_MUTE);
                if (!ok) {
                    new android.os.Handler(getMainLooper()).post(() ->
                            Toast.makeText(getApplicationContext(), "TV unreachable", Toast.LENGTH_SHORT).show());
                }
            });
            return;
        }

        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PendingIntent pi = PendingIntent.getActivity(
                    this, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
