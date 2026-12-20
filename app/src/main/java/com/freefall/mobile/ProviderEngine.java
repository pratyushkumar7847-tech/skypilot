package com.freefall.mobile;

import android.content.Context;
import android.content.SharedPreferences;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Stardive BYOK Provider Engine (pure Java HttpURLConnection).
 *
 * Supports Gemini REST (generateContent) and any OpenAI-compatible
 * /chat/completions endpoint (OpenRouter, DeepSeek, OpenAI, Claude via
 * OpenRouter, Local Server). API keys are encrypted at rest through
 * SecureVault (Android Keystore AES/GCM/NoPadding) and are never logged,
 * printed, or embedded in error messages.
 */
public final class ProviderEngine {
    public static final String PRESET_GEMINI = "gemini";
    public static final String PRESET_OPENROUTER = "openrouter";
    public static final String PRESET_DEEPSEEK = "deepseek";
    public static final String PRESET_OPENAI = "openai";
    public static final String PRESET_CLAUDE_OPENROUTER = "claude_openrouter";
    public static final String PRESET_LOCAL = "local";
    public static final String PRESET_GUI_OWL = "gui_owl";
    public static final String PRESET_UI_TARS = "ui_tars";
    public static final String PRESET_AUTOGLM = "autoglm";

    public static final String GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    public static final String GEMINI_DEFAULT_MODEL = "gemini-3.5-flash-lite";
    public static final String OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1";
    public static final String DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1";
    public static final String OPENAI_BASE_URL = "https://api.openai.com/v1";
    public static final String LOCAL_BASE_URL = "http://127.0.0.1:8080/v1";
    public static final String GUI_OWL_BASE_URL = OPENROUTER_BASE_URL;
    public static final String UI_TARS_BASE_URL = OPENROUTER_BASE_URL;
    public static final String AUTOGLM_BASE_URL = OPENROUTER_BASE_URL;

    public static final String DEFAULT_MODEL_OPENROUTER = "openai/gpt-4o-mini";
    public static final String DEFAULT_MODEL_DEEPSEEK = "deepseek-chat";
    public static final String DEFAULT_MODEL_OPENAI = "gpt-4o-mini";
    public static final String DEFAULT_MODEL_CLAUDE = "anthropic/claude-3.5-sonnet";
    public static final String DEFAULT_MODEL_LOCAL = "local-model";
    public static final String DEFAULT_MODEL_GUI_OWL = "gui-owl-1.5";
    public static final String DEFAULT_MODEL_UI_TARS = "ui-tars-1.5";
    public static final String DEFAULT_MODEL_AUTOGLM = "autoglm-phone";

    private static final String FILE = "stardive_provider";
    private static final String KEY_PROVIDER_ID = "provider_id";
    private static final String KEY_BASE_URL = "base_url";
    private static final String KEY_MODEL_ID = "model_id";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;

    private ProviderEngine() {
    }

    public static final class Preset {
        public final String id;
        public final String label;
        public final String baseUrl;
        public final String model;

        Preset(String id, String label, String baseUrl, String model) {
            this.id = id;
            this.label = label;
            this.baseUrl = baseUrl;
            this.model = model;
        }

        public boolean isGemini() {
            return PRESET_GEMINI.equals(id);
        }

        public boolean isLocal() {
            return PRESET_LOCAL.equals(id);
        }

        public boolean isGuiGrounding() {
            return isGuiGroundingId(id);
        }
    }

    public static final class Config {
        public final String providerId;
        public final String baseUrl;
        public final String model;
        public final String apiKey;

        Config(String providerId, String baseUrl, String model, String apiKey) {
            this.providerId = providerId;
            this.baseUrl = baseUrl;
            this.model = model;
            this.apiKey = apiKey;
        }

        public boolean isGemini() {
            return PRESET_GEMINI.equals(providerId);
        }

        public boolean isLocal() {
            return PRESET_LOCAL.equals(providerId);
        }

        public boolean isGuiGrounding() {
            return isGuiGroundingId(providerId);
        }
    }

    public static boolean isGuiGroundingId(String providerId) {
        return PRESET_GUI_OWL.equals(providerId) || PRESET_UI_TARS.equals(providerId)
                || PRESET_AUTOGLM.equals(providerId);
    }

    public static final class ProviderException extends Exception {
        public final boolean quota;

        public ProviderException(String message, boolean quota) {
            super(message);
            this.quota = quota;
        }
    }

