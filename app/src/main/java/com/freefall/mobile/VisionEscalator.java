package com.freefall.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Stardive v1.5.0 Dual-Brain Smart Vision Auto-Escalation.
 *
 * Keeps routine native Android screens on the 0ms Accessibility-Tree fast path
 * (zero image upload latency/tokens) and automatically escalates to Vision
 * screenshot + GUI coordinate grounding only when:
 *   1. A zoom_region crop is pending,
 *   2. The goal/context explicitly needs visual understanding,
 *   3. The previous action stalled/failed (stall recovery), OR
 *   4. The Accessibility tree has fewer than MIN_READABLE_NODES (games,
 *      canvas, Flutter/Unity or unlabeled WebViews).
 */
public final class VisionEscalator {

    public static final int MIN_READABLE_NODES = 3;

    private VisionEscalator() {
    }

    public static int countReadableNodes(JSONArray elements) {
        if (elements == null || elements.length() == 0) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < elements.length(); i++) {
            JSONObject el = elements.optJSONObject(i);
            if (el == null) {
                continue;
            }
            String text = el.optString("text", "").trim();
            String desc = el.optString("desc", el.optString("content_desc", "")).trim();
            String label = el.optString("label", "").trim();
            boolean interactive = el.optBoolean("clickable", false)
                    || el.optBoolean("editable", false);
            if (!text.isEmpty() || !desc.isEmpty() || !label.isEmpty() || interactive) {
                count++;
            }
        }
        return count;
    }

    public static String escalationReason(String goal, String visualContext,
                                          JSONArray liveElements, int step,
                                          int consecutiveStalls, boolean hasPendingZoom) {
        if (hasPendingZoom) {
            return "zoom";
        }
        if (GeminiClient.needsVisualContext(goal) || GeminiClient.needsVisualContext(visualContext)) {
            return "visual_goal";
        }
        if (consecutiveStalls >= 1) {
            return "stall_recovery";
        }
        String fgPkg = LiveScreenCache.getForegroundPackage();
        if (step >= 2 && fgPkg != null && (fgPkg.contains("youtube")
                || fgPkg.contains("chrome") || fgPkg.contains("browser")
                || fgPkg.contains("instagram") || fgPkg.contains("amazon")
                || fgPkg.contains("flipkart"))) {
            return "rich_app_visual";
        }
        if (step >= 3 && (step % 2 == 1)) {
            return "periodic_visual_check";
        }
        int readable = countReadableNodes(liveElements);
        if (readable < MIN_READABLE_NODES) {
            return "low_accessibility_nodes";
        }
        return "tree_fast_path";
    }

    public static boolean shouldEscalateVision(String goal, String visualContext,
                                               JSONArray liveElements, int step,
                                               int consecutiveStalls, boolean hasPendingZoom) {
        String reason = escalationReason(goal, visualContext, liveElements,
                step, consecutiveStalls, hasPendingZoom);
        return !"tree_fast_path".equals(reason);
    }
}
