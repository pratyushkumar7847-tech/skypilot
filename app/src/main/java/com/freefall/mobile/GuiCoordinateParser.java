package com.freefall.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stardive v1.2.0 GUI-grounding coordinate parser.
 *
 * GUI grounding models (GUI-Owl-1.5, UI-TARS-1.5, Open-AutoGLM /
 * autoglm-phone) return coordinates on a normalized 0-1000 grid. When no
 * Accessibility tap_id is available this parser maps that grid onto the
 * current screen pixels, then the agent performs a 400ms Check-Then-Act
 * verification and a 2x zoom_region retry when the tap had no effect.
 */
public final class GuiCoordinateParser {
    public static final double NORMALIZED_MAX = 1000.0;
    public static final long CHECK_THEN_ACT_MS = 400L;
    public static final int ZOOM_FACTOR = 2;
    public static final int ZOOM_RETRY_LIMIT = 2;
    public static final String COORD_SPACE_NORMALIZED = "0-1000";

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    private GuiCoordinateParser() {
    }

    public static final class Point {
        public final int x;
        public final int y;
        public final boolean normalized;
        public final double rawX;
        public final double rawY;

        Point(int x, int y, boolean normalized, double rawX, double rawY) {
            this.x = x;
            this.y = y;
            this.normalized = normalized;
            this.rawX = rawX;
            this.rawY = rawY;
        }
    }

    /** Parses a coordinate pair from text like "(500, 250)" or "500 250". */
    public static double[] parsePair(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        List<Double> values = new ArrayList<>();
        Matcher m = NUMBER.matcher(raw);
        while (m.find() && values.size() < 2) {
            try {
                values.add(Double.parseDouble(m.group()));
            } catch (NumberFormatException ignored) {
            }
        }
        if (values.size() < 2) {
            return null;
        }
        return new double[]{values.get(0), values.get(1)};
    }

    /** Maps a normalized 0-1000 point to screen pixels, clamped to the screen. */
    public static int[] normalizedToPixels(double nx, double ny, int screenW, int screenH) {
        int w = Math.max(1, screenW);
        int h = Math.max(1, screenH);
        double cx = Math.max(0.0, Math.min(NORMALIZED_MAX, nx));
        double cy = Math.max(0.0, Math.min(NORMALIZED_MAX, ny));
        int px = (int) Math.round(cx / NORMALIZED_MAX * w);
        int py = (int) Math.round(cy / NORMALIZED_MAX * h);
        px = Math.max(0, Math.min(w - 1, px));
        py = Math.max(0, Math.min(h - 1, py));
        return new int[]{px, py};
    }

    public static boolean isNormalizedSpace(JSONObject obj) {
        if (obj == null) {
            return false;
        }
        if (obj.optBoolean("normalized", false) || obj.optBoolean("normalized_1000", false)) {
            return true;
        }
        String space = obj.optString("coord_space", obj.optString("coordinate_space", ""));
        if (space == null) {
            return false;
        }
        String lowered = space.trim().toLowerCase(Locale.ROOT);
        return lowered.equals(COORD_SPACE_NORMALIZED) || lowered.equals("normalized")
                || lowered.equals("norm1000") || lowered.equals("0..1000")
                || lowered.equals("0_1000");
    }

