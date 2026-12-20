package com.freefall.mobile;

import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Stardive v1.2.0 Quick Settings tile (API 24+).
 *
 * One tap toggles Stardive ON / OFF over any app: ON starts the foreground
 * status-pill service, OFF stops it completely and clears all overlays.
 */
public class StardiveTileService extends TileService {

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
            try {
                stopService(new Intent(this, OverlayService.class));
            } catch (Exception ignored) {
            }
            refreshTile();
        } else {
            boolean canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                    || Settings.canDrawOverlays(this);
            if (!canOverlay) {
                openMainActivity();
                return;
            }
            try {
                Intent start = new Intent(this, OverlayService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(start);
                } else {
                    startService(start);
                }
                refreshTile();
            } catch (Exception e) {
                openMainActivity();
            }
        }
    }

    private void openMainActivity() {
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivityAndCollapse(open);
        } catch (Exception ignored) {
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
            tile.setLabel(running ? "Stardive ON" : "Stardive");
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
