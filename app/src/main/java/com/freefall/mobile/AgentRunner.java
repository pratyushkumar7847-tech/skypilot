package com.freefall.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Skydive-style bounded multi-step autonomous agent loop.
 *
 * Runs up to 12 plan/act steps on a background thread: each step asks Gemini
 * (through GeminiClient.planStep, Key 1 -> Key 2 failover) for one next action
 * using the original goal, a compact rolling stepHistory, current screen
 * elements and (on step 1 or when visual context is needed) a resized JPEG
 * screenshot. Actions execute through the local ScreenAgentService; risky
 * steps pause the loop for the on-phone SafetyGate confirmation panel (tap or
 * voice yes/no). The loop aborts immediately on stop/abort and finishes with a
 * spoken reply on done/reply or when the step budget is exhausted.
 */
public final class AgentRunner {
    public static final int MAX_STEPS = 12;
    private static final int MAX_HISTORY_STEPS = 8;
    private static final long SETTLE_MS = 1400L;

    private static final Set<String> EXECUTABLE = new HashSet<>(Arrays.asList(
            "tap_text", "tap_xy", "tap_number", "long_press", "open_app", "scroll_down",
            "scroll_up", "scroll_until_found", "back", "home", "recents", "notifications",
            "show_numbers", "hide_numbers", "type_text", "press_enter", "submit_search",
            "wait", "read_screen", "screenshot", "volume_up", "volume_down", "mute",
            "flashlight_on", "flashlight_off"));

    public interface ConfirmationCallback {
        void onResult(boolean confirmed);
    }

    public interface Listener {
        void onThinking(int step, int maxSteps);

        void onNeedsConfirmation(String action, String text, String reason,
                                 int x, int y, ConfirmationCallback callback);

        void onFinished(String reply);

        void onError(String error);

        void onAborted();
    }

    private static final class ExecResult {
        final boolean ok;
        final boolean cancelled;
        final String summary;
        final String contextHint;

        ExecResult(boolean ok, boolean cancelled, String summary, String contextHint) {
            this.ok = ok;
            this.cancelled = cancelled;
            this.summary = summary;
            this.contextHint = contextHint;
        }
    }

    private final Context context;
    private final String goal;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean aborted = new AtomicBoolean(false);
    private Thread worker;

    public AgentRunner(Context context, String goal, Listener listener) {
        this.context = context.getApplicationContext();
        this.goal = goal == null ? "" : goal.trim();
        this.listener = listener;
    }

    public void start() {
        synchronized (this) {
            if (worker != null) {
                return;
            }
            worker = new Thread(this::runLoop, "skypilot-agent");
            worker.start();
        }
    }

