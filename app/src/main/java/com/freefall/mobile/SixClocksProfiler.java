package com.freefall.mobile;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Reverse-engineered Six Clocks latency profiler from walidboulanouar/freefall.
 * Records exact per-step timings across all 6 stages of the agent loop:
 *   1. observationMs  (screen/tree capture)
 *   2. transportMs    (request prep / local routing)
 *   3. inferenceMs    (Gemini model latency)
 *   4. dispatchMs     (gesture/accessibility execution)
 *   5. appResponseMs  (post-action UI settle)
 *   6. feedbackMs     (history/overlay update)
 *
 * Writes compact JSONL lines to filesDir/stardive_clocks.jsonl (auto-trimmed at 256 KB).
 */
public final class SixClocksProfiler {

    private static final String LOG_FILE = "stardive_clocks.jsonl";
    private static final long MAX_LOG_BYTES = 256L * 1024L;
    private static volatile String lastSummary = "";

    private SixClocksProfiler() {
    }

    public static String getLastSummary() {
        return lastSummary;
    }

    public static void recordStep(
            Context context,
            int step,
            String action,
            boolean localFastPath,
            long observationMs,
            long transportMs,
            long inferenceMs,
            long dispatchMs,
            long appResponseMs,
            long feedbackMs) {
        long totalMs = Math.max(0L, observationMs) + Math.max(0L, transportMs)
                + Math.max(0L, inferenceMs) + Math.max(0L, dispatchMs)
                + Math.max(0L, appResponseMs) + Math.max(0L, feedbackMs);
        lastSummary = (localFastPath ? "LOCAL " : "")
                + action + " · obs " + observationMs + "ms · llm " + inferenceMs
                + "ms · act " + dispatchMs + "ms · settle " + appResponseMs
                + "ms (total " + totalMs + "ms)";

        if (context == null) {
            return;
        }
        try {
            File file = new File(context.getFilesDir(), LOG_FILE);
            if (file.exists() && file.length() > MAX_LOG_BYTES) {
                // Keep log bounded without blocking the agent loop
                file.delete();
            }
            JSONObject entry = new JSONObject();
            entry.put("ts", System.currentTimeMillis());
            entry.put("step", step);
            entry.put("action", action != null ? action : "");
            entry.put("local_fast_path", localFastPath);
            entry.put("observation_ms", observationMs);
            entry.put("transport_ms", transportMs);
            entry.put("inference_ms", inferenceMs);
            entry.put("dispatch_ms", dispatchMs);
            entry.put("app_response_ms", appResponseMs);
            entry.put("feedback_ms", feedbackMs);
            entry.put("total_ms", totalMs);
            String line = entry.toString() + "\n";
            try (FileOutputStream fos = new FileOutputStream(file, true)) {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }
}
