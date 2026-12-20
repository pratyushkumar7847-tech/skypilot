package com.freefall.mobile;

import android.content.Context;
import android.content.SharedPreferences;

/** Small shared-preferences helper for global switches (dry-run, continuous mic). */
public final class Prefs {
    private static final String FILE = "freefall_mobile";
    private static final String KEY_DRY_RUN = "dry_run";
    private static final String KEY_CONTINUOUS_MIC = "continuous_mic";
    private static final String KEY_VOICE_REPLIES = "voice_replies";
    private static final String KEY_LIVE_VIDEO_MODE = "live_video_mode";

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

    /** Spoken voice replies (Gemini TTS with built-in TTS fallback). Default ON. */
    public static boolean isVoiceRepliesEnabled(Context context) {
        SharedPreferences sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_VOICE_REPLIES, true);
    }

    public static void setVoiceRepliesEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_VOICE_REPLIES, enabled)
                .apply();
    }

    /** Gemini Live 1 FPS video + full-duplex audio mode. Default OFF. */
    public static boolean isLiveVideoMode(Context context) {
        SharedPreferences sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_LIVE_VIDEO_MODE, false);
    }

    public static void setLiveVideoMode(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LIVE_VIDEO_MODE, enabled)
                .apply();
    }
}
