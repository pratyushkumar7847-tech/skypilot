package com.freefall.mobile;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Tiny loopback HTTP client for the local agent endpoint on 127.0.0.1:8765. */
public final class AgentClient {
    public static final String HOST = "127.0.0.1";
    public static final int PORT = 8765;
    private static final String BASE = "http://" + HOST + ":" + PORT;

    private AgentClient() {
    }

    public static JSONObject get(String path) throws Exception {
        return request(null, "GET", path, null);
    }

    public static JSONObject get(Context context, String path) throws Exception {
        return request(context, "GET", path, null);
    }

    public static JSONObject post(String path, JSONObject body) throws Exception {
        return request(null, "POST", path, body == null ? new JSONObject() : body);
    }

    public static JSONObject post(Context context, String path, JSONObject body) throws Exception {
        return request(context, "POST", path, body == null ? new JSONObject() : body);
    }

    private static JSONObject request(Context context, String method, String path, JSONObject body)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path).openConnection();
        conn.setConnectTimeout(1500);
        conn.setReadTimeout(8000);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Accept", "application/json");
        if (context != null) {
            String token = SecureVault.getOrCreateLocalToken(context);
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (stream != null) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }
        }
        conn.disconnect();
        String text = sb.toString().trim();
        if (text.isEmpty()) {
            JSONObject empty = new JSONObject();
            empty.put("ok", code >= 200 && code < 300);
            empty.put("http_status", code);
            return empty;
        }
        JSONObject json = new JSONObject(text);
        if (code >= 400 && !json.has("http_status")) {
            json.put("http_status", code);
        }
        return json;
    }
}
