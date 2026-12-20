package com.freefall.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reverse-engineered action line parser and element-aware coordinate snapper.
 *
 * Combines patterns from:
 *  - walidboulanouar/freefall (LineParser plain action lines + coordinate snap near known targets)
 *  - DanielOu1208/stardive (plain action line fallback syntax)
 */
public final class LineActionParser {

    public static final int SNAP_RADIUS_PX = 64;

    private static final Pattern TAP_ID_LINE = Pattern.compile(
            "^tap\\s+#?(\\d{1,3})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAP_XY_LINE = Pattern.compile(
            "^tap\\s+(\\d{1,4})\\s+(\\d{1,4})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TYPE_LINE = Pattern.compile(
            "^type\\s+\"([^\"]+)\"$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPEN_LINE = Pattern.compile(
            "^open\\s+\"([^\"]+)\"$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCROLL_LINE = Pattern.compile(
            "^scroll\\s+(down|up)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WAIT_LINE = Pattern.compile(
            "^wait(?:\\s+(\\d{1,4}))?$", Pattern.CASE_INSENSITIVE);

    private LineActionParser() {
    }

    /**
     * Parses a single plain-text command line (e.g. 'tap 12', 'type "hello"',
     * 'scroll down', 'open "YouTube"') into a Stardive decision JSONObject.
     * Used by GeminiClient.parseDecisionText as a resilient fallback when a
     * model emits plain action syntax instead of JSON.
     */
    public static JSONObject parseLine(String rawLine) {
        if (rawLine == null) {
            return null;
        }
        String firstLine = rawLine.trim();
        int nl = firstLine.indexOf('\n');
        if (nl > 0) {
            firstLine = firstLine.substring(0, nl).trim();
        }
        if (firstLine.isEmpty()) {
            return null;
        }
        try {
            Matcher m = TAP_ID_LINE.matcher(firstLine);
            if (m.matches()) {
                JSONObject o = new JSONObject();
                o.put("action", "tap_id");
                o.put("id", Integer.parseInt(m.group(1)));
                return o;
            }
            m = TAP_XY_LINE.matcher(firstLine);
            if (m.matches()) {
                JSONObject o = new JSONObject();
                o.put("action", "tap_xy");
                o.put("x", Integer.parseInt(m.group(1)));
                o.put("y", Integer.parseInt(m.group(2)));
                return o;
            }
            m = TYPE_LINE.matcher(firstLine);
            if (m.matches()) {
                JSONObject o = new JSONObject();
                o.put("action", "type_text");
                o.put("text", m.group(1));
                return o;
            }
            m = OPEN_LINE.matcher(firstLine);
            if (m.matches()) {
                JSONObject o = new JSONObject();
                o.put("action", "open_app");
                o.put("app", m.group(1));
                return o;
            }
            m = SCROLL_LINE.matcher(firstLine);
            if (m.matches()) {
                String dir = m.group(1).toLowerCase(Locale.US);
                JSONObject o = new JSONObject();
                o.put("action", "scroll");
                o.put("direction", dir);
                return o;
            }
            m = WAIT_LINE.matcher(firstLine);
            if (m.matches()) {
                JSONObject o = new JSONObject();
                o.put("action", "wait");
                if (m.group(1) != null) {
                    o.put("ms", Integer.parseInt(m.group(1)));
                }
                return o;
            }
            String low = firstLine.toLowerCase(Locale.US);
            if ("back".equals(low) || "home".equals(low) || "enter".equals(low)
                    || "press_enter".equals(low)) {
                JSONObject o = new JSONObject();
                o.put("action", "enter".equals(low) ? "press_enter" : low);
                return o;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Freefall-inspired coordinate safety snap:
     * When the model outputs raw (x, y) pixels, if an interactive accessibility
     * element's center lies within SNAP_RADIUS_PX, snap to that exact center so
     * slight coordinate drift never misses a button.
     */
    public static int[] snapCoordinates(int x, int y, JSONArray liveElements) {
        if (liveElements == null || liveElements.length() == 0 || x < 0 || y < 0) {
            return new int[]{x, y};
        }
        int bestX = x;
        int bestY = y;
        long bestDistSq = (long) SNAP_RADIUS_PX * SNAP_RADIUS_PX;
        for (int i = 0; i < liveElements.length(); i++) {
            JSONObject el = liveElements.optJSONObject(i);
            if (el == null) {
                continue;
            }
            int cx = el.optInt("cx", -1);
            int cy = el.optInt("cy", -1);
            if (cx <= 0 || cy <= 0) {
                continue;
            }
            long dx = cx - x;
            long dy = cy - y;
            long d2 = dx * dx + dy * dy;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                bestX = cx;
                bestY = cy;
            }
        }
        return new int[]{bestX, bestY};
    }
}