    public static Preset[] presets() {
        return new Preset[]{
                new Preset(PRESET_GEMINI, "Gemini REST", GEMINI_BASE_URL, GEMINI_DEFAULT_MODEL),
                new Preset(PRESET_OPENROUTER, "OpenRouter", OPENROUTER_BASE_URL, DEFAULT_MODEL_OPENROUTER),
                new Preset(PRESET_DEEPSEEK, "DeepSeek", DEEPSEEK_BASE_URL, DEFAULT_MODEL_DEEPSEEK),
                new Preset(PRESET_OPENAI, "OpenAI", OPENAI_BASE_URL, DEFAULT_MODEL_OPENAI),
                new Preset(PRESET_CLAUDE_OPENROUTER, "Claude (OpenRouter)", OPENROUTER_BASE_URL, DEFAULT_MODEL_CLAUDE),
                new Preset(PRESET_LOCAL, "Local Server", LOCAL_BASE_URL, DEFAULT_MODEL_LOCAL),
                new Preset(PRESET_GUI_OWL, "GUI-Owl-1.5", GUI_OWL_BASE_URL, DEFAULT_MODEL_GUI_OWL),
                new Preset(PRESET_UI_TARS, "UI-TARS-1.5", UI_TARS_BASE_URL, DEFAULT_MODEL_UI_TARS),
                new Preset(PRESET_AUTOGLM, "Open-AutoGLM", AUTOGLM_BASE_URL, DEFAULT_MODEL_AUTOGLM)
        };
    }

    public static Preset preset(String id) {
        Preset[] all = presets();
        for (Preset p : all) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        return all[0];
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static Config load(Context context) {
        SharedPreferences sp = prefs(context);
        String id = sp.getString(KEY_PROVIDER_ID, PRESET_GEMINI);
        Preset preset = preset(id);
        String base = sp.getString(KEY_BASE_URL, preset.baseUrl);
        if (base == null || base.trim().isEmpty()) {
            base = preset.baseUrl;
        }
        String model = sp.getString(KEY_MODEL_ID, preset.model);
        if (model == null || model.trim().isEmpty()) {
            model = preset.model;
        }
        String key = "";
        try {
            key = SecureVault.getKey(context, SecureVault.PROVIDER_API_KEY);
        } catch (Exception ignored) {
            key = "";
        }
        return new Config(preset.id, base.trim(), model.trim(), key == null ? "" : key.trim());
    }

    public static void save(Context context, String providerId, String baseUrl, String model,
                            String apiKey) throws Exception {
        Preset preset = preset(providerId == null ? PRESET_GEMINI : providerId);
        String base = baseUrl == null || baseUrl.trim().isEmpty() ? preset.baseUrl : baseUrl.trim();
        String modelId = model == null || model.trim().isEmpty() ? preset.model : model.trim();
        prefs(context).edit()
                .putString(KEY_PROVIDER_ID, preset.id)
                .putString(KEY_BASE_URL, base)
                .putString(KEY_MODEL_ID, modelId)
                .apply();
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            SecureVault.saveKey(context, SecureVault.PROVIDER_API_KEY, apiKey.trim());
        }
    }

    public static void savePreset(Context context, String presetId) throws Exception {
        Preset preset = preset(presetId);
        save(context, preset.id, preset.baseUrl, preset.model, null);
    }

    public static boolean isConfigured(Context context) {
        Config cfg = load(context);
        if (cfg.isGemini()) {
            return !cfg.apiKey.isEmpty()
                    || SecureVault.hasKey(context, SecureVault.KEY_1)
                    || SecureVault.hasKey(context, SecureVault.KEY_2);
        }
        if (cfg.baseUrl.isEmpty() || cfg.model.isEmpty()) {
            return false;
        }
        return cfg.isLocal() || !cfg.apiKey.isEmpty();
    }

    /** Returns Gemini keys in failover order (provider key first, then Key 1/2). */
    public static List<String> geminiKeys(Context context) {
        List<String> keys = new ArrayList<>();
        Config cfg = load(context);
        addKey(keys, cfg.apiKey);
        addKey(keys, SecureVault.getKey(context, SecureVault.KEY_1));
        addKey(keys, SecureVault.getKey(context, SecureVault.KEY_2));
        return keys;
    }

    private static void addKey(List<String> keys, String key) {
        if (key == null) {
            return;
        }
        String trimmed = key.trim();
        if (!trimmed.isEmpty() && !keys.contains(trimmed)) {
            keys.add(trimmed);
        }
    }

