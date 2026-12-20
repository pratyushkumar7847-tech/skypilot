package com.freefall.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Skydive-style bounded multi-step autonomous agent loop.
 *
 * Stardive v1.1.0: runs up to 30 plan/act steps with a self-checklist
 * (update_plan), 1-line screen digests, Set-of-Mark tap_id, zoom_region,
 * open_deep_link, hand_to_user pause, tainted confirmation, and mid-task
 * "wo nahi" correction (rejectedTargets blacklist + back() recovery).
 * Each step asks Gemini (through GeminiClient.planStep, Key 1 -> Key 2
 * failover) for one next action using the original goal, a rolling 30-step
 * stepHistory, current screen elements and (on step 1 or when visual context
 * is needed) an annotated JPEG screenshot. Actions execute through the local
 * ScreenAgentService; risky steps pause for SafetyGate confirmation. The loop
 * aborts immediately on stop/abort and finishes with a spoken reply on
 * done/reply or when the step budget is exhausted.
 */
public final class AgentRunner {
    public static final int MAX_STEPS = 30;
    private static final int MAX_HISTORY_STEPS = 30;
    private static final int MAX_REJECTED_TARGETS = 12;
    private static final int MAX_PLAN_STEPS = 30;
    private static final long MIN_SETTLE_MS = 750L;
    private static final long MAX_SETTLE_MS = 1200L;
    private static final long QUIET_WINDOW_MS = 180L;
    private static final long TAP_VERIFY_MS = 400L;

    private static final Set<String> EXECUTABLE = new HashSet<>(Arrays.asList(
            "tap_text", "tap_xy", "tap_id", "tap_number", "human_tap", "human_swipe",
            "long_press", "swipe", "scroll", "open_app",
            "scroll_down", "scroll_up", "scroll_until_found", "back", "home", "recents",
            "notifications", "show_numbers", "hide_numbers", "type_text", "press_enter",
            "submit_search", "wait", "read_screen", "screenshot", "volume_up", "volume_down",
            "mute", "flashlight_on", "flashlight_off", "update_plan", "zoom_region",
            "open_deep_link", "hand_to_user", "open_adfree_browser",
            "extract_web_elements", "click_web_id", "type_web_id", "batch_actions"));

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
        final String handoffMessage;
        JSONObject response;

        ExecResult(boolean ok, boolean cancelled, String summary, String contextHint) {
            this(ok, cancelled, summary, contextHint, "");
        }

        ExecResult(boolean ok, boolean cancelled, String summary, String contextHint,
                   String handoffMessage) {
            this.ok = ok;
            this.cancelled = cancelled;
            this.summary = summary;
            this.contextHint = contextHint;
            this.handoffMessage = handoffMessage == null ? "" : handoffMessage;
        }

