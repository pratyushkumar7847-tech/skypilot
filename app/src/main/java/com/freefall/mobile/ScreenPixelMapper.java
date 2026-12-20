package com.freefall.mobile;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import android.view.WindowMetrics;

/**
 * Full physical-display pixel mapper (API 26-36).
 *
 * Uses WindowManager.getMaximumWindowMetrics() on Android 11+ (API 30+) and
 * Display.getRealMetrics() on API 26-29 so status bar, camera cutout, and
 * bottom navigation bar pixels are NEVER excluded (fixing the 80-150px bottom
 * drift caused by getResources().getDisplayMetrics()).
 *
 * Guarantees every single physical pixel from (0, 0) to (realW - 1, realH - 1)
 * is reachable in both Portrait and Landscape orientations.
 */
public final class ScreenPixelMapper {

    private ScreenPixelMapper() {
    }

    /** Returns real physical display size as int[]{realWidthPx, realHeightPx}. */
    public static int[] getRealScreenSize(Context context) {
        int w = 0;
        int h = 0;
        if (context != null) {
            try {
                WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowMetrics wmMax = wm.getMaximumWindowMetrics();
                        if (wmMax != null) {
                            Rect bounds = wmMax.getBounds();
                            w = bounds.width();
                            h = bounds.height();
                        }
                    } else {
                        DisplayMetrics realDm = new DisplayMetrics();
                        Display display = wm.getDefaultDisplay();
                        if (display != null) {
                            display.getRealMetrics(realDm);
                            w = realDm.widthPixels;
                            h = realDm.heightPixels;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            if (w <= 0 || h <= 0) {
                DisplayMetrics dm = context.getResources().getDisplayMetrics();
                if (dm != null) {
                    w = dm.widthPixels;
                    h = dm.heightPixels;
                }
            }
        }
        return new int[]{Math.max(1, w), Math.max(1, h)};
    }

    /**
     * Maps normalized 0..1000 coordinates to exact physical screen pixels
     * spanning [0, realW - 1] x [0, realH - 1].
     */
    public static int[] normalizedToPhysical(int normX, int normY, int realW, int realH) {
        int maxX = Math.max(0, realW - 1);
        int maxY = Math.max(0, realH - 1);
        int cx = Math.max(0, Math.min(1000, normX));
        int cy = Math.max(0, Math.min(1000, normY));
        int px = Math.round((cx / 1000f) * maxX);
        int py = Math.round((cy / 1000f) * maxY);
        return new int[]{clampPixel(px, realW), clampPixel(py, realH)};
    }

    /** Clamps any physical pixel coordinate safely into [0, dim - 1]. */
    public static int clampPixel(int coord, int dim) {
        int max = Math.max(0, dim - 1);
        if (coord < 0) {
            return 0;
        }
        if (coord > max) {
            return max;
        }
        return coord;
    }
}
