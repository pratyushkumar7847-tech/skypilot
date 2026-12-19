package com.freefall.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SkyPilot-style instant commands: a small English + Indian-English/Hinglish
 * grammar resolved locally in well under a millisecond, before any model or
 * network call.
 *
 * Supported: screenshot, read screen, scroll down/up, back, home, recents,
 * open/launch &lt;app&gt;, &lt;app&gt; kholo, &lt;app&gt; open karo,
 * start/stop dictation/mic, tap/click &lt;text&gt;, tap/click &lt;x&gt; &lt;y&gt;,
 * type &lt;text&gt;.
 */
public final class InstantCommands {
    private static final Pattern POLITE = Pattern.compile(
            "^(?:please\\s+|hey\\s+freefall[,\\s]+|freefall[,\\s]+|can you\\s+|could you\\s+)+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PLEASE_SUFFIX = Pattern.compile("\\s+please[.!]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCREENSHOT = Pattern.compile(
            "^(?:screenshot|screen\\s*shot|take\\s+(?:a\\s+)?screenshot|"
                    + "capture\\s+(?:the\\s+)?screen(?:shot)?|"
                    + "screenshot\\s+(?:maro|maaro|lo|le\\s+lo|lelo|kheencho|khincho|kholo?)|"
                    + "screen\\s*shot\\s+(?:maro|lo)|"
                    + "स्क्रीनशॉट(?:\\s+(?:मारो|लो|ले\\s+लो))?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern READ = Pattern.compile(
            "^(?:read(?:\\s+(?:the\\s+)?screen)?|reed\\s+screen|red\\s+screen|screen\\s+padho|"
                    + "रीड\\s+स्क्रीन|whats\\s+on(?:\\s+the\\s+)?screen|"
                    + "what\\s+is\\s+on(?:\\s+the\\s+)?screen|describe(?:\\s+the\\s+)?screen)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SCROLL_DOWN = Pattern.compile(
            "^(?:(?:scroll|scrol|skrol)\\s+down(?:\\s+\\d{1,3})?|scroll|niche|neeche|"
                    + "स्क्रॉल\\s+डाउन|नीचे|swipe\\s+up|page\\s+down)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SCROLL_UP = Pattern.compile(
            "^(?:(?:scroll|scrol|skrol)\\s+up(?:\\s+\\d{1,3})?|upar|oopar|"
                    + "स्क्रॉल\\s+अप|ऊपर|swipe\\s+down|page\\s+up)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern BACK = Pattern.compile(
            "^(?:go\\s+)?(?:back|bek|bak|wapas|vapas|बैक|वापस)(?:\\s+one\\s+page)?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HOME = Pattern.compile(
            "^(?:go\\s+(?:to\\s+)?)?(?:home|hom|ohm|होम)(?:\\s+screen)?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RECENTS = Pattern.compile(
            "^(?:(?:open|show|go\\s+to)\\s+)?(?:recents|recent|recent\\s+apps|"
                    + "app\\s+switcher|रीसेंट|रीसेंट्स)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TAP_XY = Pattern.compile(
            "^(?:tap|tab|top|tep|dab|tip|cap|click|clik|press|pres|daba|dabao|"
                    + "टैप|टैब|क्लिक|दबाओ)\\s+(?:at\\s+)?(\\d{1,5})\\s+(\\d{1,5})$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TAP_TEXT = Pattern.compile(
            "^(?:tap|tab|top|tep|dab|tip|cap|click|clik|press|pres|daba|dabao|"
                    + "टैप|टैब|क्लिक|दबाओ)\\s+(?:on\\s+)?(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TYPE_TEXT = Pattern.compile(
            "^(?:start\\s+typing|type|taip|tipe|write|likho|likh|टाइप|लिखो)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern START_DICTATION = Pattern.compile(
            "^(?:start\\s+typing|type|taip|tipe|write|likho|likh|टाइप|लिखो)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DICTATION_START_ANY = Pattern.compile(
            "^(?:start\\s+typing|type|taip|tipe|write|likho|likh|टाइप|लिखो)(?:\\s+.+)?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern STOP_DICTATION = Pattern.compile(
            "^(?:stop\\s+typing|stop\\s+dictation|stop\\s+mic|mic\\s+band(?:\\s+karo)?|"
                    + "band\\s+karo|band\\s+kar\\s+do|band\\s+kar|"
                    + "typing\\s+band\\s+karo|typing\\s+band|"
                    + "माइक\\s+बंद(?:\\s+करो)?|टाइपिंग\\s+बंद(?:\\s+करो)?|बंद\\s+करो)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern OPEN_APP_PREFIX = Pattern.compile(
            "^(?:open|launch)\\s+(?:(?:the\\s+)?app\\s+)?(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern OPEN_APP_SUFFIX = Pattern.compile(
            "^(.+?)\\s+(?:kholo|khol\\s+do|khol|open\\s+karo|open\\s+kar\\s+do|"
                    + "खोलो|खोल\\s+दो)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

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
        String phrase = prepare(raw);
        if (phrase.isEmpty()) {
            return null;
        }

        String lower = phrase.toLowerCase(Locale.ROOT);
        try {
            if (SCREENSHOT.matcher(lower).matches()) {
                return cmd("screenshot", new JSONObject());
            }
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
            if (STOP_DICTATION.matcher(lower).matches()) {
                return cmd("stop_dictation", new JSONObject());
            }
            if (START_DICTATION.matcher(lower).matches()) {
                return cmd("start_dictation", new JSONObject());
            }
            Matcher openPrefix = OPEN_APP_PREFIX.matcher(phrase);
            if (openPrefix.matches()) {
                String app = stripQuotes(openPrefix.group(1).trim());
                if (!app.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("app", app);
                    return cmd("open_app", p);
                }
            }
            Matcher openSuffix = OPEN_APP_SUFFIX.matcher(phrase);
            if (openSuffix.matches()) {
                String app = stripQuotes(openSuffix.group(1).trim());
                if (!app.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("app", app);
                    return cmd("open_app", p);
                }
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
                String text = stripQuotes(type.group(1).trim());
                if (text.isEmpty()) {
                    return null;
                }
                JSONObject p = new JSONObject();
                p.put("text", text);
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

    public static boolean isDictationStart(String raw) {
        String phrase = prepare(raw);
        if (phrase.isEmpty()) {
            return false;
        }
        return DICTATION_START_ANY.matcher(phrase).matches();
    }

    public static boolean isDictationStop(String raw) {
        String phrase = prepare(raw);
        if (phrase.isEmpty()) {
            return false;
        }
        return STOP_DICTATION.matcher(phrase).matches();
    }

    private static String prepare(String raw) {
        if (raw == null) {
            return "";
        }
        String phrase = raw.trim();
        if (phrase.isEmpty()) {
            return "";
        }
        // "tap Send" / "type hello there" keep their original casing.
        Matcher polite = POLITE.matcher(phrase);
        if (polite.find()) {
            phrase = phrase.substring(polite.end()).trim();
        }
        phrase = PLEASE_SUFFIX.matcher(phrase).replaceFirst("").trim();
        return normalize(phrase);
    }

    /**
     * Normalizes case-preserving whitespace and punctuation so phonetic or
     * punctuated transcripts ("Tap, Settings!", "tab pay") match the grammar.
     */
    private static String normalize(String text) {
        String out = text.replace('\u2019', '\'').replace('\u2018', '\'');
        out = out.replaceAll("['\u2019]", "");
        out = out.replaceAll("[\\p{P}\\p{S}]+", " ");
        return out.replaceAll("\\s+", " ").trim();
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
