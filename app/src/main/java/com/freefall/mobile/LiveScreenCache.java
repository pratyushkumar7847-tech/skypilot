package com.freefall.mobile;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Stardive v1.2.0 live screen cache.
 *
 * Instant layer (~20ms): refreshes the live Accessibility node tree and bounds
 * on every TYPE_WINDOW_STATE_CHANGED / TYPE_WINDOW_CONTENT_CHANGED event.
 * Background frame buffer: silently pre-captures the latest 540p compressed
 * JPEG (~30KB) in RAM through AccessibilityService.takeScreenshot(), throttled
 * to at most one capture every 1100ms and skipped when the UI signature/hash
 * has not changed. At speech-end the cached frame is read in 0ms.
 */
public final class LiveScreenCache {
    private static final String TAG = "StardiveLiveCache";
    public static final int MAX_FRAME_DIMENSION = 540;
    public static final int JPEG_QUALITY = 58;
    public static final long MIN_CAPTURE_INTERVAL_MS = 1100L;
    public static final long FRAME_FRESH_MS = 12000L;
    public static final int MAX_ELEMENTS = 120;
    public static final int MAX_TRAVERSED_NODES = 1200;
    private static final int MAX_NODE_DEPTH = 40;

    private static volatile AccessibilityService serviceRef;
    private static volatile HandlerThread cacheThread;
    private static volatile Handler cacheHandler;
    private static volatile ExecutorService captureExecutor;
    private static final AtomicBoolean attached = new AtomicBoolean(false);

    private static volatile JSONArray liveElements = new JSONArray();
    private static volatile String elementsLine = "no visible elements";
    private static volatile String screenHash = "";
    private static volatile String lastCapturedHash = "";
    private static volatile String frameBase64 = "";
    private static volatile byte[] frameBytes = new byte[0];
    private static volatile long lastNodeUpdateMs = 0L;
    private static volatile long lastCaptureAttemptMs = 0L;
    private static volatile long lastFrameMs = 0L;
    private static volatile boolean capturePending = true;
    private static volatile String foregroundPackage = "";

    private static final Runnable captureTick = new Runnable() {
        @Override
        public void run() {
            try {
                maybeCaptureFrame();
            } catch (Throwable t) {
                Log.w(TAG, "live frame capture tick failed", t);
            }
            Handler handler = cacheHandler;
            if (handler != null && attached.get()) {
                handler.postDelayed(this, MIN_CAPTURE_INTERVAL_MS);
            }
        }
    };

    private LiveScreenCache() {
    }

