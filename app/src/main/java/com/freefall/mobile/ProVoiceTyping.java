package com.freefall.mobile;

import java.util.Locale;

/**
 * Pro Voice Typing (v1.0.0): converts spoken punctuation commands into
 * symbols and applies clean sentence spacing/capitalization before dictation
 * text is appended to the focused field. Pure Java, zero dependencies.
 */
public final class ProVoiceTyping {
    private ProVoiceTyping() {
    }

    public static String polish(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return "";
        }
        // Spoken punctuation words only when surrounded by whitespace or at
        // the end of the phrase, so normal words like "periodic" are untouched.
        text = text.replaceAll("(?i)\\s+(?:full\\s+stop|period)\\b", ".");
        text = text.replaceAll("(?i)\\s+question\\s+mark\\b", "?");
        text = text.replaceAll("(?i)\\s+exclamation\\s+mark\\b", "!");
        text = text.replaceAll("(?i)\\s+comma\\b", ",");
        text = text.replaceAll("(?i)\\s+(?:new\\s+line|newline)\\b", "\n");
        text = text.replaceAll("(?i)\\s+colon\\b", ":");
        text = text.replaceAll("(?i)\\s+semicolon\\b", ";");
        text = text.replaceAll("(?i)\\s+open\\s+quote\\b", "\"");
        text = text.replaceAll("(?i)\\s+close\\s+quote\\b", "\"");
        text = text.replaceAll("(?i)\\s*[,;:!?](?=\\S)", "$0 ");
        text = text.replaceAll("(?i)\\s+([,.;:!?])", "$1");
        text = text.replaceAll("[ \\t]+\\n", "\n");
        text = text.replaceAll("\\n{3,}", "\n\n");
        text = text.replaceAll("[ \\t]{2,}", " ").trim();
        if (text.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        boolean capitalizeNext = true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (capitalizeNext && Character.isLetter(c)) {
                out.append(Character.toUpperCase(c));
                capitalizeNext = false;
            } else {
                out.append(c);
                if (c == '.' || c == '?' || c == '!' || c == '\n') {
                    capitalizeNext = true;
                }
            }
        }
        String result = out.toString();
        if (result.length() > 0 && !result.endsWith("\n")) {
            char last = result.charAt(result.length() - 1);
            if (Character.isLetterOrDigit(last)) {
                result = result + ".";
            }
        }
        return result;
    }

    public static String commandToText(String phrase) {
        if (phrase == null) {
            return "";
        }
        return polish(phrase.trim().toLowerCase(Locale.ROOT));
    }
}
