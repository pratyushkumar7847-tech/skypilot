package com.freefall.mobile;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean Search Query Extractor Rule (v1.0.0).
 *
 * Strips spoken command wrappers and Hindi/Hinglish fillers around a search
 * query so that type_text receives clean keywords only. Examples:
 *   "YouTube mein jaakar search karo cricket score dikhao" -> "cricket score"
 *   "Google par weather today search karo" -> "weather today"
 *   "search karo opencv tutorial" -> "opencv tutorial"
 */
public final class SearchQueryExtractor {
    private static final String PLATFORM =
            "(?:youtube|yt|google|chrome|browser|amazon|flipkart|spotify|instagram|"
                    + "facebook|twitter|whatsapp|play\\s*store|maps|zomato|swiggy|"
                    + "netflix|linkedin|reddit|songs?|videos?)";
    private static final String LOC = "(?:mein|me|par|pe|per|on|andar|inside|in)";
    private static final String GO = "(?:jaakar|jaa\\s*kar|jaake|ja\\s*kar|jake|ja)";
    private static final String SEARCHVERB =
            "(?:search|dhundo|dhondo|khojo|khoj|find|look\\s*up|lookup)";
    private static final String FILLER =
            "(?:karo|kar\\s*do|kar\\s*de|kar|kijiye|karke|dikhao|dikha\\s*do|dikha|"
                    + "kholo|khol\\s*do|khol|chalao|chala\\s*do|play\\s*karo|play|"
                    + "dekhao|dekhna|batao|bata\\s*do|please|zara|thoda)";

    private static final Pattern PREFIX_POLITE = Pattern.compile(
            "^(?:hey\\s+(?:stardive|skypilot|freefall)[,\\s]+|skypilot[,\\s]+|please\\s+)+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_APP_LOC_GO = Pattern.compile(
            "^" + PLATFORM + "\\s+" + LOC + "\\s+" + GO + "\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_APP_LOC = Pattern.compile(
            "^" + PLATFORM + "\\s+" + LOC + "\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_LOC_APP = Pattern.compile(
            "^(?:on|in|via|using)\\s+" + PLATFORM + "\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_APP = Pattern.compile(
            "^" + PLATFORM + "\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_GO = Pattern.compile(
            "^(?:" + GO + "|open\\s+karke|khol\\s+karke|kholke)\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_OPEN = Pattern.compile(
            "^(?:kholo|khol\\s*do|khol|open(?:\\s+up)?)\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PREFIX_SEARCH = Pattern.compile(
            "^(?:please\\s+)?(?:jara\\s+|zara\\s+)?(?:search(?:\\s+for)?|"
                    + "dhundo|dhondo|khojo|khoj|find|lookup|look\\s*up)"
                    + "(?:\\s+(?:karo|kar\\s*do|kar\\s*de|kar|kijiye|karke|"
                    + "for|on|in|par|pe|mein|me))*\\s+",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SUFFIX_LOC_APP = Pattern.compile(
            "\\s+(?:" + LOC + "|on|in|via|using)\\s+" + PLATFORM + "\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SUFFIX_APP = Pattern.compile(
            "\\s+" + PLATFORM + "\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SUFFIX_SEARCH = Pattern.compile(
            "\\s+(?:search|dhundo|dhondo|khojo|khoj|find|lookup|look\\s*up)"
                    + "(?:\\s+" + FILLER + ")*\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SUFFIX_FILLER = Pattern.compile(
            "\\s+" + FILLER + "\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SUFFIX_PLEASE = Pattern.compile(
            "\\s+please[.!]*\\s*$", Pattern.CASE_INSENSITIVE);

    private SearchQueryExtractor() {
    }

    /** Extracts clean search keywords, or returns the cleaned original if empty. */
    public static String extract(String raw) {
        if (raw == null) {
            return "";
        }
        String original = raw.trim();
        if (original.isEmpty()) {
            return "";
        }
        String text = stripQuotes(original);
        boolean changed = !text.equals(original);
        String previous;
        int guard = 0;
        do {
            previous = text;
            text = PREFIX_POLITE.matcher(text).replaceFirst("").trim();
            text = PREFIX_APP_LOC_GO.matcher(text).replaceFirst("").trim();
            text = PREFIX_APP_LOC.matcher(text).replaceFirst("").trim();
            text = PREFIX_LOC_APP.matcher(text).replaceFirst("").trim();
            text = PREFIX_GO.matcher(text).replaceFirst("").trim();
            text = PREFIX_OPEN.matcher(text).replaceFirst("").trim();
            text = PREFIX_APP.matcher(text).replaceFirst("").trim();
            text = PREFIX_SEARCH.matcher(text).replaceFirst("").trim();
            text = SUFFIX_PLEASE.matcher(text).replaceFirst("").trim();
            text = SUFFIX_LOC_APP.matcher(text).replaceFirst("").trim();
            text = SUFFIX_SEARCH.matcher(text).replaceFirst("").trim();
            text = SUFFIX_FILLER.matcher(text).replaceFirst("").trim();
            if (!text.equals(previous)) {
                changed = true;
            }
            // Repeated filler stripping ("dikhao please", "search karo dikhao").
            String beforeFiller = text;
            text = SUFFIX_FILLER.matcher(text).replaceFirst("").trim();
            if (!text.equals(beforeFiller)) {
                changed = true;
            }
            guard++;
        } while (guard < 12 && !text.equals(previous) && !text.isEmpty());

        // Only strip a lone trailing app name if something remains before it.
        Matcher trailingApp = SUFFIX_APP.matcher(text);
        if (trailingApp.find()) {
            String candidate = text.substring(0, trailingApp.start()).trim();
            if (!candidate.isEmpty()) {
                text = candidate;
                changed = true;
            }
        }
        text = stripQuotes(text);
        if (text.trim().isEmpty()) {
            return stripQuotes(original);
        }
        if (!changed) {
            return stripQuotes(original);
        }
        // Remove dangling punctuation and duplicated spaces.
        text = text.replaceAll("\\s+", " ").trim();
        text = text.replaceAll("^[\\-:,\\.\\s]+|[\\-:,\\.\\s]+$", "").trim();
        return text.isEmpty() ? stripQuotes(original) : text;
    }

    /** Convenience for model-produced type_text values. */
    public static String cleanForType(String raw) {
        String cleaned = extract(raw);
        return cleaned == null || cleaned.trim().isEmpty()
                ? (raw == null ? "" : raw.trim()) : cleaned;
    }

    private static String stripQuotes(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        if (t.length() >= 2) {
            char a = t.charAt(0);
            char b = t.charAt(t.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'')
                    || (a == '\u201c' && b == '\u201d') || (a == '\u2018' && b == '\u2019')) {
                return t.substring(1, t.length() - 1).trim();
            }
        }
        return t;
    }
}