    public static String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        String out = value.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    public static String buildGeminiUrl(String baseUrl, String model, String apiKey) {
        String base = trimTrailingSlash(baseUrl);
        if (base.isEmpty()) {
            base = GEMINI_BASE_URL;
        }
        String modelId = model == null || model.trim().isEmpty() ? GEMINI_DEFAULT_MODEL : model.trim();
        String url;
        if (base.contains(":generateContent")) {
            url = base;
        } else if (base.endsWith("/models")) {
            url = base + "/" + encode(modelId) + ":generateContent";
        } else {
            url = base + "/models/" + encode(modelId) + ":generateContent";
        }
        String key = apiKey == null ? "" : apiKey.trim();
        if (!key.isEmpty()) {
            url += (url.contains("?") ? "&" : "?") + "key=" + encode(key);
        }
        return url;
    }

    public static String buildOpenAiUrl(String baseUrl) {
        String base = trimTrailingSlash(baseUrl);
        if (base.isEmpty()) {
            base = OPENAI_BASE_URL;
        }
        if (base.endsWith("/chat/completions")) {
            return base;
        }
        return base + "/chat/completions";
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }

    public static String completeGemini(Config cfg, String key, String systemPrompt,
                                        String userText, String imageBase64) throws Exception {
        JSONObject payload = buildGeminiPayload(systemPrompt, userText, imageBase64);
        String url = buildGeminiUrl(cfg.baseUrl, cfg.model, key);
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
                throw httpError(code, responseText, key);
            }
            JSONObject data = new JSONObject(responseText);
            JSONArray candidates = data.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                throw new ProviderException("Gemini response had no candidates", false);
            }
            JSONObject first = candidates.optJSONObject(0);
            JSONObject content = first == null ? null : first.optJSONObject("content");
            JSONArray parts = content == null ? null : content.optJSONArray("parts");
            if (parts == null) {
                throw new ProviderException("Gemini returned an empty response", false);
            }
            StringBuilder textOut = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) {
                    textOut.append(part.optString("text", ""));
                }
            }
            return textOut.toString().trim();
        } finally {
            conn.disconnect();
        }
    }

    public static String completeOpenAi(Config cfg, String key, String systemPrompt,
                                        String userText, String imageBase64) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("model", cfg.model);
        JSONArray messages = new JSONArray();
        JSONObject system = new JSONObject();
        system.put("role", "system");
        system.put("content", systemPrompt);
        messages.put(system);
        JSONObject user = new JSONObject();
        user.put("role", "user");
        if (imageBase64 != null && !imageBase64.isEmpty()) {
            JSONArray content = new JSONArray();
            JSONObject textPart = new JSONObject();
            textPart.put("type", "text");
            textPart.put("text", userText);
            content.put(textPart);
            JSONObject imagePart = new JSONObject();
            imagePart.put("type", "image_url");
            JSONObject imageUrl = new JSONObject();
            imageUrl.put("url", "data:image/jpeg;base64," + imageBase64);
            imagePart.put("image_url", imageUrl);
            content.put(imagePart);
            user.put("content", content);
        } else {
            user.put("content", userText);
        }
        messages.put(user);
        payload.put("messages", messages);
        payload.put("temperature", 0.2);
        payload.put("max_tokens", 512);

        String url = buildOpenAiUrl(cfg.baseUrl);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json");
        String authKey = key == null ? "" : key.trim();
        if (!authKey.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + authKey);
        }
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
                throw httpError(code, responseText, authKey);
            }
            JSONObject data = new JSONObject(responseText);
            JSONArray choices = data.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                throw new ProviderException("Provider response had no choices", false);
            }
            JSONObject first = choices.optJSONObject(0);
            JSONObject message = first == null ? null : first.optJSONObject("message");
            String content = message == null ? "" : message.optString("content", "");
            if (content == null || content.trim().isEmpty()) {
                throw new ProviderException("Provider returned an empty response", false);
            }
            return content.trim();
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Stardive v1.2.0 Mode B SSE token streaming for any OpenAI-compatible
     * provider (OpenRouter / DeepSeek / OpenAI / Local 127.0.0.1). Parses
     * "data: " chunks and invokes listener.onDelta() as tokens arrive.
     * Returns the complete streamed text.
     */
    public static String streamOpenAi(Config cfg, String key, String systemPrompt,
                                      String userText, String imageBase64,
                                      StreamListener listener) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("model", cfg.model);
        payload.put("stream", true);
        JSONArray messages = new JSONArray();
        JSONObject system = new JSONObject();
        system.put("role", "system");
        system.put("content", systemPrompt);
        messages.put(system);
        JSONObject user = new JSONObject();
        user.put("role", "user");
        if (imageBase64 != null && !imageBase64.isEmpty()) {
            JSONArray content = new JSONArray();
            JSONObject textPart = new JSONObject();
            textPart.put("type", "text");
            textPart.put("text", userText);
            content.put(textPart);
            JSONObject imagePart = new JSONObject();
            imagePart.put("type", "image_url");
            JSONObject imageUrl = new JSONObject();
            imageUrl.put("url", "data:image/jpeg;base64," + imageBase64);
            imagePart.put("image_url", imageUrl);
            content.put(imagePart);
            user.put("content", content);
        } else {
            user.put("content", userText);
        }
        messages.put(user);
        payload.put("messages", messages);
        payload.put("temperature", 0.2);
        payload.put("max_tokens", 512);

        String url = buildOpenAiUrl(cfg.baseUrl);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "text/event-stream");
        String authKey = key == null ? "" : key.trim();
        if (!authKey.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + authKey);
        }
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(body.length);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (code >= 400) {
                String responseText = readAll(stream);
                throw httpError(code, responseText, authKey);
            }
            StringBuilder full = new StringBuilder();
            if (stream == null) {
                throw new ProviderException("Provider returned an empty stream", false);
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (FastVadStreamingVoice.SseParser.isDone(line)) {
                        break;
                    }
                    String delta = FastVadStreamingVoice.SseParser.extractDelta(line);
                    if (delta != null && !delta.isEmpty()) {
                        full.append(delta);
                        if (listener != null) {
                            listener.onDelta(delta);
                        }
                    }
                }
            }
            String text = full.toString().trim();
            if (text.isEmpty()) {
                throw new ProviderException("Provider returned an empty response", false);
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    public interface StreamListener {
        void onDelta(String delta);
    }

    public static String testOpenAi(Context context, Config cfg) throws Exception {
        String reply = completeOpenAi(cfg, cfg.apiKey, "Reply with exactly: OK",
                "Reply with exactly: OK", "");
        if (reply == null || reply.trim().isEmpty()) {
            throw new ProviderException("Provider returned an empty response", false);
        }
        return "OK (" + preset(cfg.providerId).label + ")";
    }

    public static JSONObject buildGeminiPayload(String systemPrompt, String userText,
                                                String imageBase64) throws Exception {
        JSONObject userTextPart = new JSONObject();
        userTextPart.put("text", userText);
        JSONArray parts = new JSONArray().put(userTextPart);
        if (imageBase64 != null && !imageBase64.isEmpty()) {
            JSONObject inline = new JSONObject();
            inline.put("mime_type", "image/jpeg");
            inline.put("data", imageBase64);
            JSONObject imagePart = new JSONObject();
            imagePart.put("inline_data", inline);
            parts.put(imagePart);
        }
        JSONObject userContent = new JSONObject();
        userContent.put("role", "user");
        userContent.put("parts", parts);
        JSONObject systemInstruction = new JSONObject();
        systemInstruction.put("parts", new JSONArray().put(new JSONObject().put("text", systemPrompt)));
        JSONObject generationConfig = new JSONObject();
        generationConfig.put("temperature", 0.2);
        generationConfig.put("responseMimeType", "application/json");
        generationConfig.put("maxOutputTokens", 512);
        JSONObject payload = new JSONObject();
        payload.put("system_instruction", systemInstruction);
        payload.put("contents", new JSONArray().put(userContent));
        payload.put("generationConfig", generationConfig);
        return payload;
    }

    private static ProviderException httpError(int code, String responseText, String key) {
        String detail = extractErrorMessage(responseText);
        if (detail.isEmpty()) {
            detail = "request failed";
        }
        String lowered = (responseText + " " + detail).toLowerCase(Locale.ROOT);
        boolean quota = code == 429 || lowered.contains("resource_exhausted")
                || lowered.contains("quota") || lowered.contains("rate limit")
                || lowered.contains("rate_limit") || code == 402;
        String message = redact("HTTP " + code + ": " + detail, key);
        return new ProviderException(message, quota);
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

    public static String redact(String text, String secret) {
        String out = text == null ? "" : text;
        if (secret != null && !secret.isEmpty()) {
            out = out.replace(secret, "***");
        }
        out = out.replaceAll("sk-[A-Za-z0-9_-]{8,}", "***");
        out = out.replaceAll("AIza[0-9A-Za-z_-]{10,}", "***");
        out = out.replaceAll("(?i)(key|token|authorization)=([^&\\s]+)", "$1=***");
        return out;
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
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
