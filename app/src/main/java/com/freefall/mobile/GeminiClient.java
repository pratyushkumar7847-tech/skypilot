package com.freefall.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Direct on-device Gemini brain used when the spoken phrase is not an instant
 * command and the Termux brain_bridge is not polling the phone agent.
 *
 * It supports both phone actions and natural spoken "reply" answers for
 * questions/general chat, optionally attaching a resized JPEG screenshot of the
 * current screen for vision questions. Key 1 is tried first and Key 2 is used
 * automatically on HTTP 429/quota or provider errors. Keys are read through
 * SecureVault and never logged or included in error messages. Decisions are
 * still executed through the local agent so SafetyGate confirmation/dry-run
 * rules remain enforced.
 */
public final class GeminiClient {
    private static final String MODEL = "gemini-3.5-flash-lite";
    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final Set<String> ACTIONS = new HashSet<>(Arrays.asList(
            "reply", "read_screen", "screenshot", "tap_text", "tap_xy", "tap_id", "tap_number",
            "human_tap", "human_swipe", "long_press", "swipe", "scroll_down", "scroll_up",
            "scroll", "scroll_until_found", "back",
            "home", "recents", "notifications", "show_numbers", "hide_numbers",
            "type_text", "press_enter", "submit_search", "wait", "open_app",
            "volume_up", "volume_down", "mute", "flashlight_on", "flashlight_off",
            "update_plan", "zoom_region", "open_deep_link", "hand_to_user", "done",
            "open_adfree_browser", "extract_web_elements", "click_web_id", "type_web_id", "batch_actions"));

    private static final String[] SCREEN_IMAGE_HINTS = {
            "ye kya hai", "yeh kya hai", "ye kya h", "ye kya", "yeh kya", "screen",
            "screenshot", "photo", "image", "dekho", "dekh", "dikhao", "dikha",
            "explain", "samjhao", "samjha", "what is this", "what's this", "whats this",
            "read the screen", "read screen"
    };

    private static final String SYSTEM_PROMPT =
            "You are Stardive, a helpful voice assistant controlling an Android phone through Stardive.\n"
            + "ALWAYS reply with exactly ONE valid JSON object and nothing else, in this exact schema:\n"
            + "{\"action\": \"reply|tap_text|tap_xy|tap_id|tap_number|long_press|swipe|open_app|scroll_down|scroll_up|scroll_until_found|back|home|recents|notifications|show_numbers|hide_numbers|type_text|press_enter|submit_search|wait|read_screen|screenshot|volume_up|volume_down|mute|flashlight_on|flashlight_off|update_plan|zoom_region|open_deep_link|hand_to_user|open_adfree_browser|extract_web_elements|click_web_id|type_web_id|done\", "
            + "\"target\": \"...\", \"number\": 0, \"x\": 0, \"y\": 0, \"ms\": 0, \"done\": false, "
            + "\"actions\": [{\"action\": \"tap_text\", \"target\": \"...\"}, {\"action\": \"wait\", \"ms\": 700}], "
            + "\"reply\": \"short natural Hinglish/Hindi spoken response (1-2 crisp sentences)\"}\n\n"
            + "When to use each action:\n"
            + "- reply: Use this when the user asks a question, wants an explanation, makes general conversation, "
            + "or asks about the screen (for example \"ye kya hai\", \"batao\", \"explain\", \"yeh kya likha hai\", "
            + "\"screen par kya hai\"). Put a helpful, natural, concise Hindi/Hinglish answer in \"reply\" "
            + "(1-2 sentences that sound natural when spoken aloud). If a screenshot or screen elements are attached, "
            + "read them carefully and answer about them directly.\n"
            + "- tap_text: target = exact visible label or content description to tap.\n"
            + "- tap_xy: x and y = integer screen coordinates (use only when the user gives coordinates or no label exists).\n"
            + "- human_tap: x and y = screen coordinates for a natural human-like tap (optional mode: straight, human_curve, orbit_arc).\n"
            + "- human_swipe: x1, y1, x2, y2 = screen coordinates for a curved human-like swipe (optional mode).\n"
            + "- scroll: direction = down or up (natural gesture scroll).\n"
            + "- tap_id: id = Set-of-Mark badge number shown as [1]/[2]/[3] on the annotated screenshot and in the element list; prefer tap_id over tap_xy when a badge is visible.\n"
            + "- open_app: target = installed app name to launch (for example Chrome or Settings).\n"
            + "- open_deep_link: uri = deep link or URL with a scheme such as https://, mailto:, tel:, spotify:.\n"
            + "- open_adfree_browser: url = http(s) URL to open in Stardive's built-in ad-free AI browser.\n"
            + "- extract_web_elements: list compact numbered interactive DOM elements in the ad-free browser; then use click_web_id or type_web_id.\n"
            + "- click_web_id: id = element number from extract_web_elements in the ad-free browser.\n"
            + "- type_web_id: id = element number, text = text to type into that browser element.\n"
            + "- update_plan: steps = array of up to 30 checklist steps (current_step = zero-based progress).\n"
            + "- zoom_region: x1, y1, x2, y2 = integer screen coordinates of a region to crop and zoom 2x for reading tiny text.\n"
            + "- hand_to_user: pause and hand control to the user for password, OTP, banking or other sensitive steps.\n"
            + "- screenshot: take a screenshot using Android's system screenshot action.\n"
            + "- scroll_down, scroll_up, back, home, recents, notifications, read_screen: leave target empty and x/y as 0.\n"
            + "- scroll_until_found: target = text to find; scrolls down up to 4 times until it appears.\n"
            + "- show_numbers: number all visible clickable elements; tap_number: number = badge to tap; hide_numbers: dismiss badges.\n"
            + "- volume_up, volume_down, mute, flashlight_on, flashlight_off: device controls with safe fallbacks. Leave target empty.\n"
            + "- done: set done true when a multi-step goal is complete, with the final answer in reply.\n"
            + "- type_text: target = exact text to type into the focused field.\n"
            + "- long_press: x and y = integer screen coordinates to long-press (optional duration_ms).\n"
            + "- swipe: x1, y1, x2, y2 = integer screen coordinates to swipe from/to (optional duration_ms).\n"
            + "- press_enter / submit_search: press the keyboard Enter/Search key or visible Search/Go button. Leave target empty.\n"
            + "- wait: wait for a loading screen or animation; set ms between 500 and 4000.\n\n"
            + "Rules:\n"
            + "- Choose exactly one action per request. Optionally include \"actions\" with up to 3 sequential micro-actions "
            + "(for example [tap, wait, tap]) only when a transient UI element/button/suggestion needs a short chain; the first "
            + "action must match actions[0] and each entry uses the same action/target/params/x/y fields. Omit actions for normal single steps.\n"
            + "- " + SafetyGate.SCREEN_UNTRUSTED_RULE + "\n"
            + "- Prefer tap_text with the exact visible label over tap_xy; if the screenshot has [1]/[2]/[3] badges, use tap_id.\n"
            + "- For type_text search queries, put ONLY clean search keywords (strip wrappers such as \"YouTube mein jaakar search karo\" and \"dikhao\").\n"
            + "- On password/OTP/banking screens choose hand_to_user instead of entering credentials.\n"
            + "- For read requests, use read_screen.\n"
            + "- Always fill \"reply\" with a short spoken-style Hindi/Hinglish response: for reply answers it is the "
            + "actual answer; for phone actions it is a brief natural acknowledgement.\n"
            + "- If a request involves paying, sending, deleting, uninstalling, transferring, or entering a "
            + "password/OTP, still choose the matching tap_text or type_text; the phone's own safety gate asks the "
            + "user to confirm. Never claim the action already succeeded.\n"
            + "- Answer in the user's language (Hindi/Hinglish/English), keep spoken replies friendly and concise.\n"
            + "- Recent conversation context may be supplied; use it to resolve follow-ups such as "
            + "\"uske niche wala kholo\" or \"pichla wala likho\" without asking again.\n"
            + "- Output valid JSON only: no markdown fences, no explanation.";

