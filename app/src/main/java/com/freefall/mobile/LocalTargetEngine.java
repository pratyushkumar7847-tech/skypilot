package com.freefall.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reverse-engineered local-first window targeting engine.
 * Combines patterns from:
 *  - saadkamal/opensky (check active window locally before calling LLM)
 *  - DanielOu1208/stardive (numbered element targeting & zero-latency interrupts)
 *  - himanshujain112/skytaps (Hindi/English offline phone commands & reels scroll)
 *
 * Only intercepts unambiguous single-step commands (e.g., "tap 3", "click Search",
 * "subscribe pe click karo", "scroll down", "agla reel"). Multi-step goals always
 * pass through to the full Gemini vision planner.
 */
public final class LocalTargetEngine {

    private static final Pattern NUMBER_TAP_PATTERN = Pattern.compile(
            "^(?:tap|click|press|select|open|dabao|chuno)\\s+#?(\\d{1,3})$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DIRECT_TAP_EN = Pattern.compile(
            "^(?:tap|click|press|hit|select)\\s+(?:on\\s+|the\\s+)?(.{1,40})$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DIRECT_TAP_HI = Pattern.compile(
            "^(.{1,40})\\s+(?:pe|par|ko)\\s+(?:tap|click|dabao|press|chalao)(?:\\s+karo|\\s+kar\\s+do)?$",
            Pattern.CASE_INSENSITIVE);

    private LocalTargetEngine() {
    }

    /**
     * Attempts to resolve a single-step user goal locally against the live
     * Accessibility tree with 0ms LLM latency.
     *
     * @return a ready-to-execute action JSONObject, or null to let Gemini plan.
     */
    public static JSONObject tryLocalAction(String rawGoal, JSONArray liveElements) {
        if (rawGoal == null) {
            return null;
        }
        String goal = rawGoal.trim();
        if (goal.isEmpty() || goal.length() > 64) {
            return null;
        }
        String lower = goal.toLowerCase(Locale.US);

        // Multi-step markers -> always let full vision planner handle
        if (lower.contains(" and ") || lower.contains(" then ") || lower.contains(" aur ")
                || lower.contains(" phir ") || lower.contains(" search ") || lower.contains(" bhejo")
                || lower.contains(" send ") || lower.contains(" message ") || lower.contains(" episode")) {
            return null;
        }

        // 1. Offline instant navigation & reels commands (SkyTaps + Stardive pattern)
        if (matchesAny(lower, "scroll down", "neeche scroll", "neeche scroll karo",
                "niche scroll", "niche jao", "next reel", "agla reel", "next short", "agla short")) {
            return buildSimple("scroll_down", "Scrolling down");
        }
        if (matchesAny(lower, "scroll up", "upar scroll", "upar scroll karo",
                "upar jao", "previous reel", "pichla reel")) {
            return buildSimple("scroll_up", "Scrolling up");
        }
        if (matchesAny(lower, "go back", "back", "peeche jao", "piche jao", "wapas jao")) {
            return buildSimple("back", "Going back");
        }
        if (matchesAny(lower, "go home", "home", "home screen", "ghar jao")) {
            return buildSimple("home", "Going home");
        }

        // 2. Direct numbered control tap: "tap 12", "click 3" (OpenSky + Stardive)
        Matcher numMatcher = NUMBER_TAP_PATTERN.matcher(goal);
        if (numMatcher.matches()) {
            try {
                int id = Integer.parseInt(numMatcher.group(1));
                if (id >= 1 && id <= 120) {
                    JSONObject obj = new JSONObject();
                    obj.put("action", "tap_id");
                    obj.put("id", id);
                    obj.put("target", "#" + id);
                    obj.put("reply", "Tapped #" + id);
                    obj.put("local_fast_path", true);
                    return obj;
                }
            } catch (Exception ignored) {
            }
            return null;
        }

        if (liveElements == null || liveElements.length() == 0) {
            return null;
        }

        // 3. Direct named control tap in active window using live cx/cy bounds (OpenSky local targeting)
        String targetLabel = extractTapLabel(goal);
        if (targetLabel == null || targetLabel.isEmpty()) {
            return null;
        }
        JSONObject bestEl = findBestClickableElement(liveElements, targetLabel);
        if (bestEl != null) {
            int cx = bestEl.optInt("cx", -1);
            int cy = bestEl.optInt("cy", -1);
            if (cx > 0 && cy > 0) {
                try {
                    JSONObject obj = new JSONObject();
                    obj.put("action", "tap_xy");
                    obj.put("x", cx);
                    obj.put("y", cy);
                    obj.put("target", targetLabel);
                    obj.put("reply", "Tapped " + targetLabel);
                    obj.put("local_fast_path", true);
                    return obj;
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static String extractTapLabel(String goal) {
        Matcher mEn = DIRECT_TAP_EN.matcher(goal);
        if (mEn.matches()) {
            return stripTrailingNoise(mEn.group(1).trim());
        }
        Matcher mHi = DIRECT_TAP_HI.matcher(goal);
        if (mHi.matches()) {
            return stripTrailingNoise(mHi.group(1).trim());
        }
        return null;
    }

    private static String stripTrailingNoise(String s) {
        String out = s.replaceAll("(?i)\\s+(?:button|icon|tab|option)$", "").trim();
        if (out.startsWith("\"") && out.endsWith("\"") && out.length() > 2) {
            out = out.substring(1, out.length() - 1).trim();
        }
        return out;
    }

    private static JSONObject findBestClickableElement(JSONArray elements, String query) {
        String q = query.toLowerCase(Locale.US).trim();
        JSONObject bestEl = null;
        int bestScore = 0;
        for (int i = 0; i < elements.length(); i++) {
            JSONObject el = elements.optJSONObject(i);
            if (el == null) {
                continue;
            }
            if (el.optInt("cx", -1) <= 0 || el.optInt("cy", -1) <= 0) {
                continue;
            }
            String text = el.optString("text", "").trim();
            String desc = el.optString("desc", "").trim();
            String label = !text.isEmpty() ? text : desc;
            if (label.isEmpty()) {
                continue;
            }
            String low = label.toLowerCase(Locale.US);
            int score = 0;
            if (low.equals(q)) {
                score = 100;
            } else if (low.startsWith(q + " ") || low.equals(q + " button")) {
                score = 85;
            } else if (low.contains(q) && low.length() <= q.length() + 18) {
                score = 70;
            }
            if (score > 0 && el.optBoolean("clickable", false)) {
                score += 10;
            }
            if (score > bestScore) {
                bestScore = score;
                bestEl = el;
            }
        }
        return bestScore >= 75 ? bestEl : null;
    }

    private static boolean matchesAny(String lower, String... options) {
        for (String opt : options) {
            if (lower.equals(opt)) {
                return true;
            }
        }
        return false;
    }

    private static JSONObject buildSimple(String action, String reply) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("action", action);
            obj.put("reply", reply);
            obj.put("local_fast_path", true);
            return obj;
        } catch (Exception e) {
            return null;
        }
    }
}
