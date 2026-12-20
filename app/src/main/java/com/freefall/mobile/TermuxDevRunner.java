package com.freefall.mobile;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Stardive v1.7.0 Allowlisted Termux Dev Voice Runner.
 *
 * Calls the local loopback Termux dev bridge (http://127.0.0.1:8766/dev_exec)
 * ONLY with strictly allowlisted read/test command keys. Never executes
 * arbitrary shell strings, destructive commands, or non-loopback URLs.
 */
public final class TermuxDevRunner {

    public static final String DEV_BRIDGE_URL = "http://127.0.0.1:8766/dev_exec";
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 25000;

    public static final Set<String> ALLOWLIST = new HashSet<>(Arrays.asList(
            "git_status", "git_diff_stat", "git_log", "run_tests", "disk_check"));

    public static final class DevResult {
        public final boolean ok;
        public final String command;
        public final int exitCode;
        public final String output;
        public final String error;

        DevResult(boolean ok, String command, int exitCode, String output, String error) {
            this.ok = ok;
            this.command = command == null ? "" : command;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.error = error == null ? "" : error;
        }
    }

    private TermuxDevRunner() {
    }

    public static boolean isAllowlisted(String commandKey) {
        if (commandKey == null) {
            return false;
        }
        return ALLOWLIST.contains(commandKey.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Executes an allowlisted dev command via the local Termux bridge.
     * Must be called on a worker thread.
     */
    public static DevResult runAllowlisted(String commandKey) {
        String key = commandKey == null ? "" : commandKey.trim().toLowerCase(Locale.ROOT);
        if (!isAllowlisted(key)) {
            return new DevResult(false, key, -1, "",
                    "Blocked: '" + key + "' allowlist me nahi hai");
        }
        HttpURLConnection conn = null;
        try {
            JSONObject payload = new JSONObject();
            payload.put("command", key);
            byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);

            conn = (HttpURLConnection) new URL(DEV_BRIDGE_URL).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String raw = readAll(stream);
            JSONObject resp = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            boolean ok = code >= 200 && code < 300 && resp.optBoolean("ok", false);
            int exitCode = resp.optInt("exit_code", ok ? 0 : -1);
            String outText = resp.optString("output", "").trim();
            String errText = resp.optString("error", "").trim();
            return new DevResult(ok, key, exitCode, outText, errText);
        } catch (Exception e) {
            return new DevResult(false, key, -1, "",
                    "Termux dev bridge (127.0.0.1:8766) chal nahi raha. Termux me chalao: python3 brain_bridge.py --dev-server");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