    public static void attach(AccessibilityService service) {
        if (service == null) {
            return;
        }
        serviceRef = service;
        captureExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "stardive-live-frame");
            t.setDaemon(true);
            return t;
        });
        if (attached.compareAndSet(false, true)) {
            HandlerThread thread = new HandlerThread("stardive-live-screen");
            thread.start();
            cacheThread = thread;
            cacheHandler = new Handler(thread.getLooper());
        }
        refreshNodes(service);
        cacheHandler.removeCallbacks(captureTick);
        cacheHandler.postDelayed(captureTick, 250L);
    }

    public static void detach() {
        attached.set(false);
        Handler handler = cacheHandler;
        if (handler != null) {
            handler.removeCallbacks(captureTick);
            handler.removeCallbacksAndMessages(null);
        }
        HandlerThread thread = cacheThread;
        if (thread != null) {
            thread.quitSafely();
        }
        cacheThread = null;
        cacheHandler = null;
        ExecutorService executor = captureExecutor;
        if (executor != null) {
            executor.shutdownNow();
        }
        captureExecutor = null;
        serviceRef = null;
        frameBase64 = "";
        frameBytes = new byte[0];
        lastCapturedHash = "";
        screenHash = "";
        foregroundPackage = "";
    }

    public static boolean isAttached() {
        return attached.get() && serviceRef != null;
    }

    /** Called from ScreenAgentService.onAccessibilityEvent for every UI event. */
    public static void onAccessibilityEvent(AccessibilityService service, AccessibilityEvent event) {
        if (service == null || event == null) {
            return;
        }
        serviceRef = service;
        if (!attached.get()) {
            attach(service);
        }
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && pkg.length() > 0) {
                foregroundPackage = pkg.toString();
            }
            refreshNodes(service);
        }
    }

    /**
     * Instant layer: walks the live Accessibility tree (bounded to 120 elements
     * and 1200 nodes) and publishes elements + bounds + hash immediately.
     */
    public static void refreshNodes(AccessibilityService service) {
        if (service == null) {
            return;
        }
        try {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root == null) {
                return;
            }
            DisplayMetrics dm = service.getResources().getDisplayMetrics();
            int screenW = Math.max(1, dm.widthPixels);
            int screenH = Math.max(1, dm.heightPixels);
            JSONArray elements = new JSONArray();
            StringBuilder signature = new StringBuilder();
            ArrayDeque<Object[]> queue = new ArrayDeque<>();
            queue.add(new Object[]{root, 0});
            int visited = 0;
            int accepted = 0;
            while (!queue.isEmpty() && visited < MAX_TRAVERSED_NODES && accepted < MAX_ELEMENTS) {
                Object[] item = queue.poll();
                AccessibilityNodeInfo node = (AccessibilityNodeInfo) item[0];
                int depth = (Integer) item[1];
                visited++;
                if (node == null || depth > MAX_NODE_DEPTH) {
                    continue;
                }
                try {
                    String text = safe(node.getText());
                    String desc = safe(node.getContentDescription());
                    boolean clickable = node.isClickable();
                    boolean editable = node.isEditable();
                    boolean visible = node.isVisibleToUser();
                    boolean meaningful = clickable || editable || !text.isEmpty() || !desc.isEmpty();
                    if (visible && meaningful) {
                        Rect r = new Rect();
                        node.getBoundsInScreen(r);
                        boolean onScreen = r.width() > 0 && r.height() > 0
                                && r.right > 0 && r.bottom > 0
                                && r.left < screenW && r.top < screenH;
                        if (onScreen && accepted < MAX_ELEMENTS) {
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
                            elements.put(e);
                            accepted++;
                            signature.append(r.left).append(',').append(r.top).append(',')
                                    .append(r.width()).append(',').append(r.height()).append('|')
                                    .append(text).append('|').append(desc).append(';');
                        }
                    }
                    int childCount = node.getChildCount();
                    for (int i = 0; i < childCount; i++) {
                        AccessibilityNodeInfo child = node.getChild(i);
                        if (child != null) {
                            queue.add(new Object[]{child, depth + 1});
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            String newHash = sha256Hex(signature.toString());
            boolean changed = !newHash.equals(screenHash);
            liveElements = elements;
            elementsLine = buildElementsLine(elements);
            screenHash = newHash;
            lastNodeUpdateMs = SystemClock.uptimeMillis();
            if (changed) {
                capturePending = true;
            }
        } catch (Exception e) {
            Log.w(TAG, "refreshNodes failed", e);
        }
    }

    /** Background capture loop: throttled >=1100ms, skipped if hash unchanged. */
    private static void maybeCaptureFrame() {
        if (!attached.get()) {
            return;
        }
        final AccessibilityService service = serviceRef;
        if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!capturePending) {
            return;
        }
        if (now - lastCaptureAttemptMs < MIN_CAPTURE_INTERVAL_MS) {
            return;
        }
        String currentHash = screenHash;
        if (currentHash == null || currentHash.isEmpty()) {
            return;
        }
        if (currentHash.equals(lastCapturedHash)) {
            capturePending = false;
            return;
        }
        if (ScreenAgentService.isProtectedScreenActive()) {
            // Banking/UPI/password screens are never cached or streamed.
            capturePending = false;
            return;
        }
        lastCaptureAttemptMs = now;
        capturePending = false;
        try {
            service.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, captureExecutor,
                    new AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(AccessibilityService.ScreenshotResult screenshot) {
                            try {
                                String encoded = encodeFrame540(screenshot);
                                if (encoded != null && !encoded.isEmpty()) {
                                    frameBase64 = encoded;
                                    lastFrameMs = SystemClock.elapsedRealtime();
                                    lastCapturedHash = currentHash;
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "live frame encode failed", t);
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            Log.w(TAG, "live frame capture failed: " + errorCode);
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "live frame capture unavailable", t);
        }
    }

    private static String encodeFrame540(AccessibilityService.ScreenshotResult screenshot) {
        HardwareBuffer buffer = null;
        Bitmap hardwareBitmap = null;
        Bitmap software = null;
        Bitmap scaled = null;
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
            software = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (software == null) {
                return null;
            }
            int width = software.getWidth();
            int height = software.getHeight();
            if (width <= 0 || height <= 0) {
                return null;
            }
            Bitmap output = software;
            if (width > MAX_FRAME_DIMENSION || height > MAX_FRAME_DIMENSION) {
                float scale = Math.min(MAX_FRAME_DIMENSION / (float) width,
                        MAX_FRAME_DIMENSION / (float) height);
                int targetW = Math.max(1, Math.round(width * scale));
                int targetH = Math.max(1, Math.round(height * scale));
                scaled = Bitmap.createScaledBitmap(software, targetW, targetH, true);
                if (scaled != null) {
                    output = scaled;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!output.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                return null;
            }
            frameBytes = out.toByteArray();
            return Base64.encodeToString(frameBytes, Base64.NO_WRAP);
        } catch (Throwable t) {
            Log.w(TAG, "live frame decode failed", t);
            return null;
        } finally {
            if (scaled != null && scaled != software) {
                try { scaled.recycle(); } catch (Exception ignored) {}
            }
            if (software != null) {
                try { software.recycle(); } catch (Exception ignored) {}
            }
            if (hardwareBitmap != null) {
                try { hardwareBitmap.recycle(); } catch (Exception ignored) {}
            }
            if (buffer != null) {
                try { buffer.close(); } catch (Exception ignored) {}
            }
        }
    }

    /** 0ms cached 540p JPEG base64, or "" when no frame has been cached yet. */
    public static String getLatestFrameBase64() {
        return frameBase64 == null ? "" : frameBase64;
    }

    /** Fresh cached frame (default max age 12s), or "" when stale/empty. */
    public static String getFreshFrameBase64() {
        String frame = frameBase64;
        if (frame == null || frame.isEmpty()) {
            return "";
        }
        if (SystemClock.elapsedRealtime() - lastFrameMs > FRAME_FRESH_MS) {
            return "";
        }
        return frame;
    }

    public static byte[] getLatestFrameBytes() {
        byte[] bytes = frameBytes;
        return bytes == null ? new byte[0] : bytes;
    }

    public static String getScreenHash() {
        return screenHash == null ? "" : screenHash;
    }

    public static long getLastNodeUpdateMs() {
        return lastNodeUpdateMs;
    }

    public static long getLastFrameMs() {
        return lastFrameMs;
    }

    /** Foreground package last reported by AccessibilityEvent (UI updates). */
    public static String getForegroundPackage() {
        return foregroundPackage == null ? "" : foregroundPackage;
    }

    public static JSONArray getLiveElements() {
        return liveElements;
    }

    public static String getElementsLine() {
        return elementsLine;
    }

    public static JSONObject snapshot() throws Exception {
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("version", ScreenAgentService.VERSION);
        out.put("screen_hash", getScreenHash());
        out.put("elements", getLiveElements());
        out.put("elements_line", getElementsLine());
        out.put("node_update_ms", lastNodeUpdateMs);
        out.put("frame_ms", lastFrameMs);
        out.put("frame_age_ms", lastFrameMs <= 0L ? -1L
                : Math.max(0L, SystemClock.elapsedRealtime() - lastFrameMs));
        out.put("frame_bytes", frameBytes == null ? 0 : frameBytes.length);
        out.put("frame_base64", getLatestFrameBase64());
        return out;
    }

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
            if (e.optBoolean("editable", false)) {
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

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input == null ? 0 : input.hashCode());
        }
    }

    private static String safe(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
