package com.freefall.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Stardive v1.2.0 fast streaming BYOK voice helpers.
 *
 * Plain-Java building blocks for Mode B:
 *  - Fast VAD: end-of-speech at ~350-450ms silence (default 400ms).
 *  - SSE token stream parser (OpenAI-compatible "data: " chunks).
 *  - First-Clause TTS splitter: emits the first spoken clause as soon as the
 *    first 4-6 words (default 5) or sentence punctuation (. ! ? ,) arrives,
 *    while the rest of the response keeps streaming.
 *  - Barge-in RMS detector shared with Mode A audio-to-audio playback.
 */
public final class FastVadStreamingVoice {
    public static final int SAMPLE_RATE = 16000;
    public static final int OUTPUT_SAMPLE_RATE = 24000;
    public static final long VAD_SILENCE_MIN_MS = 350L;
    public static final long VAD_SILENCE_MAX_MS = 450L;
    public static final long VAD_SILENCE_MS = 400L;
    public static final long VAD_MIN_SPEECH_MS = 120L;
    public static final int VAD_RMS_THRESHOLD = 1500;
    public static final int BARGE_IN_RMS_THRESHOLD = 1800;
    public static final int FIRST_CLAUSE_MIN_WORDS = 4;
    public static final int FIRST_CLAUSE_MAX_WORDS = 6;
    public static final int FIRST_CLAUSE_WORDS = 5;
    public static final String CLAUSE_PUNCTUATION = ".!?,";
    public static final String SSE_DATA_PREFIX = "data:";
    public static final String SSE_DONE = "[DONE]";

    private FastVadStreamingVoice() {
    }

    /** 16-bit little-endian PCM RMS amplitude. */
    public static int rms(byte[] pcm16le, int offset, int length) {
        if (pcm16le == null || length <= 1) {
            return 0;
        }
        int start = Math.max(0, offset);
        int end = Math.min(pcm16le.length, start + length);
        long sumSquares = 0L;
        int samples = 0;
        for (int i = start; i + 1 < end; i += 2) {
            int lo = pcm16le[i] & 0xff;
            int hi = pcm16le[i + 1];
            short sample = (short) ((hi << 8) | lo);
            sumSquares += (long) sample * (long) sample;
            samples++;
        }
        if (samples == 0) {
            return 0;
        }
        return (int) Math.sqrt(sumSquares / (double) samples);
    }

    public static boolean isSpeech(byte[] pcm16le, int offset, int length) {
        return rms(pcm16le, offset, length) >= VAD_RMS_THRESHOLD;
    }

    public static boolean isBargeIn(byte[] pcm16le, int offset, int length) {
        return rms(pcm16le, offset, length) >= BARGE_IN_RMS_THRESHOLD;
    }

    public static boolean isEndOfSpeech(long silenceMs) {
        return silenceMs >= VAD_SILENCE_MS;
    }

    /** Stateful fast VAD tracker with ~400ms silence cutoff. */
    public static final class VadState {
        private boolean speechStarted = false;
        private long speechStartMs = 0L;
        private long lastSpeechMs = 0L;
        private long lastUpdateMs = 0L;

        public boolean update(byte[] pcm16le, int offset, int length, long nowMs) {
            boolean voiced = isSpeech(pcm16le, offset, length);
            if (voiced) {
                if (!speechStarted) {
                    speechStarted = true;
                    speechStartMs = nowMs;
                }
                lastSpeechMs = nowMs;
            }
            lastUpdateMs = nowMs;
            return isEndOfSpeechNow(nowMs);
        }

        public boolean isEndOfSpeechNow(long nowMs) {
            if (!speechStarted) {
                return false;
            }
            if (nowMs - speechStartMs < VAD_MIN_SPEECH_MS) {
                return false;
            }
            long silence = Math.max(0L, nowMs - lastSpeechMs);
            return silence >= VAD_SILENCE_MS;
        }

        public long silenceMs(long nowMs) {
            return lastSpeechMs <= 0L ? 0L : Math.max(0L, nowMs - lastSpeechMs);
        }

        public boolean hasSpeech() {
            return speechStarted;
        }

        public void reset() {
            speechStarted = false;
            speechStartMs = 0L;
            lastSpeechMs = 0L;
            lastUpdateMs = 0L;
        }
    }

    public static final class FirstClause {
        public final String clause;
        public final String rest;
        public final boolean complete;

        FirstClause(String clause, String rest, boolean complete) {
            this.clause = clause == null ? "" : clause;
            this.rest = rest == null ? "" : rest;
            this.complete = complete;
        }
    }