    public void abort() {
        if (aborted.compareAndSet(false, true)) {
            PointerOverlay.hideSoon(context);
            Thread thread;
            synchronized (this) {
                thread = worker;
            }
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    public boolean isAborted() {
        return aborted.get();
    }

    private void runLoop() {
        JSONArray stepHistory = new JSONArray();
        String lastReply = "";
        String visualContext = "";
        for (int step = 1; step <= MAX_STEPS; step++) {
            if (aborted.get()) {
                notifyAborted();
                return;
            }
            final int currentStep = step;
            post(() -> {
                if (!aborted.get()) {
                    listener.onThinking(currentStep, MAX_STEPS);
                }
            });

            boolean needVisual = step == 1
                    || GeminiClient.needsVisualContext(goal)
                    || GeminiClient.needsVisualContext(visualContext);
            JSONObject decision;
            try {
                decision = GeminiClient.planStep(context, goal, stepHistory, step - 1, needVisual);
            } catch (Exception e) {
                if (aborted.get()) {
                    notifyAborted();
                } else {
                    notifyError(friendlyError(e));
                }
                return;
            }
            if (aborted.get()) {
                notifyAborted();
                return;
            }
            if (decision == null) {
                notifyError("Gemini returned no plan");
                return;
            }

            String action = decision.optString("action", "").trim();
            String reply = decision.optString("reply", "").trim();
            String target = decision.optString("target", "").trim();
            if (reply.isEmpty()) {
                reply = target;
            }
            if (!reply.isEmpty()) {
                lastReply = reply;
            }
            boolean done = decision.optBoolean("done", false)
                    || "done".equals(action) || "reply".equals(action);
            if (done) {
                notifyFinished(!reply.isEmpty() ? reply
                        : (!lastReply.isEmpty() ? lastReply : "Ho gaya."));
                return;
            }
            if (!EXECUTABLE.contains(action)) {
                if (!reply.isEmpty()) {
                    notifyFinished(reply);
                    return;
                }
                try {
                    appendHistory(stepHistory, "Step " + step + ": unsupported action " + action);
                } catch (Exception ignored) {
                }
                if (step == MAX_STEPS) {
                    notifyFinished(!lastReply.isEmpty() ? lastReply
                            : "Maine " + MAX_STEPS + " steps poore kiye.");
                    return;
                }
                continue;
            }

            ExecResult result;
            try {
                result = executeAction(action, decision, step);
            } catch (Exception e) {
                if (aborted.get()) {
                    notifyAborted();
                    return;
                }
                result = new ExecResult(false, false, "error: " + friendlyError(e), "");
            }
            if (aborted.get()) {
                notifyAborted();
                return;
            }
            if (result.cancelled) {
                notifyFinished("Theek hai, cancel kar diya.");
                return;
            }

            if (result.ok && !result.summary.startsWith("dry-run")) {
                ChatStore.logAction(context, describeAction(action, decision)
                        + " -> " + result.summary);
            }
            try {
                appendHistory(stepHistory, "Step " + step + ": "
                        + describeAction(action, decision) + " -> " + result.summary);
            } catch (Exception ignored) {
            }
            visualContext = action + " " + result.contextHint;

            if (!sleepInterruptibly(SETTLE_MS)) {
                notifyAborted();
                return;
            }
            if (step == MAX_STEPS) {
                notifyFinished(!lastReply.isEmpty() ? lastReply
                        : "Maine " + MAX_STEPS + " steps poore kiye.");
                return;
            }
        }
    }

    private static void appendHistory(JSONArray history, String line) throws Exception {
        history.put(line);
        while (history.length() > MAX_HISTORY_STEPS) {
            history.remove(0);
        }
    }

    private ExecResult executeAction(String action, JSONObject decision, int step) throws Exception {
        JSONObject req = buildCommandRequest(action, decision);
        req.put("step", step);
        req.put("max_steps", MAX_STEPS);
        req.put("dry_run", Prefs.isDryRun(context));
        req.put("confirm", false);
        JSONObject resp = AgentClient.post(context, "/command", req);
        if (resp == null) {
            throw new IllegalStateException("Screen Agent not reachable");
        }
        if (resp.optBoolean("needs_confirmation", false)) {
            final boolean[] confirmed = {false};
            final CountDownLatch latch = new CountDownLatch(1);
            final String confirmAction = resp.optString("action", action);
            final String confirmText = resp.optString("text",
                    req.optString("text", req.optString("app", "")));
            final String reason = resp.optString("reason", "risky action");
            final int cx = resp.optInt("x", req.optInt("x", -1));
            final int cy = resp.optInt("y", req.optInt("y", -1));
            post(() -> {
                if (aborted.get()) {
                    confirmed[0] = false;
                    latch.countDown();
                    return;
                }
                listener.onNeedsConfirmation(confirmAction, confirmText, reason, cx, cy,
                        ok -> {
                            confirmed[0] = ok;
                            latch.countDown();
                        });
            });
            while (!latch.await(100, TimeUnit.MILLISECONDS)) {
                if (aborted.get()) {
                    return new ExecResult(false, true, "aborted", "");
                }
            }
            if (aborted.get()) {
                return new ExecResult(false, true, "aborted", "");
            }
            if (!confirmed[0]) {
                return new ExecResult(false, true, "user cancelled", "");
            }
            req.put("confirm", true);
            resp = AgentClient.post(context, "/command", req);
            if (resp == null) {
                throw new IllegalStateException("Screen Agent not reachable");
            }
        }
        boolean ok = resp.optBoolean("ok", false);
        String summary;
        if (resp.optBoolean("dry_run", false)) {
            summary = "dry-run would " + resp.optString("would_run", action);
        } else if (ok) {
            summary = "ok" + detailSuffix(resp);
        } else {
            summary = "failed: " + resp.optString("error", "unknown error");
        }
        String hint = resp.optString("matched", "").trim();
        if (hint.isEmpty()) {
            hint = resp.optString("app", "").trim();
        }
        if (hint.isEmpty()) {
            hint = resp.optString("package", "").trim();
        }
        if (hint.isEmpty()) {
            hint = targetOf(decision);
        }
        return new ExecResult(ok, false, summary, hint);
    }

    private static String detailSuffix(JSONObject resp) {
        String matched = resp.optString("matched", "").trim();
        if (!matched.isEmpty()) {
            return " (matched " + matched + ")";
        }
        String app = resp.optString("app", "").trim();
        if (!app.isEmpty()) {
            return " (" + app + ")";
        }
        return "";
    }

    private static JSONObject buildCommandRequest(String action, JSONObject decision)
            throws Exception {
        JSONObject req = new JSONObject();
        req.put("action", action);
        JSONObject params = decision.optJSONObject("params");
        String target = decision.optString("target", "").trim();
        if ("tap_text".equals(action) || "type_text".equals(action)) {
            String text = params == null ? "" : params.optString("text", "").trim();
            if (text.isEmpty()) {
                text = target;
            }
            if (!text.isEmpty()) {
                req.put("text", text);
            }
        } else if ("open_app".equals(action)) {
            String app = params == null ? "" : params.optString("app", "").trim();
            if (app.isEmpty() && params != null) {
                app = params.optString("text", "").trim();
            }
            if (app.isEmpty()) {
                app = target;
            }
            if (!app.isEmpty()) {
                req.put("app", app);
            }
        } else if ("tap_xy".equals(action) || "long_press".equals(action)) {
            int x = params != null && params.has("x")
                    ? params.optInt("x", -1) : decision.optInt("x", -1);
            int y = params != null && params.has("y")
                    ? params.optInt("y", -1) : decision.optInt("y", -1);
            req.put("x", x);
            req.put("y", y);
            if ("long_press".equals(action)) {
                int ms = params != null && params.has("duration_ms")
                        ? params.optInt("duration_ms", 700) : decision.optInt("duration_ms", 700);
                req.put("duration_ms", Math.max(450, Math.min(2000, ms)));
            }
        } else if ("tap_number".equals(action)) {
            int number = params != null && params.has("number")
                    ? params.optInt("number", -1) : decision.optInt("number", -1);
            req.put("number", number);
        } else if ("scroll_until_found".equals(action)) {
            String text = params == null ? "" : params.optString("text", "").trim();
            if (text.isEmpty()) {
                text = target;
            }
            if (!text.isEmpty()) {
                req.put("text", text);
            }
        } else if ("wait".equals(action)) {
            int ms = params != null
                    ? params.optInt("ms", params.optInt("duration", 1000))
                    : decision.optInt("ms", decision.optInt("duration", 1000));
            req.put("ms", Math.max(500, Math.min(4000, ms)));
        }
        return req;
    }

    private static String describeAction(String action, JSONObject decision) {
        String target = targetOf(decision);
        if ("wait".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            int ms = params != null
                    ? params.optInt("ms", params.optInt("duration", 1000))
                    : decision.optInt("ms", decision.optInt("duration", 1000));
            return "wait " + Math.max(500, Math.min(4000, ms)) + "ms";
        }
        if (!target.isEmpty()) {
            return action + " " + SafetyGate.shortText(target);
        }
        if ("tap_xy".equals(action) || "long_press".equals(action)) {
            int x = decision.optInt("x", -1);
            int y = decision.optInt("y", -1);
            JSONObject params = decision.optJSONObject("params");
            if (params != null) {
                if (params.has("x")) {
                    x = params.optInt("x", x);
                }
                if (params.has("y")) {
                    y = params.optInt("y", y);
                }
            }
            return action + " (" + x + "," + y + ")";
        }
        return action;
    }

    private static String targetOf(JSONObject decision) {
        String target = decision.optString("target", "").trim();
        if (!target.isEmpty()) {
            return target;
        }
        JSONObject params = decision.optJSONObject("params");
        if (params == null) {
            return "";
        }
        String text = params.optString("text", "").trim();
        if (!text.isEmpty()) {
            return text;
        }
        return params.optString("app", "").trim();
    }

    private boolean sleepInterruptibly(long ms) {
        long deadline = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < deadline) {
            if (aborted.get()) {
                return false;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                break;
            }
            try {
                Thread.sleep(Math.min(100L, remaining));
            } catch (InterruptedException e) {
                if (aborted.get()) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return !aborted.get();
    }

    private static String friendlyError(Exception e) {
        String message = e == null || e.getMessage() == null
                ? "Gemini request failed" : e.getMessage().trim();
        if (message.isEmpty()) {
            message = "Gemini request failed";
        }
        return message.length() > 160 ? message.substring(0, 160) : message;
    }

    private void post(Runnable task) {
        mainHandler.post(task);
    }

    private void notifyFinished(final String reply) {
        PointerOverlay.hideSoon(context);
        post(() -> {
            if (!aborted.get()) {
                listener.onFinished(reply == null || reply.trim().isEmpty()
                        ? "Ho gaya." : reply.trim());
            }
        });
    }

    private void notifyError(final String error) {
        PointerOverlay.hideSoon(context);
        post(() -> {
            if (!aborted.get()) {
                listener.onError(error);
            }
        });
    }

    private void notifyAborted() {
        PointerOverlay.hideSoon(context);
        post(() -> listener.onAborted());
    }
}
