package com.freefall.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Freefall-style instant commands: a small English grammar resolved locally in
 * well under a millisecond, before any model or network call.
 *
 * Supported: read screen, scroll down/up, back, home, recents,
 * tap/click &lt;text&gt;, tap/click &lt;x&gt; &lt;y&gt;, type &lt;text&gt;.
 */
public final class InstantCommands {
    private static final Pattern POLITE = Pattern.compile(
            "^(?:please\\s+|hey\\s+freefall[,\\s]+|freefall[,\\s]+|can you\\s+|could you\\s+)+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PLEASE_SUFFIX = Pattern.compile("\\s+please[.!]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern READ = Pattern.compile(
            "^(?:read(?:\\s+(?:the\\s+)?screen)?|what(?:'s| is) on(?:\\s+the\\s+)?screen|describe(?:\\s+the\\s+)?screen)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SCROLL_DOWN = Pattern.compile(
            "^(?:scroll\\s+down(?:\\s+\\d{1,3})?|swipe\\s+up|page\\s+down)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCROLL_UP = Pattern.compile(
            "^(?:scroll\\s+up(?:\\s+\\d{1,3})?|swipe\\s+down|page\\s+up)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BACK = Pattern.compile("^(?:go\\s+)?back$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOME = Pattern.compile("^(?:go\\s+)?home$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECENTS = Pattern.compile(
            "^(?:go\\s+to\\s+)?(?:recents|recent\\s+apps|app\\s+switcher)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAP_XY = Pattern.compile(
            "^(?:tap|click)\\s+(?:at\\s+)?(\\d{1,5})\\s*[,\\s]\\s*(\\d{1,5})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAP_TEXT = Pattern.compile(
            "^(?:tap|click|press)\\s+(?:on\\s+)?(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TYPE_TEXT = Pattern.compile(
            "^(?:type|write|enter)\\s+(.+)$", Pattern.CASE_INSENSITIVE);

    private InstantCommands() {
    }

    /**
     * Returns {"action": "...", "params": {...}} or null when the phrase is not
     * an instant command and should go to the brain.
     */
    public static JSONObject parse(String raw) {
        if (raw == null) {
            return null;
        }
        String phrase = raw.trim();
        if (phrase.isEmpty()) {
            return null;
        }
        // "tap Send" / "type hello there" keep their original casing.
        Matcher polite = POLITE.matcher(phrase);
        if (polite.find()) {
            phrase = phrase.substring(polite.end()).trim();
        }
        phrase = PLEASE_SUFFIX.matcher(phrase).replaceFirst("").trim();
        if (phrase.isEmpty()) {
            return null;
        }

        String lower = phrase.toLowerCase(Locale.ROOT);
        try {
            if (READ.matcher(lower).matches()) {
                return cmd("read_screen", new JSONObject());
            }
            if (SCROLL_DOWN.matcher(lower).matches()) {
                return cmd("scroll_down", new JSONObject());
            }
            if (SCROLL_UP.matcher(lower).matches()) {
                return cmd("scroll_up", new JSONObject());
            }
            if (BACK.matcher(lower).matches()) {
                return cmd("back", new JSONObject());
            }
            if (HOME.matcher(lower).matches()) {
                return cmd("home", new JSONObject());
            }
            if (RECENTS.matcher(lower).matches()) {
                return cmd("recents", new JSONObject());
            }
            Matcher xy = TAP_XY.matcher(phrase);
            if (xy.matches()) {
                JSONObject p = new JSONObject();
                p.put("x", Integer.parseInt(xy.group(1)));
                p.put("y", Integer.parseInt(xy.group(2)));
                return cmd("tap_xy", p);
            }
            Matcher type = TYPE_TEXT.matcher(phrase);
            if (type.matches()) {
                JSONObject p = new JSONObject();
                p.put("text", stripQuotes(type.group(1).trim()));
                return cmd("type_text", p);
            }
            Matcher tap = TAP_TEXT.matcher(phrase);
            if (tap.matches()) {
                String label = stripQuotes(tap.group(1).trim());
                if (label.isEmpty()) {
                    return null;
                }
                JSONObject p = new JSONObject();
                p.put("text", label);
                return cmd("tap_text", p);
            }
        } catch (JSONException e) {
            return null;
        }
        return null;
    }

    private static JSONObject cmd(String action, JSONObject params) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("action", action);
        out.put("params", params);
        return out;
    }

    private static String stripQuotes(String text) {
        if (text.length() >= 2) {
            char a = text.charAt(0);
            char b = text.charAt(text.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'')) {
                return text.substring(1, text.length() - 1).trim();
            }
        }
        return text;
    }
}
