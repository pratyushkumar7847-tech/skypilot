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
            "reply", "read_screen", "tap_text", "tap_xy", "scroll_down", "scroll_up",
            "back", "home", "recents", "type_text", "open_app"));

    private static final String[] SCREEN_IMAGE_HINTS = {
            "ye kya hai", "yeh kya hai", "ye kya h", "ye kya", "yeh kya", "screen",
            "screenshot", "photo", "image", "dekho", "dekh", "dikhao", "dikha",
            "explain", "samjhao", "samjha", "what is this", "what's this", "whats this",
            "read the screen", "read screen"
    };

    private static final String SYSTEM_PROMPT =
            "You are SkyPilot, a helpful voice assistant controlling an Android phone through Freefall-Mobile.\n"
            + "ALWAYS reply with exactly ONE valid JSON object and nothing else, in this exact schema:\n"
            + "{\"action\": \"reply|tap_text|tap_xy|open_app|scroll_down|scroll_up|back|home|recents|type_text|read_screen\", "
            + "\"target\": \"...\", \"x\": 0, \"y\": 0, "
            + "\"reply\": \"short natural Hinglish/Hindi spoken response (1-2 crisp sentences)\"}\n\n"
            + "When to use each action:\n"
            + "- reply: Use this when the user asks a question, wants an explanation, makes general conversation, "
            + "or asks about the screen (for example \"ye kya hai\", \"batao\", \"explain\", \"yeh kya likha hai\", "
            + "\"screen par kya hai\"). Put a helpful, natural, concise Hindi/Hinglish answer in \"reply\" "
            + "(1-2 sentences that sound natural when spoken aloud). If a screenshot or screen elements are attached, "
            + "read them carefully and answer about them directly.\n"
            + "- tap_text: target = exact visible label or content description to tap.\n"
            + "- tap_xy: x and y = integer screen coordinates (use only when the user gives coordinates or no label exists).\n"
            + "- open_app: target = installed app name to launch (for example Chrome or Settings).\n"
            + "- scroll_down, scroll_up, back, home, recents, read_screen: leave target empty and x/y as 0.\n"
            + "- type_text: target = exact text to type into the focused field.\n\n"
            + "Rules:\n"
            + "- Choose exactly one action per request.\n"
            + "- Prefer tap_text with the exact visible label over tap_xy.\n"
            + "- For read requests, use read_screen.\n"
            + "- Always fill \"reply\" with a short spoken-style Hindi/Hinglish response: for reply answers it is the "
            + "actual answer; for phone actions it is a brief natural acknowledgement.\n"
            + "- If a request involves paying, sending, deleting, uninstalling, transferring, or entering a "
            + "password/OTP, still choose the matching tap_text or type_text; the phone's own safety gate asks the "
            + "user to confirm. Never claim the action already succeeded.\n"
            + "- Answer in the user's language (Hindi/Hinglish/English), keep spoken replies friendly and concise.\n"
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
        String key1 = SecureVault.getKey(context, SecureVault.KEY_1);
        String key2 = SecureVault.getKey(context, SecureVault.KEY_2);
        if (key1.isEmpty() && key2.isEmpty()) {
            return "No API key saved or vault is locked";
        }
        String[] keys = new String[]{key1, key2};
        StringBuilder errors = new StringBuilder();
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            String label = "Key " + (i + 1);
            if (key.isEmpty()) {
                if (errors.length() > 0) {
                    errors.append("; ");
                }
                errors.append(label).append(": not saved");
                continue;
            }
            try {
                testWithKey(key);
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

    private static void testWithKey(String key) throws Exception {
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
        String responseText = requestWithKey(key, payload);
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
        String key1 = SecureVault.getKey(context, SecureVault.KEY_1);
        String key2 = SecureVault.getKey(context, SecureVault.KEY_2);
        if (key1.isEmpty() && key2.isEmpty()) {
            throw new GeminiException("no API key saved or encrypted vault is locked");
        }
        String screenContext = screenContext(context);
        String screenshotBase64 = "";
        if (shouldAttachScreenshot(transcript)) {
            try {
                screenshotBase64 = ScreenAgentService.captureScreenshotBase64();
            } catch (Exception ignored) {
                screenshotBase64 = "";
            }
            if (screenshotBase64 == null) {
                screenshotBase64 = "";
            }
        }
        Exception last = null;
        String[] keys = new String[]{key1, key2};
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            if (key.isEmpty()) {
                continue;
            }
            try {
                JSONObject decision = decideWithKey(key, transcript, screenContext, screenshotBase64);
                if (decision != null) {
                    String action = decision.optString("action", "");
                    JSONObject params = decision.optJSONObject("params");
                    String text = params == null ? "" : params.optString("text", "");
                    if (!"reply".equals(action)) {
                        String risk = SafetyGate.riskReason(action, text);
                        if (risk != null) {
                            decision.put("risk_reason", risk);
                        }
                    }
                }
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

    private static JSONObject decideWithKey(String key, String transcript, String screenContext,
                                            String screenshotBase64) throws Exception {
        JSONObject userTextPart = new JSONObject();
        StringBuilder userText = new StringBuilder("User request: ").append(transcript);
        if (screenContext != null && !screenContext.isEmpty()) {
            userText.append("\n\nVisible screen elements:\n").append(screenContext);
        }
        if (screenshotBase64 != null && !screenshotBase64.isEmpty()) {
            userText.append("\n\nA resized JPEG screenshot of the current screen is attached. "
                    + "Look at it and answer the user's question about the screen.");
        }
        userTextPart.put("text", userText.toString());
        JSONArray parts = new JSONArray().put(userTextPart);
        if (screenshotBase64 != null && !screenshotBase64.isEmpty()) {
            JSONObject inline = new JSONObject();
            inline.put("mime_type", "image/jpeg");
            inline.put("data", screenshotBase64);
            JSONObject imagePart = new JSONObject();
            imagePart.put("inline_data", inline);
            parts.put(imagePart);
        }
        JSONObject userContent = new JSONObject();
        userContent.put("role", "user");
        userContent.put("parts", parts);
        JSONObject systemInstruction = new JSONObject();
        systemInstruction.put("parts", new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT)));
        JSONObject generationConfig = new JSONObject();
        generationConfig.put("temperature", 0.2);
        generationConfig.put("responseMimeType", "application/json");
        generationConfig.put("maxOutputTokens", 512);
        JSONObject payload = new JSONObject();
        payload.put("system_instruction", systemInstruction);
        payload.put("contents", new JSONArray().put(userContent));
        payload.put("generationConfig", generationConfig);

        String responseText = requestWithKey(key, payload);
        return parseDecision(responseText, key);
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

    private static String requestWithKey(String key, JSONObject payload) throws Exception {
        String url = String.format(Locale.ROOT, ENDPOINT, MODEL)
                + "?key=" + URLEncoder.encode(key, StandardCharsets.UTF_8.name());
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
            // Malformed / non-JSON answer: treat cleaned raw text as a reply
            // instead of failing or confusing the user.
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
        if (action.isEmpty()) {
            return replyDecision(!reply.isEmpty() ? reply : fallbackReplyText(rawCleaned));
        }
        if (!ACTIONS.contains(action)) {
            return replyDecision(!reply.isEmpty() ? reply : fallbackReplyText(rawCleaned));
        }
        if ("reply".equals(action)) {
            String target = obj.optString("target", "").trim();
            String paramText = legacyParams.optString("text", "").trim();
            String text = !reply.isEmpty() ? reply
                    : (!target.isEmpty() ? target
                    : (!paramText.isEmpty() ? paramText : fallbackReplyText(rawCleaned)));
            return replyDecision(text);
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
        } else if ("tap_xy".equals(action)) {
            int x = obj.has("x") ? obj.optInt("x", -1) : legacyParams.optInt("x", -1);
            int y = obj.has("y") ? obj.optInt("y", -1) : legacyParams.optInt("y", -1);
            if (x < 0 || y < 0) {
                return missingTargetReply(reply, rawCleaned);
            }
            clean.put("x", x);
            clean.put("y", y);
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
        if ("tap_xy".equals(action)) {
            out.put("x", clean.optInt("x", 0));
            out.put("y", clean.optInt("y", 0));
        }
        return out;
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
            int lines = 0;
            for (int i = 0; i < elements.length() && lines < 40; i++) {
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
                if (label.length() > 80) {
                    label = label.substring(0, 80);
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
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append("- ").append(label).append(" [").append(flags).append("] at (")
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
