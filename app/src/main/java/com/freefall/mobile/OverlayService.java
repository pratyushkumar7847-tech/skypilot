package com.freefall.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Floating side-bubble + living jelly orb mascot.
 *
 * A compact draggable JellyOrbView overlay that docks to the nearest screen
 * edge. Tapping it starts on-device speech recognition; the transcript is
 * sent to the local agent endpoint (POST /voice) which runs instant commands
 * directly and queues everything else for the Termux brain bridge. When the
 * bridge is not reachable, saved vault keys enable direct Gemini HTTPS
 * failover. Risky actions pop a confirm/cancel overlay on the phone, never
 * silently acting. Tap once for hands-free continuous listening, tap again to
 * stop. The orb morphs through its 7 live states as commands move through the
 * agent.
 */
public class OverlayService extends Service {
    private static final String TAG = "SkyPilotOverlay";
    private static final String CHANNEL_ID = "freefall_overlay";
    private static final int NOTIFICATION_ID = 1001;
    private static final int REQ_RECORD_AUDIO = 11;
    private static final long RESTART_BACKOFF_MS = 400L;
    public static final String ACTION_PREVIEW_STATE = "com.freefall.mobile.action.PREVIEW_STATE";
    public static final String ACTION_STOP_MIC = "com.freefall.mobile.action.STOP_MIC";
    public static final String EXTRA_ORB_STATE = "orb_state";

    private WindowManager windowManager;
    private JellyOrbView bubble;
    private WindowManager.LayoutParams bubbleParams;
    private LinearLayout confirmPanel;
    private SpeechRecognizer speechRecognizer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean screenReceiverRegistered = false;

    private boolean listening = false;
    private boolean continuousListening = false;
    private boolean sessionActive = false;
    private boolean dictationMode = false;
    private int savedNotificationVolume = -1;
    private int savedSystemVolume = -1;
    private int bubbleSize;
    private int edgeMargin;
    private int screenWidth;
    private int screenHeight;

    private final Runnable restartListeningRunnable = () -> {
        if (sessionActive && (continuousListening || dictationMode) && !listening) {
            startListening(false);
        }
    };

