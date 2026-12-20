package com.freefall.mobile;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Speaks Stardive replies aloud with zero third-party dependencies.
 *
 * Primary path: Gemini TTS (gemini-2.5-flash-preview-tts, voice "Aoede",
 * responseModalities ["AUDIO"]) through SecureVault Key 1 -> Key 2 failover.
 * The returned raw 24kHz 16-bit mono little-endian PCM is played with
 * AudioTrack. If Gemini TTS is offline, errors, or returns 404, replies fall
 * back instantly to Android's built-in TextToSpeech (hi-IN / en-IN).
 */
public final class VoiceSpeaker {
    private static final String TAG = "StardiveVoice";
    private static final String MODEL = "gemini-2.5-flash-preview-tts";
    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
    private static final String VOICE_NAME = "Aoede";
    private static final int SAMPLE_RATE = 24000;
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final String STREAM_POISON = "__STARDIVE_STREAM_END__";

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private int generation = 0;
    private volatile boolean released = false;
    private volatile boolean speaking = false;
    private AudioTrack track;

    private TextToSpeech tts;
    private boolean ttsInitStarted = false;
    private boolean ttsReady = false;
    private String pendingFallbackText;
    private int pendingFallbackToken = -1;
    private Runnable pendingFallbackDone;

    private int activeTtsToken = -1;
    private Runnable activeTtsDone;
    private final ConcurrentHashMap<String, CountDownLatch> fallbackLatches = new ConcurrentHashMap<>();
    private volatile StreamingSession activeStream;
    private int streamUtteranceSeq = 0;

