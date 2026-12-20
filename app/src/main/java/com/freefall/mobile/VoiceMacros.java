package com.freefall.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Custom Voice Macros (v1.0.0) with screen-fingerprint AI fallback.
 *
 * Users can say e.g.:
 *   "save macro morning open YouTube search news"
 *   "macro banao morning: open YouTube search news"
 *   "run macro morning" / "macro morning chalao"
 *
 * Each macro stores its goal, optional replay action, and the screen
 * fingerprint at save time. On invocation:
 *   - if the current screen fingerprint matches the saved fingerprint and a
 *     replayable instant action exists, it replays locally;
 *   - otherwise (screen changed, no fingerprint, or complex macro) it falls
 *     back to the AI agent loop with the macro's goal.
 */
public final class VoiceMacros {
    public static final String KEY_MACROS = "voice_macros";
    private static final Pattern DEF_COLON = Pattern.compile(
            "^(?:save|learn|set|add)\\s+macro\\s+(?:named\\s+)?([\\p{L}\\p{N}_ -]{1,40}?)\\s*(?::|=|for|to|ke\\s+liye)\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEF_BA_NAO = Pattern.compile(
            "^(?:naya\\s+)?macro\\s+(?:banao|save\\s+karo|bana\\s+do|bana)\\s+([\\p{L}\\p{N}_ -]{1,40}?)\\s*(?::|=|\\s+(?:ke\\s+liye|for|to)\\s+|\\s+)(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEF_PLAIN = Pattern.compile(
            "^(?:save|learn|set|add)\\s+macro\\s+([\\p{L}\\p{N}_ -]{1,40}?)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RUN_PREFIX = Pattern.compile(
            "^(?:run|play|chalao|chalao|chala\\s+do|start)\\s+macro\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RUN_SUFFIX = Pattern.compile(
            "^macro\\s+(.+?)\\s+(?:chalao|chalao|chala\\s+do|run\\s+karo|run\\s+kar\\s+do|karo)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RUN_BARE = Pattern.compile(
            "^macro\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private VoiceMacros() {
    }

    public static final class Definition {
        public final String name;
        public final String goal;

        Definition(String name, String goal) {
            this.name = name;
            this.goal = goal;
        }
    }

    public static Definition parseDefinition(String raw) {
        String phrase = clean(raw);
        if (phrase.isEmpty()) {
            return null;
        }
        for (Pattern p : new Pattern[]{DEF_COLON, DEF_BA_NAO, DEF_PLAIN}) {
            Matcher m = p.matcher(phrase);
            if (m.matches()) {
                String name = normalizeName(m.group(1));
                String goal = m.group(2).trim();
                if (!name.isEmpty() && !goal.isEmpty()) {
                    return new Definition(name, goal);
                }
            }
        }
        return null;
    }

    public static String parseInvocation(String raw) {
        String phrase = clean(raw);
        if (phrase.isEmpty()) {
            return "";
        }
        for (Pattern p : new Pattern[]{RUN_PREFIX, RUN_SUFFIX, RUN_BARE}) {
            Matcher m = p.matcher(phrase);
            if (m.matches()) {
                String name = normalizeName(m.group(1));
                if (!name.isEmpty()) {
                    return name;
                }
            }
        }
        return "";
    }

    public static String normalizeName(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().replace('\u2019', '\'').replace('\u2018', '\'');
        s = s.replaceAll("^please\\s+", "");
        s = s.replaceAll("\\s+please[.!]*$", "");
        return s.replaceAll("\\s+", " ").trim();
    }

    public static JSONObject loadAll(Context context) {
        String raw = Prefs.getVoiceMacrosJson(context);
        if (raw == null || raw.trim().isEmpty()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public static JSONObject get(Context context, String rawName) {
        String name = normalizeName(rawName);
        if (name.isEmpty()) {
            return null;
        }
        JSONObject all = loadAll(context);
        return all.optJSONObject(name);
    }

    public static JSONObject save(Context context, String rawName, String goal) {
        String name = normalizeName(rawName);
        String cleanGoal = goal == null ? "" : goal.trim();
        if (name.isEmpty() || cleanGoal.isEmpty()) {
            return null;
        }
        try {
            JSONObject all = loadAll(context);
            JSONObject entry = new JSONObject();
            entry.put("name", name);
            entry.put("goal", cleanGoal);
            entry.put("fingerprint", ScreenAgentService.screenSignature());
            entry.put("created_at", System.currentTimeMillis());
            JSONObject instant = InstantCommands.parse(cleanGoal);
            if (instant != null) {
                String action = instant.optString("action", "");
                if (!"start_dictation".equals(action) && !"stop_dictation".equals(action)
                        && !"study_note".equals(action)) {
                    entry.put("replay_action", action);
                    JSONObject params = instant.optJSONObject("params");
                    entry.put("replay_params", params == null ? new JSONObject() : params);
                }
            }
            all.put(name, entry);
            Prefs.setVoiceMacrosJson(context, all.toString());
            return entry;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean delete(Context context, String rawName) {
        String name = normalizeName(rawName);
        JSONObject all = loadAll(context);
        if (all.has(name)) {
            all.remove(name);
            Prefs.setVoiceMacrosJson(context, all.toString());
            return true;
        }
        return false;
    }

    /**
     * Resolves how to run a saved macro on the current screen.
     * Returns {"mode":"replay"|"ai_fallback","goal":...,"action":...,"params":{}}
     * or null when not found.
     */
    public static JSONObject planFor(Context context, String rawName) {
        JSONObject entry = get(context, rawName);
        if (entry == null) {
            return null;
        }
        String goal = entry.optString("goal", "");
        String savedFp = entry.optString("fingerprint", "");
        String currentFp = ScreenAgentService.screenSignature();
        boolean sameScreen = !savedFp.isEmpty() && savedFp.equals(currentFp);
        String replayAction = entry.optString("replay_action", "");
        try {
            JSONObject out = new JSONObject();
            out.put("goal", goal);
            if (sameScreen && !replayAction.isEmpty()) {
                out.put("mode", "replay");
                out.put("action", replayAction);
                out.put("params", entry.optJSONObject("replay_params"));
            } else if (!sameScreen) {
                out.put("mode", "ai_fallback");
                out.put("reason", savedFp.isEmpty()
                        ? "no saved screen fingerprint" : "screen fingerprint changed");
            } else {
                out.put("mode", "ai_fallback");
                out.put("reason", "macro needs AI planning");
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    public static JSONArray names(Context context) {
        JSONObject all = loadAll(context);
        JSONArray out = new JSONArray();
        Iterator<String> it = all.keys();
        while (it.hasNext()) {
            out.put(it.next());
        }
        return out;
    }
}