    private static Double numeric(JSONObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        Object value = obj.opt(key);
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static double[] readPair(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        Double x = numeric(obj, "x");
        Double y = numeric(obj, "y");
        if (x != null && y != null) {
            return new double[]{x, y};
        }
        for (String key : new String[]{"point", "coordinates", "coord", "position"}) {
            Object value = obj.opt(key);
            if (value instanceof String) {
                double[] pair = parsePair((String) value);
                if (pair != null) {
                    return pair;
                }
            } else if (value instanceof JSONArray) {
                JSONArray arr = (JSONArray) value;
                if (arr.length() >= 2) {
                    return new double[]{arr.optDouble(0), arr.optDouble(1)};
                }
            } else if (value instanceof JSONObject) {
                double[] nested = readPair((JSONObject) value);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    /**
     * Reads a point from a decision (or its params object). GUI-grounding
     * presets and explicit coord_space/normalized flags use the 0-1000 grid.
     */
    public static Point parsePoint(JSONObject decision, int screenW, int screenH,
                                   boolean guiGroundingPreset) {
        if (decision == null) {
            return null;
        }
        JSONObject params = decision.optJSONObject("params");
        double[] pair = readPair(decision);
        JSONObject source = decision;
        if (pair == null && params != null) {
            pair = readPair(params);
            source = params;
        }
        if (pair == null) {
            return null;
        }
        boolean normalized = guiGroundingPreset || isNormalizedSpace(decision)
                || (params != null && isNormalizedSpace(params));
        if (normalized) {
            int[] px = normalizedToPixels(pair[0], pair[1], screenW, screenH);
            return new Point(px[0], px[1], true, pair[0], pair[1]);
        }
        int x = (int) Math.round(pair[0]);
        int y = (int) Math.round(pair[1]);
        return new Point(x, y, false, pair[0], pair[1]);
    }

    /**
     * Converts a normalized 0-1000 coordinate decision into pixel coordinates
     * and marks visual_fallback/normalized_1000 for the Check-Then-Act retry.
     */
    public static boolean normalizeDecision(JSONObject decision, int screenW, int screenH,
                                            boolean guiGroundingPreset) {
        if (decision == null) {
            return false;
        }
        String action = decision.optString("action", "").trim().toLowerCase(Locale.ROOT);
        boolean coordinateTap = "tap_xy".equals(action) || "human_tap".equals(action)
                || "long_press".equals(action);
        boolean coordinateSwipe = "swipe".equals(action) || "human_swipe".equals(action);
        if (!coordinateTap && !coordinateSwipe) {
            return false;
        }
        JSONObject params = decision.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
            try {
                decision.put("params", params);
            } catch (Exception ignored) {
            }
        }
        boolean changed = false;
        if (coordinateTap) {
            Point point = parsePoint(decision, screenW, screenH, guiGroundingPreset);
            if (point == null) {
                return false;
            }
            if (point.normalized) {
                try {
                    decision.put("x", point.x);
                    decision.put("y", point.y);
                    decision.put("normalized_1000", true);
                    decision.put("visual_fallback", true);
                    decision.put("raw_x", point.rawX);
                    decision.put("raw_y", point.rawY);
                    params.put("x", point.x);
                    params.put("y", point.y);
                    params.put("normalized_1000", true);
                    params.put("visual_fallback", true);
                    changed = true;
                } catch (Exception ignored) {
                }
            } else if (!params.has("x") || !params.has("y")) {
                try {
                    params.put("x", point.x);
                    params.put("y", point.y);
                    changed = true;
                } catch (Exception ignored) {
                }
            }
        } else {
            boolean normalized = guiGroundingPreset || isNormalizedSpace(decision)
                    || isNormalizedSpace(params);
            if (!normalized) {
                return false;
            }
            for (String[] pairKeys : new String[][]{
                    {"x1", "y1"}, {"x2", "y2"}}) {
                Double rx = numeric(params, pairKeys[0]);
                Double ry = numeric(params, pairKeys[1]);
                if (rx == null) {
                    rx = numeric(decision, pairKeys[0]);
                }
                if (ry == null) {
                    ry = numeric(decision, pairKeys[1]);
                }
                if (rx == null || ry == null) {
                    continue;
                }
                int[] px = normalizedToPixels(rx, ry, screenW, screenH);
                try {
                    decision.put(pairKeys[0], px[0]);
                    decision.put(pairKeys[1], px[1]);
                    params.put(pairKeys[0], px[0]);
                    params.put(pairKeys[1], px[1]);
                    changed = true;
                } catch (Exception ignored) {
                }
            }
            if (changed) {
                try {
                    decision.put("normalized_1000", true);
                    decision.put("visual_fallback", true);
                    params.put("normalized_1000", true);
                    params.put("visual_fallback", true);
                } catch (Exception ignored) {
                }
            }
        }
        return changed;
    }

    /** Region around a tapped point for the 2x zoom_region Check-Then-Act retry. */
    public static int[] zoomRegionForPoint(int x, int y, int screenW, int screenH) {
        int w = Math.max(1, screenW);
        int h = Math.max(1, screenH);
        int halfW = Math.max(120, w / 4);
        int halfH = Math.max(160, h / 4);
        int left = Math.max(0, Math.min(w - 8, x - halfW));
        int top = Math.max(0, Math.min(h - 8, y - halfH));
        int right = Math.max(left + 8, Math.min(w, x + halfW));
        int bottom = Math.max(top + 8, Math.min(h, y + halfH));
        return new int[]{left, top, right, bottom};
    }

    public static boolean shouldRetryWithZoom(JSONObject result) {
        if (result == null) {
            return false;
        }
        return result.optBoolean("tap_had_no_effect", false)
                && (result.optBoolean("visual_fallback", false)
                || result.optBoolean("normalized_1000", false)
                || result.optBoolean("human_gesture", false));
    }
}