    private final Runnable restoreVolumeRunnable = () -> {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) {
            savedNotificationVolume = -1;
            savedSystemVolume = -1;
            return;
        }
        try {
            if (savedNotificationVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotificationVolume, 0);
            }
            if (savedSystemVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVolume, 0);
            }
        } catch (Exception ignored) {
        }
        savedNotificationVolume = -1;
        savedSystemVolume = -1;
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null || bubble == null) {
                return;
            }
            boolean interactive = !Intent.ACTION_SCREEN_OFF.equals(intent.getAction());
            bubble.setScreenInteractive(interactive);
        }
    };

    private final Runnable readScreenReset = () -> {
        if (bubble != null && bubble.getState() == JellyOrbView.State.READ_SCREEN) {
            if (sessionActive && continuousListening) {
                setOrbState(JellyOrbView.State.LISTENING);
            } else {
                setOrbState(JellyOrbView.State.IDLE);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        bubbleSize = dp(84);
        edgeMargin = dp(6);
        readScreenSize();
        createNotificationChannel();
        startAsForeground();
        addBubble();
        registerScreenReceiver();
        setupSpeech();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (bubble == null) {
            addBubble();
        }
        if (intent != null && ACTION_STOP_MIC.equals(intent.getAction())) {
            stopListeningSession();
            return START_STICKY;
        }
        if (intent != null && ACTION_PREVIEW_STATE.equals(intent.getAction())) {
            String stateName = intent.getStringExtra(EXTRA_ORB_STATE);
            if (stateName != null) {
                try {
                    setOrbState(JellyOrbView.State.valueOf(stateName));
                } catch (Exception ignored) {
                }
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        readScreenSize();
        if (bubble != null && bubbleParams != null) {
            bubbleParams.x = clamp(bubbleParams.x, 0, Math.max(0, screenWidth - bubbleSize));
            bubbleParams.y = clamp(bubbleParams.y, 0, Math.max(0, screenHeight - bubbleSize));
            try {
                windowManager.updateViewLayout(bubble, bubbleParams);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        continuousListening = false;
        sessionActive = false;
        listening = false;
        dictationMode = false;
        mainHandler.removeCallbacks(restartListeningRunnable);
        mainHandler.removeCallbacks(restoreVolumeRunnable);
        if (savedNotificationVolume >= 0 || savedSystemVolume >= 0) {
            restoreVolumeRunnable.run();
        }
        mainHandler.removeCallbacks(readScreenReset);
        removeConfirm();
        unregisterScreenReceiver();
        if (speechRecognizer != null) {
            try {
                speechRecognizer.destroy();
            } catch (Exception ignored) {
            }
            speechRecognizer = null;
        }
        if (bubble != null) {
            bubble.releaseAnimations();
            try {
                windowManager.removeView(bubble);
            } catch (Exception ignored) {
            }
            bubble = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---------------------------------------------------------- notification

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "SkyPilot floating mic", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Keeps the SkyPilot jelly orb ready for voice commands.");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
    }

    private void startAsForeground() {
        Intent open = new Intent(this, MainActivity.class);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
        Intent stopMic = new Intent(this, OverlayService.class);
        stopMic.setAction(ACTION_STOP_MIC);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopMic, piFlags);
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stat), "STOP MIC", stopPi).build();
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("SkyPilot")
                .setContentText("Tap the jelly orb to talk")
                .setContentIntent(pi)
                .addAction(stopAction)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    // ------------------------------------------------------------ bubble view

    private void readScreenSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenWidth = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        screenHeight = dm.heightPixels > 0 ? dm.heightPixels : 1920;
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, filter);
            }
            screenReceiverRegistered = true;
        } catch (Exception e) {
            Log.w(TAG, "cannot register screen receiver", e);
        }
    }

    private void unregisterScreenReceiver() {
        if (!screenReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(screenReceiver);
        } catch (Exception ignored) {
        }
        screenReceiverRegistered = false;
    }

    private void addBubble() {
        if (bubble != null) {
            return;
        }
        bubble = new JellyOrbView(this);
        bubble.setClickable(true);
        bubble.setContentDescription(
                "SkyPilot jelly orb. Tap to speak, drag to an edge, long-press to preview states.");

        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        bubbleParams = new WindowManager.LayoutParams(
                bubbleSize, bubbleSize, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        bubbleParams.gravity = Gravity.TOP | Gravity.START;
        bubbleParams.x = Math.max(edgeMargin, screenWidth - bubbleSize - edgeMargin);
        bubbleParams.y = Math.max(edgeMargin, screenHeight / 3);

        bubble.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private int startX;
            private int startY;
            private long downTime;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startX = bubbleParams.x;
                        startY = bubbleParams.y;
                        downTime = System.currentTimeMillis();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                            moved = true;
                        }
                        if (moved) {
                            bubbleParams.x = clamp(startX + (int) dx, 0,
                                    Math.max(0, screenWidth - bubbleSize));
                            bubbleParams.y = clamp(startY + (int) dy, 0,
                                    Math.max(0, screenHeight - bubbleSize));
                            try {
                                windowManager.updateViewLayout(bubble, bubbleParams);
                            } catch (Exception ignored) {
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        long held = System.currentTimeMillis() - downTime;
                        if (!moved) {
                            if (held >= 550) {
                                cycleOrbPreview();
                            } else {
                                onBubbleTapped();
                            }
                        } else {
                            snapToEdge();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean interactive = pm == null || pm.isInteractive();
        bubble.setScreenInteractive(interactive);

        try {
            windowManager.addView(bubble, bubbleParams);
        } catch (Exception e) {
            Log.e(TAG, "cannot add bubble (overlay permission?)", e);
            bubble = null;
            toast("Overlay permission missing - open SkyPilot");
        }
    }

    private void snapToEdge() {
        if (bubbleParams == null) {
            return;
        }
        int maxX = Math.max(edgeMargin, screenWidth - bubbleSize - edgeMargin);
        int center = bubbleParams.x + bubbleSize / 2;
        bubbleParams.x = center < screenWidth / 2 ? edgeMargin : maxX;
        bubbleParams.y = clamp(bubbleParams.y, dp(8), Math.max(dp(8), screenHeight - bubbleSize - dp(8)));
        try {
            windowManager.updateViewLayout(bubble, bubbleParams);
        } catch (Exception ignored) {
        }
    }

    private void setOrbState(JellyOrbView.State state) {
        if (bubble != null) {
            bubble.setState(state);
        }
    }

    private void cycleOrbPreview() {
        if (bubble != null) {
            bubble.cycleState();
        }
    }

    private void onBubbleTapped() {
        if (sessionActive) {
            stopListeningSession();
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening SkyPilot");
            openMainActivity();
            return;
        }
        if (speechRecognizer == null) {
            setupSpeech();
        }
        if (speechRecognizer == null || !SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("No on-device speech recognizer is available on this device");
            return;
        }
        sessionActive = true;
        continuousListening = Prefs.isContinuousMic(this);
        startListening(true);
    }

    private void stopListeningSession() {
        boolean wasContinuous = continuousListening;
        boolean wasDictation = dictationMode;
        sessionActive = false;
        continuousListening = false;
        listening = false;
        dictationMode = false;
        mainHandler.removeCallbacks(restartListeningRunnable);
        mainHandler.removeCallbacks(readScreenReset);
        mainHandler.removeCallbacks(restoreVolumeRunnable);
        if (savedNotificationVolume >= 0 || savedSystemVolume >= 0) {
            restoreVolumeRunnable.run();
        }
        removeConfirm();
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        setOrbState(JellyOrbView.State.IDLE);
        toast(wasDictation ? "Dictation and mic off" : (wasContinuous ? "Continuous mic off" : "Mic off"));
    }

    private void startListening(boolean announce) {
        if (!sessionActive || listening) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening SkyPilot");
            openMainActivity();
            continuousListening = false;
            sessionActive = false;
            setOrbState(JellyOrbView.State.IDLE);
            return;
        }
        if (speechRecognizer == null) {
            setupSpeech();
        }
        if (speechRecognizer == null || !SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("No on-device speech recognizer is available on this device");
            continuousListening = false;
            sessionActive = false;
            setOrbState(JellyOrbView.State.IDLE);
            return;
        }
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = true;
        setOrbState(JellyOrbView.State.LISTENING);
        if (announce) {
            toast(continuousListening ? "Listening continuously..." : "Listening...");
        }
        if ((continuousListening || dictationMode) && !announce) {
            muteBeepBriefly();
        }
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN");
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Log.e(TAG, "speech start failed", e);
            listening = false;
            setOrbState(JellyOrbView.State.ERROR);
            toast("Speech recognition failed to start");
            if (sessionActive && (continuousListening || dictationMode)) {
                continueAfterTurn(RESTART_BACKOFF_MS);
            } else {
                continuousListening = false;
                sessionActive = false;
            }
        }
    }

    private void muteBeepBriefly() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) {
            return;
        }
        try {
            if (savedNotificationVolume < 0) {
                savedNotificationVolume = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
            }
            if (savedSystemVolume < 0) {
                savedSystemVolume = am.getStreamVolume(AudioManager.STREAM_SYSTEM);
            }
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0);
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0);
        } catch (Exception e) {
            Log.w(TAG, "could not mute notification/system beep", e);
            return;
        }
        mainHandler.removeCallbacks(restoreVolumeRunnable);
        mainHandler.postDelayed(restoreVolumeRunnable, 250L);
    }

    private void continueAfterTurn(long delayMs) {
        if (sessionActive && (continuousListening || dictationMode)) {
            mainHandler.removeCallbacks(restartListeningRunnable);
            mainHandler.postDelayed(restartListeningRunnable, delayMs);
        } else {
            sessionActive = false;
        }
    }

    private static String chooseCandidate(ArrayList<String> matches) {
        if (matches == null || matches.isEmpty()) {
            return null;
        }
        String fallback = matches.get(0) == null ? "" : matches.get(0).trim();
        for (String candidate : matches) {
            if (candidate == null) {
                continue;
            }
            String trimmed = candidate.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (InstantCommands.parse(trimmed) != null) {
                return trimmed;
            }
        }
        return fallback;
    }

    private static String chooseDictationCandidate(ArrayList<String> matches) {
        if (matches == null || matches.isEmpty()) {
            return null;
        }
        String first = null;
        for (String candidate : matches) {
            if (candidate == null) {
                continue;
            }
            String trimmed = candidate.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (first == null) {
                first = trimmed;
            }
            if (InstantCommands.isDictationStop(trimmed)) {
                return trimmed;
            }
        }
        return first;
    }

    private void setupSpeech() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speechRecognizer = null;
            return;
        }
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override
                public void onReadyForSpeech(android.os.Bundle params) {
                }

                @Override
                public void onBeginningOfSpeech() {
                }

                @Override
                public void onRmsChanged(float rmsdB) {
                }

                @Override
                public void onBufferReceived(byte[] buffer) {
                }

                @Override
                public void onEndOfSpeech() {
                }

                @Override
                public void onError(int error) {
                    if (!sessionActive) {
                        return;
                    }
                    listening = false;
                    setOrbState(JellyOrbView.State.ERROR);
                    String message;
                    switch (error) {
                        case SpeechRecognizer.ERROR_NO_MATCH:
                        case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                            message = "Didn't catch that";
                            break;
                        case SpeechRecognizer.ERROR_CLIENT:
                            message = "Speech recognizer restarting";
                            break;
                        case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                            message = "Speech recognizer busy";
                            break;
                        case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                            message = "Microphone permission needed";
                            openMainActivity();
                            break;
                        case SpeechRecognizer.ERROR_AUDIO:
                            message = "Microphone error";
                            break;
                        case SpeechRecognizer.ERROR_NETWORK:
                        case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                            message = "Speech service unavailable offline";
                            break;
                        default:
                            message = "Speech error (" + error + ")";
                            break;
                    }
                    toast(message);
                    boolean recoverable = error == SpeechRecognizer.ERROR_NO_MATCH
                            || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                            || error == SpeechRecognizer.ERROR_CLIENT
                            || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY;
                    if (recoverable && sessionActive && (continuousListening || dictationMode)) {
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    } else {
                        continuousListening = false;
                        sessionActive = false;
                        dictationMode = false;
                        mainHandler.removeCallbacks(restartListeningRunnable);
                    }
                }

                @Override
                public void onResults(android.os.Bundle results) {
                    if (!sessionActive) {
                        return;
                    }
                    listening = false;
                    ArrayList<String> matches = results == null ? null
                            : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    String chosen = dictationMode
                            ? chooseDictationCandidate(matches) : chooseCandidate(matches);
                    if (chosen == null || chosen.isEmpty()) {
                        setOrbState(JellyOrbView.State.ERROR);
                        toast("Didn't catch that");
                        continueAfterTurn(RESTART_BACKOFF_MS);
                        return;
                    }
                    if (handleDictation(chosen)) {
                        return;
                    }
                    sendVoice(chosen);
                }

                @Override
                public void onPartialResults(android.os.Bundle partialResults) {
                }

                @Override
                public void onEvent(int eventType, android.os.Bundle params) {
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "SpeechRecognizer unavailable", e);
            speechRecognizer = null;
        }
    }

    // ----------------------------------------------------------- voice + HTTP

    private void sendVoice(final String text) {
        toast("Heard: " + text);
        setOrbState(JellyOrbView.State.THINKING);
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                req.put("text", text);
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                resp = AgentClient.post(OverlayService.this, "/voice", req);
            } catch (Exception e) {
                resp = null;
            }
            JSONObject direct = null;
            String directError = null;
            boolean bridgeUnavailable = resp == null
                    || (resp.optBoolean("queued", false) && !resp.optBoolean("bridge_online", false))
                    || (!resp.optBoolean("ok", false) && !resp.optBoolean("instant", false)
                        && !resp.optBoolean("needs_confirmation", false));
            if (bridgeUnavailable && GeminiClient.hasAnyKey(OverlayService.this)) {
                try {
                    direct = GeminiClient.decide(OverlayService.this, text);
                } catch (Exception e) {
                    if (e instanceof GeminiClient.QuotaException) {
                        directError = "quota/rate limit: " + e.getMessage();
                    } else {
                        directError = e.getMessage() == null ? "Gemini request failed" : e.getMessage();
                    }
                }
            }
            final JSONObject finalResp = resp;
            final JSONObject finalDirect = direct;
            final String finalDirectError = directError;
            mainHandler.post(() -> {
                if (!sessionActive) {
                    return;
                }
                if (finalDirect != null) {
                    handleDirectDecision(text, finalDirect);
                } else if (finalDirectError != null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Gemini: " + finalDirectError);
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else {
                    handleVoiceResponse(text, finalResp);
                }
            });
        }, "freefall-voice").start();
    }

    private boolean handleDictation(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (InstantCommands.isDictationStop(trimmed)) {
            dictationMode = false;
            toast("Dictation off");
            setOrbState(JellyOrbView.State.DONE);
            continueAfterTurn(RESTART_BACKOFF_MS);
            return true;
        }
        if (dictationMode) {
            appendDictation(trimmed);
            return true;
        }
        if (InstantCommands.isDictationStart(trimmed)) {
            dictationMode = true;
            String initial = "";
            JSONObject parsed = InstantCommands.parse(trimmed);
            if (parsed != null && "type_text".equals(parsed.optString("action", ""))) {
                JSONObject params = parsed.optJSONObject("params");
                if (params != null) {
                    initial = params.optString("text", "").trim();
                }
            }
            if (!initial.isEmpty()) {
                appendDictation(initial);
            } else {
                toast("Dictation on - speak to type");
                setOrbState(JellyOrbView.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
            }
            return true;
        }
        return false;
    }

    private void appendDictation(final String text) {
        if (text == null || text.trim().isEmpty()) {
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        toast("Typing: " + SafetyGate.shortText(text));
        setOrbState(JellyOrbView.State.THINKING);
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                req.put("action", "type_text");
                req.put("text", text);
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                req.put("confirm", false);
                resp = AgentClient.post(OverlayService.this, "/command", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> {
                if (!sessionActive) {
                    return;
                }
                if (finalResp == null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return;
                }
                handleVoiceResponse(text, finalResp);
            });
        }, "freefall-dictation").start();
    }

    private void handleDirectDecision(String transcript, JSONObject decision) {
        String action = decision.optString("action", "").trim();
        JSONObject params = decision.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }
        String text = params.optString("text", "");
        String risk = SafetyGate.riskReason(action, text);
        if (risk != null) {
            setOrbState(JellyOrbView.State.SAFETY_ALERT);
            showConfirm(action, text, risk, -1, -1);
            return;
        }
        final String finalAction = action;
        final JSONObject finalParams = params;
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                req.put("action", finalAction);
                java.util.Iterator<String> keys = finalParams.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    req.put(k, finalParams.get(k));
                }
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                req.put("confirm", false);
                resp = AgentClient.post(OverlayService.this, "/command", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> {
                if (!sessionActive) {
                    return;
                }
                if (finalResp == null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return;
                }
                handleVoiceResponse(transcript, finalResp);
            });
        }, "freefall-gemini-command").start();
    }

    private void handleVoiceResponse(String transcript, JSONObject resp) {
        if (resp == null) {
            setOrbState(JellyOrbView.State.ERROR);
            toast("Screen Agent not reachable - enable SkyPilot Screen Agent in Accessibility");
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        if (resp.optBoolean("needs_confirmation", false)) {
            setOrbState(JellyOrbView.State.SAFETY_ALERT);
            String action = resp.optString("action", "");
            String target = resp.optString("text", transcript);
            String reason = resp.optString("reason", "risky action");
            int x = resp.optInt("x", -1);
            int y = resp.optInt("y", -1);
            showConfirm(action, target, reason, x, y);
            return;
        }
        if (resp.optBoolean("queued", false)) {
            setOrbState(JellyOrbView.State.THINKING);
            toast("Sent to brain: " + transcript);
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        if (resp.optBoolean("ok", false)) {
            String action = resp.optString("action", "");
            if ("read_screen".equals(action)) {
                mainHandler.removeCallbacks(readScreenReset);
                setOrbState(JellyOrbView.State.READ_SCREEN);
                mainHandler.postDelayed(readScreenReset, 2400L);
            } else {
                setOrbState(JellyOrbView.State.DONE);
            }
            if (resp.optBoolean("dry_run", false)) {
                toast("Dry run: would " + resp.optString("would_run", resp.optString("action", "act")));
            } else {
                toast("Done: " + resp.optString("action", "voice"));
            }
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        setOrbState(JellyOrbView.State.ERROR);
        String error = resp.optString("error", "command failed");
        toast("SkyPilot: " + error);
        continueAfterTurn(RESTART_BACKOFF_MS);
    }

    private void showConfirm(final String action, final String text, String reason,
                             final int x, final int y) {
        mainHandler.post(() -> {
            if (!sessionActive) {
                return;
            }
            removeConfirm();
            setOrbState(JellyOrbView.State.SAFETY_ALERT);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(18), dp(16), dp(18), dp(12));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.WHITE);
            bg.setCornerRadius(dp(16));
            bg.setStroke(dp(1), 0xFFE5E7EB);
            box.setBackground(bg);
            box.setElevation(dp(14));

            TextView title = new TextView(this);
            title.setText("Confirm this action?");
            title.setTextColor(0xFF111827);
            title.setTextSize(18);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            box.addView(title);

            TextView msg = new TextView(this);
            msg.setText("SkyPilot wants to run a risky action:\n\n" + reason
                    + "\n\nAction: " + action + "\nTarget: " + SafetyGate.shortText(text)
                    + "\n\nOnly confirm if you asked for this.");
            msg.setTextColor(0xFF374151);
            msg.setTextSize(14);
            msg.setPadding(0, dp(8), 0, dp(12));
            box.addView(msg);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button cancel = new Button(this);
            cancel.setText("Cancel");
            cancel.setAllCaps(false);
            Button confirm = new Button(this);
            confirm.setText("Confirm");
            confirm.setAllCaps(false);
            confirm.setTextColor(0xFFB91C1C);
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(cancel, btnLp);
            row.addView(confirm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(row);

            cancel.setOnClickListener(v -> {
                removeConfirm();
                setOrbState(JellyOrbView.State.IDLE);
                toast("Cancelled");
                continueAfterTurn(RESTART_BACKOFF_MS);
            });
            confirm.setOnClickListener(v -> {
                removeConfirm();
                executeConfirmed(action, text, x, y);
            });

            int width = Math.min(screenWidth - dp(32), dp(320));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    Math.max(dp(240), width), ViewGroup.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            try {
                windowManager.addView(box, lp);
                confirmPanel = box;
            } catch (Exception e) {
                Log.e(TAG, "cannot show confirm panel", e);
                toast("Could not show confirmation; action cancelled");
            }
        });
    }

    private void removeConfirm() {
        if (confirmPanel != null) {
            try {
                windowManager.removeView(confirmPanel);
            } catch (Exception ignored) {
            }
            confirmPanel = null;
        }
    }

    private void executeConfirmed(final String action, final String text, final int x, final int y) {
        setOrbState(JellyOrbView.State.THINKING);
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                req.put("action", action);
                req.put("text", text);
                if ("tap_xy".equals(action) && x >= 0 && y >= 0) {
                    req.put("x", x);
                    req.put("y", y);
                }
                req.put("confirm", true);
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                resp = AgentClient.post(OverlayService.this, "/command", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> {
                if (!sessionActive) {
                    return;
                }
                if (finalResp == null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else if (finalResp.optBoolean("ok", false)) {
                    setOrbState(JellyOrbView.State.DONE);
                    toast(finalResp.optBoolean("dry_run", false)
                            ? "Dry run: would " + finalResp.optString("would_run", action)
                            : "Confirmed and done: " + action);
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Failed: " + finalResp.optString("error", "unknown error"));
                    continueAfterTurn(RESTART_BACKOFF_MS);
                }
            });
        }, "freefall-confirm").start();
    }

    private void openMainActivity() {
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(open);
        } catch (Exception e) {
            Log.w(TAG, "cannot open MainActivity", e);
        }
    }

    private void toast(String message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
        } else {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }
}