    public VoiceSpeaker(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Speaks text on a background worker. onDone (if non-null) is invoked on
     * the main thread only when this exact utterance finishes naturally; it is
     * suppressed if stop()/speak()/shutdown() cancels the utterance.
     */
    public void speak(final String text, final Runnable onDone) {
        final String spoken = text == null ? "" : text.trim();
        if (spoken.isEmpty() || released) {
            if (onDone != null) {
                mainHandler.post(() -> {
                    if (!released) {
                        onDone.run();
                    }
                });
            }
            return;
        }
        final int token = beginRequest();
        speaking = true;
        try {
            Thread worker = new Thread(() -> {
                byte[] pcm = null;
                try {
                    pcm = fetchGeminiPcm(spoken);
                } catch (Exception e) {
                    Log.w(TAG, "Gemini TTS unavailable, using device TTS: " + safeMessage(e));
                }
                if (!isCurrent(token)) {
                    return;
                }
                if (pcm != null && pcm.length >= 2) {
                    boolean completed = playPcm(pcm, token);
                    if (!isCurrent(token)) {
                        return;
                    }
                    if (completed) {
                        notifyDone(token, onDone);
                        return;
                    }
                }
                if (isCurrent(token)) {
                    speakWithFallback(spoken, token, onDone);
                }
            }, "stardive-tts");
            worker.start();
        } catch (Exception e) {
            Log.w(TAG, "could not start TTS worker", e);
            notifyDone(token, onDone);
        }
    }

    /**
     * v1.2.0 Mode B First-Clause streaming TTS session. Clauses are enqueued
     * as soon as the first 4-6 words or punctuation (. ! ? ,) arrives while the
     * rest of the response keeps streaming; each clause is fetched and played
     * in order without cancelling the previous one.
     */
    public final class StreamingSession {
        private final int token;
        private final BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final Runnable onDone;
        private Thread worker;

        StreamingSession(int token, Runnable onDone) {
            this.token = token;
            this.onDone = onDone;
        }

        public void enqueueClause(String clause) {
            if (cancelled.get() || finished.get() || clause == null) {
                return;
            }
            String trimmed = clause.trim();
            if (!trimmed.isEmpty()) {
                queue.offer(trimmed);
            }
        }

        public void finish() {
            if (finished.compareAndSet(false, true)) {
                queue.offer(STREAM_POISON);
            }
        }

        public void cancel() {
            cancelled.set(true);
            queue.clear();
            queue.offer(STREAM_POISON);
            Thread t = worker;
            if (t != null && t != Thread.currentThread()) {
                t.interrupt();
            }
        }

        boolean isCancelled() {
            return cancelled.get();
        }
    }

    public StreamingSession startStreaming(final Runnable onDone) {
        if (released) {
            if (onDone != null) {
                mainHandler.post(onDone);
            }
            return null;
        }
        final int token = beginRequest();
        speaking = true;
        StreamingSession session = new StreamingSession(token, onDone);
        activeStream = session;
        Thread worker = new Thread(() -> runStreamingWorker(session, token),
                "stardive-tts-stream");
        worker.setDaemon(true);
        session.worker = worker;
        worker.start();
        return session;
    }

    private void runStreamingWorker(StreamingSession session, int token) {
        try {
            while (isCurrent(token) && !session.isCancelled()) {
                String clause;
                try {
                    clause = session.queue.take();
                } catch (InterruptedException e) {
                    if (!isCurrent(token) || session.isCancelled()) {
                        break;
                    }
                    continue;
                }
                if (clause == null || STREAM_POISON.equals(clause)) {
                    break;
                }
                String text = clause.trim();
                if (text.isEmpty()) {
                    continue;
                }
                byte[] pcm = null;
                try {
                    pcm = fetchGeminiPcm(text);
                } catch (Exception e) {
                    Log.w(TAG, "Gemini streaming TTS unavailable, using device TTS: "
                            + safeMessage(e));
                }
                if (!isCurrent(token) || session.isCancelled()) {
                    break;
                }
                if (pcm != null && pcm.length >= 2) {
                    boolean completed = playPcm(pcm, token);
                    if (!isCurrent(token) || session.isCancelled()) {
                        break;
                    }
                    if (completed) {
                        continue;
                    }
                }
                if (!isCurrent(token) || session.isCancelled()) {
                    break;
                }
                speakFallbackBlocking(text, token);
            }
        } finally {
            if (isCurrent(token) && !session.isCancelled()) {
                mainHandler.post(() -> {
                    if (isCurrent(token)) {
                        speaking = false;
                        if (activeStream == session) {
                            activeStream = null;
                        }
                        if (session.onDone != null) {
                            session.onDone.run();
                        }
                    }
                });
            }
        }
    }

    /** True while an utterance is being fetched or spoken. */
    public boolean isSpeaking() {
        return speaking && !released;
    }

    /** Cancels current speech and suppresses its completion callback. */
    public void stop() {
        AudioTrack oldTrack;
        StreamingSession oldStream;
        synchronized (lock) {
            generation++;
            speaking = false;
            oldTrack = track;
            track = null;
            oldStream = activeStream;
            activeStream = null;
            activeTtsToken = -1;
            activeTtsDone = null;
            pendingFallbackText = null;
            pendingFallbackToken = -1;
            pendingFallbackDone = null;
        }
        if (oldStream != null) {
            oldStream.cancel();
        }
        releaseFallbackLatches();
        if (oldTrack != null) {
            releaseQuietly(oldTrack);
        }
        mainHandler.post(() -> {
            if (tts != null && ttsReady) {
                try {
                    tts.stop();
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void shutdown() {
        released = true;
        stop();
        mainHandler.post(() -> {
            if (tts != null) {
                try {
                    tts.shutdown();
                } catch (Exception ignored) {
                }
                tts = null;
            }
            ttsReady = false;
            ttsInitStarted = false;
        });
    }

    // ------------------------------------------------------------- lifecycle

    private int beginRequest() {
        AudioTrack oldTrack;
        StreamingSession oldStream;
        int token;
        synchronized (lock) {
            token = ++generation;
            oldTrack = track;
            track = null;
            oldStream = activeStream;
            activeStream = null;
            activeTtsToken = -1;
            activeTtsDone = null;
            pendingFallbackText = null;
            pendingFallbackToken = -1;
            pendingFallbackDone = null;
        }
        if (oldStream != null) {
            oldStream.cancel();
        }
        releaseFallbackLatches();
        if (oldTrack != null) {
            releaseQuietly(oldTrack);
        }
        mainHandler.post(() -> {
            if (tts != null && ttsReady) {
                try {
                    tts.stop();
                } catch (Exception ignored) {
                }
            }
        });
        return token;
    }

    private boolean isCurrent(int token) {
        synchronized (lock) {
            return !released && token == generation;
        }
    }

    private void releaseFallbackLatches() {
        for (CountDownLatch latch : fallbackLatches.values()) {
            try {
                latch.countDown();
            } catch (Exception ignored) {
            }
        }
        fallbackLatches.clear();
    }

    private boolean speakFallbackBlocking(final String text, final int token) {
        if (!isCurrent(token)) {
            return false;
        }
        final CountDownLatch initPosted = new CountDownLatch(1);
        mainHandler.post(() -> {
            if (isCurrent(token)) {
                ensureTts();
            }
            initPosted.countDown();
        });
        try {
            initPosted.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        long deadline = System.currentTimeMillis() + 4000L;
        while (isCurrent(token) && !ttsReady && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(40L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        if (!isCurrent(token)) {
            return false;
        }
        final String utteranceId = "stardive-stream-" + token + "-" + (++streamUtteranceSeq);
        final CountDownLatch done = new CountDownLatch(1);
        fallbackLatches.put(utteranceId, done);
        mainHandler.post(() -> {
            if (!isCurrent(token) || tts == null || !ttsReady) {
                CountDownLatch latch = fallbackLatches.remove(utteranceId);
                if (latch != null) {
                    latch.countDown();
                }
                return;
            }
            try {
                int result = tts.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId);
                if (result != TextToSpeech.SUCCESS) {
                    CountDownLatch latch = fallbackLatches.remove(utteranceId);
                    if (latch != null) {
                        latch.countDown();
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "device streaming TTS speak failed: " + safeMessage(e));
                CountDownLatch latch = fallbackLatches.remove(utteranceId);
                if (latch != null) {
                    latch.countDown();
                }
            }
        });
        long waitMs = Math.max(4000L, Math.min(20000L, text.length() * 180L));
        try {
            done.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        fallbackLatches.remove(utteranceId);
        return isCurrent(token);
    }

    private void notifyDone(final int token, final Runnable onDone) {
        mainHandler.post(() -> {
            if (isCurrent(token)) {
                speaking = false;
                if (onDone != null) {
                    onDone.run();
                }
            }
        });
    }

    // -------------------------------------------------------------- Gemini TTS

    private byte[] fetchGeminiPcm(String text) {
        String key1 = SecureVault.getKey(context, SecureVault.KEY_1);
        String key2 = SecureVault.getKey(context, SecureVault.KEY_2);
        if (key1.isEmpty() && key2.isEmpty()) {
            return null;
        }
        String[] keys = new String[]{key1, key2};
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            if (key == null || key.isEmpty()) {
                continue;
            }
            try {
                byte[] pcm = requestTtsWithKey(key, text);
                if (pcm != null && pcm.length >= 2) {
                    return pcm;
                }
            } catch (IOException e) {
                // Offline / unreachable: trying the second key won't help, so
                // fall back to built-in Android TTS immediately.
                Log.w(TAG, "Gemini TTS offline, using device TTS: " + safeMessage(e, key));
                return null;
            } catch (Exception e) {
                Log.w(TAG, "Gemini TTS Key " + (i + 1) + " failed: " + safeMessage(e, key));
            }
        }
        return null;
    }

    private byte[] requestTtsWithKey(String key, String text) throws Exception {
        JSONObject textPart = new JSONObject();
        textPart.put("text", "Say this naturally in Hindi/Hinglish, warm and clear: " + text);
        JSONObject content = new JSONObject();
        content.put("role", "user");
        content.put("parts", new JSONArray().put(textPart));

        JSONObject prebuiltVoice = new JSONObject();
        prebuiltVoice.put("voiceName", VOICE_NAME);
        JSONObject voiceConfig = new JSONObject();
        voiceConfig.put("prebuiltVoiceConfig", prebuiltVoice);
        JSONObject speechConfig = new JSONObject();
        speechConfig.put("voiceConfig", voiceConfig);
        JSONObject generationConfig = new JSONObject();
        generationConfig.put("responseModalities", new JSONArray().put("AUDIO"));
        generationConfig.put("speechConfig", speechConfig);

        JSONObject payload = new JSONObject();
        payload.put("contents", new JSONArray().put(content));
        payload.put("generationConfig", generationConfig);

        String url = String.format(Locale.ROOT, ENDPOINT, MODEL)
                + "?key=" + URLEncoder.encode(key, StandardCharsets.UTF_8.name());
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json");
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(body.length);
        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String responseText = readAll(stream);
            if (code >= 400) {
                throw new IllegalStateException("HTTP " + code + " " + extractErrorMessage(responseText));
            }
            return extractAudioBytes(responseText);
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] extractAudioBytes(String responseText) throws Exception {
        JSONObject data;
        try {
            data = new JSONObject(responseText);
        } catch (Exception e) {
            throw new IllegalStateException("Gemini TTS returned a non-JSON body");
        }
        if (data.has("error")) {
            throw new IllegalStateException(extractErrorMessage(responseText));
        }
        JSONArray candidates = data.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            return null;
        }
        for (int c = 0; c < candidates.length(); c++) {
            JSONObject candidate = candidates.optJSONObject(c);
            if (candidate == null) {
                continue;
            }
            JSONObject content = candidate.optJSONObject("content");
            JSONArray parts = content == null ? null : content.optJSONArray("parts");
            if (parts == null) {
                continue;
            }
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null) {
                    continue;
                }
                JSONObject inline = part.optJSONObject("inlineData");
                if (inline == null) {
                    inline = part.optJSONObject("inline_data");
                }
                if (inline == null) {
                    continue;
                }
                String encoded = inline.optString("data", "");
                if (encoded == null || encoded.isEmpty()) {
                    continue;
                }
                try {
                    byte[] audio = Base64.decode(encoded, Base64.DEFAULT);
                    if (audio != null && audio.length >= 2) {
                        return audio;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static String extractErrorMessage(String responseText) {
        if (responseText == null || responseText.trim().isEmpty()) {
            return "";
        }
        try {
            JSONObject data = new JSONObject(responseText);
            JSONObject err = data.optJSONObject("error");
            if (err != null) {
                String message = err.optString("message", "").trim();
                String status = err.optString("status", "").trim();
                if (!message.isEmpty()) {
                    return status.isEmpty() ? message : status + " - " + message;
                }
                return status;
            }
        } catch (Exception ignored) {
        }
        return responseText.trim();
    }

    // -------------------------------------------------------------- PCM output

    private boolean playPcm(byte[] pcm, int token) {
        AudioTrack created = null;
        try {
            int minBuffer = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufferSize = Math.max(minBuffer > 0 ? minBuffer : 0, 8192);
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            created = new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            synchronized (lock) {
                if (!isCurrent(token)) {
                    releaseQuietly(created);
                    return false;
                }
                track = created;
            }
            created.play();
            int offset = 0;
            while (offset < pcm.length && isCurrent(token)) {
                int chunk = Math.min(4096, pcm.length - offset);
                int written = created.write(pcm, offset, chunk);
                if (written <= 0) {
                    return false;
                }
                offset += written;
            }
            if (!isCurrent(token)) {
                return false;
            }
            long totalFrames = pcm.length / 2L;
            if (totalFrames > 0) {
                long deadline = System.currentTimeMillis()
                        + (totalFrames * 1000L / SAMPLE_RATE) + 2500L;
                while (isCurrent(token) && System.currentTimeMillis() < deadline) {
                    if (created.getPlaybackHeadPosition() >= totalFrames) {
                        break;
                    }
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            return isCurrent(token);
        } catch (Exception e) {
            Log.w(TAG, "Gemini TTS PCM playback failed: " + safeMessage(e));
            return false;
        } finally {
            if (created != null) {
                boolean ownsTrack;
                synchronized (lock) {
                    ownsTrack = track == created;
                    if (ownsTrack) {
                        track = null;
                    }
                }
                if (ownsTrack) {
                    releaseQuietly(created);
                }
            }
        }
    }

    private static void releaseQuietly(AudioTrack audioTrack) {
        if (audioTrack == null) {
            return;
        }
        try {
            audioTrack.pause();
        } catch (Exception ignored) {
        }
        try {
            audioTrack.flush();
        } catch (Exception ignored) {
        }
        try {
            audioTrack.stop();
        } catch (Exception ignored) {
        }
        try {
            audioTrack.release();
        } catch (Exception ignored) {
        }
    }

    // ----------------------------------------------------- built-in fallback

    private void speakWithFallback(final String text, final int token, final Runnable onDone) {
        mainHandler.post(() -> {
            if (!isCurrent(token)) {
                return;
            }
            ensureTts();
            if (ttsReady && tts != null) {
                speakWithFallbackNow(text, token, onDone);
                return;
            }
            if (ttsInitStarted) {
                synchronized (lock) {
                    pendingFallbackText = text;
                    pendingFallbackToken = token;
                    pendingFallbackDone = onDone;
                }
                mainHandler.postDelayed(() -> {
                    String pending = null;
                    int pendingToken = -1;
                    Runnable pendingDone = null;
                    synchronized (lock) {
                        if (pendingFallbackToken == token && pendingFallbackText != null) {
                            pending = pendingFallbackText;
                            pendingToken = pendingFallbackToken;
                            pendingDone = pendingFallbackDone;
                            pendingFallbackText = null;
                            pendingFallbackToken = -1;
                            pendingFallbackDone = null;
                        }
                    }
                    if (pending != null && pendingToken == token) {
                        notifyDone(token, pendingDone);
                    }
                }, 4000L);
                return;
            }
            notifyDone(token, onDone);
        });
    }

    private void ensureTts() {
        if (tts != null || ttsInitStarted) {
            return;
        }
        ttsInitStarted = true;
        try {
            tts = new TextToSpeech(context, status -> mainHandler.post(() -> onTtsInit(status)));
        } catch (Exception e) {
            Log.w(TAG, "device TextToSpeech unavailable: " + safeMessage(e));
            tts = null;
            ttsReady = false;
            ttsInitStarted = false;
        }
    }

    private void onTtsInit(int status) {
        if (status != TextToSpeech.SUCCESS || tts == null) {
            ttsReady = false;
            ttsInitStarted = false;
            TextToSpeech broken = tts;
            tts = null;
            if (broken != null) {
                try {
                    broken.shutdown();
                } catch (Exception ignored) {
                }
            }
            failPendingFallback();
            return;
        }
        ttsReady = true;
        configureTtsLanguage();
        try {
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                }

                @Override
                public void onDone(String utteranceId) {
                    handleTtsFinished(utteranceId);
                }

                @Override
                @SuppressWarnings("deprecation")
                public void onError(String utteranceId) {
                    handleTtsFinished(utteranceId);
                }

                @Override
                public void onError(String utteranceId, int errorCode) {
                    handleTtsFinished(utteranceId);
                }
            });
        } catch (Exception ignored) {
        }
        String pending = null;
        int pendingToken = -1;
        Runnable pendingDone = null;
        synchronized (lock) {
            if (pendingFallbackText != null) {
                pending = pendingFallbackText;
                pendingToken = pendingFallbackToken;
                pendingDone = pendingFallbackDone;
                pendingFallbackText = null;
                pendingFallbackToken = -1;
                pendingFallbackDone = null;
            }
        }
        if (pending != null && pendingToken >= 0) {
            speakWithFallbackNow(pending, pendingToken, pendingDone);
        }
    }

    private void failPendingFallback() {
        String pending = null;
        int pendingToken = -1;
        Runnable pendingDone = null;
        synchronized (lock) {
            pending = pendingFallbackText;
            pendingToken = pendingFallbackToken;
            pendingDone = pendingFallbackDone;
            pendingFallbackText = null;
            pendingFallbackToken = -1;
            pendingFallbackDone = null;
        }
        if (pending != null && pendingToken >= 0) {
            notifyDone(pendingToken, pendingDone);
        }
    }

    private void configureTtsLanguage() {
        if (tts == null) {
            return;
        }
        int result = TextToSpeech.LANG_MISSING_DATA | TextToSpeech.LANG_NOT_SUPPORTED;
        try {
            result = tts.setLanguage(Locale.forLanguageTag("hi-IN"));
        } catch (Exception ignored) {
        }
        if (result < TextToSpeech.LANG_AVAILABLE) {
            try {
                result = tts.setLanguage(Locale.forLanguageTag("en-IN"));
            } catch (Exception ignored) {
            }
        }
        if (result < TextToSpeech.LANG_AVAILABLE) {
            try {
                tts.setLanguage(Locale.forLanguageTag("en-US"));
            } catch (Exception ignored) {
            }
        }
        try {
            tts.setSpeechRate(1.0f);
            tts.setPitch(1.0f);
        } catch (Exception ignored) {
        }
    }

    private void speakWithFallbackNow(final String text, final int token, final Runnable onDone) {
        if (!isCurrent(token) || tts == null || !ttsReady) {
            notifyDone(token, onDone);
            return;
        }
        final String utteranceId = "stardive-" + token;
        synchronized (lock) {
            activeTtsToken = token;
            activeTtsDone = onDone;
        }
        try {
            int result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId);
            if (result != TextToSpeech.SUCCESS) {
                clearActiveTts(token);
                notifyDone(token, onDone);
                return;
            }
        } catch (Exception e) {
            Log.w(TAG, "device TTS speak failed: " + safeMessage(e));
            clearActiveTts(token);
            notifyDone(token, onDone);
            return;
        }
        long safetyMs = Math.max(6000L, Math.min(30000L, text.length() * 160L));
        mainHandler.postDelayed(() -> {
            boolean stillActive;
            Runnable done;
            synchronized (lock) {
                stillActive = activeTtsToken == token;
                done = stillActive ? activeTtsDone : null;
                if (stillActive) {
                    activeTtsToken = -1;
                    activeTtsDone = null;
                }
            }
            if (stillActive) {
                notifyDone(token, done);
            }
        }, safetyMs);
    }

    private void handleTtsFinished(String utteranceId) {
        if (utteranceId == null) {
            return;
        }
        CountDownLatch streamLatch = fallbackLatches.remove(utteranceId);
        if (streamLatch != null) {
            streamLatch.countDown();
            return;
        }
        if (!utteranceId.startsWith("stardive-")) {
            return;
        }
        final int token;
        try {
            token = Integer.parseInt(utteranceId.substring("stardive-".length()));
        } catch (NumberFormatException e) {
            return;
        }
        mainHandler.post(() -> {
            Runnable done = null;
            boolean matched = false;
            synchronized (lock) {
                if (activeTtsToken == token) {
                    done = activeTtsDone;
                    activeTtsToken = -1;
                    activeTtsDone = null;
                    matched = true;
                }
            }
            if (matched) {
                notifyDone(token, done);
            }
        });
    }

    private void clearActiveTts(int token) {
        synchronized (lock) {
            if (activeTtsToken == token) {
                activeTtsToken = -1;
                activeTtsDone = null;
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString().trim();
    }

    private static String safeMessage(Exception e) {
        return safeMessage(e, "");
    }

    private static String safeMessage(Exception e, String key) {
        String message = e == null || e.getMessage() == null ? "" : e.getMessage();
        if (key != null && !key.isEmpty()) {
            message = message.replace(key, "***");
        }
        message = message.replaceAll("([?&]key=)[^&\\s\"']+", "$1***");
        return message.length() > 160 ? message.substring(0, 160) : message;
    }
}
