package com.freefall.mobile;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Confirmation gate modelled on SkyPilot's safety/gate.py:
 * read-only actions run freely; actions that can pay, send, delete, uninstall
 * or enter credentials require an explicit confirmation ({"confirm": true}).
 * Dry-run is handled by the caller and never performs the action.
 */
public final class SafetyGate {
    private static final Pattern RISKY = Pattern.compile(
            "\\b("
                    + "pay|pays|paying|payment|payments|checkout|purchase|purchases|purchasing|buy|buys|buying|"
                    + "send|sends|sending|sent|submit|submits|submitting|forward|forwards|forwarding|"
                    + "delete|deletes|deleting|deletion|remove|removes|removing|erase|erases|erasing|trash|"
                    + "uninstall|uninstalls|uninstalling|format|factory reset|"
                    + "transfer|transfers|transferring|wire|wires|"
                    + "password|passwords|passcode|passcodes|credentials?|api key|private key|secret key|"
                    + "otp|one[ -]?time (code|password)|verification code|"
                    + "sign in|signing in|log in|logging in|login|unsubscribe|resend|place order|order now|"
                    + "confirm order|cancel subscription|cancel account|deactivate account"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE);

    private SafetyGate() {
    }

    /**
     * Returns null when the action is safe, otherwise a short human-readable
     * reason. Only actions that touch what is on screen are inspected; the
     * text is the target label (tap_text) or the text being typed (type_text).
     */
    public static String riskReason(String action, String text) {
        if (action == null) {
            return null;
        }
        if (!"tap_text".equals(action) && !"type_text".equals(action)) {
            return null;
        }
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        Matcher m = RISKY.matcher(text.trim());
        if (m.find()) {
            return "risky keyword '" + m.group(1).toLowerCase(Locale.ROOT) + "' in \""
                    + shortText(text) + "\"";
        }
        return null;
    }

    public static boolean isRisky(String action, String text) {
        return riskReason(action, text) != null;
    }

    public static String shortText(String text) {
        String t = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        return t.length() > 60 ? t.substring(0, 57) + "..." : t;
    }
}