        boolean isHandoff() {
            return !handoffMessage.isEmpty();
        }
    }

    private final Context context;
    private final String goal;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean aborted = new AtomicBoolean(false);
    private final JSONArray planSteps = new JSONArray();
    private final JSONArray rejectedTargets = new JSONArray();
    private final Object stateLock = new Object();
    private volatile boolean correctionPending = false;
    private volatile String correctionTarget = "";
    private volatile String pendingZoomImage = "";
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

    /**
     * Mid-task correction ("wo nahi", "not that", "ye nahi"): blacklists the
     * rejected target and asks the loop to recover with back() on its next
     * iteration. Safe to call from the main thread while the agent is running.
     */
    public void correct(String rejectedTarget) {
        String target = rejectedTarget == null ? "" : rejectedTarget.trim();
        synchronized (stateLock) {
            try {
                if (!target.isEmpty()) {
                    for (int i = 0; i < rejectedTargets.length(); i++) {
                        if (rejectedTargets.optString(i, "").equalsIgnoreCase(target)) {
                            target = "";
                            break;
                        }
                    }
                    if (!target.isEmpty()) {
                        rejectedTargets.put(target);
                        while (rejectedTargets.length() > MAX_REJECTED_TARGETS) {
                            rejectedTargets.remove(0);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (!target.isEmpty()) {
            AppMemoryStore.recordCorrection(context, LiveScreenCache.getForegroundPackage(), target);
        }
        correctionTarget = target;
        correctionPending = true;
    }

    public void rejectTarget(String target) {
        correct(target);
    }

    private void runLoop() {
        FlowRecorder.startRun(goal);
        JSONArray stepHistory = new JSONArray();
        String lastReply = "";
        String visualContext = "";
        int zoomRetries = 0;
        int consecutiveStalls = 0;
        String lastSearchSig = "";
        String lastActionSig = "";
        int sameActionCount = 0;
        for (int step = 1; step <= MAX_STEPS; step++) {
            if (aborted.get()) {
                notifyAborted();
                return;
            }
            if (correctionPending) {
                String rejected = correctionTarget;
                correctionPending = false;
                correctionTarget = "";
                try {
                    JSONObject backDecision = new JSONObject();
                    backDecision.put("action", "back");
                    long corrBaseline = ScreenAgentService.getLastEventTimestamp();
                    ExecResult recovery = executeAction("back", backDecision, step);
                    appendHistory(stepHistory, "Correction: user rejected '"
                            + (rejected.isEmpty() ? "last target" : rejected)
                            + "' -> back() recovery: " + recovery.summary
                            + " | rejectedTargets=" + rejectedTargets.toString());
                    settleAfterAction(corrBaseline);
                } catch (Exception e) {
                    try {
                        appendHistory(stepHistory, "Correction recovery error: "
                                + friendlyError(e));
                    } catch (Exception ignored) {
                    }
                }
            }
            final int currentStep = step;
            post(() -> {
                if (!aborted.get()) {
                    listener.onThinking(currentStep, MAX_STEPS);
                }
            });

            long clockObsStart = SystemClock.uptimeMillis();
            boolean needVisual = VisionEscalator.shouldEscalateVision(
                    goal, visualContext, LiveScreenCache.getLiveElements(),
                    step, consecutiveStalls, !pendingZoomImage.isEmpty());
            long clockObsMs = SystemClock.uptimeMillis() - clockObsStart;
            long clockInferStart = SystemClock.uptimeMillis();
            boolean usedLocalFastPath = false;
            JSONObject decision = null;
            if (step == 1 && pendingZoomImage.isEmpty()) {
                decision = LocalTargetEngine.tryLocalAction(goal, LiveScreenCache.getLiveElements());
                usedLocalFastPath = (decision != null);
            }
            try {
                if (decision == null) {
                    decision = GeminiClient.planStep(context, goal, stepHistory, step - 1,
                            needVisual, pendingZoomImage);
                }
                pendingZoomImage = "";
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

            long clockInferMs = SystemClock.uptimeMillis() - clockInferStart;
            capturePlan(decision);
            if (usedLocalFastPath) {
                long dStart = SystemClock.uptimeMillis();
                String localAct = decision.optString("action", "").trim();
                String localReply = decision.optString("reply", "Done").trim();
                long localBaseline = ScreenAgentService.getLastEventTimestamp();
                ExecResult localRes = null;
                try {
                    localRes = executeAction(localAct, decision, step);
                } catch (Exception ignored) {
                }
                long dMs = SystemClock.uptimeMillis() - dStart;
                long sStart = SystemClock.uptimeMillis();
                settleAfterAction(localBaseline);
                long sMs = SystemClock.uptimeMillis() - sStart;
                SixClocksProfiler.recordStep(context, step, localAct, true,
                        clockObsMs, 0L, 0L, dMs, sMs, 0L);
                if (localRes != null && localRes.ok) {
                    notifyFinished(localReply);
                    return;
                }
            }
            String action = decision.optString("action", "").trim();
            SixClocksProfiler.recordStep(context, step, action, false,
                    clockObsMs, 0L, clockInferMs, 0L, 0L, 0L);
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
            JSONArray microActions = decision.optJSONArray("actions");
            boolean useMicroActions = microActions != null && microActions.length() > 0;
            if (!useMicroActions && !EXECUTABLE.contains(action)) {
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

            int actionCount = useMicroActions ? Math.min(3, microActions.length()) : 1;
            boolean executedAny = false;
            for (int ai = 0; ai < actionCount; ai++) {
                if (aborted.get()) {
                    notifyAborted();
                    return;
                }
                JSONObject actionDecision = useMicroActions
                        ? microActions.optJSONObject(ai) : decision;
                if (actionDecision == null) {
                    continue;
                }
                String stepAction = actionDecision.optString("action", "").trim();
                if (!EXECUTABLE.contains(stepAction)) {
                    try {
                        appendHistory(stepHistory, "Step " + step
                                + ": unsupported action " + stepAction);
                    } catch (Exception ignored) {
                    }
                    continue;
                }
                String normTarget = actionDecision.optString("target",
                        actionDecision.optString("uri", "")).trim().toLowerCase(Locale.US);
                String curSig = stepAction + "|" + normTarget;
                boolean isSearchOp = "type_text".equals(stepAction)
                        || "submit_search".equals(stepAction)
                        || "press_enter".equals(stepAction)
                        || ("open_deep_link".equals(stepAction) && normTarget.contains("search_query"));
                if (isSearchOp && !lastSearchSig.isEmpty() && curSig.equals(lastSearchSig)) {
                    consecutiveStalls++;
                    try {
                        appendHistory(stepHistory, "[LOOP_BLOCKED] You ALREADY ran '"
                                + stepAction + " " + normTarget
                                + "'. DO NOT search or type again! Scroll down (scroll_down) past Shorts/ads and tap a real full-length video.");
                    } catch (Exception ignored) {
                    }
                    break;
                }
                if (curSig.equals(lastActionSig) && !"scroll_down".equals(stepAction)
                        && !"scroll_up".equals(stepAction) && !"scroll".equals(stepAction)) {
                    sameActionCount++;
                    if (sameActionCount >= 2) {
                        consecutiveStalls++;
                        try {
                            appendHistory(stepHistory, "[LOOP_BLOCKED] Repeated '"
                                    + stepAction + " " + normTarget
                                    + "' too many times. Try scroll_down or tap a different video card.");
                        } catch (Exception ignored) {
                        }
                        break;
                    }
                } else {
                    lastActionSig = curSig;
                    sameActionCount = 0;
                }
                if (isSearchOp) {
                    lastSearchSig = curSig;
                }
                boolean tapLike = isTapLike(stepAction);
                String beforeSignature = tapLike ? ScreenAgentService.screenSignature() : null;
                long settleBaseline = ScreenAgentService.getLastEventTimestamp();
                ExecResult result;
                try {
                    result = executeAction(stepAction, actionDecision, step);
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
                if (result.isHandoff()) {
                    notifyFinished(result.handoffMessage);
                    return;
                }
                executedAny = true;
                String description = describeAction(stepAction, actionDecision);
                if (result.ok && !result.summary.startsWith("dry-run")) {
                    ChatStore.logAction(context, description + " -> " + result.summary);
                }
                String thought = decision.optString("thought", "").trim();
                try {
                    appendHistory(stepHistory, "Step " + step + ": "
                            + (thought.isEmpty() ? "" : "[" + SafetyGate.shortText(thought) + "] ")
                            + description + " -> " + result.summary);
                } catch (Exception ignored) {
                }
                if (!result.ok || result.summary.contains("TAP_HAD_NO_EFFECT")) {
                    consecutiveStalls++;
                } else {
                    consecutiveStalls = 0;
                }
                // Event-driven settle FIRST so screenDigest and screenSignature see the NEW screen!
                if (!settleAfterAction(settleBaseline)) {
                    notifyAborted();
                    return;
                }
                visualContext = stepAction + " " + result.contextHint
                        + (result.summary.contains("TAP_HAD_NO_EFFECT")
                        ? " TAP_HAD_NO_EFFECT" : "");
                try {
                    appendHistory(stepHistory, "Screen: "
                            + ScreenAgentService.screenDigest()
                            + (planSteps.length() > 0 ? " | plan=" + planLabel() : ""));
                } catch (Exception ignored) {
                }
                // v1.2.0 visual fallback: after a 400ms Check-Then-Act tap
                // no-effect, retry with up to 2x zoom_region crops.
                if (result.ok && result.response != null
                        && GuiCoordinateParser.shouldRetryWithZoom(result.response)
                        && zoomRetries < GuiCoordinateParser.ZOOM_RETRY_LIMIT) {
                    int tx = result.response.optInt("x", actionDecision.optInt("x", -1));
                    int ty = result.response.optInt("y", actionDecision.optInt("y", -1));
                    if (tx >= 0 && ty >= 0) {
                        zoomRetries++;
                        android.util.DisplayMetrics dm =
                                context.getResources().getDisplayMetrics();
                        int[] region = GuiCoordinateParser.zoomRegionForPoint(tx, ty,
                                Math.max(1, dm.widthPixels), Math.max(1, dm.heightPixels));
                        try {
                            JSONObject zoomDecision = new JSONObject();
                            zoomDecision.put("action", "zoom_region");
                            JSONObject zp = new JSONObject();
                            zp.put("x1", region[0]);
                            zp.put("y1", region[1]);
                            zp.put("x2", region[2]);
                            zp.put("y2", region[3]);
                            zoomDecision.put("params", zp);
                            ExecResult zoomResult = executeAction("zoom_region", zoomDecision, step);
                            appendHistory(stepHistory, "Visual fallback zoom_region retry "
                                    + zoomRetries + "/" + GuiCoordinateParser.ZOOM_RETRY_LIMIT
                                    + ": " + zoomResult.summary);
                        } catch (Exception ignored) {
                        }
                    }
                } else if (result.ok) {
                    zoomRetries = 0;
                }
                if (beforeSignature != null) {
                    String afterSignature = ScreenAgentService.screenSignature();
                    if (!beforeSignature.isEmpty()
                            && beforeSignature.equals(afterSignature)) {
                        consecutiveStalls++;
                        visualContext = stepAction + " TAP_HAD_NO_EFFECT";
                        try {
                            appendHistory(stepHistory,
                                    "[TAP_HAD_NO_EFFECT] last tap did NOT change the screen! Do NOT tap the same thing again — use the screenshot, scroll, or tap a different element.");
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            if (!executedAny) {
                if (step == MAX_STEPS) {
                    notifyFinished(!lastReply.isEmpty() ? lastReply
                            : "Maine " + MAX_STEPS + " steps poore kiye.");
                    return;
                }
                continue;
            }
            if (step == MAX_STEPS) {
                notifyFinished(!lastReply.isEmpty() ? lastReply
                        : "Maine " + MAX_STEPS + " steps poore kiye.");
                return;
            }
        }
    }

    private static boolean isTapLike(String action) {
        return "tap_text".equals(action) || "tap_xy".equals(action)
                || "tap_id".equals(action) || "tap_number".equals(action)
                || "human_tap".equals(action)
                || "long_press".equals(action);
    }

    private boolean settleAfterAction(long baselineEventTs) {
        long start = SystemClock.uptimeMillis();
        while (!aborted.get()) {
            long now = SystemClock.uptimeMillis();
            long elapsed = now - start;
            if (elapsed >= MIN_SETTLE_MS) {
                long last = ScreenAgentService.getLastEventTimestamp();
                if (last <= baselineEventTs || now - last >= QUIET_WINDOW_MS) {
                    return true;
                }
            }
            if (elapsed >= MAX_SETTLE_MS) {
                return true;
            }
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                if (aborted.get()) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return !aborted.get();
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
        req.put("tainted", isTaintedAction(action, decision));
        synchronized (stateLock) {
            if (rejectedTargets.length() > 0) {
                req.put("rejected_targets", new JSONArray(rejectedTargets.toString()));
            }
        }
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
        if (resp.optBoolean("hand_to_user", false)) {
            String handoff = resp.optString("message", "Stardive paused: please complete this step yourself.");
            String reason = resp.optString("reason", "").trim();
            if (!reason.isEmpty()) {
                handoff = handoff + " (" + reason + ")";
            }
            return new ExecResult(false, false, "handed off to user", "", handoff);
        }
        if ("zoom_region".equals(action)) {
            String zoomImage = resp.optString("image_base64", "");
            if (!zoomImage.isEmpty()) {
                pendingZoomImage = zoomImage;
            }
        }
        boolean ok = resp.optBoolean("ok", false);
        String summary;
        if (resp.optBoolean("dry_run", false)) {
            summary = "dry-run would " + resp.optString("would_run", action);
        } else if (ok) {
            FlowRecorder.recordStep(goal, req, resp);
            summary = "ok" + detailSuffix(resp);
            if (resp.optBoolean("tap_had_no_effect", false)) {
                summary = summary + " [TAP_HAD_NO_EFFECT]";
            }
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
        if (hint.isEmpty() && "extract_web_elements".equals(action)) {
            JSONArray elements = resp.optJSONArray("elements");
            if (elements != null) {
                hint = elements.toString();
                if (hint.length() > 1200) {
                    hint = hint.substring(0, 1200);
                }
            }
        }
        if (hint.isEmpty()) {
            hint = targetOf(decision);
        }
        ExecResult execResult = new ExecResult(ok, false, summary, hint);
        execResult.response = resp;
        return execResult;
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
            if ("type_text".equals(action) && !text.isEmpty()) {
                String lower = text.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("search") || lower.contains("dhundo")
                        || lower.contains("dhoondo") || lower.contains("khojo")
                        || lower.contains("dikhao") || lower.contains("kholo")
                        || lower.contains("jaakar") || lower.contains("youtube")
                        || lower.contains("google") || lower.contains("find")) {
                    text = SearchQueryExtractor.cleanForType(text);
                }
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
        } else if ("tap_xy".equals(action) || "long_press".equals(action)
                || "human_tap".equals(action)) {
            int x = params != null && params.has("x")
                    ? params.optInt("x", -1) : decision.optInt("x", -1);
            int y = params != null && params.has("y")
                    ? params.optInt("y", -1) : decision.optInt("y", -1);
            int[] snapped = LineActionParser.snapCoordinates(x, y, LiveScreenCache.getLiveElements());
            req.put("x", snapped[0]);
            req.put("y", snapped[1]);
            if ("long_press".equals(action)) {
                int ms = params != null && params.has("duration_ms")
                        ? params.optInt("duration_ms", 700) : decision.optInt("duration_ms", 700);
                req.put("duration_ms", Math.max(450, Math.min(2000, ms)));
            }
            if ("human_tap".equals(action)) {
                String mode = params != null ? params.optString("mode", "") : "";
                if (mode.isEmpty()) {
                    mode = decision.optString("mode", "");
                }
                if (!mode.isEmpty()) {
                    req.put("mode", mode);
                }
            }
        } else if ("scroll".equals(action)) {
            String direction = params != null ? params.optString("direction", "") : "";
            if (direction.isEmpty()) {
                direction = decision.optString("direction", "down");
            }
            req.put("direction", "up".equalsIgnoreCase(direction) ? "up" : "down");
        } else if ("tap_number".equals(action)) {
            int number = params != null && params.has("number")
                    ? params.optInt("number", -1) : decision.optInt("number", -1);
            req.put("number", number);
        } else if ("tap_id".equals(action)) {
            int id = params != null && params.has("id")
                    ? params.optInt("id", -1) : decision.optInt("id", -1);
            if (id <= 0 && params != null && params.has("target_id")) {
                id = params.optInt("target_id", -1);
            }
            if (id <= 0 && decision.has("number")) {
                id = decision.optInt("number", -1);
            }
            if (id <= 0) {
                String rawId = target.replaceAll("[^0-9]", "");
                try {
                    id = Integer.parseInt(rawId);
                } catch (Exception ignored) {
                    id = -1;
                }
            }
            req.put("id", id);
        } else if ("zoom_region".equals(action)) {
            for (String k : new String[]{"x1", "y1", "x2", "y2"}) {
                int v = params != null && params.has(k)
                        ? params.optInt(k, -1) : decision.optInt(k, -1);
                req.put(k, v);
            }
        } else if ("update_plan".equals(action)) {
            JSONArray steps = null;
            if (params != null) {
                steps = params.optJSONArray("steps");
                if (steps == null) {
                    steps = params.optJSONArray("plan");
                }
            }
            if (steps == null) {
                steps = decision.optJSONArray("steps");
            }
            if (steps == null) {
                steps = decision.optJSONArray("plan");
            }
            if (steps == null) {
                steps = decision.optJSONArray("checklist");
            }
            if (steps != null) {
                req.put("steps", steps);
            } else {
                String rawPlan = params != null ? params.optString("text", "")
                        : decision.optString("text", "");
                if (!rawPlan.trim().isEmpty()) {
                    req.put("text", rawPlan);
                }
            }
            req.put("current_step", params != null && params.has("current_step")
                    ? params.optInt("current_step", 0)
                    : decision.optInt("current_step", 0));
        } else if ("open_deep_link".equals(action)) {
            String uri = params != null ? params.optString("uri",
                    params.optString("url", "")).trim() : "";
            if (uri.isEmpty()) {
                uri = decision.optString("uri", decision.optString("url", target)).trim();
            }
            if (!uri.isEmpty()) {
                req.put("uri", uri);
            }
        } else if ("hand_to_user".equals(action)) {
            String reason = params != null ? params.optString("reason", "").trim() : "";
            if (reason.isEmpty()) {
                reason = decision.optString("reason", target).trim();
            }
            if (!reason.isEmpty()) {
                req.put("reason", reason);
            }
        } else if ("swipe".equals(action) || "human_swipe".equals(action)) {
            int x1 = params != null && params.has("x1")
                    ? params.optInt("x1", -1) : decision.optInt("x1", -1);
            int y1 = params != null && params.has("y1")
                    ? params.optInt("y1", -1) : decision.optInt("y1", -1);
            int x2 = params != null && params.has("x2")
                    ? params.optInt("x2", -1) : decision.optInt("x2", -1);
            int y2 = params != null && params.has("y2")
                    ? params.optInt("y2", -1) : decision.optInt("y2", -1);
            req.put("x1", x1);
            req.put("y1", y1);
            req.put("x2", x2);
            req.put("y2", y2);
            int ms = params != null && params.has("duration_ms")
                    ? params.optInt("duration_ms", 300)
                    : decision.optInt("duration_ms", 300);
            req.put("duration_ms", Math.max(50, Math.min(2000, ms)));
            if ("human_swipe".equals(action)) {
                String mode = params != null ? params.optString("mode", "") : "";
                if (mode.isEmpty()) {
                    mode = decision.optString("mode", "");
                }
                if (!mode.isEmpty()) {
                    req.put("mode", mode);
                }
            }
        } else if ("scroll_until_found".equals(action)) {
            String text = params == null ? "" : params.optString("text", "").trim();
            if (text.isEmpty()) {
                text = target;
            }
            if (!text.isEmpty()) {
                req.put("text", text);
            }
        } else if ("open_adfree_browser".equals(action)) {
            String url = params != null ? params.optString("url",
                    params.optString("uri", "")).trim() : "";
            if (url.isEmpty()) {
                url = decision.optString("url", decision.optString("uri", target)).trim();
            }
            if (!url.isEmpty()) {
                req.put("url", url);
            }
        } else if ("batch_actions".equals(action)) {
            JSONArray steps = params != null ? params.optJSONArray("steps") : null;
            if (steps == null) {
                steps = decision.optJSONArray("steps");
            }
            if (steps != null) {
                req.put("steps", steps);
            }
        } else if ("extract_web_elements".equals(action)) {
            req.put("action", "extract_web_elements");
        } else if ("click_web_id".equals(action) || "type_web_id".equals(action)) {
            int id = params != null && params.has("id")
                    ? params.optInt("id", -1) : decision.optInt("id", -1);
            if (id <= 0 && params != null && params.has("number")) {
                id = params.optInt("number", -1);
            }
            if (id <= 0) {
                String rawId = target.replaceAll("[^0-9]", "");
                try {
                    id = Integer.parseInt(rawId);
                } catch (Exception ignored) {
                    id = -1;
                }
            }
            req.put("id", id);
            if ("type_web_id".equals(action)) {
                String text = params != null ? params.optString("text", "").trim() : "";
                if (text.isEmpty()) {
                    text = decision.optString("text", "").trim();
                }
                if (!text.isEmpty()) {
                    req.put("text", text);
                }
            }
        } else if ("wait".equals(action)) {
            int ms = params != null
                    ? params.optInt("ms", params.optInt("duration", 1000))
                    : decision.optInt("ms", decision.optInt("duration", 1000));
            req.put("ms", Math.max(500, Math.min(4000, ms)));
        }
        boolean normalized = decision.optBoolean("normalized_1000", false)
                || (params != null && params.optBoolean("normalized_1000", false));
        boolean visualFallback = decision.optBoolean("visual_fallback", false)
                || (params != null && params.optBoolean("visual_fallback", false));
        boolean coordsPixels = decision.optBoolean("coords_pixels", false)
                || (params != null && params.optBoolean("coords_pixels", false));
        if (normalized) {
            req.put("normalized_1000", true);
        }
        if (visualFallback) {
            req.put("visual_fallback", true);
        }
        if (coordsPixels) {
            req.put("coords_pixels", true);
        }
        return req;
    }

    private static String describeAction(String action, JSONObject decision) {
        String target = targetOf(decision);
        if ("tap_id".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            int id = params != null ? params.optInt("id", params.optInt("target_id", -1))
                    : decision.optInt("id", -1);
            if (id <= 0) {
                String raw = target.replaceAll("[^0-9]", "");
                try {
                    id = Integer.parseInt(raw);
                } catch (Exception ignored) {
                    id = -1;
                }
            }
            return "tap_id [" + id + "]";
        }
        if ("zoom_region".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            int x1 = params != null ? params.optInt("x1", decision.optInt("x1", 0))
                    : decision.optInt("x1", 0);
            int y1 = params != null ? params.optInt("y1", decision.optInt("y1", 0))
                    : decision.optInt("y1", 0);
            int x2 = params != null ? params.optInt("x2", decision.optInt("x2", 0))
                    : decision.optInt("x2", 0);
            int y2 = params != null ? params.optInt("y2", decision.optInt("y2", 0))
                    : decision.optInt("y2", 0);
            return "zoom_region (" + x1 + "," + y1 + ")-(" + x2 + "," + y2 + ")";
        }
        if ("open_adfree_browser".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            String url = params != null ? params.optString("url",
                    params.optString("uri", "")).trim() : "";
            if (url.isEmpty()) {
                url = decision.optString("url", decision.optString("uri", target)).trim();
            }
            return "open_adfree_browser " + SafetyGate.shortText(url);
        }
        if ("click_web_id".equals(action) || "type_web_id".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            int id = params != null ? params.optInt("id", params.optInt("number", -1))
                    : decision.optInt("id", -1);
            return action + " [" + id + "]";
        }
        if ("open_deep_link".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            String uri = params != null ? params.optString("uri",
                    params.optString("url", "")).trim() : "";
            if (uri.isEmpty()) {
                uri = decision.optString("uri", decision.optString("url", target)).trim();
            }
            return "open_deep_link " + SafetyGate.shortText(uri);
        }
        if ("update_plan".equals(action)) {
            return "update_plan";
        }
        if ("hand_to_user".equals(action)) {
            return "hand_to_user";
        }
        if ("wait".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            int ms = params != null
                    ? params.optInt("ms", params.optInt("duration", 1000))
                    : decision.optInt("ms", decision.optInt("duration", 1000));
            return "wait " + Math.max(500, Math.min(4000, ms)) + "ms";
        }
        if ("scroll".equals(action)) {
            return "scroll " + ("up".equalsIgnoreCase(decision.optString("direction",
                    decision.optString("target", "down"))) ? "up" : "down");
        }
        if (!target.isEmpty()) {
            return action + " " + SafetyGate.shortText(target);
        }
        if ("tap_xy".equals(action) || "long_press".equals(action)
                || "human_tap".equals(action)) {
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
        if ("swipe".equals(action) || "human_swipe".equals(action)) {
            JSONObject params = decision.optJSONObject("params");
            int x1 = params != null ? params.optInt("x1", decision.optInt("x1", 0))
                    : decision.optInt("x1", 0);
            int y1 = params != null ? params.optInt("y1", decision.optInt("y1", 0))
                    : decision.optInt("y1", 0);
            int x2 = params != null ? params.optInt("x2", decision.optInt("x2", 0))
                    : decision.optInt("x2", 0);
            int y2 = params != null ? params.optInt("y2", decision.optInt("y2", 0))
                    : decision.optInt("y2", 0);
            return action + " (" + x1 + "," + y1 + ")->(" + x2 + "," + y2 + ")";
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

    private boolean isTaintedAction(String action, JSONObject decision) {
        if (decision == null) {
            return false;
        }
        if (decision.optBoolean("tainted", false)) {
            return true;
        }
        JSONObject params = decision.optJSONObject("params");
        String text = params == null ? decision.optString("text", decision.optString("target", ""))
                : params.optString("text", params.optString("target", decision.optString("target", "")));
        return SafetyGate.isSendPostDelete(action, text);
    }

    private void capturePlan(JSONObject decision) {
        if (decision == null) {
            return;
        }
        JSONArray candidate = decision.optJSONArray("plan");
        if (candidate == null) {
            candidate = decision.optJSONArray("checklist");
        }
        JSONObject params = decision.optJSONObject("params");
        if (candidate == null && params != null) {
            candidate = params.optJSONArray("steps");
            if (candidate == null) {
                candidate = params.optJSONArray("plan");
            }
        }
        if (candidate == null && decision.has("steps")) {
            candidate = decision.optJSONArray("steps");
        }
        if (candidate == null) {
            return;
        }
        synchronized (stateLock) {
            try {
                JSONArray fresh = new JSONArray();
                int count = Math.min(candidate.length(), MAX_PLAN_STEPS);
                for (int i = 0; i < count && i < MAX_PLAN_STEPS; i++) {
                    String item = candidate.optString(i, "").trim();
                    if (!item.isEmpty()) {
                        fresh.put(item.length() > 160 ? item.substring(0, 160) : item);
                    }
                }
                if (fresh.length() > 0) {
                    while (planSteps.length() > 0) {
                        planSteps.remove(0);
                    }
                    for (int i = 0; i < fresh.length(); i++) {
                        planSteps.put(fresh.optString(i, ""));
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private String planLabel() {
        synchronized (stateLock) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < planSteps.length(); i++) {
                if (i > 0) {
                    sb.append(" > ");
                }
                sb.append(planSteps.optString(i, ""));
            }
            return sb.toString();
        }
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
