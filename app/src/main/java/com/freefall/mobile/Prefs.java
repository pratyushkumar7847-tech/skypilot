package com.freefall.mobile;

import android.content.Context;
import android.content.SharedPreferences;

/** Small shared-preferences helper for the global dry-run switch. */
public final class Prefs {
    private static final String FILE = "freefall_mobile";
    private static final String KEY_DRY_RUN = "dry_run";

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
}