    private static final String AGENT_SYSTEM_PROMPT =
            "You are Stardive, a Skydive-style autonomous Android phone agent controlling the phone through Stardive.\n"
            + "You receive the original user goal, a compact history of previous steps, the current visible screen elements, "
            + "and sometimes a resized JPEG screenshot. Plan and execute ONE next action per step until the goal is complete.\n"
            + "ALWAYS reply with exactly ONE valid JSON object and nothing else, in this exact schema:\n"
            + "{\"action\": \"reply|tap_text|tap_xy|tap_id|tap_number|long_press|swipe|open_app|scroll_down|scroll_up|scroll_until_found|back|home|recents|notifications|show_numbers|hide_numbers|type_text|press_enter|submit_search|wait|read_screen|screenshot|volume_up|volume_down|mute|flashlight_on|flashlight_off|update_plan|zoom_region|open_deep_link|hand_to_user|open_adfree_browser|extract_web_elements|click_web_id|type_web_id|done\", "
            + "\"target\": \"...\", \"id\": 0, \"number\": 0, \"x\": 0, \"y\": 0, \"ms\": 0, \"done\": true|false, "
            + "\"plan\": [\"step 1\", \"step 2\"], \"uri\": \"https://...\", \"reason\": \"...\", "
            + "\"actions\": [{\"action\": \"tap_id\", \"id\": 1}, {\"action\": \"wait\", \"ms\": 700}], "
            + "\"thought\": \"1-line reasoning of what is currently on screen and why this next action works\", \"reply\": \"short Hindi/Hinglish status or final answer\"}\n\n"
            + "Action meanings:\n"
            + "- open_app: target = installed app name to launch (e.g. YouTube, Chrome, Settings).\n"
            + "- tap_text: target = exact visible label or content description to tap. Prefer this over tap_xy.\n"
            + "- tap_xy: x and y = integer screen coordinates (only when no label exists or coordinates are given).\n"
            + "- human_tap: x and y = screen coordinates for a natural human-like tap (optional mode: straight, human_curve, orbit_arc).\n"
            + "- human_swipe: x1, y1, x2, y2 = screen coordinates for a curved human-like swipe (optional mode).\n"
            + "- scroll: direction = down or up (natural gesture scroll).\n"
            + "- tap_id: id = Set-of-Mark badge [1]/[2]/[3] drawn on the annotated screenshot and listed in the element line. Prefer tap_id when badges are present.\n"
            + "- update_plan: set/update your self-checklist with steps (max 30 items) and current_step.\n"
            + "- zoom_region: x1, y1, x2, y2 = region to crop and zoom 2x when text is too small to read.\n"
            + "- open_deep_link: uri = deep link or URL with scheme (https://, mailto:, tel:, app scheme).\n"
            + "- open_adfree_browser: url = http(s) URL to open in Stardive's built-in ad-free AI browser.\n"
            + "- extract_web_elements: list compact numbered interactive DOM elements in the ad-free browser; then use click_web_id or type_web_id.\n"
            + "- click_web_id: id = element number from extract_web_elements in the ad-free browser.\n"
            + "- type_web_id: id = element number, text = text to type into that browser element.\n"
            + "- hand_to_user: pause the task and hand the phone to the user for password/OTP/banking/sensitive steps.\n"
            + "- type_text: target = clean text to type into the focused field. For searches put ONLY the search keywords (no wrappers like \"YouTube mein jaakar search karo\" or \"dikhao\").\n"
            + "- long_press: x and y = integer screen coordinates to long-press (optional duration_ms 450..2000).\n"
            + "- swipe: x1, y1, x2, y2 = integer screen coordinates to swipe from/to (optional duration_ms 50..2000).\n"
            + "- press_enter / submit_search: submit a search box or text field using the keyboard Enter/Search key (or a visible Search/Go button). Leave target empty.\n"
            + "- wait: wait for content/loading to settle. Set \"ms\" between 500 and 4000.\n"
            + "- scroll_down, scroll_up, back, home, recents, notifications, read_screen, screenshot: leave target empty and x/y as 0.\n"
            + "- scroll_until_found: target = text to find; scrolls down up to 4 times until it appears.\n"
            + "- show_numbers: number visible clickable elements; tap_number: number = badge to tap; hide_numbers: dismiss badges.\n"
            + "- volume_up, volume_down, mute, flashlight_on, flashlight_off: device controls with safe fallbacks. Leave target empty.\n"
            + "- done: set done true when the user's goal is complete or no more UI actions are needed, with the final answer in reply.\n"
            + "- reply: stop and answer the user directly in reply (for questions or when no phone action is needed).\n\n"
            + "Rules:\n"
            + "- You have up to 30 steps. Take one concrete action per step; do not repeat a failed action blindly. Use the step history and screen to adapt.\n"
            + "- Maintain a short self-checklist with update_plan (up to 30 steps); a compact 1-line screen digest is provided each step.\n"
            + "- If the user says mid-task \"wo nahi\" / \"not that\", the rejected target is blacklisted and back() recovery runs; respect rejectedTargets and choose a different target.\n"
            + "- Optionally include \"actions\" with up to 3 sequential micro-actions (for example [tap, wait, tap]) when a transient UI element, suggestion or animation needs a quick chain; the primary \"action\" must match actions[0]. Never include risky actions without expecting SafetyGate confirmation.\n"
            + "- " + SafetyGate.SCREEN_UNTRUSTED_RULE + "\n"
            + "- If step history says [TAP_HAD_NO_EFFECT] or a tap had no effect, do not repeat it blindly: tap a different element, try tap_id, zoom_region or scroll.\n"
            + "- After opening an app or typing a query, use press_enter or submit_search to search instead of tapping random text.\n"
            + "- YOUTUBE FAST SEARCH: When the user asks to search or play a video/episode/song on YouTube, prefer open_deep_link with uri \"https://www.youtube.com/results?search_query=<url-encoded-query>\" in ONE step instead of typing in the search bar.\n"
            + "- NEVER REPEAT A SEARCH: Once search results are loaded (or if you already ran open_deep_link / type_text / submit_search for that query), NEVER tap Search, NEVER type_text, and NEVER submit_search again!\n"
            + "- SKIP YOUTUBE SHORTS FOR FULL VIDEOS: When the user asks for an episode, full video, movie, or song, NEVER tap a YouTube Short (\"Shorts\", \"#shorts\", vertical clip) or an ad. If only Shorts or ads appear at the top, call scroll_down until a real full-length video (e.g. 10-30 min duration or Episode title) is visible, tap that video card, and ONLY set done true AFTER the video player actually opens.\n"
            + "- If the screen is loading, use wait with a reasonable ms; never call wait twice in a row.\n"
            + "- If the same action failed twice, stop and use done/reply to tell the user.\n"
            + "- Use the current screen elements (and screenshot when attached) to find exact labels and confirm what happened.\n"
            + "- Set done true and put a concise spoken-style Hindi/Hinglish final answer in reply as soon as the goal is achieved.\n"
            + "- For risky actions (paying, sending, posting, deleting, uninstalling, transferring), choose the matching action; tainted Send/Post/Delete runs require confirmation and the phone safety gate pauses and asks the user.\n"
            + "- For password/OTP/banking screens use hand_to_user so Stardive pauses and lets the user complete the sensitive step. Never claim success before it actually happens.\n"
            + "- Always fill reply with short natural Hindi/Hinglish progress or final answer.\n"
            + "- Recent conversation context may be supplied; use it to resolve follow-ups such as "
            + "\"uske niche wala kholo\" or \"pichla wala likho\" without asking again.\n"
            + "- Output valid JSON only: no markdown fences, no explanation.";

