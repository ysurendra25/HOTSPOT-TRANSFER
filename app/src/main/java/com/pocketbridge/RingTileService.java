package com.pocketbridge;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile that rings this phone (find-my-phone from the shade,
 * the same action the laptop's Desk page can trigger). Tap again to stop.
 */
public final class RingTileService extends TileService {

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
        if (DeskActions.isRinging()) {
            DeskActions.stopRing();
        } else {
            DeskActions.ring(this);
        }
        refresh();
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean ringing = DeskActions.isRinging();
        tile.setLabel("Ring phone");
        tile.setState(ringing ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(ringing ? "Tap to stop" : "Find this phone");
        }
        tile.updateTile();
    }
}
