package com.freefall.mobile;

import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile (API 24+) to toggle SkyPilot ON / OFF.
 *
 * ON starts the floating orb foreground service; OFF stops it completely
 * (including any active Gemini Live video/audio session).
 */
public class SkyPilotTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean running = OverlayService.isRunning();
        if (running) {
            Prefs.setLiveVideoMode(this, false);
            try {
                stopService(new Intent(this, OverlayService.class));
            } catch (Exception ignored) {
            }
            refreshTile();
        } else {
            try {
                Intent start = new Intent(this, OverlayService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(start);
                } else {
                    startService(start);
                }
                refreshTile();
            } catch (Exception e) {
                try {
                    Intent open = new Intent(this, MainActivity.class);
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivityAndCollapse(open);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void refreshTile() {
        try {
            Tile tile = getQsTile();
            if (tile == null) {
                return;
            }
            boolean running = OverlayService.isRunning();
            tile.setState(running ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            tile.setLabel(running ? "SkyPilot ON" : "SkyPilot");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.setSubtitle(running ? "Tap to turn off" : "Tap to turn on");
            }
            try {
                tile.setIcon(Icon.createWithResource(this, R.drawable.ic_stat));
            } catch (Exception ignored) {
            }
            tile.updateTile();
        } catch (Exception ignored) {
        }
    }
}
