package com.freefall.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stardive v1.4.0 Universal Code Generator & 3-Tier Safe Code Injector.
 *
 * Generates clean, fence-stripped code (optionally conditioned on a pinned UI
 * screenshot from VisualMemoryStore) and injects it via:
 *   Tier 1: ClipboardManager + AccessibilityNodeInfo.ACTION_PASTE
 *   Tier 2: AccessibilityNodeInfo.ACTION_SET_TEXT fallback
 *   Tier 3: Clipboard-only ("Code Ready (Paste)") for Termux / custom editors
 *
 * Hard safety invariants:
 *   - NEVER auto-presses Send, Enter, or Execute.
 *   - Hard-blocked in Coach Mode, banking/UPI/wallet apps, and password/OTP fields.
 */
public final class CodeInjector {

    public static final String TIER_PASTE = "paste";
    public static final String TIER_SET_TEXT = "set_text";
    public static final String TIER_CLIPBOARD = "clipboard";
    public static final String TIER_BLOCKED = "blocked";

    private static final Pattern FENCED_BLOCK = Pattern.compile(
            "```[a-zA-Z0-9_+.-]*\\s*\\n([\\s\\S]*?)\\n?```");

    private static final String SYSTEM_PROMPT =
            "You are Stardive Code Injector. Output ONLY clean, ready-to-paste source code. "
            + "Do NOT include markdown fences (```), explanations, greetings, or commentary. "
            + "If a reference UI screenshot is attached, faithfully recreate its layout, colors, "
            + "and components in clean, self-contained code matching the user's request.";

    public static final class Result {
        public final boolean ok;
        public final boolean blocked;
        public final String tier;
        public final String code;
        public final String statusLabel;
        public final String error;

        Result(boolean ok, boolean blocked, String tier, String code,
               String statusLabel, String error) {
            this.ok = ok;
            this.blocked = blocked;
            this.tier = tier == null ? "" : tier;
            this.code = code == null ? "" : code;
            this.statusLabel = statusLabel == null ? "" : statusLabel;
            this.error = error == null ? "" : error;
        }
    }

    private CodeInjector() {
    }

