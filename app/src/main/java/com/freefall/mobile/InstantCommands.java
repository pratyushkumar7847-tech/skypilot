package com.freefall.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stardive-style instant commands: a small English + Indian-English/Hinglish
 * grammar resolved locally in well under a millisecond, before any model or
 * network call.
 *
 * Supported: screenshot, read screen, scroll down/up, scroll until found,
 * back, home, recents, notifications, open/launch &lt;app&gt;, show/hide
 * numbers, tap/click &lt;number&gt; or &lt;number&gt; dabao, volume up/down,
 * mute, flashlight on/off, start/stop dictation/mic, tap/click &lt;text&gt;,
 * tap/click &lt;x&gt; &lt;y&gt;, type &lt;text&gt;, custom voice macros
 * (save/run/delete macro), Study-Mode notes, deep links, hand_to_user.
 */
public final class InstantCommands {
    private static final Pattern POLITE = Pattern.compile(
            "^(?:please\\s+|hey\\s+(?:stardive|skypilot|freefall)[,\\s]+|(?:stardive|skypilot|freefall)[,\\s]+|can you\\s+|could you\\s+)+",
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
    private static final Pattern SCROLL_UNTIL_FOUND = Pattern.compile(
            "^(?:(?:scroll|scrol|skrol)(?:\\s+(?:down|up))?\\s+(?:until|till|to)\\s+"
                    + "(?:you\\s+)?(?:find|see|reach)\\s+(.+?)|"
                    + "(?:find|dhoondo|dhundo)\\s+(.+?)\\s+(?:by\\s+)?scroll(?:ing)?|"
                    + "(?:scroll|scrol|skrol)\\s+(?:karke\\s+)?(.+?)\\s+(?:dhoondo|dhundo|find\\s+karo)|"
                    + "(.+?)\\s+tak\\s+(?:scroll|scrol|skrol)(?:\\s+(?:karo|kar\\s+do))?)$",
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
    private static final Pattern NOTIFICATIONS = Pattern.compile(
            "^(?:(?:show|open|pull\\s+down|view)\\s+(?:the\\s+)?notifications?|"
                    + "notifications?|notification\\s+(?:panel|shade|bar|kholo|dikhao)|"
                    + "notifications?\\s+(?:kholo|dikhao|open\\s+karo|show\\s+karo)|"
                    + "नोटिफिकेशन(?:्स)?(?:\\s+(?:खोलो|दिखाओ))?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SHOW_NUMBERS = Pattern.compile(
            "^(?:(?:show|display)\\s+(?:me\\s+)?(?:the\\s+)?numbers?|"
                    + "numbers?\\s+(?:dikhao|dikha\\s+do|dikha|show\\s+karo|show)|"
                    + "dikhao\\s+numbers?|नंबर(?:्स)?\\s+दिखाओ)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HIDE_NUMBERS = Pattern.compile(
            "^(?:(?:hide|clear|remove|dismiss)\\s+(?:the\\s+)?numbers?|"
                    + "numbers?\\s+(?:hide\\s+karo|hatao|hata\\s+do|band\\s+karo|chhupao|chhupa\\s+do)|"
                    + "नंबर(?:्स)?\\s+(?:छुपाओ|हटाओ|बंद\\s+करो))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TAP_NUMBER_PREFIX = Pattern.compile(
            "^(?:tap|tab|top|tep|dab|tip|cap|click|clik|press|pres|daba|dabao|"
                    + "टैप|टैब|क्लिक|दबाओ)\\s+(?:number\\s+|no\\s+|#)?(\\d{1,3})$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern TAP_NUMBER_SUFFIX = Pattern.compile(
            "^(?:number\\s+|no\\s+|#)?(\\d{1,3})\\s+(?:dabao|daba|click|tap|press)(?:\\s+karo)?$",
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
    private static final Pattern VOLUME_UP = Pattern.compile(
            "^(?:volume\\s+(?:up|badhao|badha\\s+do|barhao|up\\s+karo|increase|tez\\s+karo)|"
                    + "vol\\s+up|(?:sound|aawaz|awaz)\\s+(?:badhao|badha\\s+do|tez\\s+karo|up)|"
                    + "louder|वॉल्यूम\\s+(?:अप|बढ़ाओ)|आवाज़\\s+बढ़ाओ)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern VOLUME_DOWN = Pattern.compile(
            "^(?:volume\\s+(?:down|kam(?:\\s+karo)?|kam\\s+kar\\s+do|ghatao|down\\s+karo|dheere)|"
                    + "vol\\s+down|(?:sound|aawaz|awaz)\\s+(?:kam(?:\\s+karo)?|kam\\s+kar\\s+do|ghatao|down)|"
                    + "quieter|वॉल्यूम\\s+(?:डाउन|कम\\s+करो)|आवाज़\\s+कम\\s+करो)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern MUTE = Pattern.compile(
            "^(?:mute|mute\\s+karo|mute\\s+kar\\s+do|silent|silence|sound\\s+off|"
                    + "(?:aawaz|awaz)\\s+band\\s+karo|volume\\s+mute|म्यूट(?:\\s+करो)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern FLASHLIGHT_ON = Pattern.compile(
            "^(?:(?:flashlight|flash\\s*light|torch|light)\\s+"
                    + "(?:on|kholo|khol\\s+do|chalu\\s+karo|chalao|jalao)|"
                    + "(?:flashlight|torch)\\s+on\\s+karo|on\\s+(?:the\\s+)?(?:flashlight|torch)|"
                    + "टॉर्च\\s+(?:ऑन|जलाओ|चालू\\s+करो)|फ्लैशलाइट\\s+(?:ऑन|जलाओ))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern FLASHLIGHT_OFF = Pattern.compile(
            "^(?:(?:flashlight|flash\\s*light|torch|light)\\s+"
                    + "(?:off|band\\s+karo|band|bujhao|bujha\\s+do)|"
                    + "(?:flashlight|torch)\\s+off\\s+karo|off\\s+(?:the\\s+)?(?:flashlight|torch)|"
                    + "टॉर्च\\s+(?:ऑफ़|ऑफ|बंद\\s+करो|बुझाओ)|फ्लैशलाइट\\s+(?:ऑफ़|ऑफ|बंद\\s+करो))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DELETE_MACRO = Pattern.compile(
            "^(?:delete|remove|forget)\\s+macro\\s+(.+)$|^macro\\s+(.+?)\\s+"
                    + "(?:hatao|hata\\s+do|delete|remove|mita\\s+do)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern STUDY_MODE_ON = Pattern.compile(
            "^(?:study\\s+mode|padhai\\s+mode|study)\\s+(?:on|chalu|chalu\\s+karo|start|shuru)(?:\\s+karo)?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern STUDY_MODE_OFF = Pattern.compile(
            "^(?:study\\s+mode|padhai\\s+mode|study)\\s+(?:off|band|band\\s+karo|stop)(?:\\s+karo)?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern STUDY_NOTE = Pattern.compile(
            "^(?:study\\s+note|note|likho\\s+note|yaad\\s+rakho|remember|"
                    + "note\\s+(?:karo|likho|save\\s+karo))\\s*[:\\-]?\\s*(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEEP_LINK = Pattern.compile(
            "^(?:(?:open|kholo|khol\\s+do|launch|go\\s+to)\\s+)?"
                    + "(?:deep\\s*link|deeplink|link|url)\\s*[:\\-]?\\s*(\\S+)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HAND_TO_USER = Pattern.compile(
            "^(?:hand\\s*(?:it\\s*)?(?:over|off)?\\s*to\\s*(?:the\\s*)?user|"
                    + "mujhe\\s+de\\s+do|main\\s+(?:khud|kar\\s+lunga|karunga)|"
                    + "user\\s+ko\\s+do|pause\\s+karo)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    // v1.2.0: human gesture engine modes + Gemini Live voice mode voice toggles.
    private static final Pattern GESTURE_STRAIGHT = Pattern.compile(
            "^(?:(?:set|use|switch(?:\\s+to)?|change(?:\\s+to)?|enable|turn\\s+on)\\s+)?"
                    + "(?:(?:gesture|swipe)\\s+mode\\s+)?(?:gesture\\s+)?"
                    + "(?:straight|seedha|direct|line)"
                    + "(?:\\s+(?:gesture\\s+)?(?:mode|gesture|swipe))*"
                    + "(?:\\s+(?:karo|kar\\s+do|on|chalu\\s+karo))?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern GESTURE_HUMAN_CURVE = Pattern.compile(
            "^(?:(?:set|use|switch(?:\\s+to)?|change(?:\\s+to)?|enable|turn\\s+on)\\s+)?"
                    + "(?:(?:gesture|swipe)\\s+mode\\s+)?(?:gesture\\s+)?"
                    + "(?:human\\s*curve|human\\s+gesture|human|curve|natural|windmouse)"
                    + "(?:\\s+(?:gesture\\s+)?(?:mode|gesture|swipe))*"
                    + "(?:\\s+(?:karo|kar\\s+do|on|chalu\\s+karo))?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern GESTURE_ORBIT_ARC = Pattern.compile(
            "^(?:(?:set|use|switch(?:\\s+to)?|change(?:\\s+to)?|enable|turn\\s+on)\\s+)?"
                    + "(?:(?:gesture|swipe)\\s+mode\\s+)?(?:gesture\\s+)?"
                    + "(?:orbit\\s*arc|orbit|arc|curved|joystick)"
                    + "(?:\\s+(?:gesture\\s+)?(?:mode|gesture|swipe))*"
                    + "(?:\\s+(?:karo|kar\\s+do|on|chalu\\s+karo))?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final String LIVE_WORDS =
            "(?:live|realtime|real\\s+time|gemini\\s+live)(?:\\s+(?:voice|audio))?(?:\\s+mode)?";
    private static final Pattern LIVE_VOICE_ON = Pattern.compile(
            "^(?:(?:turn\\s+on|start|enable)\\s+(?:the\\s+)?" + LIVE_WORDS + "(?:\\s+karo)?|"
                    + LIVE_WORDS + "\\s+(?:on|enable|chalu(?:\\s+karo)?|start(?:\\s+karo)?))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LIVE_VOICE_OFF = Pattern.compile(
            "^(?:(?:turn\\s+off|stop|disable)\\s+(?:the\\s+)?" + LIVE_WORDS + "(?:\\s+karo)?|"
                    + LIVE_WORDS + "\\s+(?:off|disable|band(?:\\s+karo)?|stop(?:\\s+karo)?))$",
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
        String rawPhrase = raw.trim().replaceAll("(?i)^please\\s+", "").trim();

        String lower = phrase.toLowerCase(Locale.ROOT);
        try {
            // Custom Voice Macros (v1.0.0).
            VoiceMacros.Definition macroDef = VoiceMacros.parseDefinition(raw);
            if (macroDef != null) {
                JSONObject p = new JSONObject();
                p.put("name", macroDef.name);
                p.put("goal", macroDef.goal);
                return cmd("define_macro", p);
            }
            Matcher deleteMacro = DELETE_MACRO.matcher(phrase);
            if (deleteMacro.matches()) {
                String name = deleteMacro.group(1) != null
                        ? deleteMacro.group(1).trim() : deleteMacro.group(2).trim();
                if (!name.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("name", VoiceMacros.normalizeName(stripQuotes(name)));
                    return cmd("delete_macro", p);
                }
            }
            String macroRun = VoiceMacros.parseInvocation(raw);
            if (!macroRun.isEmpty()) {
                JSONObject p = new JSONObject();
                p.put("name", macroRun);
                return cmd("run_macro", p);
            }
            // Study-Mode Voice Notes.
            if (STUDY_MODE_ON.matcher(lower).matches()) {
                return cmd("study_mode_on", new JSONObject());
            }
            if (STUDY_MODE_OFF.matcher(lower).matches()) {
                return cmd("study_mode_off", new JSONObject());
            }
            Matcher studyNote = STUDY_NOTE.matcher(phrase);
            if (studyNote.matches()) {
                String note = stripQuotes(studyNote.group(1).trim());
                if (!note.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("text", note);
                    return cmd("study_note", p);
                }
            }
            // v1.2.0 human gesture modes + live voice mode toggles.
            if (GESTURE_STRAIGHT.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("mode", HumanGestureEngine.MODE_STRAIGHT);
                return cmd("set_gesture_mode", p);
            }
            if (GESTURE_HUMAN_CURVE.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("mode", HumanGestureEngine.MODE_HUMAN_CURVE);
                return cmd("set_gesture_mode", p);
            }
            if (GESTURE_ORBIT_ARC.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("mode", HumanGestureEngine.MODE_ORBIT_ARC);
                return cmd("set_gesture_mode", p);
            }
            if (LIVE_VOICE_ON.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("enabled", true);
                return cmd("set_live_mode", p);
            }
            if (LIVE_VOICE_OFF.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("enabled", false);
                return cmd("set_live_mode", p);
            }
            // Deep links / URLs (before open_app so URLs are not treated as apps).
            Matcher deepLink = DEEP_LINK.matcher(rawPhrase);
            if (deepLink.matches()) {
                String uri = stripQuotes(deepLink.group(1).trim());
                if (isDeepLinkUri(uri)) {
                    JSONObject p = new JSONObject();
                    p.put("uri", uri);
                    return cmd("open_deep_link", p);
                }
            }
            String candidateUri = stripQuotes(rawPhrase.replaceFirst(
                    "(?i)^(?:open|kholo|khol\\s+do|launch|go\\s+to)\\s+", "").trim());
            if (isDeepLinkUri(candidateUri)
                    && !rawPhrase.toLowerCase(Locale.ROOT).startsWith("send ")
                    && !rawPhrase.toLowerCase(Locale.ROOT).startsWith("share ")) {
                JSONObject p = new JSONObject();
                p.put("uri", candidateUri);
                return cmd("open_deep_link", p);
            }
            if (HAND_TO_USER.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("reason", "user asked to take over");
                return cmd("hand_to_user", p);
            }
            if (SCREENSHOT.matcher(lower).matches()) {
                return cmd("screenshot", new JSONObject());
            }
            if (READ.matcher(lower).matches()) {
                return cmd("read_screen", new JSONObject());
            }
            if (SCROLL_UNTIL_FOUND.matcher(phrase).matches()) {
                Matcher m = SCROLL_UNTIL_FOUND.matcher(phrase);
                if (m.matches()) {
                    String query = null;
                    for (int i = 1; i <= m.groupCount(); i++) {
                        if (m.group(i) != null && !m.group(i).trim().isEmpty()) {
                            query = m.group(i).trim();
                            break;
                        }
                    }
                    if (query != null) {
                        query = stripQuotes(query);
                        if (!query.isEmpty()) {
                            JSONObject p = new JSONObject();
                            p.put("text", query);
                            return cmd("scroll_until_found", p);
                        }
                    }
                }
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
            if (NOTIFICATIONS.matcher(lower).matches()) {
                return cmd("notifications", new JSONObject());
            }
            if (SHOW_NUMBERS.matcher(lower).matches()) {
                return cmd("show_numbers", new JSONObject());
            }
            if (HIDE_NUMBERS.matcher(lower).matches()) {
                return cmd("hide_numbers", new JSONObject());
            }
            if (VOLUME_UP.matcher(lower).matches()) {
                return cmd("volume_up", new JSONObject());
            }
            if (VOLUME_DOWN.matcher(lower).matches()) {
                return cmd("volume_down", new JSONObject());
            }
            if (MUTE.matcher(lower).matches()) {
                return cmd("mute", new JSONObject());
            }
            if (FLASHLIGHT_ON.matcher(lower).matches()) {
                return cmd("flashlight_on", new JSONObject());
            }
            if (FLASHLIGHT_OFF.matcher(lower).matches()) {
                return cmd("flashlight_off", new JSONObject());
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
            Matcher tapNum = TAP_NUMBER_PREFIX.matcher(phrase);
            if (!tapNum.matches()) {
                tapNum = TAP_NUMBER_SUFFIX.matcher(phrase);
            }
            if (tapNum.matches()) {
                int number = Integer.parseInt(tapNum.group(1));
                if (number > 0) {
                    JSONObject p = new JSONObject();
                    p.put("number", number);
                    return cmd("tap_number", p);
                }
            }
            Matcher type = TYPE_TEXT.matcher(phrase);
            if (type.matches()) {
                String text = stripQuotes(type.group(1).trim());
                if (text.isEmpty()) {
                    return null;
                }
                if (text.toLowerCase(Locale.ROOT).contains("search")
                        || text.toLowerCase(Locale.ROOT).contains("dhundo")
                        || text.toLowerCase(Locale.ROOT).contains("dikhao")
                        || text.toLowerCase(Locale.ROOT).contains("kholo")
                        || text.toLowerCase(Locale.ROOT).contains("jaakar")) {
                    text = SearchQueryExtractor.cleanForType(text);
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
        } catch (JSONException | NumberFormatException e) {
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

    private static boolean isDeepLinkUri(String uri) {
        if (uri == null || uri.isEmpty() || uri.contains(" ")) {
            return false;
        }
        String lower = uri.toLowerCase(Locale.ROOT);
        return uri.contains("://") || lower.startsWith("mailto:")
                || lower.startsWith("tel:") || lower.startsWith("sms:")
                || lower.startsWith("geo:") || lower.startsWith("market:")
                || lower.startsWith("whatsapp:") || lower.startsWith("spotify:");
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
