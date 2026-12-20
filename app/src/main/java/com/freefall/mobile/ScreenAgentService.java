package com.freefall.mobile;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorSpace;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.hardware.HardwareBuffer;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Stardive screen agent.
 *
 * An AccessibilityService that exposes a small agent API on loopback HTTP
 * (127.0.0.1:8765) - no Wi-Fi, no ADB, no root, no Wireless Debugging:
 *
 *   GET  /health   -> service status + dry-run flag
 *   GET  /screen   -> read_screen (visible text/buttons and tap centers)
 *   GET  /voice    -> poll the last queued (non-instant) voice transcript
 *   POST /command  -> {"action": "...", ...}
 *   POST /voice    -> {"text": "..."} instant command or queue for the brain
 *
 * v1.1.0 Actions: read_screen, screenshot, tap_text, tap_xy, tap_id, tap_number,
 * long_press, swipe, scroll_down, scroll_up, scroll_until_found, back, home,
 * recents, notifications, show_numbers, hide_numbers, type_text, press_enter,
 * submit_search, wait, open_app, volume_up, volume_down, mute, flashlight_on,
 * flashlight_off, update_plan, zoom_region, open_deep_link, hand_to_user.
 * Set-of-Mark [1]/[2]/[3] boxes are drawn on outbound screenshots for clickable
 * nodes and tap_id(id) taps the matching box. Post-tap ~400ms screen-diff
 * verification returns [TAP_HAD_NO_EFFECT] when the UI did not change. Every
 * mutating action is checked by SafetyGate; risky/tainted ones return
 * {"needs_confirmation": true} until {"confirm": true}. PointerOverlay animates
 * every executed tap, long-press, focus click and swipe right before dispatch.
 * {"dry_run": true} reports what would happen without touching the screen.
 * Banking/UPI/password screens automatically pause screenshots and hand off.
 */
public class ScreenAgentService extends AccessibilityService {
    private static final String TAG = "StardiveAgent";
    public static final int PORT = 8765;
    public static final String VERSION = "1.3.0";
    public static final int MAX_PLAN_STEPS = 30;
    private static final int MAX_ELEMENTS = 120;
    private static final int MAX_SOM_MARKS = 60;
    private static final long POST_TAP_VERIFY_MS = 400L;
    private static final int MAX_BODY_BYTES = 65536;
    private static final String[] ACTION_LIST = new String[]{
            "read_screen", "screenshot", "tap_text", "tap_xy", "tap_id", "tap_number",
            "human_tap", "human_swipe", "long_press", "swipe", "scroll", "scroll_down",
            "scroll_up", "scroll_until_found",
            "back", "home", "recents", "notifications", "show_numbers",
            "hide_numbers", "type_text", "press_enter", "submit_search", "wait",
            "open_app", "volume_up", "volume_down", "mute", "flashlight_on",
            "flashlight_off", "update_plan", "zoom_region", "open_deep_link",
            "hand_to_user", "open_adfree_browser", "extract_web_elements",
            "click_web_id", "type_web_id"};
    private static final Set<String> ACTIONS =
            new HashSet<>(Arrays.asList(ACTION_LIST));

    private static volatile ScreenAgentService instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private volatile boolean serverRunning;
    private ServerSocket serverSocket;
    private Thread serverThread;

    private static final long BRIDGE_ONLINE_WINDOW_MS = 15000L;
    private final Object voiceLock = new Object();
    private String lastVoiceText = "";
    private long lastVoiceTs = 0L;
    private volatile long lastBridgePollTs = 0L;
    private volatile long lastAccessibilityEventMs = 0L;
    private volatile String lastForegroundPackage = "";
    private volatile JSONArray numberedTargets = new JSONArray();
    private volatile JSONArray somMarks = new JSONArray();
    private volatile JSONArray currentPlan = new JSONArray();
    private volatile int currentPlanProgress = 0;

    public static ScreenAgentService getInstance() {
        return instance;
    }

