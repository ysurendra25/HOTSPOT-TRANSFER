package com.pocketbridge;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile that opens PocketBridge so a share can be started or
 * stopped from the shade. It deliberately does not start the foreground
 * service itself: Android only allows that from a user-visible window, and
 * the app's own start buttons handle the permission prompts correctly.
 */
public final class ShareTileService extends TileService {

    @Override
    public void onTileAdded() {
        refresh();
    }

    @Override
    public void onStartListening() {
        refresh();
    }

    @Override
    public void onClick() {
        unlockAndRun(() -> {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                android.app.PendingIntent pending = android.app.PendingIntent.getActivity(
                        this, 0, open,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                | android.app.PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pending);
            } else {
                startActivityAndCollapseLegacy(open);
            }
        });
    }

    @SuppressLint("Deprecated")
    private void startActivityAndCollapseLegacy(Intent intent) {
        startActivityAndCollapse(intent);
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("PocketBridge");
        tile.setState(Tile.STATE_INACTIVE);
        if (android.os.Build.VERSION.SDK_INT >= 29) tile.setSubtitle("Open to share");
        tile.updateTile();
    }
}
