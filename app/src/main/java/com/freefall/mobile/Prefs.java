package com.freefall.mobile;

import android.content.Context;
import android.content.SharedPreferences;

/** Small shared-preferences helper for global switches (dry-run, continuous mic). */
public final class Prefs {
    private static final String FILE = "freefall_mobile";
    private static final String KEY_DRY_RUN = "dry_run";
    private static final String KEY_CONTINUOUS_MIC = "continuous_mic";
    private static final String KEY_VOICE_REPLIES = "voice_replies";
    private static final String KEY_VOICE_MACROS_JSON = "voice_macros_json";
    private static final String KEY_STUDY_MODE = "study_mode";
    private static final String KEY_LOCAL_MCP_ENABLED = "local_mcp_enabled";
    private static final String KEY_PRO_VOICE_TYPING = "pro_voice_typing";
    private static final String KEY_GESTURE_MODE = "gesture_mode";
    private static final String KEY_LIVE_VOICE_MODE = "live_voice_mode";
    private static final String KEY_STREAMING_TTS = "streaming_tts";
    private static final String KEY_LIVE_VISION_CACHE = "live_vision_cache";
    private static final String KEY_QUICK_WRITE = "quick_write_enabled";
    private static final String KEY_COACH_MODE = "coach_mode";
    private static final String KEY_PILL_BELOW_BAR = "pill_below_status_bar";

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

    /** Saved Custom Voice Macros JSON. */
    public static String getVoiceMacrosJson(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getString(KEY_VOICE_MACROS_JSON, "");
    }

    public static void setVoiceMacrosJson(Context context, String json) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_VOICE_MACROS_JSON, json == null ? "" : json)
                .apply();
    }

    /** Study Mode: voice notes append to /sdcard/Download/Stardive_Notes.md. */
    public static boolean isStudyMode(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_STUDY_MODE, false);
    }

    public static void setStudyMode(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_STUDY_MODE, enabled)
                .apply();
    }

    /** Local /mcp HTTP endpoint toggle on the loopback agent. Default ON. */
    public static boolean isLocalMcpEnabled(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_LOCAL_MCP_ENABLED, true);
    }

    public static void setLocalMcpEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LOCAL_MCP_ENABLED, enabled)
                .apply();
    }

    /** Pro Voice Typing: smart punctuation + sentence spacing. Default ON. */
    public static boolean isProVoiceTyping(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_PRO_VOICE_TYPING, true);
    }

    public static void setProVoiceTyping(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PRO_VOICE_TYPING, enabled)
                .apply();
    }

    /** Human gesture engine mode: straight, human_curve (default) or orbit_arc. */
    public static String getGestureMode(Context context) {
        SharedPreferences sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return HumanGestureEngine.normalizeMode(
                sp.getString(KEY_GESTURE_MODE, HumanGestureEngine.DEFAULT_MODE));
    }

    public static void setGestureMode(Context context, String mode) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_GESTURE_MODE, HumanGestureEngine.normalizeMode(mode))
                .apply();
    }

    /** Mode A: Gemini Live audio-to-audio WebSocket. Default OFF (Mode B fast streaming). */
    public static boolean isLiveVoiceMode(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_LIVE_VOICE_MODE, false);
    }

    public static void setLiveVoiceMode(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LIVE_VOICE_MODE, enabled)
                .apply();
    }

    /** First-Clause streaming TTS for Mode B. Default ON. */
    public static boolean isStreamingTtsEnabled(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_STREAMING_TTS, true);
    }

    public static void setStreamingTtsEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_STREAMING_TTS, enabled)
                .apply();
    }

    /** 0ms pre-cached live screen vision (540p JPEG in RAM). Default ON. */
    public static boolean isLiveVisionCacheEnabled(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_LIVE_VISION_CACHE, true);
    }

    public static void setLiveVisionCacheEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LIVE_VISION_CACHE, enabled)
                .apply();
    }

    /** Smart app-aware Quick Write (double Volume Up). Default ON. */
    public static boolean isQuickWriteEnabled(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_QUICK_WRITE, true);
    }

    public static void setQuickWriteEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_QUICK_WRITE, enabled)
                .apply();
    }

    /** Zero-Touch Live Voice Coach Mode (strict watch-only, touch blocked). Default OFF. */
    public static boolean isCoachMode(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_COACH_MODE, false);
    }

    public static void setCoachMode(Context context, boolean enabled) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_COACH_MODE, enabled)
                .apply();
    }

    /** Place floating pill cleanly below status bar (avoids camera cutout & shade conflict). Default ON. */
    public static boolean isPillBelowStatusBar(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_PILL_BELOW_BAR, true);
    }

    public static void setPillBelowStatusBar(Context context, boolean below) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PILL_BELOW_BAR, below)
                .apply();
    }
}
