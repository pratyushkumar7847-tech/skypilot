package com.freefall.mobile;

import android.content.Context;
import android.content.SharedPreferences;

/** Small shared-preferences helper for global switches (dry-run, continuous mic). */
public final class Prefs {
    private static final String FILE = "freefall_mobile";
    private static final String KEY_DRY_RUN = "dry_run";
    private static final String KEY_CONTINUOUS_MIC = "continuous_mic";

    private Prefs() {
    }

    public static boolean isDryRun(Context context) {
        SharedPreferences sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_DRY_RUN, false);
    }

    public static void setDryRun(Context context, boolean dryRun) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DRY_RUN, dryRun)
                .apply();
    }

    /** Hands-free continuous mic mode. Default ON. */
    public static boolean isContinuousMic(Context context) {
        SharedPreferences sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_CONTINUOUS_MIC, true);
    }

    public static void setContinuousMic(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_CONTINUOUS_MIC, enabled)
                .apply();
    }
}
