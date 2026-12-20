package com.freefall.mobile;

/**
 * One-line screen digest + fingerprint helpers for the v1.0.0 agent loop.
 * Digests keep the planner grounded in what is actually visible and let the
 * loop refuse repeated blind taps on an unchanged screen.
 */
public final class ScreenJournal {
    private ScreenJournal() {
    }

    public static String digest(String pkg, String signature, String topLabels) {
        String p = pkg == null ? "" : pkg.trim();
        String sig = signature == null ? "" : signature.trim();
        String labels = topLabels == null ? "" : topLabels.replaceAll("\\s+", " ").trim();
        if (labels.length() > 96) {
            labels = labels.substring(0, 95) + "\u2026";
        }
        String line = "pkg=" + (p.isEmpty() ? "?" : p)
                + " sig=" + (sig.isEmpty() ? "?" : sig)
                + (labels.isEmpty() ? "" : " top=\"" + labels + "\"");
        return line.length() > 180 ? line.substring(0, 180) : line;
    }

    /** Returns true when two non-empty screen signatures/digests are identical. */
    public static boolean unchanged(String before, String after) {
        return before != null && after != null
                && !before.isEmpty() && before.equals(after);
    }
}