    /**
     * Timestamp (uptime millis) of the most recent AccessibilityEvent, used by
     * AgentRunner for event-driven UI settle detection instead of blind sleeps.
     */
    public static long getLastEventTimestamp() {
        ScreenAgentService svc = instance;
        return svc == null ? 0L : svc.lastAccessibilityEventMs;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        try {
            SecureVault.getOrCreateLocalToken(this);
        } catch (Exception ignored) {
        }
        try {
            LiveScreenCache.attach(this);
        } catch (Throwable ignored) {
        }
        CoachModeController.syncWithPrefs(this);
        startServer();
        Log.i(TAG, "accessibility service connected");
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        try {
            CoachModeController.getInstance(this).stop();
        } catch (Throwable ignored) {
        }
        try {
            LiveScreenCache.detach();
        } catch (Throwable ignored) {
        }
        stopServer();
        if (instance == this) {
            instance = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        NumberOverlay.hideNow();
        try {
            CoachModeController.getInstance(this).stop();
        } catch (Throwable ignored) {
        }
        try {
            LiveScreenCache.detach();
        } catch (Throwable ignored) {
        }
        stopServer();
        workers.shutdownNow();
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        try {
            long now = SystemClock.uptimeMillis();
            long eventTs = event.getEventTime();
            lastAccessibilityEventMs = (eventTs > 0L && eventTs <= now + 1000L)
                    ? Math.max(lastAccessibilityEventMs, eventTs) : now;
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                CharSequence pkg = event.getPackageName();
                if (pkg != null && pkg.length() > 0) {
                    lastForegroundPackage = pkg.toString();
                }
            }
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                LiveScreenCache.onAccessibilityEvent(this, event);
                if (Prefs.isCoachMode(this)) {
                    CoachModeController.getInstance(this).onUiUpdate();
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onInterrupt() {
        // Nothing held open between calls.
    }

    // Hardware emergency kill switch: 3x Volume Down within 1500ms.
    private static final long KILL_WINDOW_MS = 1500L;
    private long lastVolumeDownMs = 0L;
    private int volumeDownStreak = 0;

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                && event.getAction() == KeyEvent.ACTION_DOWN) {
            if (QuickWriteController.getInstance(this).handleVolumeUpKey(this, event)) {
                return true;
            }
        }
        if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN
                && event.getAction() == KeyEvent.ACTION_DOWN) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastVolumeDownMs <= KILL_WINDOW_MS) {
                volumeDownStreak++;
            } else {
                volumeDownStreak = 1;
            }
            lastVolumeDownMs = now;
            if (volumeDownStreak >= 3) {
                volumeDownStreak = 0;
                lastVolumeDownMs = 0L;
                lastVoiceText = "";
                currentPlan = new JSONArray();
                currentPlanProgress = 0;
                NumberOverlay.hideNow();
                PointerOverlay.hideNow();
                OverlayService.emergencyStopAll();
                return true;
            }
        }
        return super.onKeyEvent(event);
    }

    // ------------------------------------------------------------------ HTTP

    private synchronized void startServer() {
        if (serverRunning) {
            return;
        }
        serverRunning = true;
        serverThread = new Thread(() -> {
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 32);
                serverSocket = ss;
                Log.i(TAG, "agent listening on 127.0.0.1:" + PORT);
                while (!ss.isClosed()) {
                    Socket socket;
                    try {
                        socket = ss.accept();
                    } catch (SocketException e) {
                        break;
                    }
                    workers.execute(() -> handleConnection(socket));
                }
            } catch (Exception e) {
                Log.e(TAG, "agent http server stopped", e);
            } finally {
                serverRunning = false;
            }
        }, "stardive-agent-http");
        serverThread.start();
    }

    private synchronized void stopServer() {
        serverRunning = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(5000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream());

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.trim().isEmpty()) {
                return;
            }
            int contentLength = 0;
            String authHeader = null;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String value = line.substring(colon + 1).trim();
                    if ("content-length".equals(name)) {
                        try {
                            contentLength = Integer.parseInt(value);
                        } catch (NumberFormatException ignored) {
                        }
                    } else if ("authorization".equals(name)) {
                        authHeader = value;
                    }
                }
            }
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeJson(out, 413, err("request body too large"));
                return;
            }
            byte[] bodyBytes = new byte[contentLength];
            int off = 0;
            while (off < contentLength) {
                int n = in.read(bodyBytes, off, contentLength - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            String body = new String(bodyBytes, 0, off, StandardCharsets.UTF_8);

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeJson(out, 400, err("malformed request"));
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }

            JSONObject response;
            int status = 200;
            try {
                if (isProtectedPath(path) && !isAuthorized(authHeader)) {
                    status = 401;
                    response = err("unauthorized: missing or invalid bearer token");
                    response.put("http_status", 401);
                } else if ("GET".equals(method)) {
                    if ("/health".equals(path)) {
                        response = healthJson();
                    } else if ("/screen".equals(path)) {
                        response = readScreen();
                    } else if ("/voice".equals(path)) {
                        response = voicePoll(query);
                    } else if ("/mcp".equals(path)) {
                        if (Prefs.isLocalMcpEnabled(this)) {
                            response = mcpInfoJson();
                        } else {
                            status = 403;
                            response = err("local /mcp is disabled");
                            response.put("enabled", false);
                        }
                    } else if ("/".equals(path)) {
                        response = infoJson();
                    } else {
                        status = 404;
                        response = err("unknown endpoint: " + path);
                    }
                } else if ("POST".equals(method)) {
                    JSONObject req = body.trim().isEmpty() ? new JSONObject() : new JSONObject(body);
                    if ("/command".equals(path)) {
                        response = dispatchCommand(req);
                    } else if ("/voice".equals(path)) {
                        response = handleVoice(req);
                    } else {
                        status = 404;
                        response = err("unknown endpoint: " + path);
                    }
                } else {
                    status = 405;
                    response = err("method not allowed: " + method);
                }
            } catch (JSONException e) {
                status = 400;
                response = err("invalid JSON body: " + e.getMessage());
            } catch (Exception e) {
                Log.e(TAG, "request failed: " + method + " " + path, e);
                status = 500;
                response = err("internal error: " + e.getMessage());
            }
            writeJson(out, status, response);
        } catch (Exception e) {
            Log.w(TAG, "connection error", e);
        }
    }

    private static boolean isProtectedPath(String path) {
        return "/screen".equals(path) || "/command".equals(path) || "/voice".equals(path);
    }

    private boolean isAuthorized(String authHeader) {
        if (authHeader == null) {
            return false;
        }
        String header = authHeader.trim();
        if (header.length() < 7 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String supplied = header.substring(7).trim();
        if (supplied.isEmpty()) {
            return false;
        }
        try {
            String expected = SecureVault.getOrCreateLocalToken(this);
            if (expected == null || expected.isEmpty()) {
                return false;
            }
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    supplied.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buf.write(b);
            }
            if (buf.size() > 8192) {
                break;
            }
        }
        if (b == -1 && buf.size() == 0) {
            return null;
        }
        return buf.toString(StandardCharsets.UTF_8.name());
    }

    private static void writeJson(OutputStream out, int status, JSONObject body) throws Exception {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        String reason;
        switch (status) {
            case 200: reason = "OK"; break;
            case 400: reason = "Bad Request"; break;
            case 401: reason = "Unauthorized"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            case 405: reason = "Method Not Allowed"; break;
            case 413: reason = "Payload Too Large"; break;
            default: reason = "Internal Server Error"; break;
        }
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private JSONObject healthJson() throws JSONException {
        JSONObject o = ok("health");
        o.put("service", "stardive-agent");
        o.put("version", VERSION);
        o.put("accessibility", true);
        o.put("dry_run", Prefs.isDryRun(this));
        o.put("port", PORT);
        o.put("local_mcp", Prefs.isLocalMcpEnabled(this));
        o.put("som_count", somMarks.length());
        o.put("plan_steps", currentPlan.length());
        o.put("gesture_mode", Prefs.getGestureMode(this));
        o.put("live_voice_mode", Prefs.isLiveVoiceMode(this));
        o.put("live_screen_cache", LiveScreenCache.isAttached());
        o.put("live_screen_hash", LiveScreenCache.getScreenHash());
        o.put("coach_mode", Prefs.isCoachMode(this));
        o.put("quick_write", Prefs.isQuickWriteEnabled(this));
        return o;
    }

    private JSONObject infoJson() throws JSONException {
        JSONObject o = healthJson();
        JSONArray actions = new JSONArray();
        for (String a : ACTION_LIST) {
            actions.put(a);
        }
        o.put("actions", actions);
        return o;
    }

    private JSONObject mcpInfoJson() throws JSONException {
        JSONObject o = ok("mcp");
        o.put("enabled", true);
        o.put("server", "stardive");
        o.put("version", VERSION);
        o.put("transport", "loopback-http");
        o.put("url", "http://127.0.0.1:" + PORT);
        o.put("local_mcp", true);
        JSONArray actions = new JSONArray();
        for (String a : ACTION_LIST) {
            actions.put(a);
        }
        o.put("actions", actions);
        JSONArray tools = new JSONArray();
        for (String t : new String[]{"phone_health", "read_screen", "screenshot",
                "tap_text", "tap_xy", "tap_id", "tap_number", "human_tap", "human_swipe",
                "long_press", "swipe", "scroll", "scroll_down", "scroll_up",
                "scroll_until_found", "back", "home",
                "recents", "notifications", "show_numbers", "hide_numbers",
                "type_text", "press_enter", "submit_search", "wait", "open_app",
                "update_plan", "zoom_region", "open_deep_link", "hand_to_user",
                "open_adfree_browser", "extract_web_elements", "click_web_id",
                "type_web_id", "instant_cmd", "decide"}) {
            tools.put(t);
        }
        o.put("tools", tools);
        return o;
    }

    // -------------------------------------------------------------- commands

    /**
     * Runs a command action after the safety gate. Returns needs_confirmation
     * for risky taps/types unless the request has "confirm": true.
     */
    private JSONObject dispatchCommand(JSONObject req) throws Exception {
        String action = req.optString("action", "").trim();
        String text = req.optString("text", req.optString("label", ""));
        String appName = req.optString("app", text);
        boolean dryRun = req.has("dry_run") ? req.optBoolean("dry_run", false) : Prefs.isDryRun(this);
        boolean confirm = req.optBoolean("confirm", false);
        int step = req.optInt("step", 0);
        int maxSteps = req.optInt("max_steps", 0);

        if (action.isEmpty()) {
            return err("missing action");
        }
        if (!ACTIONS.contains(action)) {
            return err("unknown action: " + action + " (allowed: " + ACTIONS + ")");
        }
        if (Prefs.isCoachMode(this) && isCoachBlockedAction(action)) {
            return coachBlockedJson(action);
        }
        applyNormalizedCoordinateRequest(req, action);

        boolean tainted = req.optBoolean("tainted", false);
        JSONObject numberTarget = null;
        int number = -1;
        if ("tap_number".equals(action)) {
            number = req.optInt("number", -1);
            if (number <= 0) {
                String rawNumber = req.optString("text", "").trim();
                try {
                    number = Integer.parseInt(rawNumber);
                } catch (Exception ignored) {
                    number = -1;
                }
            }
            if (number <= 0) {
                return err("tap_number requires a positive number (say \"show numbers\" first)");
            }
            numberTarget = findNumberedTarget(number);
            if (numberTarget == null) {
                return err("number #" + number + " is not on screen; say \"show numbers\" first");
            }
            text = numberTarget.optString("label", "");
        }

        JSONObject somTarget = null;
        int somId = -1;
        if ("tap_id".equals(action)) {
            somId = req.optInt("id", req.optInt("target_id",
                    req.optInt("number", -1)));
            if (somId <= 0) {
                String rawId = req.optString("text", req.optString("target", "")).trim();
                rawId = rawId.replaceAll("[^0-9]", "");
                try {
                    somId = Integer.parseInt(rawId);
                } catch (Exception ignored) {
                    somId = -1;
                }
            }
            if (somId <= 0) {
                return err("tap_id requires a positive Set-of-Mark id (from a fresh screenshot or read_screen)");
            }
            somTarget = resolveSomTarget(somId);
            if (somTarget == null) {
                return err("Set-of-Mark id [" + somId + "] is not on screen; take a fresh screenshot or read_screen first");
            }
            text = somTarget.optString("label", "");
        }

        if ("hand_to_user".equals(action)) {
            return handToUserJson(req.optString("reason",
                    "password/OTP/banking or sensitive step requires the user"));
        }

        // Mid-task "wo nahi" correction blacklist: never tap rejected targets.
        JSONArray rejectedTargets = req.optJSONArray("rejected_targets");
        if (rejectedTargets != null && !text.trim().isEmpty()
                && ("tap_text".equals(action) || "tap_id".equals(action))) {
            for (int i = 0; i < rejectedTargets.length(); i++) {
                String rejected = rejectedTargets.optString(i, "").trim();
                if (!rejected.isEmpty() && (rejected.equalsIgnoreCase(text.trim())
                        || text.toLowerCase(Locale.ROOT).contains(rejected.toLowerCase(Locale.ROOT))
                        || rejected.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)))) {
                    JSONObject o = err("[TAP_REJECTED] target rejected by user correction: "
                            + SafetyGate.shortText(text));
                    o.put("rejected", true);
                    o.put("action", action);
                    o.put("text", text);
                    return o;
                }
            }
        }

        boolean mutating = isMutatingAction(action);
        if (mutating && isProtectedScreenActive()) {
            return handToUserJson("protected banking/UPI/password screen");
        }
        if (mutating && ("tap_text".equals(action) || "tap_id".equals(action)
                || "type_text".equals(action) || "type_web_id".equals(action))
                && SafetyGate.isSensitiveLabel(text)) {
            return handToUserJson("password/OTP/banking requires the user");
        }

        String risk = ("tap_number".equals(action) || "tap_id".equals(action))
                ? SafetyGate.riskReason("tap_text", text)
                : SafetyGate.riskReason("type_web_id".equals(action) ? "type_text" : action, text);
        if (risk == null && ("tap_xy".equals(action) || "human_tap".equals(action))
                && req.has("x") && req.has("y")) {
            // A coordinate tap on a risky button ("Pay now", "Delete") must ask too.
            int px = req.optInt("x", -1);
            int py = req.optInt("y", -1);
            if (px >= 0 && py >= 0) {
                String under = labelAtPoint(px, py);
                if (under != null && !under.isEmpty()) {
                    String coordinateRisk = SafetyGate.riskReason("tap_text", under);
                    if (coordinateRisk != null) {
                        risk = coordinateRisk;
                        text = under;
                    }
                }
            }
        }
        String taintedReason = tainted && !isReadOnlyAction(action)
                ? "tainted action requires confirmation before Send/Post/Delete or other side effects"
                : null;
        if ((risk != null || taintedReason != null) && !confirm) {
            String reason = risk != null ? risk : taintedReason;
            JSONObject o = err("confirmation required: " + reason);
            o.put("needs_confirmation", true);
            o.put("action", action);
            o.put("text", text);
            o.put("reason", reason);
            o.put("dry_run", dryRun);
            if (tainted) {
                o.put("tainted", true);
            }
            if ("tap_xy".equals(action) || "human_tap".equals(action)) {
                o.put("x", req.optInt("x", -1));
                o.put("y", req.optInt("y", -1));
            } else if ("tap_number".equals(action) && numberTarget != null) {
                o.put("number", number);
                o.put("x", numberTarget.optInt("cx", -1));
                o.put("y", numberTarget.optInt("cy", -1));
            } else if ("tap_id".equals(action) && somTarget != null) {
                o.put("id", somId);
                o.put("x", somTarget.optInt("cx", -1));
                o.put("y", somTarget.optInt("cy", -1));
            }
            return o;
        }

        if (dryRun) {
            JSONObject o = ok(action);
            o.put("dry_run", true);
            o.put("would_run", describe(action, req));
            if (risk != null) {
                o.put("confirmed", true);
            }
            return o;
        }

        String beforeSignature = isTapLikeAction(action) ? screenSignature() : null;
        JSONObject out;
        switch (action) {
            case "batch_actions":
                return handleBatchActions(req);
            case "read_screen":
                return readScreen();
            case "screenshot": {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                    return err("screenshot requires Android 9+ (GLOBAL_ACTION_TAKE_SCREENSHOT)");
                }
                out = doGlobal("screenshot", GLOBAL_ACTION_TAKE_SCREENSHOT);
                break;
            }
            case "tap_text":
                out = doTapText(text, pointerLabel(step, maxSteps,
                        "Tap: " + SafetyGate.shortText(text)));
                break;
            case "tap_id": {
                int x = somTarget.optInt("cx", -1);
                int y = somTarget.optInt("cy", -1);
                String label = somTarget.optString("label", "");
                if (x < 0 || y < 0) {
                    return err("Set-of-Mark element [" + somId + "] has no on-screen bounds");
                }
                boolean done = dispatchTapBlocking(x, y, pointerLabel(step, maxSteps,
                        "Tap [" + somId + "]: " + SafetyGate.shortText(label)));
                out = ok("tap_id");
                out.put("id", somId);
                out.put("matched", label);
                out.put("x", x);
                out.put("y", y);
                out.put("method", "gesture");
                out.put("som", true);
                if (!done) {
                    out.put("ok", false);
                    out.put("error", "gesture was not completed");
                }
                break;
            }
            case "tap_number": {
                int x = numberTarget.optInt("cx", -1);
                int y = numberTarget.optInt("cy", -1);
                String label = numberTarget.optString("label", "");
                NumberOverlay.hide(this);
                numberedTargets = new JSONArray();
                if (x < 0 || y < 0) {
                    return err("numbered element #" + number + " has no on-screen bounds");
                }
                boolean done = dispatchTapBlocking(x, y, pointerLabel(step, maxSteps,
                        "Tap #" + number + ": " + SafetyGate.shortText(label)));
                out = ok("tap_number");
                out.put("number", number);
                out.put("matched", label);
                out.put("x", x);
                out.put("y", y);
                out.put("method", "gesture");
                out.put("numbers_hidden", true);
                if (!done) {
                    out.put("ok", false);
                    out.put("error", "gesture was not completed");
                }
                break;
            }
            case "tap_xy": {
                if (!req.has("x") || !req.has("y")) {
                    return err("tap_xy requires integer x and y");
                }
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                if (x < 0 || y < 0 || x > 20000 || y > 20000) {
                    return err("tap_xy coordinates out of range");
                }
                boolean done = dispatchTapBlocking(x, y, pointerLabel(step, maxSteps,
                        "Tap (" + x + "," + y + ")"));
                out = ok("tap_xy");
                out.put("x", x);
                out.put("y", y);
                out.put("method", "gesture");
                out.put("gesture_mode", Prefs.getGestureMode(this));
                if (!done) {
                    out.put("ok", false);
                    out.put("error", "gesture was not completed");
                }
                break;
            }
            case "human_tap": {
                if (!req.has("x") || !req.has("y")) {
                    return err("human_tap requires integer x and y");
                }
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                if (x < 0 || y < 0 || x > 20000 || y > 20000) {
                    return err("human_tap coordinates out of range");
                }
                String mode = HumanGestureEngine.normalizeMode(
                        req.optString("mode", Prefs.getGestureMode(this)));
                boolean done = dispatchTapBlocking(x, y, pointerLabel(step, maxSteps,
                        "Human tap (" + x + "," + y + ")"), mode);
                out = ok("human_tap");
                out.put("x", x);
                out.put("y", y);
                out.put("method", "gesture");
                out.put("human_gesture", true);
                out.put("gesture_mode", mode);
                if (!done) {
                    out.put("ok", false);
                    out.put("error", "gesture was not completed");
                }
                break;
            }
            case "swipe": {
                out = doSwipe(req, pointerLabel(step, maxSteps,
                        "Swipe (" + req.optInt("x1") + "," + req.optInt("y1")
                                + ") -> (" + req.optInt("x2") + "," + req.optInt("y2") + ")"),
                        Prefs.getGestureMode(this), false);
                break;
            }
            case "human_swipe": {
                String mode = HumanGestureEngine.normalizeMode(
                        req.optString("mode", Prefs.getGestureMode(this)));
                out = doSwipe(req, pointerLabel(step, maxSteps,
                        "Human swipe (" + req.optInt("x1") + "," + req.optInt("y1")
                                + ") -> (" + req.optInt("x2") + "," + req.optInt("y2") + ")"),
                        mode, true);
                break;
            }
            case "scroll": {
                String direction = req.optString("direction", "down").trim().toLowerCase(Locale.ROOT);
                boolean down = !"up".equals(direction);
                out = doScroll(down, pointerLabel(step, maxSteps,
                        down ? "Swipe: Scroll down" : "Swipe: Scroll up"));
                break;
            }
            case "long_press": {
                if (!req.has("x") || !req.has("y")) {
                    return err("long_press requires integer x and y");
                }
                int x = req.optInt("x", -1);
                int y = req.optInt("y", -1);
                if (x < 0 || y < 0 || x > 20000 || y > 20000) {
                    return err("long_press coordinates out of range");
                }
                int durationMs = Math.max(450, Math.min(2000,
                        req.optInt("duration_ms", req.optInt("ms", 700))));
                boolean done = dispatchLongPressBlocking(x, y, durationMs,
                        pointerLabel(step, maxSteps, "Hold (" + x + "," + y + ")"));
                out = ok("long_press");
                out.put("x", x);
                out.put("y", y);
                out.put("duration_ms", durationMs);
                out.put("method", "gesture");
                if (!done) {
                    out.put("ok", false);
                    out.put("error", "gesture was not completed");
                }
                break;
            }
            case "scroll_down":
                out = doScroll(true, pointerLabel(step, maxSteps, "Swipe: Scroll down"));
                break;
            case "scroll_up":
                out = doScroll(false, pointerLabel(step, maxSteps, "Swipe: Scroll up"));
                break;
            case "scroll_until_found":
                out = doScrollUntilFound(text, step, maxSteps);
                break;
            case "back":
                out = doGlobal("back", GLOBAL_ACTION_BACK);
                break;
            case "home":
                out = doGlobal("home", GLOBAL_ACTION_HOME);
                break;
            case "recents":
                out = doGlobal("recents", GLOBAL_ACTION_RECENTS);
                break;
            case "notifications":
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    return err("notifications requires Android 12+ (GLOBAL_ACTION_NOTIFICATIONS)");
                }
                out = doGlobal("notifications", GLOBAL_ACTION_NOTIFICATIONS);
                break;
            case "show_numbers":
                out = doShowNumbers();
                break;
            case "hide_numbers":
                out = doHideNumbers();
                break;
            case "volume_up":
                out = doVolume(true);
                break;
            case "volume_down":
                out = doVolume(false);
                break;
            case "mute":
                out = doMute();
                break;
            case "flashlight_on":
                out = doTorch(true);
                break;
            case "flashlight_off":
                out = doTorch(false);
                break;
            case "type_text": {
                String cleanedText = cleanForTyping(text);
                out = doTypeText(cleanedText, pointerLabel(step, maxSteps,
                        "Type: " + SafetyGate.shortText(cleanedText)));
                if (!cleanedText.equals(text)) {
                    out.put("cleaned_text", cleanedText);
                    out.put("search_query_extracted", true);
                }
                break;
            }
            case "press_enter":
            case "submit_search": {
                out = doPressEnter(action, pointerLabel(step, maxSteps,
                        "press_enter".equals(action) ? "Enter / Search" : "Submit Search"));
                break;
            }
            case "wait": {
                out = doWait(req);
                break;
            }
            case "open_app": {
                out = doOpenApp(appName);
                break;
            }
            case "update_plan": {
                out = doUpdatePlan(req, step);
                break;
            }
            case "zoom_region": {
                if (isProtectedScreenActive()) {
                    return handToUserJson("protected banking/UPI/password screen");
                }
                out = doZoomRegion(req);
                break;
            }
            case "open_deep_link": {
                out = doOpenDeepLink(req);
                break;
            }
            case "hand_to_user": {
                out = handToUserJson(req.optString("reason",
                        "password/OTP/banking or sensitive step requires the user"));
                break;
            }
            case "open_adfree_browser": {
                out = doOpenAdFreeBrowser(req);
                break;
            }
            case "extract_web_elements": {
                out = doExtractWebElements();
                break;
            }
            case "click_web_id": {
                out = doClickWebId(req);
                break;
            }
            case "type_web_id": {
                out = doTypeWebId(req);
                break;
            }
            default:
                return err("unknown action: " + action);
        }
        if (risk != null) {
            out.put("confirmed", true);
        }
        if (tainted) {
            out.put("tainted", true);
        }
        if (req.optBoolean("visual_fallback", false)) {
            out.put("visual_fallback", true);
        }
        if (req.optBoolean("normalized_1000", false)) {
            out.put("normalized_1000", true);
        }
        if (beforeSignature != null && out.optBoolean("ok", false)) {
            markTapEffect(beforeSignature, out);
        }
        return out;
    }

    private void applyNormalizedCoordinateRequest(JSONObject req, String action) {
        if (req == null) {
            return;
        }
        boolean normalized = req.optBoolean("normalized_1000", false)
                || GuiCoordinateParser.isNormalizedSpace(req);
        if (!normalized) {
            return;
        }
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int sw = Math.max(1, dm.widthPixels);
            int sh = Math.max(1, dm.heightPixels);
            if ("tap_xy".equals(action) || "human_tap".equals(action)
                    || "long_press".equals(action)) {
                if (req.has("x") && req.has("y")) {
                    int[] px = GuiCoordinateParser.normalizedToPixels(
                            req.optDouble("x", 0), req.optDouble("y", 0), sw, sh);
                    req.put("x", px[0]);
                    req.put("y", px[1]);
                    req.put("visual_fallback", true);
                }
            } else if ("swipe".equals(action) || "human_swipe".equals(action)) {
                for (String[] pair : new String[][]{{"x1", "y1"}, {"x2", "y2"}}) {
                    if (req.has(pair[0]) && req.has(pair[1])) {
                        int[] px = GuiCoordinateParser.normalizedToPixels(
                                req.optDouble(pair[0], 0), req.optDouble(pair[1], 0), sw, sh);
                        req.put(pair[0], px[0]);
                        req.put(pair[1], px[1]);
                    }
                }
                req.put("visual_fallback", true);
            }
        } catch (Exception ignored) {
        }
    }

    /** Strict watch-only observation actions allowed while Coach Mode is ON. */
    private static final Set<String> COACH_OBSERVE_ACTIONS = new HashSet<>(Arrays.asList(
            "read_screen", "screenshot", "wait", "zoom_region", "update_plan",
            "extract_web_elements", "show_numbers", "hide_numbers", "hand_to_user"));

    /** True for every touch/gesture/click/type/navigation action blocked in Coach Mode. */
    public static boolean isCoachBlockedAction(String action) {
        return action == null || action.trim().isEmpty()
                || !COACH_OBSERVE_ACTIONS.contains(action.trim());
    }

    private static JSONObject coachBlockedJson(String action) throws JSONException {
        JSONObject o = err("coach mode is watch-only: " + action
                + " blocked (zero touch/gesture/click/type actions)");
        o.put("action", action);
        o.put("blocked", true);
        o.put("coach_blocked", true);
        o.put("watch_only", true);
        return o;
    }

    public static final int MAX_BATCH_STEPS = 5;
    private static final long BATCH_SETTLE_MS = 160L;
    private static final Set<String> BATCH_ALLOWED_ACTIONS = new HashSet<>(Arrays.asList(
            "tap_id", "tap_text", "tap_xy", "human_tap", "type_text",
            "press_enter", "submit_search", "scroll", "scroll_down", "scroll_up",
            "back", "wait"));

    private JSONObject handleBatchActions(JSONObject req) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("batch_actions");
        }
        JSONArray steps = req.optJSONArray("steps");
        if (steps == null || steps.length() == 0) {
            return err("batch_actions requires non-empty steps array");
        }
        if (steps.length() > MAX_BATCH_STEPS) {
            return err("batch_actions capped at " + MAX_BATCH_STEPS + " steps");
        }
        boolean dryRun = req.optBoolean("dry_run", false);
        boolean confirm = req.optBoolean("confirm", false);
        JSONArray results = new JSONArray();
        int completed = 0;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject rawStep = steps.optJSONObject(i);
            if (rawStep == null) {
                continue;
            }
            String subAction = rawStep.optString("action", "").trim();
            if (!BATCH_ALLOWED_ACTIONS.contains(subAction)) {
                JSONObject out = err("batch_actions disallows step action: " + subAction);
                out.put("action", "batch_actions");
                out.put("completed_steps", completed);
                out.put("total_steps", steps.length());
                out.put("results", results);
                return out;
            }
            JSONObject subReq = new JSONObject(rawStep.toString());
            subReq.put("dry_run", dryRun);
            subReq.put("confirm", confirm);
            JSONObject subResp = dispatchCommand(subReq);
            results.put(subResp);
            if (subResp.optBoolean("needs_confirmation", false)
                    || subResp.optBoolean("blocked", false)
                    || subResp.optBoolean("hand_to_user", false)) {
                subResp.put("batch_aborted_at", i);
                subResp.put("completed_steps", completed);
                subResp.put("total_steps", steps.length());
                return subResp;
            }
            if (!subResp.optBoolean("ok", false)) {
                JSONObject fail = err(subResp.optString("error", "batch step failed at #" + (i + 1)));
                fail.put("action", "batch_actions");
                fail.put("completed_steps", completed);
                fail.put("total_steps", steps.length());
                fail.put("failed_step", i);
                fail.put("results", results);
                return fail;
            }
            completed++;
            if (i + 1 < steps.length()) {
                try {
                    Thread.sleep(BATCH_SETTLE_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        JSONObject out = ok("batch_actions");
        out.put("completed_steps", completed);
        out.put("total_steps", steps.length());
        out.put("results", results);
        return out;
    }

    private static boolean isTapLikeAction(String action) {
        return "tap_text".equals(action) || "tap_id".equals(action)
                || "tap_xy".equals(action) || "human_tap".equals(action)
                || "tap_number".equals(action)
                || "long_press".equals(action);
    }

    private static boolean isReadOnlyAction(String action) {
        return "read_screen".equals(action) || "screenshot".equals(action)
                || "show_numbers".equals(action) || "wait".equals(action)
                || "update_plan".equals(action) || "zoom_region".equals(action)
                || "back".equals(action) || "home".equals(action)
                || "recents".equals(action) || "notifications".equals(action)
                || "extract_web_elements".equals(action);
    }

    private static boolean isMutatingAction(String action) {
        if (isReadOnlyAction(action) || "hide_numbers".equals(action)
                || "mute".equals(action) || "volume_up".equals(action)
                || "volume_down".equals(action) || "flashlight_on".equals(action)
                || "flashlight_off".equals(action) || "hand_to_user".equals(action)) {
            return false;
        }
        return true;
    }

    private void markTapEffect(String beforeSignature, JSONObject out) {
        try {
            Thread.sleep(POST_TAP_VERIFY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String afterSignature = screenSignature();
        try {
            if (ScreenJournal.unchanged(beforeSignature, afterSignature)) {
                out.put("tap_had_no_effect", true);
                out.put("warning", "[TAP_HAD_NO_EFFECT]");
            } else if (!afterSignature.isEmpty()) {
                out.put("screen_changed", true);
            }
        } catch (Exception ignored) {
        }
    }

    private JSONObject handToUserJson(String reason) throws JSONException {
        JSONObject o = ok("hand_to_user");
        o.put("hand_to_user", true);
        o.put("paused", true);
        o.put("reason", reason == null || reason.trim().isEmpty()
                ? "requires the user" : reason.trim());
        o.put("message", "Stardive paused: please complete this sensitive step yourself.");
        return o;
    }

    private static String cleanForTyping(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.trim();
        if (t.isEmpty()) {
            return "";
        }
        String lower = t.toLowerCase(Locale.ROOT);
        boolean searchLike = lower.contains("search") || lower.contains("dhundo")
                || lower.contains("dhoondo") || lower.contains("khojo") || lower.contains("khoj")
                || lower.contains("find") || lower.contains("look up") || lower.contains("lookup")
                || lower.contains("dikhao") || lower.contains("dikha") || lower.contains("kholo")
                || lower.contains("jaakar") || lower.contains("jaake")
                || lower.contains("youtube") || lower.contains("google")
                || lower.contains("chrome") || lower.contains("browser");
        if (!searchLike) {
            return t;
        }
        String cleaned = SearchQueryExtractor.cleanForType(t);
        return cleaned == null || cleaned.trim().isEmpty() ? t : cleaned;
    }

    private JSONObject doUpdatePlan(JSONObject req, int step) throws JSONException {
        JSONArray steps = req.optJSONArray("steps");
        if (steps == null) {
            steps = req.optJSONArray("plan");
        }
        if (steps == null) {
            steps = req.optJSONArray("checklist");
        }
        if (steps == null) {
            String raw = req.optString("text", req.optString("plan_text", ""));
            steps = new JSONArray();
            if (!raw.trim().isEmpty()) {
                for (String line : raw.split("\\r?\\n")) {
                    String trimmed = line.trim().replaceFirst("^[-*\\d.()\\s]+", "").trim();
                    if (!trimmed.isEmpty()) {
                        steps.put(trimmed);
                    }
                }
            }
        }
        JSONArray stored = new JSONArray();
        for (int i = 0; i < steps.length() && i < MAX_PLAN_STEPS; i++) {
            String item = steps.optString(i, "").trim();
            if (!item.isEmpty()) {
                stored.put(clip(item, 160));
            }
        }
        currentPlan = stored;
        int progress = Math.max(0, Math.min(stored.length(),
                req.optInt("current_step", req.optInt("progress", step))));
        currentPlanProgress = progress;
        JSONObject o = ok("update_plan");
        o.put("steps", stored);
        o.put("count", stored.length());
        o.put("max_steps", MAX_PLAN_STEPS);
        o.put("current_step", progress);
        return o;
    }

    private JSONObject doOpenAdFreeBrowser(JSONObject req) throws JSONException {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("open_adfree_browser");
        }
        String url = req.optString("url", req.optString("uri", req.optString("text", ""))).trim();
        if (url.isEmpty()) {
            return err("open_adfree_browser requires a url");
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            url = "https://" + url;
        }
        try {
            AdFreeAiBrowserActivity.open(this, url);
        } catch (Exception e) {
            return err("could not open ad-free browser: " + e.getMessage());
        }
        JSONObject o = ok("open_adfree_browser");
        o.put("url", url);
        o.put("ad_blocker", true);
        return o;
    }

    private JSONObject doExtractWebElements() throws JSONException {
        String raw = AdFreeAiBrowserActivity.extractWebElementsSync();
        return parseBrowserResult("extract_web_elements", raw);
    }

    private JSONObject doClickWebId(JSONObject req) throws JSONException {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("click_web_id");
        }
        int id = req.optInt("id", req.optInt("number", -1));
        if (id <= 0) {
            String raw = req.optString("text", req.optString("target", "")).replaceAll("[^0-9]", "");
            try {
                id = Integer.parseInt(raw);
            } catch (Exception ignored) {
                id = -1;
            }
        }
        if (id <= 0) {
            return err("click_web_id requires a positive id from extract_web_elements");
        }
        String raw = AdFreeAiBrowserActivity.clickWebIdSync(id);
        JSONObject parsed = parseBrowserResult("click_web_id", raw);
        parsed.put("id", id);
        return parsed;
    }

    private JSONObject doTypeWebId(JSONObject req) throws JSONException {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("type_web_id");
        }
        int id = req.optInt("id", req.optInt("number", -1));
        if (id <= 0) {
            String raw = req.optString("target", "").replaceAll("[^0-9]", "");
            try {
                id = Integer.parseInt(raw);
            } catch (Exception ignored) {
                id = -1;
            }
        }
        String text = req.optString("text", req.optString("value", ""));
        if (id <= 0) {
            return err("type_web_id requires a positive id from extract_web_elements");
        }
        if (text == null || text.isEmpty()) {
            return err("type_web_id requires text");
        }
        String raw = AdFreeAiBrowserActivity.typeWebIdSync(id, text);
        JSONObject parsed = parseBrowserResult("type_web_id", raw);
        parsed.put("id", id);
        return parsed;
    }

    private JSONObject parseBrowserResult(String action, String raw) throws JSONException {
        if (raw == null || raw.trim().isEmpty()) {
            return err("ad-free browser returned an empty response");
        }
        JSONObject parsed;
        try {
            parsed = new JSONObject(raw);
        } catch (Exception e) {
            JSONObject o = ok(action);
            o.put("result", raw);
            return o;
        }
        if (!parsed.optBoolean("ok", false)) {
            return err(parsed.optString("error", "browser action failed"));
        }
        parsed.put("action", action);
        return parsed;
    }

    private JSONObject doOpenDeepLink(JSONObject req) throws JSONException {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("open_deep_link");
        }
        String raw = req.optString("uri", req.optString("url", req.optString("text", ""))).trim();
        if (raw.isEmpty()) {
            return err("open_deep_link requires a uri");
        }
        Uri parsed;
        try {
            parsed = Uri.parse(raw);
        } catch (Exception e) {
            return err("invalid deep link uri: " + e.getMessage());
        }
        String scheme = parsed.getScheme();
        if (scheme == null || scheme.trim().isEmpty()) {
            return err("open_deep_link requires a uri with a scheme (https://, mailto:, tel:, ...)");
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if ("file".equals(lowerScheme) || "javascript".equals(lowerScheme)
                || "content".equals(lowerScheme)) {
            return err("deep link scheme not allowed: " + scheme);
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, parsed);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            JSONObject o = err("could not open deep link: " + e.getMessage());
            o.put("uri", raw);
            return o;
        }
        JSONObject o = ok("open_deep_link");
        o.put("uri", raw);
        o.put("scheme", scheme);
        o.put("method", "Intent");
        return o;
    }

    private JSONArray collectSoMMarksFromRoot() {
        JSONArray marks = new JSONArray();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            somMarks = marks;
            return marks;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = Math.max(1, dm.widthPixels);
        int screenH = Math.max(1, dm.heightPixels);
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        int id = 0;
        Set<String> seenBounds = new HashSet<>();
        while (!queue.isEmpty() && visited < 4000 && id < MAX_SOM_MARKS) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            try {
                int childCount = n.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
                if (!n.isClickable() || !n.isEnabled() || !n.isVisibleToUser()) {
                    continue;
                }
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() < 12 || r.height() < 12 || r.right <= 0 || r.bottom <= 0
                        || r.left >= screenW || r.top >= screenH) {
                    continue;
                }
                String key = r.left + "," + r.top + "," + r.right + "," + r.bottom;
                if (!seenBounds.add(key)) {
                    continue;
                }
                id++;
                String label = nodeLabel(n);
                if (label.isEmpty()) {
                    label = safe(n.getViewIdResourceName());
                }
                if (label.isEmpty()) {
                    label = simpleClass(safe(n.getClassName()));
                }
                JSONObject mark = new JSONObject();
                mark.put("id", id);
                mark.put("label", clip(label, 80));
                mark.put("cx", r.centerX());
                mark.put("cy", r.centerY());
                mark.put("x", r.left);
                mark.put("y", r.top);
                mark.put("w", r.width());
                mark.put("h", r.height());
                marks.put(mark);
            } catch (Exception ignored) {
            }
        }
        somMarks = marks;
        return marks;
    }

    private JSONObject resolveSomTarget(int id) {
        return onMain(() -> {
            JSONArray marks = collectSoMMarksFromRoot();
            for (int i = 0; i < marks.length(); i++) {
                JSONObject mark = marks.optJSONObject(i);
                if (mark != null && mark.optInt("id", -1) == id) {
                    return mark;
                }
            }
            return null;
        }, null);
    }

    private JSONObject doZoomRegion(JSONObject req) throws JSONException {
        if (!req.has("x1") || !req.has("y1") || !req.has("x2") || !req.has("y2")) {
            return err("zoom_region requires integer x1, y1, x2, y2");
        }
        int x1 = req.optInt("x1", -1);
        int y1 = req.optInt("y1", -1);
        int x2 = req.optInt("x2", -1);
        int y2 = req.optInt("y2", -1);
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0 || x1 > 20000 || x2 > 20000
                || y1 > 20000 || y2 > 20000) {
            return err("zoom_region coordinates out of range");
        }
        int left = Math.min(x1, x2);
        int top = Math.min(y1, y2);
        int right = Math.max(x1, x2);
        int bottom = Math.max(y1, y2);
        if (right - left < 8 || bottom - top < 8) {
            return err("zoom_region area is too small (need at least 8x8)");
        }
        JSONObject image = captureZoomRegion(left, top, right, bottom);
        if (!image.optBoolean("ok", false)) {
            image.put("action", "zoom_region");
            return image;
        }
        image.put("action", "zoom_region");
        image.put("zoom", 2);
        image.put("region", new JSONArray().put(left).put(top).put(right).put(bottom));
        return image;
    }

    private String describe(String action, JSONObject req) {
        switch (action) {
            case "tap_text":
                return "tap element with text \"" + req.optString("text", req.optString("label", "")) + "\"";
            case "tap_xy":
                return "tap at (" + req.optInt("x") + ", " + req.optInt("y") + ")";
            case "type_text":
                return "type \"" + SafetyGate.shortText(req.optString("text", "")) + "\"";
            case "press_enter":
            case "submit_search":
                return "press the keyboard enter/search key";
            case "wait":
                return "wait " + describeWaitMs(req) + "ms";
            case "long_press":
                return "long-press at (" + req.optInt("x") + ", " + req.optInt("y") + ")";
            case "human_tap":
                return "human-like tap at (" + req.optInt("x") + ", " + req.optInt("y") + ")";
            case "human_swipe":
                return "human-like swipe from (" + req.optInt("x1") + "," + req.optInt("y1")
                        + ") to (" + req.optInt("x2") + "," + req.optInt("y2") + ")";
            case "swipe":
                return "swipe from (" + req.optInt("x1") + "," + req.optInt("y1")
                        + ") to (" + req.optInt("x2") + "," + req.optInt("y2") + ")";
            case "scroll":
                return "scroll " + ("up".equalsIgnoreCase(req.optString("direction", "down"))
                        ? "up" : "down");
            case "open_app":
                return "open app \"" + req.optString("app", req.optString("text", "")) + "\"";
            case "read_screen":
                return "read visible screen elements";
            case "screenshot":
                return "take a screenshot";
            case "scroll_down":
            case "scroll_up":
                return "scroll " + (action.endsWith("down") ? "down" : "up");
            case "scroll_until_found":
                return "scroll until \"" + req.optString("text", "") + "\" is visible";
            case "tap_number":
                return "tap numbered element #" + req.optInt("number", 0);
            case "tap_id":
                return "tap Set-of-Mark element [" + req.optInt("id", 0) + "]";
            case "update_plan":
                return "update the agent self-checklist";
            case "zoom_region":
                return "zoom into region (" + req.optInt("x1") + "," + req.optInt("y1")
                        + ")-(" + req.optInt("x2") + "," + req.optInt("y2") + ")";
            case "open_deep_link":
                return "open deep link \"" + req.optString("uri",
                        req.optString("url", req.optString("text", ""))) + "\"";
            case "hand_to_user":
                return "pause and hand control to the user";
            case "show_numbers":
                return "show numbered badges on clickable elements";
            case "hide_numbers":
                return "hide numbered badges";
            case "volume_up":
            case "volume_down":
                return "adjust media volume " + (action.endsWith("up") ? "up" : "down");
            case "mute":
                return "mute media volume";
            case "flashlight_on":
            case "flashlight_off":
                return "turn the flashlight " + (action.endsWith("on") ? "on" : "off");
            case "notifications":
                return "open the notification shade";
            case "batch_actions": {
                JSONArray st = req.optJSONArray("steps");
                int n = st == null ? 0 : st.length();
                return "execute " + n + " batched actions";
            }
            default:
                return action;
        }
    }

    private JSONObject handleVoice(JSONObject req) throws Exception {
        String text = req.optString("text", "").trim();
        if (text.isEmpty()) {
            return err("missing text");
        }
        JSONObject parsed = InstantCommands.parse(text);
        if (parsed != null) {
            String parsedAction = parsed.getString("action");
            JSONObject p = parsed.getJSONObject("params");
            if ("start_dictation".equals(parsedAction) || "stop_dictation".equals(parsedAction)) {
                JSONObject o = ok(parsedAction);
                o.put("dictation", "start_dictation".equals(parsedAction));
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            if ("define_macro".equals(parsedAction)) {
                JSONObject saved = VoiceMacros.save(this,
                        p.optString("name", ""), p.optString("goal", ""));
                JSONObject o = saved == null
                        ? err("could not save macro")
                        : ok("define_macro");
                if (saved != null) {
                    o.put("name", saved.optString("name", ""));
                    o.put("goal", saved.optString("goal", ""));
                }
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            if ("study_note".equals(parsedAction)) {
                StudyNotes.Result result = StudyNotes.appendNote(this,
                        p.optString("text", ""));
                JSONObject o = result.ok ? ok("study_note") : err(result.error);
                o.put("path", result.path);
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            if ("study_mode_on".equals(parsedAction) || "study_mode_off".equals(parsedAction)) {
                boolean on = "study_mode_on".equals(parsedAction);
                Prefs.setStudyMode(this, on);
                JSONObject o = ok(parsedAction);
                o.put("study_mode", on);
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            if ("set_gesture_mode".equals(parsedAction)) {
                String mode = HumanGestureEngine.normalizeMode(p.optString("mode", ""));
                Prefs.setGestureMode(this, mode);
                JSONObject o = ok("set_gesture_mode");
                o.put("gesture_mode", mode);
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            if ("set_live_mode".equals(parsedAction)) {
                boolean on = p.optBoolean("enabled", true);
                Prefs.setLiveVoiceMode(this, on);
                JSONObject o = ok("set_live_mode");
                o.put("live_voice_mode", on);
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            if ("delete_macro".equals(parsedAction) || "run_macro".equals(parsedAction)) {
                String macroName = p.optString("name", "");
                if ("delete_macro".equals(parsedAction)) {
                    boolean deleted = VoiceMacros.delete(this, macroName);
                    JSONObject o = deleted ? ok("delete_macro") : err("macro not found");
                    o.put("name", macroName);
                    o.put("deleted", deleted);
                    o.put("transcript", text);
                    o.put("instant", true);
                    return o;
                }
                JSONObject o = ok(parsedAction);
                o.put("name", macroName);
                o.put("local", true);
                JSONObject plan = VoiceMacros.planFor(this, macroName);
                if (plan != null) {
                    o.put("plan", plan);
                }
                o.put("transcript", text);
                o.put("instant", true);
                return o;
            }
            JSONObject cmd = new JSONObject();
            cmd.put("action", parsedAction);
            Iterator<String> keys = p.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                cmd.put(k, p.get(k));
            }
            JSONObject out = dispatchCommand(cmd);
            out.put("transcript", text);
            out.put("instant", true);
            return out;
        }
        rememberVoice(text);
        JSONObject o = ok("voice");
        o.put("queued", true);
        o.put("bridge_online", isBridgeOnline());
        o.put("transcript", text);
        o.put("detail", "not an instant command; queued for the Termux brain bridge");
        return o;
    }

    private boolean isBridgeOnline() {
        long last = lastBridgePollTs;
        return last > 0L && System.currentTimeMillis() - last <= BRIDGE_ONLINE_WINDOW_MS;
    }

    /** Label of the topmost/smallest labelled element containing (x, y), if any. */
    private String labelAtPoint(int x, int y) {
        return onMain(() -> findLabelAtPoint(x, y), null);
    }

    private String findLabelAtPoint(int x, int y) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return null;
        }
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        String best = null;
        long bestArea = Long.MAX_VALUE;
        while (!queue.isEmpty() && visited < 4000) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            try {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0 && r.contains(x, y)) {
                    String label = nodeLabel(n);
                    if (!label.isEmpty()) {
                        long area = (long) r.width() * (long) r.height();
                        if (area < bestArea) {
                            bestArea = area;
                            best = label;
                        }
                    }
                }
                int childCount = n.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    private void rememberVoice(String text) {
        synchronized (voiceLock) {
            lastVoiceText = text;
            lastVoiceTs = Math.max(System.currentTimeMillis(), lastVoiceTs + 1);
        }
    }

    private JSONObject voicePoll(String query) throws JSONException {
        lastBridgePollTs = System.currentTimeMillis();
        long since = 0L;
        if (query != null) {
            for (String kv : query.split("&")) {
                int eq = kv.indexOf('=');
                if (eq > 0 && "since".equals(kv.substring(0, eq))) {
                    try {
                        since = Long.parseLong(kv.substring(eq + 1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        synchronized (voiceLock) {
            JSONObject o = ok("voice_poll");
            o.put("ts", lastVoiceTs);
            o.put("text", lastVoiceText);
            o.put("new", lastVoiceTs > since && !lastVoiceText.isEmpty());
            return o;
        }
    }

    // ------------------------------------------------------------ screen read

    private JSONObject readScreen() {
        return onMain(this::buildScreenJson, errorNow("read_screen", "main thread timeout"));
    }

    private JSONObject buildScreenJson() throws JSONException {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return err("no active window (is the accessibility service enabled?)");
        }
        JSONArray elements = new JSONArray();
        collectNodes(root, elements, 0, new int[]{0});
        JSONArray som = collectSoMMarksFromRoot();
        java.util.HashMap<String, Integer> idByBounds = new java.util.HashMap<>();
        for (int i = 0; i < som.length(); i++) {
            JSONObject mark = som.optJSONObject(i);
            if (mark != null) {
                idByBounds.put(mark.optInt("x") + "," + mark.optInt("y") + ","
                        + mark.optInt("w") + "," + mark.optInt("h"), mark.optInt("id"));
            }
        }
        for (int i = 0; i < elements.length(); i++) {
            JSONObject e = elements.optJSONObject(i);
            if (e == null || !e.optBoolean("clickable", false)) {
                continue;
            }
            String key = e.optInt("x") + "," + e.optInt("y") + ","
                    + e.optInt("w") + "," + e.optInt("h");
            Integer id = idByBounds.get(key);
            if (id != null) {
                e.put("id", id);
                e.put("som", true);
            }
        }
        JSONObject out = ok("read_screen");
        CharSequence pkg = root.getPackageName();
        String pkgName = pkg == null ? "" : pkg.toString();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        String sig = computeScreenSignature(root, dm);
        out.put("package", pkgName);
        out.put("count", elements.length());
        out.put("elements", elements);
        out.put("som_count", som.length());
        out.put("elements_line", buildElementsLine(elements));
        out.put("digest", ScreenJournal.digest(pkgName, sig, collectTopLabels(root)));
        return out;
    }

    /** One compact 1-line UI element list for planning prompts. */
    private static String buildElementsLine(JSONArray elements) {
        if (elements == null || elements.length() == 0) {
            return "no visible elements";
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < elements.length() && used < 14; i++) {
            JSONObject e = elements.optJSONObject(i);
            if (e == null) {
                continue;
            }
            String label = e.optString("text", "").trim();
            if (label.isEmpty()) {
                label = e.optString("desc", "").trim();
            }
            if (label.isEmpty() && !e.optBoolean("editable", false)) {
                continue;
            }
            label = label.replaceAll("\\s+", " ").trim();
            if (label.length() > 34) {
                label = label.substring(0, 33) + "\u2026";
            }
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            if (e.optBoolean("clickable", false) && e.has("id")) {
                sb.append('[').append(e.optInt("id")).append("] ");
            } else if (e.optBoolean("editable", false)) {
                sb.append("<input> ");
            }
            sb.append(label.isEmpty() ? "(icon)" : label);
            if (e.optBoolean("clickable", false) || e.optBoolean("editable", false)) {
                sb.append(" @").append(e.optInt("cx")).append(',').append(e.optInt("cy"));
            }
            used++;
        }
        String line = sb.toString();
        if (line.length() > 420) {
            line = line.substring(0, 419) + "\u2026";
        }
        return line.isEmpty() ? "no visible elements" : line;
    }

    private void collectNodes(AccessibilityNodeInfo node, JSONArray out, int depth, int[] count) {
        if (node == null || depth > 40 || count[0] >= MAX_ELEMENTS) {
            return;
        }
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int screenW = Math.max(1, dm.widthPixels);
            int screenH = Math.max(1, dm.heightPixels);
            String text = safe(node.getText());
            String desc = safe(node.getContentDescription());
            boolean clickable = node.isClickable();
            boolean editable = node.isEditable();
            boolean visible = node.isVisibleToUser();
            boolean meaningful = clickable || editable || !text.isEmpty() || !desc.isEmpty();
            // Compact agent payload: only visible clickable / editable / text
            // nodes; empty layout wrappers and off-screen nodes are dropped.
            if (visible && meaningful) {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                boolean onScreen = r.width() > 0 && r.height() > 0
                        && r.right > 0 && r.bottom > 0
                        && r.left < screenW && r.top < screenH;
                if (onScreen && count[0] < MAX_ELEMENTS) {
                    JSONObject e = new JSONObject();
                    e.put("text", clip(text, 120));
                    e.put("desc", clip(desc, 120));
                    e.put("clickable", clickable);
                    e.put("editable", editable);
                    e.put("scrollable", node.isScrollable());
                    e.put("x", r.left);
                    e.put("y", r.top);
                    e.put("w", r.width());
                    e.put("h", r.height());
                    e.put("cx", r.centerX());
                    e.put("cy", r.centerY());
                    e.put("class", simpleClass(safe(node.getClassName())));
                    out.put(e);
                    count[0]++;
                }
            }
            int childCount = node.getChildCount();
            for (int i = 0; i < childCount && count[0] < MAX_ELEMENTS; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    collectNodes(child, out, depth + 1, count);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "node collect failed", e);
        }
    }

    /**
     * Stable fingerprint of the visible interactive/text tree. AgentRunner
     * compares it before and after a tap to notice taps that had no effect.
     */
    public static String screenSignature() {
        final ScreenAgentService svc = instance;
        if (svc == null) {
            return "";
        }
        return svc.onMain(() -> {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null) {
                return "";
            }
            DisplayMetrics dm = svc.getResources().getDisplayMetrics();
            return computeScreenSignature(root, dm);
        }, "");
    }

    /** UI-tree + active-window/package fingerprint used for screen-diff checks. */
    private static String computeScreenSignature(AccessibilityNodeInfo root, DisplayMetrics dm) {
        if (root == null || dm == null) {
            return "";
        }
        int sw = Math.max(1, dm.widthPixels);
        int sh = Math.max(1, dm.heightPixels);
        long hash = 1469598103934665603L;
        CharSequence pkg = root.getPackageName();
        String prefix = (pkg == null ? "" : pkg.toString()) + "|win:" + root.getWindowId();
        for (int i = 0; i < prefix.length(); i++) {
            hash ^= prefix.charAt(i);
            hash *= 1099511628211L;
        }
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        int used = 0;
        while (!queue.isEmpty() && visited < 2500 && used < 240) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            try {
                int childCount = n.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
                boolean clickable = n.isClickable();
                boolean editable = n.isEditable();
                String text = safe(n.getText());
                String desc = safe(n.getContentDescription());
                if (!n.isVisibleToUser() || !(clickable || editable
                        || !text.isEmpty() || !desc.isEmpty())) {
                    continue;
                }
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() <= 0 || r.height() <= 0 || r.right <= 0
                        || r.bottom <= 0 || r.left >= sw || r.top >= sh) {
                    continue;
                }
                String token = text + "|" + desc + "|" + clickable + "|" + editable
                        + "|" + r.left + "," + r.top + "," + r.right + "," + r.bottom;
                for (int i = 0; i < token.length(); i++) {
                    hash ^= token.charAt(i);
                    hash *= 1099511628211L;
                }
                hash ^= 0x1F;
                hash *= 1099511628211L;
                used++;
            } catch (Exception ignored) {
            }
        }
        return Long.toHexString(hash) + ":" + used;
    }

    /** Compact 1-line screen digest for AgentRunner history/prompts. */
    public static String screenDigest() {
        final ScreenAgentService svc = instance;
        if (svc == null) {
            return ScreenJournal.digest("", "", "");
        }
        return svc.onMain(() -> {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null) {
                return ScreenJournal.digest(svc.lastForegroundPackage, "", "");
            }
            CharSequence pkg = root.getPackageName();
            String pkgName = pkg == null ? svc.lastForegroundPackage : pkg.toString();
            DisplayMetrics dm = svc.getResources().getDisplayMetrics();
            return ScreenJournal.digest(pkgName, computeScreenSignature(root, dm),
                    svc.collectTopLabels(root));
        }, "");
    }

    public static String activePackage() {
        final ScreenAgentService svc = instance;
        if (svc == null) {
            return "";
        }
        return svc.onMain(() -> {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                return root.getPackageName().toString();
            }
            return svc.lastForegroundPackage;
        }, "");
    }

    private String collectTopLabels(AccessibilityNodeInfo root) {
        StringBuilder sb = new StringBuilder();
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        if (root != null) {
            queue.add(root);
        }
        int visited = 0;
        int used = 0;
        while (!queue.isEmpty() && visited < 1200 && used < 7) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            try {
                int childCount = n.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
                if (!n.isVisibleToUser()) {
                    continue;
                }
                String label = nodeLabel(n).replaceAll("\\s+", " ").trim();
                if (label.isEmpty()) {
                    continue;
                }
                if (label.length() > 24) {
                    label = label.substring(0, 23) + "\u2026";
                }
                if (sb.indexOf(label) >= 0) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(label);
                used++;
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    private AccessibilityNodeInfo findTextNode(String target) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return null;
        }
        String needle = target.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return null;
        }
        AccessibilityNodeInfo containsMatch = null;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited < 3000) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            String text = safe(n.getText()).trim();
            String desc = safe(n.getContentDescription()).trim();
            String textLower = text.toLowerCase(Locale.ROOT);
            String descLower = desc.toLowerCase(Locale.ROOT);
            if (textLower.equals(needle) || descLower.equals(needle)) {
                return n;
            }
            if (containsMatch == null
                    && ((!textLower.isEmpty() && textLower.contains(needle))
                    || (!descLower.isEmpty() && descLower.contains(needle)))) {
                containsMatch = n;
            }
            int childCount = n.getChildCount();
            for (int i = 0; i < childCount; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) {
                    queue.add(child);
                }
            }
        }
        return containsMatch;
    }

    private AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; i < 8 && current != null; i++) {
            if (current.isClickable() && current.isEnabled()) {
                return current;
            }
            current = current.getParent();
        }
        return null;
    }

    private String nodeLabel(AccessibilityNodeInfo node) {
        if (node == null) {
            return "";
        }
        String text = safe(node.getText()).trim();
        if (!text.isEmpty()) {
            return text;
        }
        return safe(node.getContentDescription()).trim();
    }

    private JSONObject doTapText(String target, String label) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("tap_text");
        }
        String wanted = target == null ? "" : target.trim();
        if (wanted.isEmpty()) {
            return err("tap_text requires text");
        }
        JSONObject prep = onMain(() -> {
            AccessibilityNodeInfo node = findTextNode(wanted);
            if (node == null) {
                return err("text not found on screen: \"" + SafetyGate.shortText(wanted) + "\"");
            }
            String matched = nodeLabel(node);
            AccessibilityNodeInfo clickable = clickableAncestor(node);
            if (clickable != null) {
                Rect cr = new Rect();
                clickable.getBoundsInScreen(cr);
                if (cr.width() > 0 && cr.height() > 0) {
                    PointerOverlay.showTap(ScreenAgentService.this,
                            cr.centerX(), cr.centerY(), label);
                }
                if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    JSONObject o = ok("tap_text");
                    o.put("matched", matched);
                    o.put("method", "ACTION_CLICK");
                    if (cr.width() > 0 && cr.height() > 0) {
                        o.put("x", cr.centerX());
                        o.put("y", cr.centerY());
                    }
                    return o;
                }
            }
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                return err("matched element has no on-screen bounds: \"" + SafetyGate.shortText(matched) + "\"");
            }
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("needs_gesture", true);
            o.put("matched", matched);
            o.put("cx", r.centerX());
            o.put("cy", r.centerY());
            return o;
        }, errorNow("tap_text", "main thread timeout"));

        if (prep.optBoolean("ok", false)) {
            return prep;
        }
        if (!prep.optBoolean("needs_gesture", false)) {
            return prep;
        }
        int cx = prep.getInt("cx");
        int cy = prep.getInt("cy");
        boolean done = dispatchTapBlocking(cx, cy, label);
        JSONObject out = ok("tap_text");
        out.put("matched", prep.optString("matched"));
        out.put("x", cx);
        out.put("y", cy);
        out.put("method", "gesture");
        if (!done) {
            out.put("ok", false);
            out.put("error", "gesture was not completed");
        }
        return out;
    }

    private JSONObject doTypeText(String text, String label) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("type_text");
        }
        if (text == null || text.isEmpty()) {
            return err("type_text requires non-empty text");
        }
        JSONObject prep = onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return err("no active window");
            }
            AccessibilityNodeInfo focusedNode = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            boolean focused = focusedNode != null && focusedNode.isEditable()
                    && focusedNode.isEnabled();
            AccessibilityNodeInfo node = focused ? focusedNode : findFirstEditable(root);
            if (node == null) {
                return err("no focused or editable text field found");
            }
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("needs_type", true);
            o.put("focused", focused);
            o.put("has_bounds", r.width() > 0 && r.height() > 0);
            o.put("cx", r.centerX());
            o.put("cy", r.centerY());
            return o;
        }, errorNow("type_text", "main thread timeout"));

        if (!prep.optBoolean("needs_type", false)) {
            return prep;
        }
        boolean hasBounds = prep.optBoolean("has_bounds", false);
        if (!prep.optBoolean("focused", false) && hasBounds) {
            // Animate the virtual cursor and tap the editable field to focus it
            // before typing.
            dispatchTapBlocking(prep.optInt("cx"), prep.optInt("cy"), label);
            try {
                Thread.sleep(80L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else if (hasBounds) {
            // Already focused: still show the pointer on the field being typed.
            PointerOverlay.showTap(this, prep.optInt("cx"), prep.optInt("cy"), label);
        }
        return doTypeTextFocused(text);
    }

    private JSONObject doTypeTextFocused(String text) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("type_text");
        }
        return onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return err("no active window");
            }
            AccessibilityNodeInfo node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (node == null || !node.isEditable()) {
                node = findFirstEditable(root);
            }
            if (node == null) {
                return err("no focused or editable text field found");
            }
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);

            String existing = safe(node.getText());
            if (!existing.isEmpty() && existing.trim().equalsIgnoreCase(text.trim())) {
                JSONObject already = ok("type_text");
                already.put("method", "ALREADY_PRESENT");
                already.put("chars", text.length());
                return already;
            }
            int len = existing.length();
            int selStart = node.getTextSelectionStart();
            int selEnd = node.getTextSelectionEnd();
            if (selStart < 0 || selStart > len) {
                selStart = len;
            }
            if (selEnd < 0 || selEnd > len) {
                selEnd = selStart;
            }
            if (selEnd < selStart) {
                int tmp = selStart;
                selStart = selEnd;
                selEnd = tmp;
            }
            String before = existing.substring(0, selStart);
            String after = existing.substring(selEnd);
            String insertion = text;
            if (needsAutoSpace(before, insertion)) {
                insertion = " " + insertion;
            }
            boolean isSingleLine = !node.isMultiLine();
            String newText = isSingleLine ? text : (before + insertion + after);
            int cursor = isSingleLine ? text.length() : (before + insertion).length();

            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText);
            args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
            args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
            boolean done = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (!done) {
                // Fallback: keep the original selection, copy the inserted text
                // (with auto-space) and paste it into the focused field.
                try {
                    Bundle selArgs = new Bundle();
                    selArgs.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selStart);
                    selArgs.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selEnd);
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs);
                } catch (Exception ignored) {
                }
                ClipboardManager clipboard =
                        (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    try {
                        clipboard.setPrimaryClip(ClipData.newPlainText("Stardive", insertion));
                        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                        done = node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                    } catch (Exception e) {
                        Log.w(TAG, "clipboard paste fallback failed", e);
                        done = false;
                    }
                }
                JSONObject out = ok("type_text");
                out.put("method", "CLIPBOARD_PASTE");
                out.put("appended", true);
                out.put("chars", text.length());
                out.put("cursor", cursor);
                if (!done) {
                    out.put("ok", false);
                    out.put("error", "ACTION_SET_TEXT and clipboard paste both failed");
                }
                return out;
            }
            JSONObject out = ok("type_text");
            out.put("method", "ACTION_SET_TEXT");
            out.put("appended", true);
            out.put("chars", text.length());
            out.put("cursor", cursor);
            return out;
        }, errorNow("type_text", "main thread timeout"));
    }

    private static boolean needsAutoSpace(String before, String text) {
        if (before == null || before.isEmpty() || text == null || text.isEmpty()) {
            return false;
        }
        if (Character.isWhitespace(before.charAt(before.length() - 1))) {
            return false;
        }
        if (Character.isWhitespace(text.charAt(0))) {
            return false;
        }
        char first = text.charAt(0);
        return ",.!?;:)]}".indexOf(first) < 0;
    }

    private JSONObject doOpenApp(String appName) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("open_app");
        }
        String query = appName == null ? "" : appName.trim();
        if (query.isEmpty()) {
            return err("open_app requires an app name");
        }
        PackageManager pm = getPackageManager();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN, null);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> activities;
        try {
            activities = pm.queryIntentActivities(launcherIntent, 0);
        } catch (Exception e) {
            return err("could not list installed apps: " + e.getMessage());
        }
        String needle = normalizeAppName(query);
        ResolveInfo best = null;
        String bestLabel = "";
        String bestPkg = "";
        int bestScore = -1;
        for (ResolveInfo ri : activities) {
            if (ri == null || ri.activityInfo == null) {
                continue;
            }
            String label = "";
            try {
                CharSequence cs = ri.loadLabel(pm);
                label = cs == null ? "" : cs.toString().trim();
            } catch (Exception ignored) {
            }
            String pkg = ri.activityInfo.packageName == null ? "" : ri.activityInfo.packageName;
            String cls = ri.activityInfo.name == null ? "" : ri.activityInfo.name;
            int score = appMatchScore(needle, label, pkg, cls);
            if (score > bestScore) {
                bestScore = score;
                best = ri;
                bestLabel = label.isEmpty() ? pkg : label;
                bestPkg = pkg;
            }
        }
        if (best == null || bestScore <= 0) {
            return err("app not found: \"" + query + "\"");
        }
        Intent launch = pm.getLaunchIntentForPackage(bestPkg);
        if (launch == null) {
            launch = new Intent(Intent.ACTION_MAIN);
            launch.addCategory(Intent.CATEGORY_LAUNCHER);
            launch.setComponent(new ComponentName(bestPkg, best.activityInfo.name));
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(launch);
        } catch (Exception e) {
            return err("could not launch " + bestLabel + ": " + e.getMessage());
        }
        JSONObject out = ok("open_app");
        out.put("app", bestLabel);
        out.put("package", bestPkg);
        out.put("method", "Intent");
        return out;
    }

    private static String normalizeAppName(String value) {
        String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
        return lower.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static int appMatchScore(String needle, String label, String pkg, String cls) {
        if (needle.isEmpty()) {
            return -1;
        }
        String l = normalizeAppName(label);
        String p = normalizeAppName(pkg);
        String c = normalizeAppName(cls);
        String lCompact = l.replace(" ", "");
        String nCompact = needle.replace(" ", "");
        if (l.equals(needle)) {
            return 1000;
        }
        if (p.equals(needle)) {
            return 950;
        }
        if (l.startsWith(needle)) {
            return 900;
        }
        if (!nCompact.isEmpty() && lCompact.equals(nCompact)) {
            return 880;
        }
        if (p.startsWith(needle)) {
            return 850;
        }
        if (l.contains(needle)) {
            return 800;
        }
        if (!nCompact.isEmpty() && lCompact.contains(nCompact)) {
            return 780;
        }
        if (p.contains(needle) || c.contains(needle)) {
            return 700;
        }
        String[] tokens = needle.split("\\s+");
        if (tokens.length > 0) {
            boolean all = true;
            for (String token : tokens) {
                if (token.isEmpty()) {
                    continue;
                }
                if (!l.contains(token) && !p.contains(token) && !c.contains(token)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return 650;
            }
        }
        if (!l.isEmpty() && needle.contains(l)) {
            return 600;
        }
        return -1;
    }

    private AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited < 3000) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            if (n.isEditable() && n.isEnabled()) {
                return n;
            }
            int childCount = n.getChildCount();
            for (int i = 0; i < childCount; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) {
                    queue.add(child);
                }
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited < 3000) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            if (n.isScrollable() && n.isEnabled()) {
                return n;
            }
            int childCount = n.getChildCount();
            for (int i = 0; i < childCount; i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) {
                    queue.add(child);
                }
            }
        }
        return null;
    }

    private JSONObject doSwipe(JSONObject req, String label) throws Exception {
        return doSwipe(req, label, Prefs.getGestureMode(this), false);
    }

    private JSONObject doSwipe(JSONObject req, String label, String mode,
                               boolean humanGesture) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson(humanGesture ? "human_swipe" : "swipe");
        }
        if (!req.has("x1") || !req.has("y1") || !req.has("x2") || !req.has("y2")) {
            return err("swipe requires integer x1, y1, x2, y2");
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int sw = Math.max(1, dm.widthPixels);
        int sh = Math.max(1, dm.heightPixels);
        int x1 = Math.max(0, Math.min(sw, req.optInt("x1", 0)));
        int y1 = Math.max(0, Math.min(sh, req.optInt("y1", 0)));
        int x2 = Math.max(0, Math.min(sw, req.optInt("x2", sw / 2)));
        int y2 = Math.max(0, Math.min(sh, req.optInt("y2", sh / 2)));
        int durationMs = Math.max(50, Math.min(2000,
                req.optInt("duration_ms", req.optInt("ms", 300))));
        String normalizedMode = HumanGestureEngine.normalizeMode(
                mode == null || mode.isEmpty() ? Prefs.getGestureMode(this) : mode);
        boolean done = dispatchSwipeBlocking(x1, y1, x2, y2, durationMs, label, normalizedMode);
        JSONObject out = ok(humanGesture ? "human_swipe" : "swipe");
        out.put("x1", x1);
        out.put("y1", y1);
        out.put("x2", x2);
        out.put("y2", y2);
        out.put("duration_ms", durationMs);
        out.put("method", "gesture");
        out.put("gesture_mode", normalizedMode);
        if (humanGesture) {
            out.put("human_gesture", true);
        }
        if (!done) {
            out.put("ok", false);
            out.put("error", "gesture was not completed");
        }
        return out;
    }

    private JSONObject doScroll(boolean down, String label) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson(down ? "scroll_down" : "scroll_up");
        }
        String action = down ? "scroll_down" : "scroll_up";
        JSONObject prep = onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                AccessibilityNodeInfo scrollable = findScrollable(root);
                if (scrollable != null) {
                    int act = down ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                    if (scrollable.performAction(act)) {
                        JSONObject o = ok(action);
                        o.put("method", "ACTION_SCROLL");
                        return o;
                    }
                }
            }
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.max(1, dm.widthPixels);
            int h = Math.max(1, dm.heightPixels);
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("needs_gesture", true);
            o.put("x", w / 2);
            o.put("y1", (int) (h * (down ? 0.72 : 0.28)));
            o.put("y2", (int) (h * (down ? 0.28 : 0.72)));
            return o;
        }, errorNow(action, "main thread timeout"));

        if (prep.optBoolean("ok", false)) {
            return prep;
        }
        if (!prep.optBoolean("needs_gesture", false)) {
            return prep;
        }
        boolean done = dispatchSwipeBlocking(prep.getInt("x"), prep.getInt("y1"),
                prep.getInt("x"), prep.getInt("y2"), 280, label);
        JSONObject out = ok(action);
        out.put("method", "gesture");
        if (!done) {
            out.put("ok", false);
            out.put("error", "gesture was not completed");
        }
        return out;
    }

    private JSONObject doScrollUntilFound(String target, int step, int maxSteps) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson("scroll_until_found");
        }
        String wanted = target == null ? "" : target.trim();
        if (wanted.isEmpty()) {
            return err("scroll_until_found requires text");
        }
        for (int attempt = 0; attempt <= 4; attempt++) {
            Boolean found = onMain(() -> findTextNode(wanted) != null, Boolean.FALSE);
            if (Boolean.TRUE.equals(found)) {
                JSONObject out = ok("scroll_until_found");
                out.put("found", true);
                out.put("text", wanted);
                out.put("attempts", attempt);
                return out;
            }
            if (attempt >= 4) {
                break;
            }
            doScroll(true, pointerLabel(step, maxSteps,
                    "Find: " + SafetyGate.shortText(wanted)));
            try {
                Thread.sleep(700L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        JSONObject out = err("text not found after 4 scrolls: \"" + SafetyGate.shortText(wanted) + "\"");
        out.put("found", false);
        out.put("text", wanted);
        out.put("attempts", 4);
        return out;
    }

    private JSONObject doShowNumbers() throws Exception {
        JSONObject collected = onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return err("no active window");
            }
            JSONArray marks = collectNumberedNodes(root);
            numberedTargets = marks;
            NumberOverlay.show(ScreenAgentService.this, marks);
            JSONObject o = ok("show_numbers");
            o.put("count", marks.length());
            o.put("marks", marks);
            return o;
        }, errorNow("show_numbers", "main thread timeout"));
        return collected;
    }

    private JSONArray collectNumberedNodes(AccessibilityNodeInfo root) {
        JSONArray marks = new JSONArray();
        if (root == null) {
            return marks;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = Math.max(1, dm.widthPixels);
        int screenH = Math.max(1, dm.heightPixels);
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        int number = 0;
        Set<String> seenBounds = new HashSet<>();
        while (!queue.isEmpty() && visited < 4000 && number < 60) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            try {
                int childCount = n.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
                if (!n.isClickable() || !n.isEnabled() || !n.isVisibleToUser()) {
                    continue;
                }
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() < 12 || r.height() < 12) {
                    continue;
                }
                if (r.right <= 0 || r.bottom <= 0 || r.left >= screenW || r.top >= screenH) {
                    continue;
                }
                String key = r.left + "," + r.top + "," + r.right + "," + r.bottom;
                if (!seenBounds.add(key)) {
                    continue;
                }
                number++;
                JSONObject mark = new JSONObject();
                String label = nodeLabel(n);
                if (label.isEmpty()) {
                    label = safe(n.getViewIdResourceName());
                }
                mark.put("number", number);
                mark.put("label", clip(label, 80));
                mark.put("cx", r.centerX());
                mark.put("cy", r.centerY());
                mark.put("x", r.left);
                mark.put("y", r.top);
                mark.put("w", r.width());
                mark.put("h", r.height());
                marks.put(mark);
            } catch (Exception ignored) {
            }
        }
        return marks;
    }

    private JSONObject doHideNumbers() throws Exception {
        NumberOverlay.hide(this);
        numberedTargets = new JSONArray();
        JSONObject out = ok("hide_numbers");
        out.put("hidden", true);
        return out;
    }

    private JSONObject findNumberedTarget(int number) {
        JSONArray marks = numberedTargets;
        for (int i = 0; i < marks.length(); i++) {
            JSONObject mark = marks.optJSONObject(i);
            if (mark != null && mark.optInt("number", -1) == number) {
                return mark;
            }
        }
        return null;
    }

    private JSONObject doVolume(boolean up) {
        String action = up ? "volume_up" : "volume_down";
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return errorNow(action, "audio manager unavailable");
        }
        try {
            int stream = AudioManager.STREAM_MUSIC;
            am.adjustStreamVolume(stream, up ? AudioManager.ADJUST_RAISE
                    : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
            JSONObject out = ok(action);
            out.put("stream", "music");
            out.put("volume", am.getStreamVolume(stream));
            out.put("max", am.getStreamMaxVolume(stream));
            return out;
        } catch (Exception e) {
            return errorNow(action, "could not adjust volume: " + e.getMessage());
        }
    }

    private JSONObject doMute() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            return errorNow("mute", "audio manager unavailable");
        }
        try {
            int stream = AudioManager.STREAM_MUSIC;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI);
            } else {
                am.setStreamMute(stream, true);
            }
            JSONObject out = ok("mute");
            out.put("stream", "music");
            out.put("muted", true);
            return out;
        } catch (Exception e) {
            return errorNow("mute", "could not mute volume: " + e.getMessage());
        }
    }

    private JSONObject doTorch(boolean on) {
        String action = on ? "flashlight_on" : "flashlight_off";
        CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (cm == null) {
            return errorNow(action, "camera manager unavailable");
        }
        try {
            String torchCamera = null;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics chars = cm.getCameraCharacteristics(id);
                Boolean flash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (!Boolean.TRUE.equals(flash)) {
                    continue;
                }
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                boolean back = facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK;
                if (torchCamera == null || back) {
                    torchCamera = id;
                }
                if (back) {
                    break;
                }
            }
            if (torchCamera == null) {
                return errorNow(action, "no flashlight is available on this device");
            }
            cm.setTorchMode(torchCamera, on);
            JSONObject out = ok(action);
            out.put("torch", on);
            out.put("camera", torchCamera);
            return out;
        } catch (Exception e) {
            return errorNow(action, "flashlight unavailable: " + e.getMessage());
        }
    }

    private JSONObject doGlobal(String action, int globalAction) {
        if (Prefs.isCoachMode(this) && !"screenshot".equals(action)) {
            return errorNow(action, "coach mode is watch-only: global navigation blocked");
        }
        Boolean done = onMain(() -> performGlobalAction(globalAction), Boolean.FALSE);
        try {
            JSONObject out = ok(action);
            boolean ok = Boolean.TRUE.equals(done);
            out.put("ok", ok);
            if (!ok) {
                out.put("error", "global action failed");
            }
            return out;
        } catch (JSONException e) {
            return errorNow(action, e.getMessage());
        }
    }

    private JSONObject doPressEnter(String requestedAction, String label) throws Exception {
        if (Prefs.isCoachMode(this)) {
            return coachBlockedJson(requestedAction);
        }
        JSONObject prep = onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return err("no active window");
            }
            AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focused == null || !focused.isEnabled()) {
                AccessibilityNodeInfo editable = findFirstEditable(root);
                if (editable != null) {
                    focused = editable;
                    editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                }
            }
            if (focused != null && focused.isEnabled()) {
                Rect fr = new Rect();
                focused.getBoundsInScreen(fr);
                if (fr.width() > 0 && fr.height() > 0) {
                    PointerOverlay.showTap(ScreenAgentService.this,
                            fr.centerX(), fr.centerY(), label);
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        boolean sent = focused.performAction(
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                        if (sent) {
                            JSONObject o = ok(requestedAction);
                            o.put("method", "ACTION_IME_ENTER");
                            return o;
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "ACTION_IME_ENTER failed", e);
                    }
                }
            }
            // Fallback: click a visible Search / Go / Enter / Submit button.
            AccessibilityNodeInfo button = findSearchActionNode(root);
            if (button != null) {
                Rect br = new Rect();
                button.getBoundsInScreen(br);
                String matched = nodeLabel(button);
                AccessibilityNodeInfo clickable = clickableAncestor(button);
                if (clickable != null) {
                    Rect cr = new Rect();
                    clickable.getBoundsInScreen(cr);
                    if (cr.width() > 0 && cr.height() > 0) {
                        br = cr;
                    }
                    PointerOverlay.showTap(ScreenAgentService.this,
                            br.centerX(), br.centerY(), label);
                    if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        JSONObject o = ok(requestedAction);
                        o.put("method", "ACTION_CLICK");
                        o.put("matched", matched);
                        return o;
                    }
                }
                if (br.width() > 0 && br.height() > 0) {
                    JSONObject o = new JSONObject();
                    o.put("ok", false);
                    o.put("needs_gesture", true);
                    o.put("matched", matched);
                    o.put("cx", br.centerX());
                    o.put("cy", br.centerY());
                    return o;
                }
            }
            return err("no focused input or visible Search/Go button found for "
                    + requestedAction);
        }, errorNow(requestedAction, "main thread timeout"));

        if (prep.optBoolean("ok", false) || !prep.optBoolean("needs_gesture", false)) {
            return prep;
        }
        int cx = prep.getInt("cx");
        int cy = prep.getInt("cy");
        boolean done = dispatchTapBlocking(cx, cy, label);
        JSONObject out = ok(requestedAction);
        out.put("matched", prep.optString("matched"));
        out.put("x", cx);
        out.put("y", cy);
        out.put("method", "gesture");
        if (!done) {
            out.put("ok", false);
            out.put("error", "gesture was not completed");
        }
        return out;
    }

    private AccessibilityNodeInfo findSearchActionNode(AccessibilityNodeInfo root) {
        if (root == null) {
            return null;
        }
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        int visited = 0;
        AccessibilityNodeInfo best = null;
        while (!queue.isEmpty() && visited < 3000) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            try {
                if (n.isEnabled() && n.isVisibleToUser()) {
                    String label = (nodeLabel(n) + " " + safe(n.getViewIdResourceName()))
                            .toLowerCase(Locale.ROOT).trim();
                    if (looksLikeSearchButton(label)) {
                        if (clickableAncestor(n) != null) {
                            return n;
                        }
                        if (best == null) {
                            best = n;
                        }
                    }
                }
                int childCount = n.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    private static boolean looksLikeSearchButton(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("search") || lower.contains("submit")
                || lower.contains("खोज") || lower.contains("सर्च")
                || lower.contains("ढूंढ") || lower.contains("जाओ")) {
            return true;
        }
        String[] tokens = lower.replaceAll("[^\\p{L}\\p{N}]+", " ").trim().split("\\s+");
        for (String token : tokens) {
            if ("go".equals(token) || "enter".equals(token) || "done".equals(token)
                    || "send".equals(token) || "find".equals(token)) {
                return true;
            }
        }
        return false;
    }

    private JSONObject doWait(JSONObject req) {
        long ms = req.optLong("ms", req.optLong("duration", req.optLong("delay_ms", 1000L)));
        ms = Math.max(500L, Math.min(4000L, ms));
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            try {
                JSONObject out = ok("wait");
                out.put("ok", false);
                out.put("error", "wait interrupted");
                out.put("ms", ms);
                return out;
            } catch (JSONException ignored) {
                return new JSONObject();
            }
        }
        try {
            JSONObject out = ok("wait");
            out.put("ms", ms);
            out.put("waited", true);
            return out;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static long describeWaitMs(JSONObject req) {
        long ms = req.optLong("ms", req.optLong("duration", req.optLong("delay_ms", 1000L)));
        return Math.max(500L, Math.min(4000L, ms));
    }

    private static String pointerLabel(int step, int maxSteps, String base) {
        String detail = base == null || base.trim().isEmpty() ? "Tap: Live" : base.trim();
        String label = (step > 0 && maxSteps > 0)
                ? "Step " + step + "/" + maxSteps + " \u2022 " + detail
                : detail;
        return label.length() > 46 ? label.substring(0, 45) + "\u2026" : label;
    }

    // -------------------------------------------------------------- gestures

    private boolean dispatchTapBlocking(int x, int y, String label) {
        return dispatchTapBlocking(x, y, label, Prefs.getGestureMode(this));
    }

    private boolean dispatchTapBlocking(int rawX, int rawY, String label, String mode) {
        if (Prefs.isCoachMode(this)) {
            Log.i(TAG, "coach mode blocked tap gesture (watch-only)");
            return false;
        }
        int[] realSize = ScreenPixelMapper.getRealScreenSize(this);
        final int x = ScreenPixelMapper.clampPixel(rawX, realSize[0]);
        final int y = ScreenPixelMapper.clampPixel(rawY, realSize[1]);
        PointerOverlay.showTap(this, x, y, label);
        final String gestureMode = HumanGestureEngine.normalizeMode(mode);
        final RectF safeBox = safeBoxAtPoint(x, y);
        final float density = getResources().getDisplayMetrics().density;
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        mainHandler.post(() -> {
            try {
                HumanGestureEngine.GesturePlan plan = HumanGestureEngine.planTap(
                        gestureMode, x, y, safeBox, density, new Random());
                GestureDescription gesture = HumanGestureEngine.buildGesture(
                        plan.path, plan.durationMs);
                boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        ok[0] = true;
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        latch.countDown();
                    }
                }, mainHandler);
                if (!accepted) {
                    latch.countDown();
                }
            } catch (Exception e) {
                Log.w(TAG, "tap gesture failed", e);
                latch.countDown();
            }
        });
        try {
            latch.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ok[0];
    }

    /**
     * Safe target bounding box for jitter clamping: smallest visible node
     * containing (x, y), otherwise a conservative 12dp box clipped to screen.
     */
    private RectF safeBoxAtPoint(final int x, final int y) {
        RectF found = onMain(() -> {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return null;
            }
            ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
            queue.add(root);
            int visited = 0;
            RectF best = null;
            long bestArea = Long.MAX_VALUE;
            while (!queue.isEmpty() && visited < 2500) {
                AccessibilityNodeInfo n = queue.poll();
                visited++;
                try {
                    Rect r = new Rect();
                    n.getBoundsInScreen(r);
                    if (r.width() > 0 && r.height() > 0 && r.contains(x, y)) {
                        long area = (long) r.width() * (long) r.height();
                        if (area < bestArea) {
                            bestArea = area;
                            best = new RectF(r);
                        }
                    }
                    int count = n.getChildCount();
                    for (int i = 0; i < count; i++) {
                        AccessibilityNodeInfo child = n.getChild(i);
                        if (child != null) {
                            queue.add(child);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            return best;
        }, null);
        if (found != null && found.width() >= 1f && found.height() >= 1f) {
            return found;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float pad = Math.max(8f, 12f * dm.density);
        int sw = Math.max(1, dm.widthPixels);
        int sh = Math.max(1, dm.heightPixels);
        return new RectF(Math.max(0f, x - pad), Math.max(0f, y - pad),
                Math.min(sw, x + pad), Math.min(sh, y + pad));
    }

    private boolean dispatchLongPressBlocking(int x, int y, int durationMs, String label) {
        if (Prefs.isCoachMode(this)) {
            Log.i(TAG, "coach mode blocked long-press gesture (watch-only)");
            return false;
        }
        PointerOverlay.showTap(this, x, y, label);
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        mainHandler.post(() -> {
            try {
                Path path = new Path();
                path.moveTo(x, y);
                GestureDescription.StrokeDescription stroke =
                        new GestureDescription.StrokeDescription(path, 0,
                                Math.max(450, durationMs));
                GestureDescription gesture = new GestureDescription.Builder()
                        .addStroke(stroke).build();
                boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        ok[0] = true;
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        latch.countDown();
                    }
                }, mainHandler);
                if (!accepted) {
                    latch.countDown();
                }
            } catch (Exception e) {
                Log.w(TAG, "long press gesture failed", e);
                latch.countDown();
            }
        });
        try {
            latch.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ok[0];
    }

    private boolean dispatchSwipeBlocking(int x1, int y1, int x2, int y2,
                                          int durationMs, String label) {
        return dispatchSwipeBlocking(x1, y1, x2, y2, durationMs, label,
                Prefs.getGestureMode(this));
    }

    private boolean dispatchSwipeBlocking(int x1, int y1, int x2, int y2,
                                          int durationMs, String label, String mode) {
        if (Prefs.isCoachMode(this)) {
            Log.i(TAG, "coach mode blocked swipe gesture (watch-only)");
            return false;
        }
        PointerOverlay.showSwipe(this, x1, y1, x2, y2, label);
        final String gestureMode = HumanGestureEngine.normalizeMode(mode);
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        mainHandler.post(() -> {
            try {
                GestureDescription gesture = HumanGestureEngine.buildSwipeGesture(
                        gestureMode, x1, y1, x2, y2, Math.max(50, durationMs), new Random());
                boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        ok[0] = true;
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        latch.countDown();
                    }
                }, mainHandler);
                if (!accepted) {
                    latch.countDown();
                }
            } catch (Exception e) {
                Log.w(TAG, "swipe gesture failed", e);
                latch.countDown();
            }
        });
        try {
            latch.await(4, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ok[0];
    }

    /**
     * Returns true when the active window currently has an editable text field
     * focused (used by the seamless hybrid mic to auto-append spoken text).
     */
    public static boolean hasFocusedInput() {
        final ScreenAgentService svc = instance;
        if (svc == null) {
            return false;
        }
        Boolean focused = svc.onMain(() -> {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null) {
                return false;
            }
            AccessibilityNodeInfo node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            return node != null && node.isEditable() && node.isEnabled();
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(focused);
    }

    // ------------------------------------------------------------ screenshot

    /**
     * True while the foreground app is a protected banking/UPI/payment app or
     * the active window contains a password input field. Screenshots and chat
     * memory writes are paused for the whole time this returns true.
     */
    public static boolean isProtectedScreenActive() {
        final ScreenAgentService svc = instance;
        if (svc == null) {
            return false;
        }
        Boolean active = svc.onMain(() -> {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            String pkg = svc.lastForegroundPackage;
            if (root != null && root.getPackageName() != null) {
                pkg = root.getPackageName().toString();
            }
            if (SafetyGate.isProtectedPackage(pkg)
                    || SafetyGate.isProtectedPackage(svc.lastForegroundPackage)) {
                return true;
            }
            return root != null && SafetyGate.containsPasswordField(root);
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(active);
    }

    /**
     * Banking / UPI Auto-Shield screenshot entry point. Returns null while a
     * protected banking/UPI/password screen is active; otherwise returns a
     * resized JPEG base64 string (or "" when capture is unavailable/fails).
     */
    public static String takeScreenshot() {
        if (isProtectedScreenActive()) {
            Log.i(TAG, "screenshot paused: protected banking/UPI/password screen");
            return null;
        }
        ScreenAgentService svc = instance;
        if (svc != null && Prefs.isLiveVisionCacheEnabled(svc)) {
            String cached = LiveScreenCache.getFreshFrameBase64();
            if (cached != null && !cached.isEmpty()) {
                return cached;
            }
        }
        return captureScreenshotBase64Internal();
    }

    /**
     * Captures the current display through AccessibilityService.takeScreenshot
     * on Android 11+ (API 30+) with no screen-capture dialog and no root.
     * Returns a resized JPEG (max 720px wide, quality 70) as base64, or "" on
     * older Android versions or when capture fails/times out so callers can
     * gracefully fall back to text-only screen reading.
     */
    public static String captureScreenshotBase64() {
        return takeScreenshot();
    }

    private static String captureScreenshotBase64Internal() {
        final ScreenAgentService svc = instance;
        if (svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "";
        }
        // Never block the Main Thread waiting on a screenshot callback that posts
        // back to the Main Thread (guaranteed 4s ANR/deadlock). Return cached frame.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return LiveScreenCache.getLatestFrameBase64();
        }
        DisplayMetrics dm = svc.getResources().getDisplayMetrics();
        final int screenW = Math.max(1, dm.widthPixels);
        final int screenH = Math.max(1, dm.heightPixels);
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] result = new String[]{""};
        final Runnable capture = () -> {
            try {
                svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.workers,
                        new AccessibilityService.TakeScreenshotCallback() {
                            @Override
                            public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                                try {
                                    JSONArray marks = svc.onMain(
                                            svc::collectSoMMarksFromRoot, new JSONArray());
                                    result[0] = encodeScreenshotJpeg(screenshot, marks,
                                            screenW, screenH);
                                } catch (Throwable t) {
                                    Log.w(TAG, "screenshot encode failed", t);
                                } finally {
                                    latch.countDown();
                                }
                            }

                            @Override
                            public void onFailure(int errorCode) {
                                Log.w(TAG, "takeScreenshot failed: " + errorCode);
                                latch.countDown();
                            }
                        });
            } catch (Throwable t) {
                Log.w(TAG, "takeScreenshot unavailable", t);
                latch.countDown();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            capture.run();
        } else {
            svc.mainHandler.post(capture);
        }
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) {
                Log.w(TAG, "screenshot timed out");
                return "";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
        return result[0];
    }

    private static Bitmap decodeScreenshotBitmap(AccessibilityService.ScreenshotResult screenshot) {
        HardwareBuffer buffer = null;
        Bitmap hardwareBitmap = null;
        try {
            buffer = screenshot.getHardwareBuffer();
            if (buffer == null) {
                return null;
            }
            ColorSpace colorSpace = screenshot.getColorSpace();
            if (colorSpace == null) {
                colorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
            }
            hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace);
            if (hardwareBitmap == null) {
                return null;
            }
            return hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false);
        } catch (Throwable t) {
            Log.w(TAG, "screenshot decode failed", t);
            return null;
        } finally {
            if (hardwareBitmap != null) {
                try {
                    hardwareBitmap.recycle();
                } catch (Exception ignored) {
                }
            }
            if (buffer != null) {
                try {
                    buffer.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Draws crisp Set-of-Mark [1]/[2]/[3] boxes for clickable nodes. */
    private static void annotateSetOfMark(Canvas canvas, Bitmap output, JSONArray marks,
                                          int screenW, int screenH) {
        if (marks == null || marks.length() == 0) {
            return;
        }
        float sx = output.getWidth() / (float) Math.max(1, screenW);
        float sy = output.getHeight() / (float) Math.max(1, screenH);
        Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setColor(0xFFFF3B30);
        boxPaint.setStrokeWidth(Math.max(2f, output.getWidth() / 240f));
        Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xE6111827);
        Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(Math.max(14f, output.getWidth() / 34f));
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textH = fm.descent - fm.ascent;
        float pad = Math.max(2f, textPaint.getTextSize() * 0.18f);
        for (int i = 0; i < marks.length(); i++) {
            JSONObject mark = marks.optJSONObject(i);
            if (mark == null) {
                continue;
            }
            float left = mark.optInt("x") * sx;
            float top = mark.optInt("y") * sy;
            float right = left + mark.optInt("w") * sx;
            float bottom = top + mark.optInt("h") * sy;
            left = Math.max(0f, Math.min(output.getWidth() - 1, left));
            top = Math.max(0f, Math.min(output.getHeight() - 1, top));
            right = Math.max(left + 1f, Math.min(output.getWidth(), right));
            bottom = Math.max(top + 1f, Math.min(output.getHeight(), bottom));
            canvas.drawRect(new RectF(left, top, right, bottom), boxPaint);
            String tag = "[" + mark.optInt("id") + "]";
            float tw = textPaint.measureText(tag);
            float bgW = tw + pad * 2f;
            float bgH = textH + pad * 2f;
            float bgLeft = Math.max(0f, Math.min(output.getWidth() - bgW, left));
            float bgTop = Math.max(0f, Math.min(output.getHeight() - bgH, top - bgH));
            canvas.drawRect(new RectF(bgLeft, bgTop, bgLeft + bgW, bgTop + bgH), fillPaint);
            canvas.drawText(tag, bgLeft + pad, bgTop + pad - fm.ascent, textPaint);
        }
    }

    private static String encodeScreenshotJpeg(AccessibilityService.ScreenshotResult screenshot,
                                               JSONArray marks, int screenW, int screenH) {
        Bitmap softwareBitmap = null;
        Bitmap scaledBitmap = null;
        try {
            softwareBitmap = decodeScreenshotBitmap(screenshot);
            if (softwareBitmap == null) {
                return "";
            }
            int width = softwareBitmap.getWidth();
            int height = softwareBitmap.getHeight();
            if (width <= 0 || height <= 0) {
                return "";
            }
            Bitmap output = softwareBitmap;
            if (width > 720) {
                int targetHeight = Math.max(1, Math.round(height * (720f / (float) width)));
                scaledBitmap = Bitmap.createScaledBitmap(softwareBitmap, 720, targetHeight, true);
                if (scaledBitmap != null) {
                    output = scaledBitmap;
                }
            }
            annotateSetOfMark(new Canvas(output), output, marks, screenW, screenH);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!output.compress(Bitmap.CompressFormat.JPEG, 70, out)) {
                return "";
            }
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            Log.w(TAG, "screenshot encode failed", t);
            return "";
        } finally {
            if (scaledBitmap != null && scaledBitmap != softwareBitmap) {
                try {
                    scaledBitmap.recycle();
                } catch (Exception ignored) {
                }
            }
            if (softwareBitmap != null) {
                try {
                    softwareBitmap.recycle();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private JSONObject captureZoomRegion(int left, int top, int right, int bottom) {
        final ScreenAgentService svc = instance;
        if (svc == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return new JSONObject();
        }
        DisplayMetrics dm = svc.getResources().getDisplayMetrics();
        final int screenW = Math.max(1, dm.widthPixels);
        final int screenH = Math.max(1, dm.heightPixels);
        final CountDownLatch latch = new CountDownLatch(1);
        final JSONObject[] result = new JSONObject[]{new JSONObject()};
        final Runnable capture = () -> {
            try {
                svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.workers,
                        new AccessibilityService.TakeScreenshotCallback() {
                            @Override
                            public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                                Bitmap software = null;
                                Bitmap crop = null;
                                Bitmap zoomed = null;
                                try {
                                    software = decodeScreenshotBitmap(screenshot);
                                    if (software == null) {
                                        result[0] = err("screenshot capture returned no bitmap");
                                        return;
                                    }
                                    int bw = software.getWidth();
                                    int bh = software.getHeight();
                                    float sx = bw / (float) screenW;
                                    float sy = bh / (float) screenH;
                                    int l = Math.max(0, Math.min(bw - 1, Math.round(left * sx)));
                                    int t = Math.max(0, Math.min(bh - 1, Math.round(top * sy)));
                                    int r = Math.max(l + 1, Math.min(bw, Math.round(right * sx)));
                                    int b = Math.max(t + 1, Math.min(bh, Math.round(bottom * sy)));
                                    int cw = r - l;
                                    int ch = b - t;
                                    crop = Bitmap.createBitmap(software, l, t, cw, ch);
                                    int nw = Math.min(1440, Math.max(1, cw * 2));
                                    int nh = Math.min(1440, Math.max(1, ch * 2));
                                    zoomed = Bitmap.createScaledBitmap(crop, nw, nh, true);
                                    if (zoomed == null) {
                                        result[0] = err("zoom region scale failed");
                                        return;
                                    }
                                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                                    if (!zoomed.compress(Bitmap.CompressFormat.JPEG, 82, out)) {
                                        result[0] = err("zoom region encode failed");
                                        return;
                                    }
                                    JSONObject o = ok("zoom_region");
                                    o.put("image_base64", Base64.encodeToString(
                                            out.toByteArray(), Base64.NO_WRAP));
                                    o.put("mime_type", "image/jpeg");
                                    o.put("width", nw);
                                    o.put("height", nh);
                                    o.put("source_width", cw);
                                    o.put("source_height", ch);
                                    result[0] = o;
                                } catch (Throwable t2) {
                                    Log.w(TAG, "zoom_region failed", t2);
                                    result[0] = errorNow("zoom_region",
                                            "zoom_region failed: " + t2.getMessage());
                                } finally {
                                    if (zoomed != null && zoomed != crop) {
                                        try { zoomed.recycle(); } catch (Exception ignored) {}
                                    }
                                    if (crop != null && crop != software) {
                                        try { crop.recycle(); } catch (Exception ignored) {}
                                    }
                                    if (software != null) {
                                        try { software.recycle(); } catch (Exception ignored) {}
                                    }
                                    latch.countDown();
                                }
                            }

                            @Override
                            public void onFailure(int errorCode) {
                                try {
                                    result[0] = errorNow("zoom_region",
                                            "screenshot failed: " + errorCode);
                                } catch (Exception ignored) {
                                }
                                latch.countDown();
                            }
                        });
            } catch (Throwable t) {
                Log.w(TAG, "zoom_region unavailable", t);
                latch.countDown();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            capture.run();
        } else {
            svc.mainHandler.post(capture);
        }
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) {
                return errorNow("zoom_region", "zoom screenshot timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return errorNow("zoom_region", "zoom region interrupted");
        }
        return result[0];
    }

    // --------------------------------------------------------------- helpers

    private <T> T onMain(Callable<T> task, T fallback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return task.call();
            } catch (Exception e) {
                Log.e(TAG, "main task failed", e);
                return fallback;
            }
        }
        final Object[] holder = new Object[]{fallback};
        final CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                holder[0] = task.call();
            } catch (Exception e) {
                Log.e(TAG, "main task failed", e);
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                Log.w(TAG, "main task timed out");
                return fallback;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallback;
        }
        @SuppressWarnings("unchecked")
        T result = (T) holder[0];
        return result;
    }

    private static JSONObject ok(String action) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("action", action);
        return o;
    }

    private static JSONObject err(String message) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("ok", false);
        o.put("error", message == null ? "error" : message);
        return o;
    }

    private static JSONObject errorNow(String action, String message) {
        try {
            JSONObject o = err(message);
            o.put("action", action);
            return o;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static String safe(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    private static String clip(String s, int max) {
        String t = s == null ? "" : s.trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "\u2026";
    }

    private static String simpleClass(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }
}
