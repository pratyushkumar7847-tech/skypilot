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
 * Direct on-device Gemini HTTPS fallback used when the spoken phrase is not an
 * instant command and the Termux brain_bridge is not polling the phone agent.
 *
 * Key 1 is tried first and Key 2 is used automatically on HTTP 429/quota or
 * provider errors. Keys are read through SecureVault and never logged or
 * included in error messages. Decisions are still executed through the local
 * agent so SafetyGate confirmation/dry-run rules remain enforced.
 */
public final class GeminiClient {
    private static final String MODEL = "gemini-3.5-flash-lite";
    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final Set<String> ACTIONS = new HashSet<>(Arrays.asList(
            "read_screen", "tap_text", "tap_xy", "scroll_down", "scroll_up",
            "back", "home", "recents", "type_text", "open_app"));

    private static final String SYSTEM_PROMPT = "You control an Android phone through Freefall-Mobile.\n"
            + "Reply with exactly ONE JSON object and nothing else:\n"
            + "{\"action\": \"<action>\", \"params\": {...}}\n\n"
            + "Actions and params:\n"
            + "- read_screen  {}\n"
            + "- tap_text     {\"text\": \"<visible label or content description>\"}\n"
            + "- tap_xy       {\"x\": <int>, \"y\": <int>}\n"
            + "- scroll_down  {}\n"
            + "- scroll_up    {}\n"
            + "- back         {}\n"
            + "- home         {}\n"
            + "- recents      {}\n"
            + "- type_text    {\"text\": \"<exact text to type>\"}\n"
            + "- open_app     {\"app\": \"<installed app name, e.g. Chrome or Settings>\"}\n\n"
            + "Rules:\n"
            + "- Choose exactly one action per request.\n"
            + "- Prefer tap_text with the exact visible label over tap_xy; use tap_xy only when given coordinates or when no label exists.\n"
            + "- For read requests, use read_screen.\n"
            + "- If a request involves paying, sending, deleting, uninstalling, transferring, or entering a password/OTP, still choose the matching tap_text or type_text; the phone's own safety gate asks the user to confirm. Never claim the action already succeeded.\n"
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
     * Returns {"action": "...", "params": {...}} from Key 1, failing over to
     * Key 2 on 429/quota or provider errors.
     */
    public static JSONObject decide(Context context, String transcript) throws Exception {
        String key1 = SecureVault.getKey(context, SecureVault.KEY_1);
        String key2 = SecureVault.getKey(context, SecureVault.KEY_2);
        if (key1.isEmpty() && key2.isEmpty()) {
            throw new GeminiException("no API key saved or encrypted vault is locked");
        }
        String screenContext = screenContext(context);
        Exception last = null;
        String[] keys = new String[]{key1, key2};
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            if (key.isEmpty()) {
                continue;
            }
            try {
                JSONObject decision = decideWithKey(key, transcript, screenContext);
                if (decision != null) {
                    String action = decision.optString("action", "");
                    JSONObject params = decision.optJSONObject("params");
                    String text = params == null ? "" : params.optString("text", "");
                    String risk = SafetyGate.riskReason(action, text);
                    if (risk != null) {
                        decision.put("risk_reason", risk);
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

    private static JSONObject decideWithKey(String key, String transcript, String screenContext)
            throws Exception {
        JSONObject userPart = new JSONObject();
        StringBuilder userText = new StringBuilder("User request: ").append(transcript);
        if (screenContext != null && !screenContext.isEmpty()) {
            userText.append("\n\nVisible screen elements:\n").append(screenContext);
        }
        userPart.put("text", userText.toString());
        JSONObject userContent = new JSONObject();
        userContent.put("role", "user");
        userContent.put("parts", new JSONArray().put(userPart));
        JSONObject systemInstruction = new JSONObject();
        systemInstruction.put("parts", new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT)));
        JSONObject generationConfig = new JSONObject();
        generationConfig.put("temperature", 0);
        generationConfig.put("responseMimeType", "application/json");
        generationConfig.put("maxOutputTokens", 256);
        JSONObject payload = new JSONObject();
        payload.put("system_instruction", systemInstruction);
        payload.put("contents", new JSONArray().put(userContent));
        payload.put("generationConfig", generationConfig);

        String responseText = requestWithKey(key, payload);
        return parseDecision(responseText, key);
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
        if (raw.startsWith("```")) {
            raw = raw.replaceFirst("^```[a-zA-Z0-9_-]*\\s*", "");
            raw = raw.replaceFirst("\\s*```$", "").trim();
        }
        JSONObject obj;
        try {
            obj = new JSONObject(raw);
        } catch (Exception e) {
            int start = raw.indexOf('{');
            int end = raw.lastIndexOf('}');
            if (start < 0 || end <= start) {
                throw new GeminiException("Gemini did not return a JSON action");
            }
            try {
                obj = new JSONObject(raw.substring(start, end + 1));
            } catch (Exception e2) {
                throw new GeminiException("Gemini returned malformed JSON");
            }
        }
        String action = obj.optString("action", "").trim();
        if (!ACTIONS.contains(action)) {
            throw new GeminiException("Gemini proposed unsupported action");
        }
        JSONObject params = obj.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }
        JSONObject clean = new JSONObject();
        if ("tap_text".equals(action) || "type_text".equals(action)) {
            String text = params.optString("text", "");
            if (text.trim().isEmpty()) {
                throw new GeminiException(action + " requires non-empty text");
            }
            clean.put("text", text);
        } else if ("open_app".equals(action)) {
            String app = params.optString("app", params.optString("text", "")).trim();
            if (app.isEmpty()) {
                throw new GeminiException("open_app requires an app name");
            }
            clean.put("app", app);
        } else if ("tap_xy".equals(action)) {
            int x = params.optInt("x", -1);
            int y = params.optInt("y", -1);
            if (x < 0 || y < 0) {
                throw new GeminiException("tap_xy requires non-negative coordinates");
            }
            clean.put("x", x);
            clean.put("y", y);
        }
        JSONObject out = new JSONObject();
        out.put("action", action);
        out.put("params", clean);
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
