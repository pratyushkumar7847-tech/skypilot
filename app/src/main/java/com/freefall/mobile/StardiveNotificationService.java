package com.freefall.mobile;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Stardive v1.6.0 Read-Only Passive Notification Brain.
 *
 * Passively buffers recent non-ongoing notifications so the user can ask
 * "read notifications" / "kya notification aaya hai" without opening apps.
 *
 * Hard privacy & safety invariants:
 *   - Strictly READ-ONLY: never clicks actions or auto-replies.
 *   - Hard-skips banking/UPI/wallet/password-manager packages.
 *   - Hard-redacts any notification containing OTP, PIN, CVV, or password patterns.
 */
public class StardiveNotificationService extends NotificationListenerService {

    public static final int MAX_RECENT = 25;

    private static final Pattern SENSITIVE_TEXT = Pattern.compile(
            "(?i)\\b(?:otp|one\\s*time\\s*password|verification\\s*code|passcode|mpin|upi\\s*pin|cvv|password)\\b");
    private static final Pattern DIGIT_CODE = Pattern.compile("\\b\\d{4,8}\\b");

    public static final class Entry {
        public final String packageName;
        public final String title;
        public final String text;
        public final long postedAtMs;

        Entry(String packageName, String title, String text, long postedAtMs) {
            this.packageName = packageName;
            this.title = title;
            this.text = text;
            this.postedAtMs = postedAtMs;
        }
    }

    private static final Object LOCK = new Object();
    private static final Deque<Entry> RECENT = new ArrayDeque<>();

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.isOngoing()) {
            return;
        }
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.isEmpty() || getPackageName().equals(pkg)) {
            return;
        }
        if (QuickWriteController.isBlockedPackage(pkg)) {
            return;
        }
        Notification notif = sbn.getNotification();
        if (notif == null) {
            return;
        }
        Bundle extras = notif.extras;
        if (extras == null) {
            return;
        }
        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        String title = titleCs == null ? "" : titleCs.toString().trim();
        String text = textCs == null ? "" : textCs.toString().trim();
        if (title.isEmpty() && text.isEmpty()) {
            return;
        }
        String combined = title + " " + text;
        if (isSensitiveNotification(combined)) {
            return;
        }
        if (text.length() > 140) {
            text = text.substring(0, 140).trim() + "...";
        }
        synchronized (LOCK) {
            RECENT.addFirst(new Entry(pkg, title, text, sbn.getPostTime()));
            while (RECENT.size() > MAX_RECENT) {
                RECENT.removeLast();
            }
        }
    }

    public static boolean isSensitiveNotification(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (SENSITIVE_TEXT.matcher(text).find()) {
            return true;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return (lower.contains("code") || lower.contains("pin") || lower.contains("bank")
                || lower.contains("upi") || lower.contains("debited") || lower.contains("credited"))
                && DIGIT_CODE.matcher(text).find();
    }

    public static boolean isListenerEnabled(Context context) {
        if (context == null) {
            return false;
        }
        try {
            String flat = Settings.Secure.getString(
                    context.getContentResolver(), "enabled_notification_listeners");
            if (flat == null || flat.isEmpty()) {
                return false;
            }
            ComponentName cn = new ComponentName(context, StardiveNotificationService.class);
            return flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString());
        } catch (Exception e) {
            return false;
        }
    }

    public static int getRecentCount() {
        synchronized (LOCK) {
            return RECENT.size();
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            RECENT.clear();
        }
    }

    public static String summarizeRecent(int limit) {
        List<Entry> copy = new ArrayList<>();
        synchronized (LOCK) {
            int n = Math.max(1, Math.min(limit, MAX_RECENT));
            for (Entry e : RECENT) {
                copy.add(e);
                if (copy.size() >= n) {
                    break;
                }
            }
        }
        if (copy.isEmpty()) {
            return "Abhi koi naya notification saved nahi hai.";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < copy.size(); i++) {
            Entry e = copy.get(i);
            if (i > 0) {
                sb.append(" | ");
            }
            if (!e.title.isEmpty()) {
                sb.append(e.title);
                if (!e.text.isEmpty()) {
                    sb.append(": ").append(e.text);
                }
            } else {
                sb.append(e.text);
            }
        }
        return sb.toString();
    }
}