    /**
     * Strips markdown code fences (```lang ... ```) and trims whitespace so
     * pasted code compiles or runs cleanly without stray backticks.
     */
    public static String stripCodeFences(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        Matcher m = FENCED_BLOCK.matcher(trimmed);
        if (m.find()) {
            String inner = m.group(1);
            return inner == null ? "" : inner.trim();
        }
        if (trimmed.startsWith("```")) {
            int firstNl = trimmed.indexOf('\n');
            if (firstNl >= 0) {
                trimmed = trimmed.substring(firstNl + 1);
            } else {
                trimmed = trimmed.substring(3);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }

    /**
     * Generates clean code via the configured BYOK provider (using pinned UI
     * memory if requested) and injects it via the 3-tier universal injector.
     * Must be called on a background thread.
     */
    public static Result generateAndInject(Context context, String prompt, boolean usePinnedUi) {
        return generateAndInjectFromSlot(context, prompt, usePinnedUi ? "" : null);
    }

    public static Result generateAndInjectFromSlot(Context context, String prompt, String slotName) {
        if (context == null) {
            return new Result(false, false, "", "", "", "Missing context");
        }
        Context app = context.getApplicationContext();
        boolean usePinnedUi = slotName != null;
        String cleanPrompt = prompt == null ? "" : prompt.trim();
        if (cleanPrompt.isEmpty() && !usePinnedUi) {
            return new Result(false, false, "", "", "", "Empty code prompt");
        }

        String imageBase64 = "";
        if (usePinnedUi) {
            imageBase64 = slotName.trim().isEmpty()
                    ? VisualMemoryStore.getPinnedImageBase64(app)
                    : VisualMemoryStore.getSlotImageBase64(app, slotName);
            if (imageBase64.isEmpty()) {
                return new Result(false, false, "", "", "",
                        slotName.trim().isEmpty()
                                ? "Koi UI pinned nahi hai. Pehle boliye: is UI ko yaad rakh lo"
                                : "Slot '" + slotName + "' me koi UI pinned nahi hai");
            }
        }

        ProviderEngine.Config cfg = ProviderEngine.load(app);
        String key = cfg.apiKey;
        if (cfg.isGemini() && (key == null || key.isEmpty())) {
            List<String> keys = ProviderEngine.geminiKeys(app);
            if (!keys.isEmpty()) {
                key = keys.get(0);
            }
        }
        if (!cfg.isLocal() && (key == null || key.isEmpty())) {
            return new Result(false, false, "", "", "", "API key configured nahi hai");
        }

        StringBuilder userText = new StringBuilder();
        if (usePinnedUi) {
            userText.append("Recreate the attached pinned UI screenshot in clean code.");
            String note = VisualMemoryStore.getPinnedNote();
            if (!note.isEmpty()) {
                userText.append(" Saved note: ").append(note).append(".");
            }
            if (!cleanPrompt.isEmpty()) {
                userText.append(" User request: ").append(cleanPrompt);
            }
        } else {
            userText.append("Write clean, runnable code for: ").append(cleanPrompt);
        }

        String raw;
        try {
            if (cfg.isGemini()) {
                raw = ProviderEngine.completeGemini(cfg, key, SYSTEM_PROMPT,
                        userText.toString(), imageBase64);
            } else {
                raw = ProviderEngine.completeOpenAi(cfg, key, SYSTEM_PROMPT,
                        userText.toString(), imageBase64);
            }
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "Code generation failed" : e.getMessage();
            return new Result(false, false, "", "", "", msg);
        }

        String code = stripCodeFences(raw);
        if (code.isEmpty()) {
            return new Result(false, false, "", "", "", "Model returned empty code");
        }
        return injectCode(app, code);
    }

    /**
     * 3-Tier Universal Safe Code Injection.
     * NEVER auto-presses Send/Enter. Blocked on banking/UPI/password/OTP fields.
     */
    public static Result injectCode(Context context, final String code) {
        if (context == null || code == null || code.isEmpty()) {
            return new Result(false, false, "", "", "", "Nothing to inject");
        }
        final Context app = context.getApplicationContext();
        final ScreenAgentService svc = ScreenAgentService.getInstance();

        if (Prefs.isCoachMode(app)) {
            return new Result(false, true, TIER_BLOCKED, code, "Coach Mode (Blocked)",
                    "Coach Mode ON hai — code injection blocked");
        }

        String fgPkg = LiveScreenCache.getForegroundPackage();
        if (QuickWriteController.isBlockedPackage(fgPkg)) {
            return new Result(false, true, TIER_BLOCKED, "", "Blocked (Banking)",
                    "Banking/UPI/sensitive app par code injection blocked hai");
        }

        if (svc == null) {
            boolean copied = copyToClipboard(app, code);
            if (copied) {
                return new Result(true, false, TIER_CLIPBOARD, code, "Code Ready (Paste)", "");
            }
            return new Result(false, false, "", code, "", "Clipboard unavailable");
        }

        Result mainResult = runOnMain(() -> {
            AccessibilityNodeInfo root = null;
            try {
                root = svc.getRootInActiveWindow();
            } catch (Exception ignored) {
            }
            String pkg = root != null && root.getPackageName() != null
                    ? root.getPackageName().toString() : LiveScreenCache.getForegroundPackage();
            if (QuickWriteController.isBlockedPackage(pkg)) {
                return new Result(false, true, TIER_BLOCKED, "", "Blocked (Banking)",
                        "Banking/UPI/sensitive app par code injection blocked hai");
            }
            AccessibilityNodeInfo focused = null;
            if (root != null) {
                try {
                    focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                } catch (Exception ignored) {
                }
            }
            if (focused != null && QuickWriteController.isSensitiveInputNode(focused)) {
                return new Result(false, true, TIER_BLOCKED, "", "Blocked (Password/OTP)",
                        "Password/OTP field par code injection blocked hai");
            }

            // Always put code on clipboard first so Tier 1 (ACTION_PASTE) and
            // Tier 3 (Termux / manual paste) both work seamlessly.
            boolean copied = copyToClipboard(app, code);

            if (focused != null && focused.isEditable() && focused.isEnabled()) {
                // Tier 1: Clipboard + ACTION_PASTE (preserves newlines & formatting best).
                if (copied) {
                    try {
                        if (focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                            return new Result(true, false, TIER_PASTE, code, "Code Pasted", "");
                        }
                    } catch (Exception ignored) {
                    }
                }
                // Tier 2: ACTION_SET_TEXT fallback.
                try {
                    Bundle args = new Bundle();
                    args.putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code);
                    if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        return new Result(true, false, TIER_SET_TEXT, code, "Code Inserted", "");
                    }
                } catch (Exception ignored) {
                }
            }

            // Tier 3: Clipboard-only fallback (Termux, custom editors, no focused EditText).
            if (copied) {
                return new Result(true, false, TIER_CLIPBOARD, code, "Code Ready (Paste)", "");
            }
            return new Result(false, false, "", code, "", "Could not copy or paste code");
        }, new Result(false, false, "", code, "", "Main-thread injection timeout"));

        return mainResult;
    }

    private static boolean copyToClipboard(Context context, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                return false;
            }
            cm.setPrimaryClip(ClipData.newPlainText("Stardive Code", text));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static <T> T runOnMain(Callable<T> task, T fallback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return task.call();
            } catch (Exception e) {
                return fallback;
            }
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final Object[] box = new Object[]{fallback};
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                box[0] = task.call();
            } catch (Exception ignored) {
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(2500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        @SuppressWarnings("unchecked")
        T out = (T) box[0];
        return out;
    }
}