    /**
     * Splits the first speakable clause as soon as punctuation (. ! ? ,) or
     * FIRST_CLAUSE_WORDS words (default 5, range 4-6) is available.
     */
    public static FirstClause splitFirstClause(String text) {
        String raw = text == null ? "" : text;
        int start = 0;
        while (start < raw.length() && Character.isWhitespace(raw.charAt(start))) {
            start++;
        }
        String trimmed = raw.substring(start);
        if (trimmed.isEmpty()) {
            return new FirstClause("", "", false);
        }
        int punct = -1;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (CLAUSE_PUNCTUATION.indexOf(c) >= 0) {
                punct = i;
                break;
            }
        }
        if (punct >= 0) {
            String clause = trimmed.substring(0, punct + 1).trim();
            String rest = trimmed.substring(punct + 1).trim();
            if (!clause.isEmpty()) {
                return new FirstClause(clause, rest, true);
            }
        }
        int words = 0;
        int endIndex = -1;
        boolean inWord = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c)) {
                if (inWord) {
                    inWord = false;
                    if (words >= FIRST_CLAUSE_WORDS && endIndex < 0) {
                        endIndex = i;
                        break;
                    }
                }
            } else {
                if (!inWord) {
                    inWord = true;
                    words++;
                }
            }
        }
        if (endIndex < 0 && inWord && words >= FIRST_CLAUSE_WORDS) {
            endIndex = trimmed.length();
        }
        if (endIndex > 0) {
            String clause = trimmed.substring(0, endIndex).trim();
            String rest = trimmed.substring(endIndex).trim();
            if (!clause.isEmpty()) {
                return new FirstClause(clause, rest, true);
            }
        }
        return new FirstClause("", trimmed, false);
    }

    /** Splits a complete response into speakable clauses. */
    public static List<String> splitClauses(String text) {
        List<String> out = new ArrayList<>();
        String rest = text == null ? "" : text.trim();
        int guard = 0;
        while (!rest.isEmpty() && guard++ < 200) {
            FirstClause first = splitFirstClause(rest);
            if (!first.complete) {
                break;
            }
            if (!first.clause.isEmpty()) {
                out.add(first.clause);
            }
            rest = first.rest;
        }
        if (!rest.isEmpty()) {
            out.add(rest.trim());
        }
        return out;
    }

    /**
     * Incremental splitter for streaming tokens. append(delta) returns any
     * clauses that are ready to be sent to TTS immediately.
     */
    public static final class StreamingTtsBuffer {
        private final StringBuilder buffer = new StringBuilder();
        private boolean firstEmitted = false;

        public List<String> append(String delta) {
            List<String> ready = new ArrayList<>();
            if (delta != null && !delta.isEmpty()) {
                buffer.append(delta);
            }
            if (!firstEmitted) {
                FirstClause first = splitFirstClause(buffer.toString());
                if (first.complete) {
                    ready.add(first.clause);
                    buffer.setLength(0);
                    buffer.append(first.rest);
                    firstEmitted = true;
                }
            }
            if (firstEmitted) {
                ready.addAll(drainSentenceClauses());
            }
            return ready;
        }

        public List<String> flush() {
            List<String> ready = new ArrayList<>();
            String rest = buffer.toString().trim();
            if (!rest.isEmpty()) {
                ready.add(rest);
            }
            buffer.setLength(0);
            return ready;
        }

        private List<String> drainSentenceClauses() {
            List<String> ready = new ArrayList<>();
            while (true) {
                String current = buffer.toString();
                int cut = -1;
                for (int i = 0; i < current.length(); i++) {
                    char c = current.charAt(i);
                    if (c == '.' || c == '!' || c == '?' || c == ',') {
                        cut = i;
                        break;
                    }
                }
                if (cut < 0) {
                    break;
                }
                String clause = current.substring(0, cut + 1).trim();
                if (!clause.isEmpty()) {
                    ready.add(clause);
                }
                buffer.setLength(0);
                buffer.append(current.substring(cut + 1).trim());
            }
            return ready;
        }

        public String pending() {
            return buffer.toString();
        }
    }

    /** SSE parser for OpenAI-compatible "data: {...}" streaming responses. */
    public static final class SseParser {
        public static String extractData(String line) {
            if (line == null) {
                return null;
            }
            String trimmed = line.trim();
            if (!trimmed.startsWith(SSE_DATA_PREFIX)) {
                return null;
            }
            String payload = trimmed.substring(SSE_DATA_PREFIX.length()).trim();
            if (payload.isEmpty() || SSE_DONE.equals(payload)) {
                return null;
            }
            return payload;
        }

        public static String extractDelta(String line) {
            String payload = extractData(line);
            if (payload == null) {
                return null;
            }
            try {
                JSONObject obj = new JSONObject(payload);
                JSONArray choices = obj.optJSONArray("choices");
                if (choices != null && choices.length() > 0) {
                    JSONObject first = choices.optJSONObject(0);
                    if (first != null) {
                        JSONObject delta = first.optJSONObject("delta");
                        if (delta != null) {
                            String content = delta.optString("content", "");
                            if (!content.isEmpty()) {
                                return content;
                            }
                        }
                        JSONObject message = first.optJSONObject("message");
                        if (message != null) {
                            String content = message.optString("content", "");
                            if (!content.isEmpty()) {
                                return content;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return null;
        }

        public static boolean isDone(String line) {
            if (line == null) {
                return false;
            }
            String trimmed = line.trim();
            return trimmed.equals(SSE_DATA_PREFIX + " " + SSE_DONE)
                    || trimmed.equals(SSE_DATA_PREFIX + SSE_DONE);
        }
    }

    public static String normalizeModeLabel(String mode) {
        String value = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        return value.isEmpty() ? HumanGestureEngine.DEFAULT_MODE : value;
    }
}
