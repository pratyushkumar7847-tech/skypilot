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
                    + "band\\s+karo|band\\s+kar\\s+do|band\\s+kar|band\\s+ho\\s+ja|band\\s+kar\\s+de|ruk\\s+ja|"
                    + "typing\\s+band\\s+karo|typing\\s+band|"
                    + "माइक\\s+बंद(?:\\s+करो)?|टाइपिंग\\s+बंद(?:\\s+करो)?|बंद\\s+करो|बंद\\s+हो\\s+जा|बंद\\s+कर\\s+दे|रुक\\s+जा)$",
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
    // v1.3.0: Quick Write and Zero-Touch Live Voice Coach Mode toggles.
    private static final String QUICK_WRITE_WORDS =
            "(?:quick\\s*write|quickwrite|quick\\s+likho)(?:\\s+mode)?";
    private static final Pattern QUICK_WRITE_ON = Pattern.compile(
            "^(?:(?:turn\\s+on|enable|start)\\s+(?:the\\s+)?" + QUICK_WRITE_WORDS + "(?:\\s+karo)?|"
                    + QUICK_WRITE_WORDS + "\\s+(?:on|enable|chalu(?:\\s+karo)?|start(?:\\s+karo)?))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern QUICK_WRITE_OFF = Pattern.compile(
            "^(?:(?:turn\\s+off|disable|stop)\\s+(?:the\\s+)?" + QUICK_WRITE_WORDS + "(?:\\s+karo)?|"
                    + QUICK_WRITE_WORDS + "\\s+(?:off|disable|band(?:\\s+karo)?|stop(?:\\s+karo)?))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final String COACH_WORDS =
            "(?:(?:live\\s+|voice\\s+)?coach(?:\\s+mode)?)";
    private static final Pattern COACH_MODE_ON = Pattern.compile(
            "^(?:(?:turn\\s+on|enable|start)\\s+(?:the\\s+)?" + COACH_WORDS + "(?:\\s+karo)?|"
                    + COACH_WORDS + "\\s+(?:on|enable|chalu(?:\\s+karo)?|start(?:\\s+karo)?))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern COACH_MODE_OFF = Pattern.compile(
            "^(?:(?:turn\\s+off|disable|stop)\\s+(?:the\\s+)?" + COACH_WORDS + "(?:\\s+karo)?|"
                    + COACH_WORDS + "\\s+(?:off|disable|band(?:\\s+karo)?|stop(?:\\s+karo)?))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    // v1.4.0: Cross-App Visual Memory & Universal Code Injection voice commands.
    private static final Pattern PIN_VISUAL_MEMORY = Pattern.compile(
            "^(?:is\\s+(?:ui|screen|design)\\s+ko\\s+yaad\\s+rakh(?:\\s+lo|\\s+le|\\s+lena)?|"
                    + "(?:remember|pin|save)\\s+(?:this\\s+)?(?:ui|screen|design))(?:\\s+(.+))?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CLEAR_VISUAL_MEMORY = Pattern.compile(
            "^(?:(?:clear|forget|reset)\\s+(?:visual\\s+memory|pinned\\s+(?:ui|screen))|"
                    + "(?:ui\\s+memory\\s+clear|is\\s+ui\\s+ko\\s+bhool\\s+jao)(?:\\s+karo)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern INJECT_PINNED_CODE = Pattern.compile(
            "^(?:(?:jo\\s+(?:ui|screen|design)\\s+dekha\\s+tha|pinned\\s+(?:ui|screen)|saved\\s+(?:ui|screen))\\s+"
                    + "(?:uska\\s+|ka\\s+)?code\\s+(?:daal|dal|paste|likh|inject)(?:\\s+do|\\s+karo)?|"
                    + "(?:inject|paste)\\s+(?:pinned\\s+)?ui\\s+code)(?:\\s+(.+))?$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern INJECT_PROMPT_CODE = Pattern.compile(
            "^(?:(.+?)\\s+ka\\s+code\\s+(?:daal|dal|paste|likh|inject)(?:\\s+do|\\s+karo)?|"
                    + "(?:inject|paste)\\s+code\\s+(?:for\\s+)?(.+))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    // v1.5.0: Zero-LLM Action Flow Replay voice commands.
    private static final Pattern SAVE_FLOW = Pattern.compile(
            "^(?:save\\s+flow\\s+(.+)|(.+?)\\s+flow\\s+save(?:\\s+karo|\\s+kar\\s+do)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern RUN_FLOW = Pattern.compile(
            "^(?:(?:run|replay|play)\\s+flow\\s+(.+)|(.+?)\\s+flow\\s+(?:chalao|chala\\s+do|run\\s+karo|replay\\s+karo))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DELETE_FLOW = Pattern.compile(
            "^(?:(?:delete|remove)\\s+flow\\s+(.+)|(.+?)\\s+flow\\s+(?:delete|hatao)(?:\\s+karo|\\s+kar\\s+do)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LIST_FLOWS = Pattern.compile(
            "^(?:list\\s+flows|saved\\s+flows(?:\\s+dikhao|\\s+batao)?|mere\\s+flows)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    // v1.6.0: Per-App Correction Memory, Read-Only Notification Brain & Scheduled Routines.
    private static final Pattern REMEMBER_RULE = Pattern.compile(
            "^(?:remember\\s+rule\\s+(.+)|is\\s+app\\s+(?:me|mein)\\s+yaad\\s+rakh(?:\\s+lo|\\s+lena)?\\s+(.+))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LIST_RULES = Pattern.compile(
            "^(?:list\\s+(?:app\\s+)?rules|app\\s+rules(?:\\s+dikhao|\\s+batao)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CLEAR_RULES = Pattern.compile(
            "^(?:clear\\s+(?:app\\s+)?rules|app\\s+rules\\s+clear(?:\\s+karo)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern READ_NOTIFICATIONS = Pattern.compile(
            "^(?:read\\s+notifications|notifications\\s+(?:padho|sunao|batao)|kya\\s+notification\\s+aaya(?:\\s+hai)?|new\\s+messages\\s+batao)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CLEAR_NOTIFICATIONS_MEM = Pattern.compile(
            "^(?:clear\\s+notifications\\s+memory|notification\\s+memory\\s+clear(?:\\s+karo)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SCHEDULE_ROUTINE = Pattern.compile(
            "^(?:(?:schedule|set)\\s+routine\\s+(\\d{1,2})(?::(\\d{2}))?\\s+(.+)|"
                    + "roz\\s+(\\d{1,2})(?::(\\d{2}))?\\s+baje\\s+(.+)|"
                    + "routine\\s+set\\s+karo\\s+(\\d{1,2})(?::(\\d{2}))?\\s+(.+))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LIST_ROUTINES = Pattern.compile(
            "^(?:list\\s+routines|mere\\s+routines(?:\\s+dikhao|\\s+batao)?|saved\\s+routines)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CLEAR_ROUTINES = Pattern.compile(
            "^(?:clear\\s+routines|routines\\s+(?:band|clear)(?:\\s+karo)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    // v1.7.0: 3-Slot Visual Memory & Allowlisted Termux Dev Voice Runner.
    private static final Pattern PIN_VISUAL_SLOT = Pattern.compile(
            "^(?:is\\s+(?:ui|screen)\\s+ko\\s+(slot\\s*[123]|[a-z0-9_-]+)\\s+(?:me|mein)\\s+yaad\\s+rakh(?:\\s+lo|\\s+lena)?|"
                    + "(?:pin|remember|save)\\s+(?:this\\s+)?(?:ui|screen)\\s+(?:to|in)\\s+(slot\\s*[123]|[a-z0-9_-]+))$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LIST_VISUAL_SLOTS = Pattern.compile(
            "^(?:list\\s+ui\\s+slots|pinned\\s+ui(?:\\s+slots)?(?:\\s+dikhao|\\s+batao)?|ui\\s+slots\\s+dikhao)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern INJECT_SLOT_CODE = Pattern.compile(
            "^(?:(slot\\s*[123])\\s+(?:ka|ki)\\s+code\\s+(?:daal|dal|paste|likh|inject)(?:\\s+do|\\s+karo)?|"
                    + "(?:inject|paste)\\s+(slot\\s*[123])\\s+code(?:\\s+(.+))?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEV_GIT_STATUS = Pattern.compile(
            "^(?:dev\\s+git\\s+status|git\\s+status(?:\\s+check(?:\\s+karo)?|\\s+dikhao)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEV_RUN_TESTS = Pattern.compile(
            "^(?:dev\\s+run\\s+tests|(?:python\\s+)?tests\\s+(?:chalao|run\\s+karo)|run\\s+unit\\s+tests)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEV_GIT_LOG = Pattern.compile(
            "^(?:dev\\s+git\\s+log|recent\\s+commits(?:\\s+dikhao|\\s+batao)?)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DEV_GIT_DIFF = Pattern.compile(
            "^(?:dev\\s+git\\s+diff|git\\s+diff(?:\\s+dikhao|\\s+batao)?)$",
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
            if (QUICK_WRITE_ON.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("enabled", true);
                return cmd("set_quick_write", p);
            }
            if (QUICK_WRITE_OFF.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("enabled", false);
                return cmd("set_quick_write", p);
            }
            if (COACH_MODE_ON.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("enabled", true);
                return cmd("set_coach_mode", p);
            }
            if (COACH_MODE_OFF.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("enabled", false);
                return cmd("set_coach_mode", p);
            }
            if (LIST_VISUAL_SLOTS.matcher(lower).matches()) {
                return cmd("list_visual_slots", new JSONObject());
            }
            Matcher pinSlot = PIN_VISUAL_SLOT.matcher(rawPhrase);
            if (pinSlot.matches()) {
                String slot = pinSlot.group(1) != null ? pinSlot.group(1) : pinSlot.group(2);
                JSONObject p = new JSONObject();
                p.put("slot", slot == null ? VisualMemoryStore.DEFAULT_SLOT : slot.trim());
                return cmd("pin_visual_slot", p);
            }
            Matcher injSlot = INJECT_SLOT_CODE.matcher(rawPhrase);
            if (injSlot.matches()) {
                String slot = injSlot.group(1) != null ? injSlot.group(1) : injSlot.group(2);
                String extra = injSlot.group(3) == null ? "" : injSlot.group(3).trim();
                JSONObject p = new JSONObject();
                p.put("slot", slot == null ? VisualMemoryStore.DEFAULT_SLOT : slot.trim());
                p.put("prompt", extra);
                return cmd("inject_slot_code", p);
            }
            if (DEV_GIT_STATUS.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("command", "git_status");
                return cmd("dev_command", p);
            }
            if (DEV_RUN_TESTS.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("command", "run_tests");
                return cmd("dev_command", p);
            }
            if (DEV_GIT_LOG.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("command", "git_log");
                return cmd("dev_command", p);
            }
            if (DEV_GIT_DIFF.matcher(lower).matches()) {
                JSONObject p = new JSONObject();
                p.put("command", "git_diff_stat");
                return cmd("dev_command", p);
            }
            Matcher pinVm = PIN_VISUAL_MEMORY.matcher(rawPhrase);
            if (pinVm.matches()) {
                JSONObject p = new JSONObject();
                String note = pinVm.group(1) == null ? "" : pinVm.group(1).trim();
                p.put("note", note);
                return cmd("pin_visual_memory", p);
            }
            if (CLEAR_VISUAL_MEMORY.matcher(lower).matches()) {
                return cmd("clear_visual_memory", new JSONObject());
            }
            if (LIST_FLOWS.matcher(lower).matches()) {
                return cmd("list_flows", new JSONObject());
            }
            Matcher remRule = REMEMBER_RULE.matcher(rawPhrase);
            if (remRule.matches()) {
                String rule = remRule.group(1) != null ? remRule.group(1) : remRule.group(2);
                rule = rule == null ? "" : rule.trim();
                if (!rule.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("rule", rule);
                    return cmd("remember_rule", p);
                }
            }
            if (LIST_RULES.matcher(lower).matches()) {
                return cmd("list_rules", new JSONObject());
            }
            if (CLEAR_RULES.matcher(lower).matches()) {
                return cmd("clear_rules", new JSONObject());
            }
            if (READ_NOTIFICATIONS.matcher(lower).matches()) {
                return cmd("read_notifications", new JSONObject());
            }
            if (CLEAR_NOTIFICATIONS_MEM.matcher(lower).matches()) {
                return cmd("clear_notifications_memory", new JSONObject());
            }
            if (LIST_ROUTINES.matcher(lower).matches()) {
                return cmd("list_routines", new JSONObject());
            }
            if (CLEAR_ROUTINES.matcher(lower).matches()) {
                return cmd("clear_routines", new JSONObject());
            }
            Matcher sched = SCHEDULE_ROUTINE.matcher(rawPhrase);
            if (sched.matches()) {
                String hStr = sched.group(1) != null ? sched.group(1)
                        : (sched.group(4) != null ? sched.group(4) : sched.group(7));
                String mStr = sched.group(2) != null ? sched.group(2)
                        : (sched.group(5) != null ? sched.group(5) : sched.group(8));
                String task = sched.group(3) != null ? sched.group(3)
                        : (sched.group(6) != null ? sched.group(6) : sched.group(9));
                try {
                    int hour = Integer.parseInt(hStr.trim());
                    int minute = (mStr == null || mStr.trim().isEmpty()) ? 0 : Integer.parseInt(mStr.trim());
                    String cleanTask = task == null ? "" : task.trim();
                    if (hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59 && !cleanTask.isEmpty()) {
                        JSONObject p = new JSONObject();
                        p.put("hour", hour);
                        p.put("minute", minute);
                        p.put("task", cleanTask);
                        return cmd("schedule_routine", p);
                    }
                } catch (Exception ignored) {
                }
            }
            Matcher saveFl = SAVE_FLOW.matcher(rawPhrase);
            if (saveFl.matches()) {
                String name = saveFl.group(1) != null ? saveFl.group(1) : saveFl.group(2);
                name = name == null ? "" : name.trim();
                if (!name.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("name", name);
                    return cmd("save_flow", p);
                }
            }
            Matcher runFl = RUN_FLOW.matcher(rawPhrase);
            if (runFl.matches()) {
                String name = runFl.group(1) != null ? runFl.group(1) : runFl.group(2);
                name = name == null ? "" : name.trim();
                if (!name.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("name", name);
                    return cmd("run_flow", p);
                }
            }
            Matcher delFl = DELETE_FLOW.matcher(rawPhrase);
            if (delFl.matches()) {
                String name = delFl.group(1) != null ? delFl.group(1) : delFl.group(2);
                name = name == null ? "" : name.trim();
                if (!name.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("name", name);
                    return cmd("delete_flow", p);
                }
            }
            Matcher injectPinned = INJECT_PINNED_CODE.matcher(rawPhrase);
            if (injectPinned.matches()) {
                JSONObject p = new JSONObject();
                String extra = injectPinned.group(1) == null ? "" : injectPinned.group(1).trim();
                p.put("prompt", extra);
                p.put("use_pinned_ui", true);
                return cmd("inject_code", p);
            }
            Matcher injectPrompt = INJECT_PROMPT_CODE.matcher(rawPhrase);
            if (injectPrompt.matches()) {
                String req = injectPrompt.group(1) != null ? injectPrompt.group(1) : injectPrompt.group(2);
                req = req == null ? "" : req.trim();
                if (!req.isEmpty()) {
                    JSONObject p = new JSONObject();
                    p.put("prompt", req);
                    p.put("use_pinned_ui", false);
                    return cmd("inject_code", p);
                }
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