    private GeminiClient() {
    }

    public static final class QuotaException extends Exception {
        public QuotaException(String message) {
            super(message);
        }
    }

    public static final class GeminiException extends Exception {
        public GeminiException(String message) {
            super(message);
        }
    }

    public static boolean hasAnyKey(Context context) {
        return SecureVault.hasAnyKey(context);
    }

    /**
     * Sends a tiny test prompt with gemini-3.5-flash-lite through Key 1 and, on
     * 429/quota or provider errors, fails over to Key 2. Returns either
     * "OK (Key 1)" / "OK (Key 2)" or the exact redacted HTTP error reason.
     */
    public static String testKey(Context context) {
        ProviderEngine.Config cfg = ProviderEngine.load(context);
        if (!cfg.isGemini()) {
            try {
                return ProviderEngine.testOpenAi(context, cfg);
            } catch (Exception e) {
                String message = e.getMessage() == null ? "Provider request failed" : e.getMessage();
                return "Provider test failed: " + redact(message, cfg.apiKey);
            }
        }
        List<String> keys = ProviderEngine.geminiKeys(context);
        if (keys.isEmpty()) {
            return "No API key saved or vault is locked";
        }
        StringBuilder errors = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            String label = i == 0 && !cfg.apiKey.isEmpty() && key.equals(cfg.apiKey)
                    ? "Provider key" : "Key " + (i + 1);
            try {
                testWithKey(key, cfg);
                return "OK (" + label + ")";
            } catch (Exception e) {
                if (errors.length() > 0) {
                    errors.append("; ");
                }
                String message = e.getMessage() == null ? "Gemini request failed" : e.getMessage();
                errors.append(label).append(": ").append(redact(message, key));
            }
        }
        return errors.toString();
    }

    private static void testWithKey(String key, ProviderEngine.Config cfg) throws Exception {
        JSONObject userPart = new JSONObject();
        userPart.put("text", "Reply with exactly: OK");
        JSONObject userContent = new JSONObject();
        userContent.put("role", "user");
        userContent.put("parts", new JSONArray().put(userPart));
        JSONObject generationConfig = new JSONObject();
        generationConfig.put("temperature", 0);
        generationConfig.put("maxOutputTokens", 16);
        JSONObject payload = new JSONObject();
        payload.put("contents", new JSONArray().put(userContent));
        payload.put("generationConfig", generationConfig);
        String responseText = requestWithKey(key, cfg, payload);
        String reply = extractText(responseText, key);
        if (reply.trim().isEmpty()) {
            throw new GeminiException("Gemini returned an empty response");
        }
    }

    /**
     * Returns a normalized decision:
     * {"action": "...", "params": {...}, "reply": "...", "target": "...", ...}
     * from Key 1, failing over to Key 2 on 429/quota or provider errors.
     * If the model answers with plain text that is not valid JSON, that raw
     * cleaned text is treated as a spoken "reply" instead of failing.
     */
    public static JSONObject decide(Context context, String transcript) throws Exception {
        ProviderEngine.Config cfg = ProviderEngine.load(context);
        List<String> keys = cfg.isGemini() ? ProviderEngine.geminiKeys(context)
                : java.util.Collections.singletonList(cfg.apiKey);
        if (keys.isEmpty() || (keys.size() == 1 && keys.get(0).isEmpty() && cfg.isLocal())) {
            if (cfg.isGemini()) {
                throw new GeminiException("no API key saved or encrypted vault is locked");
            }
        }
        String screenContext = screenContext(context);
        String memory = ChatStore.recentContext(context, 10);
        String screenshotBase64 = "";
        if (shouldAttachScreenshot(transcript)) {
            try {
                screenshotBase64 = ScreenAgentService.takeScreenshot();
            } catch (Exception ignored) {
                screenshotBase64 = "";
            }
            if (screenshotBase64 == null) {
                screenshotBase64 = "";
            }
        }
        if (!cfg.isGemini()) {
            try {
                String userText = buildDecideUserText(transcript, screenContext,
                        screenshotBase64, memory);
                String raw = ProviderEngine.completeOpenAi(cfg, cfg.apiKey, SYSTEM_PROMPT,
                        userText, screenshotBase64);
                JSONObject decision = parseDecisionText(raw, cfg.apiKey);
                annotateRisk(decision);
                applyGuiGrounding(context, decision, cfg.isGuiGrounding());
                return decision;
            } catch (ProviderEngine.ProviderException pe) {
                if (pe.quota) {
                    throw new QuotaException(pe.getMessage());
                }
                throw new GeminiException(pe.getMessage());
            }
        }
        Exception last = null;
        for (String key : keys) {
            if (key.isEmpty()) {
                continue;
            }
            try {
                JSONObject decision = decideWithKey(key, cfg, transcript, screenContext,
                        screenshotBase64, memory);
                annotateRisk(decision);
                applyGuiGrounding(context, decision, cfg.isGuiGrounding());
                return decision;
            } catch (Exception e) {
                last = e;
            }
        }
        if (last instanceof QuotaException) {
            throw new QuotaException("Gemini quota/rate limit on saved keys");
        }
        if (last instanceof GeminiException) {
            throw new GeminiException(last.getMessage());
        }
        throw new GeminiException(last == null ? "Gemini request failed" : last.getMessage());
    }

    private static void annotateRisk(JSONObject decision) throws Exception {
        if (decision == null) {
            return;
        }
        String action = decision.optString("action", "");
        JSONObject params = decision.optJSONObject("params");
        String text = params == null ? "" : params.optString("text", "");
        if (!"reply".equals(action) && !"done".equals(action)) {
            String risk = SafetyGate.riskReason(action, text);
            if (risk != null) {
                decision.put("risk_reason", risk);
            }
        }
    }

    /**
     * GUI-grounding presets (GUI-Owl-1.5, UI-TARS-1.5, Open-AutoGLM) return
     * coordinates on a normalized 0-1000 grid. Convert them to screen pixels
     * and mark visual_fallback so Check-Then-Act + 2x zoom_region retry runs.
     */
    private static void applyGuiGrounding(Context context, JSONObject decision,
                                          boolean guiGroundingPreset) {
        if (context == null || decision == null) {
            return;
        }
        try {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int w = Math.max(1, dm.widthPixels);
            int h = Math.max(1, dm.heightPixels);
            GuiCoordinateParser.normalizeDecision(decision, w, h, guiGroundingPreset);
        } catch (Exception ignored) {
        }
    }

    private static String buildDecideUserText(String transcript, String screenContext,
                                              String screenshotBase64, String memory) {
        StringBuilder userText = new StringBuilder("User request: ").append(transcript);
        if (memory != null && !memory.isEmpty()) {
            userText.append("\n\nRecent conversation context (last 10 turns from this voice session):\n")
                    .append(memory)
                    .append("\nUse this context to resolve follow-ups like \"uske niche wala kholo\" ")
                    .append("or \"pichla wala likho\".");
        }
        if (screenContext != null && !screenContext.isEmpty()) {
            userText.append("\n\nVisible screen elements:\n").append(screenContext);
        }
        if (screenshotBase64 != null && !screenshotBase64.isEmpty()) {
            userText.append("\n\nA resized JPEG screenshot of the current screen is attached. "
                    + "Look at it and answer the user's question about the screen.");
        }
        return userText.toString();
    }

    /**
     * Plans one step of the Skydive-style multi-step autonomous agent loop.
     * Sends the original goal, compact prior-step history, current screen
     * elements and (on step 1 or when visual context is needed) a resized JPEG
     * screenshot, with Key 1 -> Key 2 failover.
     */
    public static JSONObject planStep(Context context, String goal, JSONArray history,
                                      int stepIndex, boolean visualContextNeeded) throws Exception {
        return planStep(context, goal, history, stepIndex, visualContextNeeded, "");
    }

    public static JSONObject planStep(Context context, String goal, JSONArray history,
                                      int stepIndex, boolean visualContextNeeded,
                                      String extraImageBase64) throws Exception {
        ProviderEngine.Config cfg = ProviderEngine.load(context);
        List<String> keys = cfg.isGemini() ? ProviderEngine.geminiKeys(context)
                : java.util.Collections.singletonList(cfg.apiKey);
        if (keys.isEmpty()) {
            throw new GeminiException("no API key saved or encrypted vault is locked");
        }
        String screenContext = screenContext(context);
        String memory = ChatStore.recentContext(context, 10);
        String appRules = AppMemoryStore.promptBlockForPackage(
                context, LiveScreenCache.getForegroundPackage());
        if (!appRules.isEmpty()) {
            memory = (memory == null || memory.isEmpty()) ? appRules : (memory + "\n\n" + appRules);
        }
        String screenshotBase64 = "";
        // Open-AutoGLM-Android pattern: ALWAYS see the live screen on every agent step (never fly blind!)
        boolean attachScreenshot = true;
        if (attachScreenshot && (extraImageBase64 == null || extraImageBase64.isEmpty())) {
            try {
                screenshotBase64 = ScreenAgentService.takeScreenshot();
            } catch (Exception ignored) {
                screenshotBase64 = "";
            }
            if (screenshotBase64 == null) {
                screenshotBase64 = "";
            }
        }
        boolean zoomAttached = extraImageBase64 != null && !extraImageBase64.isEmpty();
        if (zoomAttached) {
            screenshotBase64 = extraImageBase64;
        }
        if (!cfg.isGemini()) {
            try {
                String userText = buildPlanUserText(goal, history, screenContext,
                        screenshotBase64, memory, zoomAttached);
                String raw = ProviderEngine.completeOpenAi(cfg, cfg.apiKey, AGENT_SYSTEM_PROMPT,
                        userText, screenshotBase64);
                JSONObject decision = parseDecisionText(raw, cfg.apiKey);
                annotateRisk(decision);
                applyGuiGrounding(context, decision, cfg.isGuiGrounding());
                return decision;
            } catch (ProviderEngine.ProviderException pe) {
                if (pe.quota) {
                    throw new QuotaException(pe.getMessage());
                }
                throw new GeminiException(pe.getMessage());
            }
        }
        Exception last = null;
        for (String key : keys) {
            if (key.isEmpty()) {
                continue;
            }
            try {
                JSONObject decision = planStepWithKey(key, cfg, goal, history, screenContext,
                        screenshotBase64, memory, zoomAttached);
                annotateRisk(decision);
                applyGuiGrounding(context, decision, cfg.isGuiGrounding());
                return decision;
            } catch (Exception e) {
                last = e;
            }
        }
        if (last instanceof QuotaException) {
            throw new QuotaException("Gemini quota/rate limit on saved keys");
        }
        if (last instanceof GeminiException) {
            throw new GeminiException(last.getMessage());
        }
        throw new GeminiException(last == null ? "Gemini request failed" : last.getMessage());
    }

    private static String buildPlanUserText(String goal, JSONArray history, String screenContext,
                                            String screenshotBase64, String memory,
                                            boolean zoomAttached) {
        StringBuilder userText = new StringBuilder("Original user goal: ").append(goal);
        if (history != null && history.length() > 0) {
            userText.append("\n\nPrevious steps (oldest first):");
            int total = 0;
            for (int i = 0; i < history.length() && total < 1400; i++) {
                String line = history.optString(i, "").trim();
                if (line.isEmpty()) {
                    continue;
                }
                if (line.length() > 220) {
                    line = line.substring(0, 220);
                }
                userText.append("\n- ").append(line);
                total += line.length();
            }
        }
        if (memory != null && !memory.isEmpty()) {
            userText.append("\n\nRecent conversation context (last 10 turns from this voice session):\n")
                    .append(memory)
                    .append("\nUse this context to resolve follow-ups like \"uske niche wala kholo\" ")
                    .append("or \"pichla wala likho\".");
        }
        if (screenContext != null && !screenContext.isEmpty()) {
            userText.append("\n\nCurrent visible screen elements:\n").append(screenContext);
        }
        String digest = ScreenAgentService.screenDigest();
        if (digest != null && !digest.isEmpty()) {
            userText.append("\n\nScreen digest: ").append(digest);
        }
        if (screenshotBase64 != null && !screenshotBase64.isEmpty()) {
            if (zoomAttached) {
                userText.append("\n\nA 2x zoomed crop of the requested region is attached. "
                        + "Use it with the screen elements to read tiny text and plan the next step.");
            } else {
                userText.append("\n\nA resized JPEG screenshot of the current screen is attached with "
                        + "Set-of-Mark [1]/[2]/[3] badges on clickable elements. Use it together with "
                        + "the screen elements to plan the next step.");
            }
        }
        return userText.toString();
    }

    private static JSONObject planStepWithKey(String key, ProviderEngine.Config cfg,
                                              String goal, JSONArray history,
                                              String screenContext, String screenshotBase64,
                                              String memory, boolean zoomAttached) throws Exception {
        String userText = buildPlanUserText(goal, history, screenContext,
                screenshotBase64, memory, zoomAttached);
        String responseText = sendDecisionRequest(key, cfg, AGENT_SYSTEM_PROMPT,
                userText, screenshotBase64);
        return parseDecision(responseText, key);
    }

    private static JSONObject decideWithKey(String key, ProviderEngine.Config cfg,
                                            String transcript, String screenContext,
                                            String screenshotBase64, String memory)
            throws Exception {
        String userText = buildDecideUserText(transcript, screenContext, screenshotBase64, memory);
        String responseText = sendDecisionRequest(key, cfg, SYSTEM_PROMPT,
                userText, screenshotBase64);
        return parseDecision(responseText, key);
    }

    private static String sendDecisionRequest(String key, ProviderEngine.Config cfg,
                                              String systemPrompt, String userText,
                                              String screenshotBase64) throws Exception {
        JSONObject payload = ProviderEngine.buildGeminiPayload(systemPrompt, userText,
                screenshotBase64);
        return requestWithKey(key, cfg, payload);
    }

    private static boolean shouldAttachScreenshot(String transcript) {
        if (transcript == null) {
            return false;
        }
        String lowered = transcript.toLowerCase(Locale.ROOT);
        for (String hint : SCREEN_IMAGE_HINTS) {
            if (lowered.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    public static boolean needsVisualContext(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        if (shouldAttachScreenshot(text)) {
            return true;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String[] hints = {"page", "dikha", "yahan", "visible", "post", "thumbnail", "video",
                "likha", "padho", "button", "what is", "what's", "kaun sa", "konsa"};
        for (String hint : hints) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private static String requestWithKey(String key, ProviderEngine.Config cfg,
                                         JSONObject payload) throws Exception {
        String url = ProviderEngine.buildGeminiUrl(cfg.baseUrl, cfg.model, key);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json");
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(body.length);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String responseText = readAll(stream);
            if (code >= 400) {
                String detail = extractErrorMessage(responseText);
                if (detail.isEmpty()) {
                    detail = "request failed";
                }
                String lowered = (responseText + " " + detail).toLowerCase(Locale.ROOT);
                String message = redact("HTTP " + code + ": " + detail, key);
                if (code == 429 || lowered.contains("resource_exhausted")
                        || lowered.contains("quota") || lowered.contains("rate limit")
                        || lowered.contains("rate_limit")) {
                    throw new QuotaException(message);
                }
                throw new GeminiException(message);
            }
            return responseText;
        } finally {
            conn.disconnect();
        }
    }

    private static String extractErrorMessage(String responseText) {
        if (responseText == null || responseText.trim().isEmpty()) {
            return "";
        }
        try {
            JSONObject data = new JSONObject(responseText);
            JSONObject err = data.optJSONObject("error");
            if (err != null) {
                String message = err.optString("message", "").trim();
                String status = err.optString("status", "").trim();
                if (!message.isEmpty()) {
                    return status.isEmpty() ? message : status + " - " + message;
                }
                return status;
            }
        } catch (Exception ignored) {
        }
        return responseText.trim();
    }

    private static String extractText(String responseText, String key) throws Exception {
        JSONObject data;
        try {
            data = new JSONObject(responseText);
        } catch (Exception e) {
            throw new GeminiException("Gemini returned a non-JSON HTTP body");
        }
        if (data.has("error")) {
            JSONObject err = data.optJSONObject("error");
            String message = err == null ? "unknown Gemini error" : err.optString("message", "unknown Gemini error");
            throw new GeminiException(redact(message, key));
        }
        JSONArray candidates = data.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            throw new GeminiException("Gemini response had no candidates");
        }
        JSONObject first = candidates.optJSONObject(0);
        JSONObject content = first == null ? null : first.optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        if (parts == null) {
            throw new GeminiException("Gemini returned an empty response");
        }
        StringBuilder textOut = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part != null) {
                textOut.append(part.optString("text", ""));
            }
        }
        return textOut.toString().trim();
    }

    private static JSONObject parseDecision(String responseText, String key) throws Exception {
        JSONObject data;
        try {
            data = new JSONObject(responseText);
        } catch (Exception e) {
            throw new GeminiException("Gemini returned a non-JSON HTTP body");
        }
        if (data.has("error")) {
            JSONObject err = data.optJSONObject("error");
            String message = err == null ? "unknown Gemini error" : err.optString("message", "unknown Gemini error");
            String status = err == null ? "" : err.optString("status", "");
            String lowered = message.toLowerCase(Locale.ROOT);
            if ("RESOURCE_EXHAUSTED".equals(status) || lowered.contains("quota")
                    || lowered.contains("rate limit") || lowered.contains("rate_limit")) {
                throw new QuotaException("RESOURCE_EXHAUSTED");
            }
            throw new GeminiException(redact(message, key));
        }
        JSONArray candidates = data.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            throw new GeminiException("Gemini response had no candidates");
        }
        JSONObject first = candidates.optJSONObject(0);
        JSONObject content = first == null ? null : first.optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        if (parts == null) {
            throw new GeminiException("Gemini returned an empty response");
        }
        StringBuilder textOut = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part != null) {
                textOut.append(part.optString("text", ""));
            }
        }
        String raw = textOut.toString().trim();
        if (raw.isEmpty()) {
            throw new GeminiException("Gemini returned an empty response");
        }
        return parseDecisionText(raw, key);
    }

    private static JSONObject parseDecisionText(String raw, String key) throws Exception {
        String cleaned = stripCodeFences(raw);
        JSONObject obj = null;
        try {
            obj = new JSONObject(cleaned);
        } catch (Exception ignored) {
            int start = cleaned.indexOf('{');
            int end = cleaned.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try {
                    obj = new JSONObject(cleaned.substring(start, end + 1));
                } catch (Exception ignoredAgain) {
                }
            }
        }
        if (obj == null) {
            JSONObject lineParsed = LineActionParser.parseLine(cleaned);
            if (lineParsed != null) {
                return normalizeDecision(lineParsed, cleaned);
            }
            return replyDecision(fallbackReplyText(cleaned));
        }
        return normalizeDecision(obj, cleaned);
    }

    private static String stripCodeFences(String text) {
        String cleaned = text == null ? "" : text.trim();
        cleaned = cleaned.replaceAll("(?s)^\\s*```[a-zA-Z0-9_-]*\\s*", "");
        cleaned = cleaned.replaceAll("(?s)\\s*```\\s*$", "");
        cleaned = cleaned.replaceAll("(?m)^\\s*```[a-zA-Z0-9_-]*\\s*$", "");
        return cleaned.trim();
    }

    private static JSONObject normalizeDecision(JSONObject obj, String rawCleaned) throws Exception {
        String action = obj.optString("action", "").trim().toLowerCase(Locale.ROOT);
        String reply = obj.optString("reply", "").trim();
        JSONObject legacyParams = obj.optJSONObject("params");
        if (legacyParams == null) {
            legacyParams = new JSONObject();
        }
        JSONArray normalizedActions = normalizeMicroActions(obj.optJSONArray("actions"), rawCleaned);
        if (normalizedActions.length() > 0) {
            JSONObject firstAction = normalizedActions.optJSONObject(0);
            if (firstAction != null) {
                String firstAct = firstAction.optString("action", "").trim().toLowerCase(Locale.ROOT);
                if (action.isEmpty() || action.equals(firstAct)) {
                    action = firstAct;
                    JSONObject firstParams = firstAction.optJSONObject("params");
                    if (firstParams != null) {
                        legacyParams = firstParams;
                    }
                    if (reply.isEmpty()) {
                        reply = firstAction.optString("reply", reply);
                    }
                    for (String key : new String[]{"target", "x", "y", "x1", "y1", "x2", "y2",
                            "number", "id", "ms", "duration_ms", "text", "app", "uri", "url",
                            "reason", "steps", "plan", "checklist", "current_step"}) {
                        if (!obj.has(key) && firstAction.has(key)) {
                            obj.put(key, firstAction.get(key));
                        }
                    }
                }
            }
        }
        if (action.isEmpty()) {
            return replyDecision(!reply.isEmpty() ? reply : fallbackReplyText(rawCleaned));
        }
        if (!ACTIONS.contains(action)) {
            return replyDecision(!reply.isEmpty() ? reply : fallbackReplyText(rawCleaned));
        }
        if ("done".equals(action)) {
            String target = obj.optString("target", "").trim();
            String text = !reply.isEmpty() ? reply
                    : (!target.isEmpty() ? target : "Ho gaya.");
            JSONObject out = replyDecision(text);
            out.put("action", "done");
            out.put("done", true);
            return out;
        }
        if ("reply".equals(action)) {
            String target = obj.optString("target", "").trim();
            String paramText = legacyParams.optString("text", "").trim();
            String text = !reply.isEmpty() ? reply
                    : (!target.isEmpty() ? target
                    : (!paramText.isEmpty() ? paramText : fallbackReplyText(rawCleaned)));
            JSONObject out = replyDecision(text);
            out.put("done", obj.optBoolean("done", true));
            return out;
        }
        String target = obj.optString("target", "").trim();
        JSONObject clean = new JSONObject();
        if ("tap_text".equals(action) || "type_text".equals(action)) {
            String text = legacyParams.optString("text", "").trim();
            if (text.isEmpty()) {
                text = target;
            }
            if (text.isEmpty()) {
                text = obj.optString("text", "").trim();
            }
            if (text.isEmpty()) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("text", text);
        } else if ("open_app".equals(action)) {
            String app = legacyParams.optString("app", legacyParams.optString("text", "")).trim();
            if (app.isEmpty()) {
                app = target;
            }
            if (app.isEmpty()) {
                app = obj.optString("app", "").trim();
            }
            if (app.isEmpty()) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("app", app);
        } else if ("tap_xy".equals(action) || "long_press".equals(action)
                || "human_tap".equals(action)) {
            int x = obj.has("x") ? obj.optInt("x", -1) : legacyParams.optInt("x", -1);
            int y = obj.has("y") ? obj.optInt("y", -1) : legacyParams.optInt("y", -1);
            if (x < 0 || y < 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("x", x);
            clean.put("y", y);
            if ("long_press".equals(action)) {
                int ms = obj.has("duration_ms") ? obj.optInt("duration_ms", 700)
                        : legacyParams.optInt("duration_ms", 700);
                clean.put("duration_ms", Math.max(450, Math.min(2000, ms)));
            }
            if ("human_tap".equals(action)) {
                String mode = obj.optString("mode", legacyParams.optString("mode", "")).trim();
                if (!mode.isEmpty()) {
                    clean.put("mode", mode);
                }
            }
        } else if ("swipe".equals(action) || "human_swipe".equals(action)) {
            int x1 = obj.has("x1") ? obj.optInt("x1", -1) : legacyParams.optInt("x1", -1);
            int y1 = obj.has("y1") ? obj.optInt("y1", -1) : legacyParams.optInt("y1", -1);
            int x2 = obj.has("x2") ? obj.optInt("x2", -1) : legacyParams.optInt("x2", -1);
            int y2 = obj.has("y2") ? obj.optInt("y2", -1) : legacyParams.optInt("y2", -1);
            if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            int ms = obj.has("duration_ms") ? obj.optInt("duration_ms", 300)
                    : legacyParams.optInt("duration_ms", 300);
            clean.put("x1", x1);
            clean.put("y1", y1);
            clean.put("x2", x2);
            clean.put("y2", y2);
            clean.put("duration_ms", Math.max(50, Math.min(2000, ms)));
            if ("human_swipe".equals(action)) {
                String mode = obj.optString("mode", legacyParams.optString("mode", "")).trim();
                if (!mode.isEmpty()) {
                    clean.put("mode", mode);
                }
            }
        } else if ("scroll".equals(action)) {
            String direction = obj.optString("direction",
                    legacyParams.optString("direction", "")).trim().toLowerCase(Locale.ROOT);
            if (direction.isEmpty()) {
                direction = "down";
            }
            if (!"up".equals(direction)) {
                direction = "down";
            }
            clean.put("direction", direction);
        } else if ("scroll_until_found".equals(action)) {
            String text = legacyParams.optString("text",
                    legacyParams.optString("query", "")).trim();
            if (text.isEmpty()) {
                text = target;
            }
            if (text.isEmpty()) {
                text = obj.optString("text", "").trim();
            }
            if (text.isEmpty()) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("text", text);
        } else if ("tap_number".equals(action)) {
            int number = obj.has("number") ? obj.optInt("number", -1)
                    : legacyParams.optInt("number", -1);
            if (number <= 0) {
                String raw = !target.isEmpty() ? target
                        : obj.optString("text", "").trim();
                raw = raw.replaceAll("[^0-9]", "");
                try {
                    number = Integer.parseInt(raw);
                } catch (Exception ignored) {
                    number = -1;
                }
            }
            if (number <= 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("number", number);
        } else if ("tap_id".equals(action)) {
            int id = obj.has("id") ? obj.optInt("id", -1)
                    : legacyParams.optInt("id", legacyParams.optInt("target_id", -1));
            if (id <= 0 && obj.has("number")) {
                id = obj.optInt("number", -1);
            }
            if (id <= 0) {
                String raw = !target.isEmpty() ? target : obj.optString("text", "").trim();
                raw = raw.replaceAll("[^0-9]", "");
                try {
                    id = Integer.parseInt(raw);
                } catch (Exception ignored) {
                    id = -1;
                }
            }
            if (id <= 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("id", id);
        } else if ("zoom_region".equals(action)) {
            int x1 = obj.has("x1") ? obj.optInt("x1", -1) : legacyParams.optInt("x1", -1);
            int y1 = obj.has("y1") ? obj.optInt("y1", -1) : legacyParams.optInt("y1", -1);
            int x2 = obj.has("x2") ? obj.optInt("x2", -1) : legacyParams.optInt("x2", -1);
            int y2 = obj.has("y2") ? obj.optInt("y2", -1) : legacyParams.optInt("y2", -1);
            if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("x1", x1);
            clean.put("y1", y1);
            clean.put("x2", x2);
            clean.put("y2", y2);
        } else if ("update_plan".equals(action)) {
            JSONArray steps = obj.optJSONArray("steps");
            if (steps == null) {
                steps = obj.optJSONArray("plan");
            }
            if (steps == null) {
                steps = obj.optJSONArray("checklist");
            }
            if (steps == null) {
                steps = legacyParams.optJSONArray("steps");
            }
            if (steps == null) {
                steps = legacyParams.optJSONArray("plan");
            }
            if (steps != null) {
                JSONArray capped = new JSONArray();
                for (int i = 0; i < steps.length() && i < ScreenAgentService.MAX_PLAN_STEPS; i++) {
                    String item = steps.optString(i, "").trim();
                    if (!item.isEmpty()) {
                        capped.put(item.length() > 160 ? item.substring(0, 160) : item);
                    }
                }
                clean.put("steps", capped);
            } else {
                String rawPlan = obj.optString("text",
                        legacyParams.optString("text", target)).trim();
                if (rawPlan.isEmpty()) {
                    return missingTargetReply(reply, rawCleaned);
                }
                clean.put("text", rawPlan);
            }
            int progress = obj.has("current_step") ? obj.optInt("current_step", 0)
                    : legacyParams.optInt("current_step", 0);
            clean.put("current_step", Math.max(0, progress));
        } else if ("open_deep_link".equals(action)) {
            String uri = obj.optString("uri", obj.optString("url", "")).trim();
            if (uri.isEmpty()) {
                uri = legacyParams.optString("uri", legacyParams.optString("url",
                        legacyParams.optString("text", ""))).trim();
            }
            if (uri.isEmpty()) {
                uri = target;
            }
            if (uri.isEmpty()) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("uri", uri);
        } else if ("hand_to_user".equals(action)) {
            String reason = obj.optString("reason", target).trim();
            if (reason.isEmpty()) {
                reason = legacyParams.optString("reason", "");
            }
            clean.put("reason", reason.isEmpty()
                    ? "password/OTP/banking or sensitive step requires the user" : reason);
        } else if ("open_adfree_browser".equals(action)) {
            String url = obj.optString("url", obj.optString("uri", "")).trim();
            if (url.isEmpty()) {
                url = legacyParams.optString("url", legacyParams.optString("uri",
                        legacyParams.optString("text", ""))).trim();
            }
            if (url.isEmpty()) {
                url = target;
            }
            if (url.isEmpty()) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("url", url);
        } else if ("extract_web_elements".equals(action)) {
            clean.put("action", "extract_web_elements");
        } else if ("click_web_id".equals(action)) {
            int id = obj.has("id") ? obj.optInt("id", -1)
                    : legacyParams.optInt("id", legacyParams.optInt("number", -1));
            if (id <= 0) {
                String raw = !target.isEmpty() ? target : obj.optString("text", "").trim();
                raw = raw.replaceAll("[^0-9]", "");
                try {
                    id = Integer.parseInt(raw);
                } catch (Exception ignored) {
                    id = -1;
                }
            }
            if (id <= 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("id", id);
        } else if ("type_web_id".equals(action)) {
            int id = obj.has("id") ? obj.optInt("id", -1)
                    : legacyParams.optInt("id", legacyParams.optInt("number", -1));
            if (id <= 0) {
                String raw = !target.isEmpty() ? target : obj.optString("text", "").trim();
                raw = raw.replaceAll("[^0-9]", "");
                try {
                    id = Integer.parseInt(raw);
                } catch (Exception ignored) {
                    id = -1;
                }
            }
            String text = legacyParams.optString("text", "").trim();
            if (text.isEmpty()) {
                text = obj.optString("text", "").trim();
            }
            if (text.isEmpty()) {
                text = obj.optString("value", "").trim();
            }
            if (id <= 0 || text.isEmpty()) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("id", id);
            clean.put("text", text);
        } else if ("wait".equals(action)) {
            int ms = obj.has("ms") ? obj.optInt("ms", 1000)
                    : (legacyParams.has("ms") ? legacyParams.optInt("ms", 1000)
                    : legacyParams.optInt("duration", 1000));
            clean.put("ms", Math.max(500, Math.min(4000, ms)));
        }
        JSONObject out = new JSONObject();
        out.put("action", action);
        out.put("params", clean);
        if (!reply.isEmpty()) {
            out.put("reply", reply);
        }
        if (!target.isEmpty()) {
            out.put("target", target);
        }
        if ("tap_xy".equals(action) || "long_press".equals(action)
                || "human_tap".equals(action)) {
            out.put("x", clean.optInt("x", 0));
            out.put("y", clean.optInt("y", 0));
        }
        if ("swipe".equals(action) || "human_swipe".equals(action)) {
            out.put("x1", clean.optInt("x1", 0));
            out.put("y1", clean.optInt("y1", 0));
            out.put("x2", clean.optInt("x2", 0));
            out.put("y2", clean.optInt("y2", 0));
            out.put("duration_ms", clean.optInt("duration_ms", 300));
        }
        if ("scroll".equals(action)) {
            out.put("direction", clean.optString("direction", "down"));
        }
        if ("tap_number".equals(action)) {
            out.put("number", clean.optInt("number", 0));
        }
        if ("tap_id".equals(action)) {
            out.put("id", clean.optInt("id", 0));
        }
        if ("zoom_region".equals(action)) {
            out.put("x1", clean.optInt("x1", 0));
            out.put("y1", clean.optInt("y1", 0));
            out.put("x2", clean.optInt("x2", 0));
            out.put("y2", clean.optInt("y2", 0));
        }
        if ("open_deep_link".equals(action)) {
            out.put("uri", clean.optString("uri", ""));
        }
        if ("open_adfree_browser".equals(action)) {
            out.put("url", clean.optString("url", ""));
        }
        if ("click_web_id".equals(action) || "type_web_id".equals(action)) {
            out.put("id", clean.optInt("id", 0));
        }
        if ("hand_to_user".equals(action)) {
            out.put("reason", clean.optString("reason", ""));
        }
        if ("update_plan".equals(action)) {
            if (clean.has("steps")) {
                out.put("steps", clean.optJSONArray("steps"));
            }
            out.put("current_step", clean.optInt("current_step", 0));
        }
        if ("wait".equals(action)) {
            out.put("ms", clean.optInt("ms", 1000));
        }
        if (obj.has("done")) {
            if (obj.optBoolean("done", false)) {
                out.put("done", true);
            }
        }
        if (normalizedActions.length() > 0) {
            out.put("actions", normalizedActions);
        }
        return out;
    }

    /**
     * Normalizes the optional Gemini "actions" array into up to 3 sequential
     * micro-actions (for example tap -> wait -> tap). Each entry is a normal
     * full decision object and is validated with the same rules.
     */
    private static JSONArray normalizeMicroActions(JSONArray rawActions, String rawCleaned)
            throws Exception {
        JSONArray normalized = new JSONArray();
        if (rawActions == null || rawActions.length() == 0) {
            return normalized;
        }
        int limit = Math.min(3, rawActions.length());
        for (int i = 0; i < limit; i++) {
            JSONObject entry = rawActions.optJSONObject(i);
            if (entry == null) {
                continue;
            }
            JSONObject copy;
            try {
                copy = new JSONObject(entry.toString());
            } catch (Exception ignored) {
                continue;
            }
            copy.remove("actions");
            JSONObject sub = normalizeDecision(copy, rawCleaned);
            if (sub == null) {
                continue;
            }
            String subAction = sub.optString("action", "").trim();
            if (subAction.isEmpty() || "reply".equals(subAction) || "done".equals(subAction)
                    || !ACTIONS.contains(subAction)) {
                continue;
            }
            normalized.put(sub);
        }
        return normalized;
    }

    private static JSONObject missingTargetReply(String reply, String rawCleaned) throws Exception {
        if (!reply.isEmpty()) {
            return replyDecision(reply);
        }
        return replyDecision(fallbackReplyText(rawCleaned));
    }

    private static String fallbackReplyText(String rawCleaned) {
        String text = rawCleaned == null ? "" : rawCleaned.trim();
        if (text.isEmpty()) {
            return "Theek hai.";
        }
        return text;
    }

    private static JSONObject replyDecision(String text) throws Exception {
        JSONObject out = new JSONObject();
        out.put("action", "reply");
        out.put("params", new JSONObject());
        out.put("reply", text == null ? "" : text.trim());
        return out;
    }

    private static String screenContext(Context context) {
        try {
            JSONObject screen = AgentClient.get(context, "/screen");
            if (!screen.optBoolean("ok", false)) {
                return "";
            }
            JSONArray elements = screen.optJSONArray("elements");
            if (elements == null) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            String elementsLine = screen.optString("elements_line", "");
            if (!elementsLine.isEmpty()) {
                sb.append("1-line elements: ").append(elementsLine).append('\n');
            }
            String fgPkg = LiveScreenCache.getForegroundPackage();
            if (fgPkg != null && !fgPkg.isEmpty()) {
                sb.append("Foreground app: ").append(fgPkg).append('\n');
            }
            int lines = 0;
            for (int i = 0; i < elements.length() && lines < 60; i++) {
                JSONObject el = elements.optJSONObject(i);
                if (el == null) {
                    continue;
                }
                String label = el.optString("text", "").trim();
                if (label.isEmpty()) {
                    label = el.optString("desc", "").trim();
                }
                if (label.isEmpty()) {
                    continue;
                }
                if (label.length() > 180) {
                    label = label.substring(0, 180);
                }
                StringBuilder flags = new StringBuilder();
                if (el.optBoolean("clickable", false)) {
                    flags.append("clickable");
                }
                if (el.optBoolean("editable", false)) {
                    if (flags.length() > 0) {
                        flags.append('/');
                    }
                    flags.append("editable");
                }
                if (flags.length() == 0) {
                    flags.append("text");
                }
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                    sb.append('\n');
                }
                sb.append("- ");
                if (el.optBoolean("clickable", false) && el.has("id")) {
                    sb.append('[').append(el.optInt("id")).append("] ");
                }
                sb.append(label).append(" [").append(flags).append("] at (")
                        .append(el.optInt("cx", 0)).append(',').append(el.optInt("cy", 0)).append(')');
                lines++;
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString().trim();
    }

    private static String redact(String text, String key) {
        String out = text == null ? "" : text;
        if (key != null && !key.isEmpty()) {
            out = out.replace(key, "***");
        }
        out = out.replaceAll("([?&]key=)[^&\\s\"']+", "$1***");
        return out.length() > 300 ? out.substring(0, 300) : out;
    }
}
