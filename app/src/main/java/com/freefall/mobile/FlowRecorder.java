package com.freefall.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Stardive v1.5.0 Zero-LLM Action Flow Recorder, Deterministic Replay & Auto-Repair.
 *
 * Records successful multi-step agent actions with element identity (action,
 * matched label, package, coordinates, input text). Saved flows replay locally
 * with ZERO LLM API calls; if an app UI changes and any step fails, replay
 * halts safely and builds a focused repairGoal so AgentRunner repairs only the
 * diverged remainder.
 */
public final class FlowRecorder {

    private static final String FLOWS_FILE = "stardive_flows_v150.json";
    public static final int MAX_RECORDED_STEPS = 25;
    private static final long STEP_SETTLE_MS = 220L;

    private static final Set<String> REPLAYABLE_ACTIONS = new HashSet<>(Arrays.asList(
            "open_app", "open_deep_link", "open_adfree_browser",
            "tap_text", "tap_xy", "human_tap", "type_text",
            "press_enter", "submit_search", "scroll", "scroll_down",
            "scroll_up", "back", "home", "wait"));

    private static final Object LOCK = new Object();
    private static String activeGoal = "";
    private static final List<JSONObject> activeSteps = new ArrayList<>();

    public static final class ReplayResult {
        public final boolean ok;
        public final boolean diverged;
        public final boolean blocked;
        public final int completedSteps;
        public final int totalSteps;
        public final String flowName;
        public final String repairGoal;
        public final String error;

        ReplayResult(boolean ok, boolean diverged, boolean blocked,
                     int completedSteps, int totalSteps, String flowName,
                     String repairGoal, String error) {
            this.ok = ok;
            this.diverged = diverged;
            this.blocked = blocked;
            this.completedSteps = completedSteps;
            this.totalSteps = totalSteps;
            this.flowName = flowName == null ? "" : flowName;
            this.repairGoal = repairGoal == null ? "" : repairGoal;
            this.error = error == null ? "" : error;
        }
    }

    private FlowRecorder() {
    }

    public static void startRun(String goal) {
        synchronized (LOCK) {
            activeGoal = goal == null ? "" : goal.trim();
            activeSteps.clear();
        }
    }

    public static void recordStep(String goal, JSONObject req, JSONObject resp) {
        if (req == null || resp == null || !resp.optBoolean("ok", false)) {
            return;
        }
        String action = req.optString("action", "").trim();
        if ("batch_actions".equals(action)) {
            JSONArray sub = req.optJSONArray("steps");
            if (sub != null) {
                for (int i = 0; i < sub.length(); i++) {
                    JSONObject item = sub.optJSONObject(i);
                    if (item != null) {
                        recordSingleStep(goal, item, resp);
                    }
                }
            }
            return;
        }
        recordSingleStep(goal, req, resp);
    }

    private static void recordSingleStep(String goal, JSONObject req, JSONObject resp) {
        String action = req.optString("action", "").trim();
        // Convert ephemeral tap_id into stable tap_text (using matched label) or human_tap
        if ("tap_id".equals(action) || "tap_number".equals(action)) {
            String matched = resp.optString("matched", "").trim();
            if (!matched.isEmpty()) {
                action = "tap_text";
            } else if (resp.has("x") && resp.has("y")) {
                action = "human_tap";
            } else {
                return;
            }
        }
        if (!REPLAYABLE_ACTIONS.contains(action)) {
            return;
        }
        try {
            JSONObject step = new JSONObject();
            step.put("action", action);
            String pkg = LiveScreenCache.getForegroundPackage();
            if (!pkg.isEmpty()) {
                step.put("package", pkg);
            }
            String matched = resp.optString("matched", "").trim();
            String text = req.optString("text", "").trim();
            if ("tap_text".equals(action)) {
                String label = !text.isEmpty() ? text : matched;
                if (label.isEmpty()) {
                    return;
                }
                step.put("text", label);
            } else if (!text.isEmpty()) {
                step.put("text", text);
            }
            if (req.has("app")) {
                step.put("app", req.optString("app", ""));
            }
            if (req.has("url")) {
                step.put("url", req.optString("url", ""));
            }
            if (req.has("uri")) {
                step.put("uri", req.optString("uri", ""));
            }
            if (req.has("direction")) {
                step.put("direction", req.optString("direction", "down"));
            }
            if (req.has("ms")) {
                step.put("ms", req.optInt("ms", 300));
            }
            if ("tap_xy".equals(action) || "human_tap".equals(action)) {
                int x = req.has("x") ? req.optInt("x", -1) : resp.optInt("x", -1);
                int y = req.has("y") ? req.optInt("y", -1) : resp.optInt("y", -1);
                if (x >= 0 && y >= 0) {
                    step.put("x", x);
                    step.put("y", y);
                }
            }
            synchronized (LOCK) {
                if (activeGoal.isEmpty() && goal != null) {
                    activeGoal = goal.trim();
                }
                if (activeSteps.size() < MAX_RECORDED_STEPS) {
                    activeSteps.add(step);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static String normalizeName(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}\\s_-]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    public static boolean saveLastFlow(Context context, String rawName) {
        String key = normalizeName(rawName);
        if (context == null || key.isEmpty()) {
            return false;
        }
        String goalCopy;
        JSONArray stepsArr = new JSONArray();
        synchronized (LOCK) {
            if (activeSteps.isEmpty()) {
                return false;
            }
            goalCopy = activeGoal;
            for (JSONObject s : activeSteps) {
                stepsArr.put(s);
            }
        }
        try {
            JSONObject db = loadDb(context);
            JSONObject entry = new JSONObject();
            entry.put("name", key);
            entry.put("goal", goalCopy);
            entry.put("saved_at_ms", System.currentTimeMillis());
            entry.put("steps", stepsArr);
            db.put(key, entry);
            saveDb(context, db);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean deleteFlow(Context context, String rawName) {
        String key = normalizeName(rawName);
        if (context == null || key.isEmpty()) {
            return false;
        }
        try {
            JSONObject db = loadDb(context);
            if (!db.has(key)) {
                return false;
            }
            db.remove(key);
            saveDb(context, db);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static List<String> listFlowNames(Context context) {
        List<String> names = new ArrayList<>();
        if (context == null) {
            return names;
        }
        try {
            JSONObject db = loadDb(context);
            Iterator<String> it = db.keys();
            while (it.hasNext()) {
                names.add(it.next());
            }
            Collections.sort(names);
        } catch (Exception ignored) {
        }
        return names;
    }

    /**
     * Replays a saved flow with ZERO LLM calls. Must be called on a worker thread.
     * On divergence, stops safely and constructs a focused repairGoal.
     */
    public static ReplayResult replayFlow(Context context, String rawName) {
        String key = normalizeName(rawName);
        if (context == null || key.isEmpty()) {
            return new ReplayResult(false, false, false, 0, 0, key, "", "Invalid flow name");
        }
        if (Prefs.isCoachMode(context)) {
            return new ReplayResult(false, false, true, 0, 0, key, "",
                    "Coach Mode ON hai — flow replay blocked");
        }
        JSONObject entry;
        try {
            JSONObject db = loadDb(context);
            entry = db.optJSONObject(key);
        } catch (Exception e) {
            return new ReplayResult(false, false, false, 0, 0, key, "", "Could not read flows");
        }
        if (entry == null) {
            return new ReplayResult(false, false, false, 0, 0, key, "",
                    "Flow nahi mila: " + key);
        }
        JSONArray steps = entry.optJSONArray("steps");
        if (steps == null || steps.length() == 0) {
            return new ReplayResult(false, false, false, 0, 0, key, "", "Flow empty hai");
        }
        String originalGoal = entry.optString("goal", key);
        int total = steps.length();
        for (int i = 0; i < total; i++) {
            JSONObject step = steps.optJSONObject(i);
            if (step == null) {
                continue;
            }
            try {
                JSONObject req = new JSONObject(step.toString());
                req.put("dry_run", Prefs.isDryRun(context));
                req.put("confirm", false);
                req.put("step", i + 1);
                req.put("max_steps", total);
                JSONObject resp = AgentClient.post(context, "/command", req);
                if (resp == null) {
                    return new ReplayResult(false, true, false, i, total, key,
                            buildRepairGoal(originalGoal, step, i, total),
                            "Screen Agent unreachable");
                }
                if (resp.optBoolean("needs_confirmation", false)
                        || resp.optBoolean("blocked", false)
                        || resp.optBoolean("hand_to_user", false)) {
                    return new ReplayResult(false, false, true, i, total, key, "",
                            resp.optString("reason", resp.optString("error", "Stopped for safety")));
                }
                if (!resp.optBoolean("ok", false)) {
                    return new ReplayResult(false, true, false, i, total, key,
                            buildRepairGoal(originalGoal, step, i, total),
                            resp.optString("error", "Step diverged at #" + (i + 1)));
                }
                if (i + 1 < total) {
                    Thread.sleep(STEP_SETTLE_MS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new ReplayResult(false, false, false, i, total, key, "", "Replay interrupted");
            } catch (Exception e) {
                return new ReplayResult(false, true, false, i, total, key,
                        buildRepairGoal(originalGoal, step, i, total),
                        e.getMessage() == null ? "Step failed" : e.getMessage());
            }
        }
        return new ReplayResult(true, false, false, total, total, key, "", "");
    }

    private static String buildRepairGoal(String originalGoal, JSONObject failedStep,
                                          int stepIndex, int total) {
        String act = failedStep == null ? "" : failedStep.optString("action", "");
        String target = failedStep == null ? "" : failedStep.optString("text",
                failedStep.optString("app", ""));
        return "Finish remaining goal from current screen: " + originalGoal
                + " (automated replay stopped at step " + (stepIndex + 1) + "/" + total
                + ": " + act + (target.isEmpty() ? "" : " \"" + target + "\"") + ")";
    }

    private static JSONObject loadDb(Context context) throws Exception {
        File f = new File(context.getApplicationContext().getFilesDir(), FLOWS_FILE);
        if (!f.isFile() || f.length() <= 0) {
            return new JSONObject();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n;
            while ((n = fis.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
        return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    private static void saveDb(Context context, JSONObject db) throws Exception {
        File f = new File(context.getApplicationContext().getFilesDir(), FLOWS_FILE);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(db.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
