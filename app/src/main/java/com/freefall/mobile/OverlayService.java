package com.freefall.mobile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.service.quicksettings.TileService;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Floating dark metallic liquid-glass 4-star orb + always-on voice mic.
 *
 * A compact draggable JellyOrbView overlay that docks to the nearest screen
 * edge. Tapping it starts on-device speech recognition; the transcript is
 * sent to the local agent endpoint (POST /voice) which runs instant commands
 * directly and queues everything else for the Termux brain bridge. When the
 * bridge is not reachable, saved vault keys enable direct Gemini HTTPS
 * failover. Risky actions pop a confirm/cancel overlay on the phone, never
 * silently acting. Tap once for hands-free continuous listening, tap again to
 * stop. The orb animates through its 7 live states as commands move through the
 * agent. Voice hide aliases tuck the orb while keeping the mic pinned ON, and
 * SafetyGate confirmation accepts tap or hands-free voice yes/no.
 */
public class OverlayService extends Service {
    private static final String TAG = "SkyPilotOverlay";
    private static final String CHANNEL_ID = "freefall_overlay";
    private static final int NOTIFICATION_ID = 1001;
    private static final int REQ_RECORD_AUDIO = 11;
    private static final long RESTART_BACKOFF_MS = 400L;
    private static final long SILENCE_RESTART_MS = 150L;
    private static final long HARD_BACKOFF_MS_1 = 400L;
    private static final long HARD_BACKOFF_MS_2 = 800L;
    private static final long HARD_BACKOFF_MS_3 = 1500L;
    private static final long WATCHDOG_INTERVAL_MS = 4000L;
    private static final long WATCHDOG_STALE_MS = 12000L;
    private static final long SPEECH_SAFETY_TIMEOUT_MS = 15000L;
    private static final long IDLE_TUCK_DELAY_MS = 5000L;
    private static final long DONE_AUTO_RETURN_MS = 1900L;
    private static final int PEEK_WIDTH_DP = 12;
    private static final int PEEK_HEIGHT_DP = 52;
    public static final String ACTION_PREVIEW_STATE = "com.freefall.mobile.action.PREVIEW_STATE";
    public static final String ACTION_STOP_MIC = "com.freefall.mobile.action.STOP_MIC";
    public static final String ACTION_START_LIVE = "com.freefall.mobile.action.START_LIVE";
    public static final String ACTION_STOP_LIVE = "com.freefall.mobile.action.STOP_LIVE";
    public static final String EXTRA_ORB_STATE = "orb_state";
    public static final String EXTRA_MEDIA_PROJECTION_RESULT_CODE = "mp_result_code";
    public static final String EXTRA_MEDIA_PROJECTION_DATA = "mp_data";

    private static volatile OverlayService activeInstance;
    private static volatile boolean serviceRunning = false;

    private WindowManager windowManager;
    private JellyOrbView bubble;
    private WindowManager.LayoutParams bubbleParams;
    private LinearLayout confirmPanel;
    private boolean confirmPending = false;
    private Runnable pendingConfirmAction;
    private Runnable pendingCancelAction;
    private Runnable confirmCountdownRunnable;
    private String earlyLaunchApp = "";
    private String earlyLaunchPending = "";
    private SpeechRecognizer speechRecognizer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean screenReceiverRegistered = false;

    // Hard user-intent lock: ONLY the orb OFF tap, notification STOP MIC, or
    // onDestroy() may clear this flag. No error, timeout, TTS finish, agent
    // finish, or auto-hide tuck may ever turn the pinned microphone off.
    private boolean micPinnedOn = false;
    private boolean listening = false;
    private boolean continuousListening = false;
    private boolean sessionActive = false;
    private boolean dictationMode = false;
    private boolean speaking = false;
    private boolean actionRunning = false;
    private boolean usingOnDeviceRecognizer = false;
    private boolean onDeviceFailedForSession = false;
    private int recognizerGeneration = 0;
    private int hardErrorBackoffIndex = 0;
    private long lastRecognizerEventMs = 0L;
    private int speechSequence = 0;
    private Runnable speechSafetyRunnable;
    private RecognizerBeepSilencer beepSilencer;
    private boolean tucked = false;
    private boolean tuckedOnLeft = false;
    private VoiceSpeaker voiceSpeaker;
    private AgentRunner activeAgentRunner;
    private ValueAnimator slideAnimator;
    private View edgeTab;
    private WindowManager.LayoutParams edgeTabParams;
    private int bubbleSize;
    private int edgeMargin;
    private int screenWidth;
    private int screenHeight;
    private GeminiLiveEngine liveEngine;
    private ScreenStreamCapturer streamCapturer;
    private boolean liveModeActive = false;

    public static boolean isRunning() {
        return serviceRunning;
    }

    private final Runnable restartListeningRunnable = () -> {
        if (!isPinnedOrSessionActive() || listening || speaking || actionRunning) {
            return;
        }
        if (tucked && !micPinnedOn) {
            return;
        }
        if (micPinnedOn) {
            sessionActive = true;
            continuousListening = true;
        }
        startListening(false);
    };

    private final Runnable watchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (!micPinnedOn) {
                return;
            }
            if (liveModeActive) {
                mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
                return;
            }
            boolean busy = speaking || isVoiceSpeaking() || actionRunning
                    || activeAgentRunner != null || confirmPanel != null;
            long now = SystemClock.elapsedRealtime();
            if (!busy && now - lastRecognizerEventMs > WATCHDOG_STALE_MS) {
                Log.w(TAG, "mic watchdog: recognizer stalled, forcing restart");
                listening = false;
                mainHandler.removeCallbacks(restartListeningRunnable);
                sessionActive = true;
                continuousListening = true;
                recreateSpeechRecognizer();
                lastRecognizerEventMs = now;
                if (bubble != null) {
                    setOrbState(JellyOrbView.State.LISTENING);
                }
                startListening(false);
            }
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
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

    private final Runnable idleTuckRunnable = () -> maybeTuckOrb();

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        serviceRunning = true;
        requestTileRefresh();
        SkyPilotWidgetProvider.updateAll(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        bubbleSize = dp(84);
        edgeMargin = dp(6);
        readScreenSize();
        createNotificationChannel();
        startAsForeground();
        addBubble();
        registerScreenReceiver();
        beepSilencer = new RecognizerBeepSilencer();
        setupSpeech();
        voiceSpeaker = new VoiceSpeaker(this);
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
        if (intent != null && ACTION_START_LIVE.equals(intent.getAction())) {
            int resultCode = intent.getIntExtra(EXTRA_MEDIA_PROJECTION_RESULT_CODE, 0);
            Intent consentData;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                consentData = intent.getParcelableExtra(EXTRA_MEDIA_PROJECTION_DATA, Intent.class);
            } else {
                consentData = intent.getParcelableExtra(EXTRA_MEDIA_PROJECTION_DATA);
            }
            startLiveMode(resultCode, consentData);
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP_LIVE.equals(intent.getAction())) {
            Prefs.setLiveVideoMode(this, false);
            stopLiveModeInternal(liveModeActive && micPinnedOn);
            requestTileRefresh();
            return START_STICKY;
        }
        if (intent != null && ACTION_PREVIEW_STATE.equals(intent.getAction())) {
            String stateName = intent.getStringExtra(EXTRA_ORB_STATE);
            if (stateName != null) {
                try {
                    JellyOrbView.State preview = JellyOrbView.State.valueOf(stateName);
                    if (tucked) {
                        untuckOrb(false);
                    }
                    setOrbState(preview);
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
            if (tucked) {
                bubbleParams.x = tuckedOnLeft ? -bubbleSize : screenWidth;
                bubbleParams.y = clamp(bubbleParams.y, 0, Math.max(0, screenHeight - bubbleSize));
                updateBubbleLayout();
                removeEdgeTab();
                showEdgeTab(tuckedOnLeft);
            } else {
                bubbleParams.x = clamp(bubbleParams.x, 0, Math.max(0, screenWidth - bubbleSize));
                bubbleParams.y = clamp(bubbleParams.y, 0, Math.max(0, screenHeight - bubbleSize));
                updateBubbleLayout();
            }
        }
        PointerOverlay.onDisplayChanged();
        InkOverlay.onDisplayChanged();
        if (liveEngine != null) {
            liveEngine.refreshScreenSize();
        }
    }

    @Override
    public void onDestroy() {
        stopLiveModeInternal(false);
        InkOverlay.hideNow();
        abortActiveAgent();
        PointerOverlay.hideNow();
        confirmPending = false;
        pendingConfirmAction = null;
        pendingCancelAction = null;
        micPinnedOn = false;
        continuousListening = false;
        sessionActive = false;
        listening = false;
        speaking = false;
        actionRunning = false;
        dictationMode = false;
        speechSequence++;
        cancelIdleTuck();
        cancelSlideAnimation();
        mainHandler.removeCallbacks(watchdogRunnable);
        mainHandler.removeCallbacks(restartListeningRunnable);
        if (speechSafetyRunnable != null) {
            mainHandler.removeCallbacks(speechSafetyRunnable);
            speechSafetyRunnable = null;
        }
        if (voiceSpeaker != null) {
            voiceSpeaker.shutdown();
            voiceSpeaker = null;
        }
        if (beepSilencer != null) {
            beepSilencer.release();
            beepSilencer = null;
        }
        removeConfirm();
        removeEdgeTab();
        unregisterScreenReceiver();
        destroySpeechRecognizer();
        if (bubble != null) {
            bubble.releaseAnimations();
            try {
                windowManager.removeView(bubble);
            } catch (Exception ignored) {
            }
            bubble = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        if (activeInstance == this) {
            activeInstance = null;
        }
        serviceRunning = false;
        requestTileRefresh();
        SkyPilotWidgetProvider.updateAll(this);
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
            channel.setDescription("Keeps the SkyPilot liquid-glass orb ready for voice commands.");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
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
        return builder
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("SkyPilot")
                .setContentText(liveModeActive
                        ? "Live video mode active - tap orb to stop"
                        : "Tap the SkyPilot orb to talk")
                .setContentIntent(pi)
                .addAction(stopAction)
                .setOngoing(true)
                .build();
    }

    private int foregroundTypes(boolean withProjection) {
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (withProjection) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        }
        return types;
    }

    private void startAsForeground() {
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                startForeground(NOTIFICATION_ID, notification, foregroundTypes(false));
                return;
            } catch (Exception e) {
                Log.w(TAG, "typed startForeground failed, retrying safely", e);
            }
        }
        try {
            startForeground(NOTIFICATION_ID, notification);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    private void updateForegroundTypes(boolean withProjection) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification(),
                    foregroundTypes(withProjection));
        } catch (Exception e) {
            Log.w(TAG, "could not update foreground service type", e);
        }
    }

    private void requestTileRefresh() {
        try {
            TileService.requestListeningState(this,
                    new ComponentName(this, SkyPilotTileService.class));
        } catch (Throwable ignored) {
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
                "SkyPilot liquid-glass 4-star orb. Tap to speak, drag to an edge, long-press to preview states.");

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
                        cancelIdleTuck();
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
                            updateBubbleLayout();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        long held = System.currentTimeMillis() - downTime;
                        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                            scheduleIdleTuckForCurrentState();
                            return true;
                        }
                        if (!moved) {
                            if (held >= 550) {
                                cycleOrbPreview();
                            } else {
                                onBubbleTapped();
                            }
                        } else {
                            snapToEdge();
                            scheduleIdleTuckForCurrentState();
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
            return;
        }
        scheduleIdleTuck();
    }

    private void snapToEdge() {
        if (bubbleParams == null) {
            return;
        }
        int maxX = Math.max(edgeMargin, screenWidth - bubbleSize - edgeMargin);
        int center = bubbleParams.x + bubbleSize / 2;
        bubbleParams.x = center < screenWidth / 2 ? edgeMargin : maxX;
        bubbleParams.y = clamp(bubbleParams.y, dp(8), Math.max(dp(8), screenHeight - bubbleSize - dp(8)));
        updateBubbleLayout();
    }

    private void setOrbState(JellyOrbView.State state) {
        if (bubble != null) {
            bubble.setState(state);
        }
        mainHandler.removeCallbacks(idleTuckRunnable);
        if (tucked || bubble == null) {
            return;
        }
        scheduleIdleTuckForCurrentState();
    }

    private void scheduleIdleTuckForCurrentState() {
        if (tucked || bubble == null) {
            return;
        }
        JellyOrbView.State state = bubble.getState();
        if (state == JellyOrbView.State.IDLE) {
            scheduleIdleTuck();
        } else if (state == JellyOrbView.State.DONE || state == JellyOrbView.State.ERROR) {
            mainHandler.postDelayed(idleTuckRunnable, DONE_AUTO_RETURN_MS + IDLE_TUCK_DELAY_MS);
        }
    }

    private void cycleOrbPreview() {
        if (bubble != null) {
            bubble.cycleState();
            mainHandler.removeCallbacks(idleTuckRunnable);
            if (!tucked) {
                scheduleIdleTuckForCurrentState();
            }
        }
    }

    private void onBubbleTapped() {
        cancelIdleTuck();
        if (tucked) {
            untuckOrb(true);
            return;
        }
        if (liveModeActive || micPinnedOn || sessionActive) {
            stopListeningSession();
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening SkyPilot");
            openMainActivity();
            return;
        }
        onDeviceFailedForSession = false;
        hardErrorBackoffIndex = 0;
        if (speechRecognizer != null) {
            destroySpeechRecognizer();
        }
        setupSpeech();
        if (speechRecognizer == null) {
            toast("No on-device speech recognizer is available on this device");
            return;
        }
        // Hard pin: once turned ON, only the explicit orb OFF tap or the
        // notification STOP MIC action (or service destroy) turns it off.
        micPinnedOn = true;
        sessionActive = true;
        continuousListening = true;
        ChatStore.startSession(this);
        listening = false;
        speaking = false;
        actionRunning = false;
        lastRecognizerEventMs = SystemClock.elapsedRealtime();
        refreshBeepSilence();
        startWatchdog();
        startListening(true);
    }

    /**
     * Explicit user stop only: called from the orb OFF tap and the notification
     * STOP MIC action. This is one of the only places that clears micPinnedOn.
     */
    private void stopListeningSession() {
        if (liveModeActive) {
            Prefs.setLiveVideoMode(this, false);
        }
        stopLiveModeInternal(false);
        abortActiveAgent();
        boolean wasContinuous = continuousListening;
        boolean wasDictation = dictationMode;
        micPinnedOn = false;
        sessionActive = false;
        continuousListening = false;
        listening = false;
        speaking = false;
        actionRunning = false;
        dictationMode = false;
        speechSequence++;
        ChatStore.endSession();
        if (voiceSpeaker != null) {
            voiceSpeaker.stop();
        }
        cancelIdleTuck();
        cancelSlideAnimation();
        mainHandler.removeCallbacks(watchdogRunnable);
        mainHandler.removeCallbacks(restartListeningRunnable);
        if (speechSafetyRunnable != null) {
            mainHandler.removeCallbacks(speechSafetyRunnable);
            speechSafetyRunnable = null;
        }
        refreshBeepSilence();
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

    private void startWatchdog() {
        mainHandler.removeCallbacks(watchdogRunnable);
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS);
    }

    private void startListening(boolean announce) {
        if (!isPinnedOrSessionActive() || liveModeActive) {
            return;
        }
        if (listening || speaking || actionRunning) {
            return;
        }
        if (micPinnedOn) {
            sessionActive = true;
            continuousListening = true;
        }
        cancelIdleTuck();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening SkyPilot");
            openMainActivity();
            listening = false;
            setOrbState(JellyOrbView.State.ERROR);
            if (!micPinnedOn) {
                continuousListening = false;
                sessionActive = false;
            }
            return;
        }
        if (speechRecognizer == null) {
            setupSpeech();
        }
        if (speechRecognizer == null) {
            toast("No on-device speech recognizer is available on this device");
            listening = false;
            setOrbState(JellyOrbView.State.ERROR);
            if (!micPinnedOn) {
                continuousListening = false;
                sessionActive = false;
            }
            return;
        }
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = true;
        lastRecognizerEventMs = SystemClock.elapsedRealtime();
        setOrbState(activeListenState());
        if (announce) {
            toast("Listening continuously...");
        }
        // Mute the start chime and the low-pitched end/timeout "BNUUUU" tone
        // right before every startListening call while pinned on.
        refreshBeepSilence();
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN");
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            earlyLaunchPending = "";
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Log.e(TAG, "speech start failed", e);
            listening = false;
            setOrbState(JellyOrbView.State.ERROR);
            toast("Speech recognition failed to start");
            if (isPinnedOrSessionActive()) {
                long delay = nextHardErrorBackoff();
                recreateSpeechRecognizer();
                continueAfterTurn(delay);
            } else {
                continuousListening = false;
                sessionActive = false;
            }
        }
    }

    private boolean isPinnedOrSessionActive() {
        return micPinnedOn || (sessionActive && (continuousListening || dictationMode));
    }

    private boolean isVoiceSpeaking() {
        return speaking || (voiceSpeaker != null && voiceSpeaker.isSpeaking());
    }

    private long nextHardErrorBackoff() {
        long delay;
        if (hardErrorBackoffIndex <= 0) {
            delay = HARD_BACKOFF_MS_1;
        } else if (hardErrorBackoffIndex == 1) {
            delay = HARD_BACKOFF_MS_2;
        } else {
            delay = HARD_BACKOFF_MS_3;
        }
        if (hardErrorBackoffIndex < 2) {
            hardErrorBackoffIndex++;
        }
        return delay;
    }

    private void refreshBeepSilence() {
        if (beepSilencer == null) {
            return;
        }
        if (micPinnedOn && !isVoiceSpeaking()) {
            beepSilencer.applySilence();
        } else {
            beepSilencer.restoreAllStreams();
        }
    }

    private void continueAfterTurn(long delayMs) {
        if (liveModeActive) {
            return;
        }
        if (isPinnedOrSessionActive()) {
            if (micPinnedOn) {
                sessionActive = true;
                continuousListening = true;
            }
            mainHandler.removeCallbacks(restartListeningRunnable);
            mainHandler.postDelayed(restartListeningRunnable, Math.max(0L, delayMs));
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
            if (InstantCommands.parse(trimmed) != null
                    || isVoiceHideAlias(trimmed)
                    || isConfirmYes(trimmed) || isConfirmNo(trimmed)) {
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
        final int generation = ++recognizerGeneration;
        SpeechRecognizer created = null;
        boolean onDevice = false;
        if (!onDeviceFailedForSession && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            boolean onDeviceAvailable = false;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    onDeviceAvailable = SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
                } else {
                    // API 31/32 lack the availability query; attempt creation
                    // and fall back cleanly if the device has no on-device engine.
                    onDeviceAvailable = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "on-device recognition availability check failed", e);
            }
            if (onDeviceAvailable) {
                try {
                    created = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
                    onDevice = created != null;
                } catch (Exception e) {
                    Log.w(TAG, "on-device speech recognizer unavailable, using standard", e);
                    created = null;
                    onDevice = false;
                }
            }
        }
        if (created == null) {
            try {
                if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                    speechRecognizer = null;
                    usingOnDeviceRecognizer = false;
                    return;
                }
                created = SpeechRecognizer.createSpeechRecognizer(this);
                onDevice = false;
            } catch (Exception e) {
                Log.w(TAG, "SpeechRecognizer unavailable", e);
                speechRecognizer = null;
                usingOnDeviceRecognizer = false;
                return;
            }
        }
        speechRecognizer = created;
        usingOnDeviceRecognizer = onDevice;
        created.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(android.os.Bundle params) {
                if (generation != recognizerGeneration) {
                    return;
                }
                lastRecognizerEventMs = SystemClock.elapsedRealtime();
            }

            @Override
            public void onBeginningOfSpeech() {
                if (generation != recognizerGeneration) {
                    return;
                }
                lastRecognizerEventMs = SystemClock.elapsedRealtime();
            }

            @Override
            public void onRmsChanged(float rmsdB) {
                if (generation != recognizerGeneration) {
                    return;
                }
                float level = Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f));
                mainHandler.post(() -> {
                    if (bubble != null && generation == recognizerGeneration) {
                        bubble.setInputLevel(level);
                    }
                });
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
            }

            @Override
            public void onError(int error) {
                if (generation != recognizerGeneration) {
                    return;
                }
                lastRecognizerEventMs = SystemClock.elapsedRealtime();
                if (speaking || !listening || !isPinnedOrSessionActive()) {
                    return;
                }
                listening = false;
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    // Only permission loss stops the retry loop, and even then
                    // micPinnedOn itself is never cleared except by user action.
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Microphone permission needed");
                    openMainActivity();
                    mainHandler.removeCallbacks(restartListeningRunnable);
                    return;
                }
                if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                        || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                    boolean wasOnDevice = usingOnDeviceRecognizer;
                    onDeviceFailedForSession = true;
                    if (wasOnDevice) {
                        recreateSpeechRecognizer();
                        if (bubble != null
                                && bubble.getState() != activeListenState()) {
                            setOrbState(activeListenState());
                        }
                        continueAfterTurn(SILENCE_RESTART_MS);
                        return;
                    }
                    long delay = nextHardErrorBackoff();
                    recreateSpeechRecognizer();
                    if (bubble != null && bubble.getState() != activeListenState()) {
                        setOrbState(activeListenState());
                    }
                    continueAfterTurn(delay);
                    return;
                }
                if (error == SpeechRecognizer.ERROR_NO_MATCH
                        || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    hardErrorBackoffIndex = 0;
                    if (isPinnedOrSessionActive()) {
                        // Silent always-on restart: steady LISTENING state,
                        // no ERROR/IDLE flicker, no restart toast.
                        if (bubble != null
                                && bubble.getState() != activeListenState()) {
                            setOrbState(activeListenState());
                        }
                        continueAfterTurn(SILENCE_RESTART_MS);
                        return;
                    }
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Didn't catch that");
                    continuousListening = false;
                    sessionActive = false;
                    dictationMode = false;
                    mainHandler.removeCallbacks(restartListeningRunnable);
                    return;
                }
                // Busy / client / audio / network / server and other hard
                // errors: cancel + destroy on main thread, recreate recognizer
                // and restart with a short capped backoff (400 -> 800 -> 1500ms).
                boolean hardError = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                        || error == SpeechRecognizer.ERROR_CLIENT
                        || error == SpeechRecognizer.ERROR_AUDIO
                        || error == SpeechRecognizer.ERROR_NETWORK
                        || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                        || error == SpeechRecognizer.ERROR_SERVER;
                if (isPinnedOrSessionActive()) {
                    long delay = nextHardErrorBackoff();
                    Log.w(TAG, "speech recognizer error " + error
                            + (hardError ? " (hard)" : "")
                            + ", recreating in " + delay + "ms");
                    recreateSpeechRecognizer();
                    if (bubble != null && bubble.getState() != activeListenState()) {
                        setOrbState(activeListenState());
                    }
                    continueAfterTurn(delay);
                    return;
                }
                setOrbState(JellyOrbView.State.ERROR);
                toast("Speech error (" + error + ")");
                continuousListening = false;
                sessionActive = false;
                dictationMode = false;
                mainHandler.removeCallbacks(restartListeningRunnable);
            }

            @Override
            public void onResults(android.os.Bundle results) {
                if (generation != recognizerGeneration) {
                    return;
                }
                lastRecognizerEventMs = SystemClock.elapsedRealtime();
                if (speaking || !listening || !isPinnedOrSessionActive()) {
                    return;
                }
                listening = false;
                hardErrorBackoffIndex = 0;
                ArrayList<String> matches = results == null ? null
                        : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String chosen = dictationMode
                        ? chooseDictationCandidate(matches) : chooseCandidate(matches);
                if (chosen == null || chosen.isEmpty()) {
                    if (isPinnedOrSessionActive()) {
                        if (bubble != null
                                && bubble.getState() != activeListenState()) {
                            setOrbState(activeListenState());
                        }
                        continueAfterTurn(SILENCE_RESTART_MS);
                    } else {
                        setOrbState(JellyOrbView.State.ERROR);
                        toast("Didn't catch that");
                        continueAfterTurn(SILENCE_RESTART_MS);
                    }
                    return;
                }
                routeUtterance(chosen);
            }

            @Override
            public void onPartialResults(android.os.Bundle partialResults) {
                if (generation != recognizerGeneration || partialResults == null
                        || speaking || !listening || !isPinnedOrSessionActive()) {
                    return;
                }
                lastRecognizerEventMs = SystemClock.elapsedRealtime();
                ArrayList<String> partialMatches = partialResults.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION);
                if (partialMatches == null || partialMatches.isEmpty()) {
                    return;
                }
                String partial = partialMatches.get(0);
                if (partial == null || partial.trim().isEmpty()) {
                    return;
                }
                maybeEarlyLaunchFromPartial(partial);
            }

            @Override
            public void onEvent(int eventType, android.os.Bundle params) {
            }
        });
    }

    private void destroySpeechRecognizer() {
        SpeechRecognizer old = speechRecognizer;
        speechRecognizer = null;
        usingOnDeviceRecognizer = false;
        recognizerGeneration++;
        listening = false;
        if (old != null) {
            try {
                old.cancel();
            } catch (Exception ignored) {
            }
            try {
                old.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    private void recreateSpeechRecognizer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::recreateSpeechRecognizer);
            return;
        }
        destroySpeechRecognizer();
        setupSpeech();
    }

    // ---------------------------------------------- hybrid routing + agent

    /**
     * Smart Hybrid Routing for every spoken utterance:
     * 1) InstantCommands always win first (even while a text box is focused),
     * 2) otherwise a focused editable field auto-appends plain speech at the
     *    cursor unless it looks like a question or multi-step request,
     * 3) otherwise the multi-step Skydive-style AgentRunner handles the goal.
     */
    private void routeUtterance(final String transcript) {
        String trimmed = transcript == null ? "" : transcript.trim();
        if (bubble != null) {
            bubble.setInputLevel(0f);
        }
        if (trimmed.isEmpty()) {
            continueAfterTurn(SILENCE_RESTART_MS);
            return;
        }
        if (confirmPending) {
            String normalized = normalizeVoicePhrase(trimmed);
            if (isConfirmNo(normalized)) {
                resolveConfirm(false);
                return;
            }
            if (isConfirmYes(normalized)) {
                resolveConfirm(true);
                return;
            }
            toast("Confirm ya cancel boliye");
            continueAfterTurn(SILENCE_RESTART_MS);
            return;
        }
        if (activeAgentRunner != null) {
            if (isCorrectionPhrase(trimmed)) {
                String rejected = correctionTargetFrom(trimmed);
                activeAgentRunner.correct(rejected);
                toast("Theek hai, wapas ja raha hoon");
                setOrbState(JellyOrbView.State.THINKING);
                continueAfterTurn(SILENCE_RESTART_MS);
                return;
            }
            toast("SkyPilot kaam kar raha hai...");
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        ChatStore.logUser(this, trimmed);
        if (isVoiceHideAlias(trimmed)) {
            hideOrbByVoice();
            return;
        }
        JSONObject instant = InstantCommands.parse(trimmed);
        if (instant != null) {
            String action = instant.optString("action", "");
            if (handleLocalInstant(action, instant)) {
                return;
            }
            if ("open_app".equals(action)) {
                JSONObject p = instant.optJSONObject("params");
                String app = p == null ? "" : p.optString("app", "");
                if (!earlyLaunchApp.isEmpty() && !app.isEmpty()
                        && VoiceMacros.normalizeName(earlyLaunchApp)
                        .equals(VoiceMacros.normalizeName(app))) {
                    earlyLaunchApp = "";
                    setOrbState(JellyOrbView.State.DONE);
                    toast("Opened " + app);
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return;
                }
                earlyLaunchApp = "";
            }
            if ("start_dictation".equals(action) || "type_text".equals(action)) {
                if (handleDictation(trimmed)) {
                    return;
                }
            }
            if ("stop_dictation".equals(action)) {
                if (dictationMode && handleDictation(trimmed)) {
                    return;
                }
                // Voice "stop mic"/"band karo" only exits dictation; the hard
                // pin is cleared solely by orb OFF tap or notification STOP MIC.
                toast("Dictation off");
                if (micPinnedOn) {
                    setOrbState(JellyOrbView.State.LISTENING);
                }
                continueAfterTurn(SILENCE_RESTART_MS);
                return;
            }
            // screenshot, open app, scroll, tap, back/home/recents, read screen:
            // execute immediately even if an editable field has focus.
            sendVoice(trimmed);
            return;
        }
        if (dictationMode) {
            appendDictation(trimmed);
            return;
        }
        if (ScreenAgentService.hasFocusedInput() && !looksLikeQuestionOrMultiStep(trimmed)) {
            appendDictation(trimmed);
            return;
        }
        startAgent(trimmed);
    }

    private static String normalizeVoicePhrase(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean isVoiceHideAlias(String text) {
        String n = normalizeVoicePhrase(text);
        return "side hat jao".equals(n) || "side hato".equals(n)
                || "side hatjao".equals(n) || "hide".equals(n)
                || "chhup jao".equals(n) || "chhup jaao".equals(n)
                || "chup jao".equals(n);
    }

    private static boolean isConfirmYes(String text) {
        String n = normalizeVoicePhrase(text);
        if (n.isEmpty()) {
            return false;
        }
        for (String token : n.split(" ")) {
            if ("haan".equals(token) || "han".equals(token) || "ha".equals(token)
                    || "yes".equals(token) || "ok".equals(token) || "okay".equals(token)
                    || "confirm".equals(token) || "proceed".equals(token)
                    || "करो".equals(token) || "karo".equals(token)
                    || "हाँ".equals(token) || "हां".equals(token)) {
                return true;
            }
        }
        return n.contains("kar do") || n.contains("kardo");
    }

    private static boolean isConfirmNo(String text) {
        String n = normalizeVoicePhrase(text);
        if (n.isEmpty()) {
            return false;
        }
        for (String token : n.split(" ")) {
            if ("nahi".equals(token) || "nahin".equals(token) || "na".equals(token)
                    || "no".equals(token) || "cancel".equals(token)
                    || "ruko".equals(token) || "abort".equals(token)
                    || "stop".equals(token) || "नहीं".equals(token)
                    || "ना".equals(token)) {
                return true;
            }
        }
        return n.contains("mat karo");
    }

    private void hideOrbByVoice() {
        toast("Orb hidden");
        cancelIdleTuck();
        if (!tucked) {
            tuckOrb();
        } else if (edgeTab == null) {
            showEdgeTab(tuckedOnLeft);
        }
        continueAfterTurn(SILENCE_RESTART_MS);
    }

    private JellyOrbView.State activeListenState() {
        return confirmPending ? JellyOrbView.State.SAFETY_ALERT
                : JellyOrbView.State.LISTENING;
    }

    private void onEdgeTabTapped() {
        if (micPinnedOn) {
            untuckOrb(false);
            if (bubble != null) {
                setOrbState(activeListenState());
            }
            continueAfterTurn(SILENCE_RESTART_MS);
        } else {
            untuckOrb(true);
        }
    }

    private static boolean looksLikeQuestionOrMultiStep(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String[] hints = {
                "ye kya hai", "yeh kya hai", "ye kya h", "kya hai", "kya h ",
                "batao", "bata do", "explain", "samjhao", "samjha do",
                "search karo", "search kar", "khol kar", "khol ke", "kholo",
                "khol do", " aur ", " then ", "uske baad", "play ", "chalao",
                "dhoondo", "dhundo", "find ", "what is", "what's", "whats this",
                "why ", "how ", "kaise ", "kaun ", "kitna ", "kab ", "kahan ", "?"
        };
        for (String hint : hints) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private void startAgent(final String goal) {
        if (!GeminiClient.hasAnyKey(this)) {
            // No saved vault key: keep the existing Termux bridge queue path.
            sendVoice(goal);
            return;
        }
        abortActiveAgent();
        cancelIdleTuck();
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = false;
        speaking = false;
        actionRunning = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        setOrbState(JellyOrbView.State.THINKING);
        AgentRunner runner = new AgentRunner(this, goal, new AgentRunner.Listener() {
            @Override
            public void onThinking(int step, int maxSteps) {
                if (isPinnedOrSessionActive() && activeAgentRunner != null) {
                    setOrbState(JellyOrbView.State.THINKING);
                }
            }

            @Override
            public void onNeedsConfirmation(final String action, final String text,
                                            final String reason, final int x, final int y,
                                            final AgentRunner.ConfirmationCallback callback) {
                if (!isPinnedOrSessionActive()) {
                    callback.onResult(false);
                    return;
                }
                setOrbState(JellyOrbView.State.SAFETY_ALERT);
                showConfirm(action, text, reason, x, y,
                        () -> {
                            setOrbState(JellyOrbView.State.THINKING);
                            callback.onResult(true);
                        },
                        () -> callback.onResult(false));
            }

            @Override
            public void onFinished(String reply) {
                if (!isPinnedOrSessionActive()) {
                    return;
                }
                activeAgentRunner = null;
                actionRunning = false;
                setOrbState(JellyOrbView.State.DONE);
                speakReplyAndContinue(reply);
            }

            @Override
            public void onError(String error) {
                if (!isPinnedOrSessionActive()) {
                    return;
                }
                activeAgentRunner = null;
                actionRunning = false;
                setOrbState(JellyOrbView.State.ERROR);
                toast("SkyPilot: " + error);
                continueAfterTurn(RESTART_BACKOFF_MS);
            }

            @Override
            public void onAborted() {
                // stopListeningSession already reset the orb and confirm UI.
            }
        });
        activeAgentRunner = runner;
        runner.start();
        // Keep the mic available during the run so the user can interrupt
        // mid-task with "wo nahi" / "not that" corrections.
        if (isPinnedOrSessionActive()) {
            mainHandler.postDelayed(() -> {
                if (activeAgentRunner != null && isPinnedOrSessionActive()) {
                    startListening(false);
                }
            }, 180L);
        }
    }

    // ------------------------------------------------------ Gemini Live mode

    private void startLiveMode(int resultCode, Intent consentData) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Prefs.setLiveVideoMode(this, false);
            toast("Microphone permission needed for Live Video Mode - opening SkyPilot");
            openMainActivity();
            return;
        }
        if (consentData == null) {
            Prefs.setLiveVideoMode(this, false);
            toast("Screen capture consent missing - using normal mode");
            return;
        }
        stopLiveModeInternal(false);
        abortActiveAgent();
        cancelIdleTuck();
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = false;
        speaking = false;
        actionRunning = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        if (voiceSpeaker != null) {
            voiceSpeaker.stop();
        }
        micPinnedOn = true;
        sessionActive = true;
        continuousListening = true;
        liveModeActive = true;
        ChatStore.startSession(this);
        refreshBeepSilence();
        updateForegroundTypes(true);

        ScreenStreamCapturer capturer = new ScreenStreamCapturer(this, resultCode, consentData);
        if (!capturer.start()) {
            try {
                capturer.stop();
            } catch (Exception ignored) {
            }
            liveModeActive = false;
            micPinnedOn = false;
            sessionActive = false;
            continuousListening = false;
            updateForegroundTypes(false);
            Prefs.setLiveVideoMode(this, false);
            toast("Screen capture failed - live video unavailable");
            setOrbState(JellyOrbView.State.ERROR);
            return;
        }
        streamCapturer = capturer;
        setOrbState(JellyOrbView.State.THINKING);
        GeminiLiveEngine engine = new GeminiLiveEngine(this, capturer,
                new GeminiLiveEngine.Listener() {
                    @Override
                    public void onStateChanged(final String state) {
                        mainHandler.post(() -> handleLiveState(state));
                    }

                    @Override
                    public void onLiveReady() {
                        mainHandler.post(() -> {
                            if (!liveModeActive) {
                                return;
                            }
                            toast("Live video mode ready");
                            setOrbState(JellyOrbView.State.LISTENING);
                        });
                    }

                    @Override
                    public void onFallbackToNormal(final String reason) {
                        mainHandler.post(() -> handleLiveFallback(reason));
                    }
                });
        liveEngine = engine;
        engine.start();
    }

    private void handleLiveState(String state) {
        if (!liveModeActive || bubble == null) {
            return;
        }
        String s = state == null ? "" : state.toLowerCase(Locale.ROOT);
        switch (s) {
            case "listening":
            case "speaking":
                setOrbState(JellyOrbView.State.LISTENING);
                break;
            case "connecting":
            case "reconnecting":
            case "thinking":
                setOrbState(JellyOrbView.State.THINKING);
                break;
            case "error":
                setOrbState(JellyOrbView.State.ERROR);
                break;
            default:
                break;
        }
    }

    private void handleLiveFallback(String reason) {
        if (!liveModeActive) {
            return;
        }
        String detail = reason == null || reason.trim().isEmpty() ? "" : " (" + reason + ")";
        toast("Live video unavailable" + detail + " - switched to normal mode");
        Prefs.setLiveVideoMode(this, false);
        stopLiveModeInternal(true);
        requestTileRefresh();
    }

    /**
     * Stops the live WebSocket engine + screen capture. When resumeNormal is
     * true and the mic is still pinned ON, resumes the normal speech loop.
     */
    private void stopLiveModeInternal(boolean resumeNormal) {
        boolean wasLive = liveModeActive;
        liveModeActive = false;
        GeminiLiveEngine engine = liveEngine;
        liveEngine = null;
        if (engine != null) {
            try {
                engine.stop();
            } catch (Exception ignored) {
            }
        }
        ScreenStreamCapturer capturer = streamCapturer;
        streamCapturer = null;
        if (capturer != null) {
            try {
                capturer.stop();
            } catch (Exception ignored) {
            }
        }
        InkOverlay.clear();
        updateForegroundTypes(false);
        if (wasLive && resumeNormal && micPinnedOn) {
            if (speechRecognizer == null) {
                setupSpeech();
            }
            setOrbState(activeListenState());
            continueAfterTurn(150L);
        } else if (wasLive && !micPinnedOn) {
            setOrbState(JellyOrbView.State.IDLE);
        }
    }

    /** Called by the Gemini Live hide_orb tool. */
    public static void hideOrbFromLive() {
        final OverlayService svc = activeInstance;
        if (svc == null) {
            return;
        }
        svc.mainHandler.post(() -> {
            svc.toast("Orb hidden");
            svc.cancelIdleTuck();
            if (!svc.tucked) {
                svc.tuckOrb();
            } else if (svc.edgeTab == null) {
                svc.showEdgeTab(svc.tuckedOnLeft);
            }
        });
    }

    private void abortActiveAgent() {
        AgentRunner runner = activeAgentRunner;
        activeAgentRunner = null;
        if (runner != null) {
            runner.abort();
        }
    }

    private boolean handleLocalInstant(String action, JSONObject instant) {
        if (instant == null || action == null) {
            return false;
        }
        JSONObject params = instant.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }
        try {
            if ("define_macro".equals(action)) {
                JSONObject saved = VoiceMacros.save(this,
                        params.optString("name", ""), params.optString("goal", ""));
                if (saved == null) {
                    toast("Macro save failed");
                } else {
                    toast("Macro saved: " + saved.optString("name", ""));
                    setOrbState(JellyOrbView.State.DONE);
                }
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("delete_macro".equals(action)) {
                boolean deleted = VoiceMacros.delete(this, params.optString("name", ""));
                toast(deleted ? "Macro deleted" : "Macro not found");
                setOrbState(deleted ? JellyOrbView.State.DONE : JellyOrbView.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("run_macro".equals(action)) {
                String name = params.optString("name", "");
                JSONObject plan = VoiceMacros.planFor(this, name);
                if (plan == null) {
                    toast("Macro not found: " + name);
                    setOrbState(JellyOrbView.State.ERROR);
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return true;
                }
                String mode = plan.optString("mode", "");
                if ("replay".equals(mode) && !plan.optString("action", "").isEmpty()) {
                    JSONObject decision = new JSONObject();
                    decision.put("action", plan.optString("action", ""));
                    decision.put("params", plan.optJSONObject("params") == null
                            ? new JSONObject() : plan.optJSONObject("params"));
                    handleDirectDecision("macro " + name, decision);
                    return true;
                }
                String goal = plan.optString("goal", "");
                toast("Macro " + name + ": AI planning");
                startAgent(goal);
                return true;
            }
            if ("study_note".equals(action)) {
                StudyNotes.Result result = StudyNotes.appendNote(this,
                        params.optString("text", ""));
                toast(result.ok ? "Note saved: " + StudyNotes.DISPLAY_PATH
                        : "Note failed: " + result.error);
                setOrbState(result.ok ? JellyOrbView.State.DONE : JellyOrbView.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("study_mode_on".equals(action) || "study_mode_off".equals(action)) {
                boolean on = "study_mode_on".equals(action);
                Prefs.setStudyMode(this, on);
                toast(on ? "Study Mode ON - say \"note ...\"" : "Study Mode OFF");
                setOrbState(JellyOrbView.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
        } catch (Exception e) {
            toast("Action failed: " + e.getMessage());
            continueAfterTurn(RESTART_BACKOFF_MS);
            return true;
        }
        return false;
    }

    private static boolean isCorrectionPhrase(String text) {
        String n = normalizeVoicePhrase(text);
        if (n.isEmpty()) {
            return false;
        }
        return n.equals("wo nahi") || n.equals("woh nahi") || n.equals("wo nahi karo")
                || n.equals("woh nahi karo") || n.equals("ye nahi") || n.equals("yeh nahi")
                || n.equals("not that") || n.equals("not this") || n.contains("wo nahi")
                || n.contains("woh nahi") || n.contains("not that") || n.contains("galat")
                || n.contains("ye nahi") || n.contains("yeh nahi");
    }

    private static String correctionTargetFrom(String text) {
        String trimmed = text == null ? "" : text.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : new String[]{"wo nahi", "woh nahi", "ye nahi", "yeh nahi",
                "not that", "not this", "galat"}) {
            int idx = lower.indexOf(prefix);
            if (idx >= 0) {
                String rest = trimmed.substring(idx + prefix.length())
                        .replaceFirst("^[\\s,:-]+", "")
                        .replaceFirst("(?i)^(?:karo|kar do|tha|wala|target)\\s*", "")
                        .trim();
                if (!rest.isEmpty() && rest.length() <= 60) {
                    return rest;
                }
                break;
            }
        }
        return "";
    }

    private void maybeEarlyLaunchFromPartial(String partial) {
        if (partial == null || activeAgentRunner != null || confirmPending
                || speaking || dictationMode || !isPinnedOrSessionActive()) {
            return;
        }
        String raw = partial.trim();
        if (raw.isEmpty()) {
            return;
        }
        String lower = normalizeVoicePhrase(raw);
        String app = "";
        String[] words = lower.split(" ");
        if (words.length < 2) {
            return;
        }
        if (words[0].equals("open") || words[0].equals("launch")) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < words.length && i <= 4; i++) {
                String w = words[i];
                if (w.equals("and") || w.equals("then") || w.equals("search")
                        || w.equals("play") || w.equals("mein") || w.equals("par")
                        || w.equals("pe") || w.equals("kholo") || w.equals("khol")) {
                    break;
                }
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(w);
            }
            app = sb.toString().trim();
        } else if (words.length >= 2 && (words[words.length - 1].equals("kholo")
                || words[words.length - 1].equals("khol")
                || (words.length >= 3 && words[words.length - 2].equals("khol")
                && words[words.length - 1].equals("do")))) {
            int end = words.length - 1;
            if (words.length >= 3 && words[end - 1].equals("khol")
                    && words[end].equals("do")) {
                end--;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < end && i < 3; i++) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(words[i]);
            }
            app = sb.toString().trim();
        }
        if (app.isEmpty() || app.length() > 32) {
            return;
        }
        if (SafetyGate.riskReason("open_app", app) != null
                || SafetyGate.isSensitiveLabel(app)) {
            return;
        }
        if (app.equals(earlyLaunchPending)) {
            return;
        }
        earlyLaunchPending = app;
        earlyLaunchApp = app;
        final String launchApp = app;
        new Thread(() -> {
            try {
                JSONObject req = new JSONObject();
                req.put("action", "open_app");
                req.put("app", launchApp);
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                req.put("confirm", false);
                JSONObject resp = AgentClient.post(OverlayService.this, "/command", req);
                final boolean launched = resp != null && resp.optBoolean("ok", false);
                mainHandler.post(() -> {
                    if (OverlayService.this.earlyLaunchApp.equals(launchApp)
                            && isPinnedOrSessionActive()) {
                        if (launched) {
                            toast("Opening " + launchApp + "...");
                        } else {
                            earlyLaunchApp = "";
                        }
                    }
                });
            } catch (Exception ignored) {
            }
        }, "skypilot-early-launch").start();
    }

    private void sendVoice(final String text) {
        toast("Heard: " + text);
        setOrbState(JellyOrbView.State.THINKING);
        actionRunning = true;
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
                actionRunning = false;
                if (!isPinnedOrSessionActive()) {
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
        }, "skypilot-voice").start();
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
        String outgoing = text;
        if (Prefs.isProVoiceTyping(this)) {
            String polished = ProVoiceTyping.polish(outgoing);
            if (!polished.isEmpty()) {
                outgoing = polished;
            }
        }
        final String finalOutgoing = outgoing;
        toast("Typing: " + SafetyGate.shortText(finalOutgoing));
        setOrbState(JellyOrbView.State.THINKING);
        actionRunning = true;
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                req.put("action", "type_text");
                req.put("text", finalOutgoing);
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                req.put("confirm", false);
                resp = AgentClient.post(OverlayService.this, "/command", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> {
                actionRunning = false;
                if (!isPinnedOrSessionActive()) {
                    return;
                }
                if (finalResp == null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return;
                }
                handleVoiceResponse(finalOutgoing, finalResp);
            });
        }, "skypilot-dictation").start();
    }

    private void handleDirectDecision(String transcript, JSONObject decision) {
        String action = decision.optString("action", "").trim();
        String reply = decision.optString("reply", "").trim();
        if ("reply".equals(action)) {
            if (reply.isEmpty()) {
                reply = decision.optString("target", "").trim();
            }
            if (reply.isEmpty()) {
                reply = "Theek hai.";
            }
            setOrbState(JellyOrbView.State.DONE);
            speakReplyAndContinue(reply);
            return;
        }
        JSONObject params = decision.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
            try {
                String target = decision.optString("target", "").trim();
                if ("tap_text".equals(action) || "type_text".equals(action)) {
                    params.put("text", target.isEmpty()
                            ? decision.optString("text", "") : target);
                } else if ("open_app".equals(action)) {
                    params.put("app", target.isEmpty()
                            ? decision.optString("app", "") : target);
                } else if ("tap_xy".equals(action) || "long_press".equals(action)) {
                    params.put("x", decision.optInt("x", -1));
                    params.put("y", decision.optInt("y", -1));
                } else if ("tap_id".equals(action)) {
                    params.put("id", decision.optInt("id", decision.optInt("number", -1)));
                } else if ("zoom_region".equals(action)) {
                    params.put("x1", decision.optInt("x1", -1));
                    params.put("y1", decision.optInt("y1", -1));
                    params.put("x2", decision.optInt("x2", -1));
                    params.put("y2", decision.optInt("y2", -1));
                } else if ("open_deep_link".equals(action)) {
                    params.put("uri", decision.optString("uri",
                            decision.optString("url", target)));
                } else if ("hand_to_user".equals(action)) {
                    params.put("reason", decision.optString("reason", target));
                } else if ("update_plan".equals(action)) {
                    if (decision.has("steps")) {
                        params.put("steps", decision.optJSONArray("steps"));
                    } else if (decision.has("plan")) {
                        params.put("steps", decision.optJSONArray("plan"));
                    }
                    params.put("current_step", decision.optInt("current_step", 0));
                }
            } catch (Exception ignored) {
            }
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
        final String finalReply = reply;
        actionRunning = true;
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
                req.put("tainted", decision.optBoolean("tainted", false)
                        || SafetyGate.isSendPostDelete(finalAction, finalParams.optString("text", "")));
                resp = AgentClient.post(OverlayService.this, "/command", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> {
                actionRunning = false;
                if (!isPinnedOrSessionActive()) {
                    return;
                }
                if (finalResp == null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return;
                }
                handleVoiceResponse(transcript, finalResp, finalReply);
            });
        }, "skypilot-gemini-command").start();
    }

    private void handleVoiceResponse(String transcript, JSONObject resp) {
        handleVoiceResponse(transcript, resp, "");
    }

    private void handleVoiceResponse(String transcript, JSONObject resp, String spokenHint) {
        if (resp == null) {
            setOrbState(JellyOrbView.State.ERROR);
            toast("Screen Agent not reachable - enable SkyPilot Screen Agent in Accessibility");
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        if (resp.optBoolean("hand_to_user", false) || resp.optBoolean("paused", false)) {
            setOrbState(JellyOrbView.State.SAFETY_ALERT);
            String msg = resp.optString("message", "SkyPilot paused: please complete this sensitive step yourself.");
            toast("SkyPilot paused - aap is step ko khud complete karein");
            speakReplyAndContinue(msg);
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
        String hint = spokenHint == null ? "" : spokenHint.trim();
        if (hint.isEmpty()) {
            hint = resp.optString("reply", "").trim();
        }
        if (resp.optBoolean("ok", false)) {
            String action = resp.optString("action", "");
            logExecutedAction(resp);
            if ("screenshot".equals(action)) {
                if (resp.optBoolean("dry_run", false)) {
                    toast("Dry run: would " + resp.optString("would_run", "take a screenshot"));
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else {
                    setOrbState(JellyOrbView.State.DONE);
                    toast("Screenshot le liya");
                    if (Prefs.isVoiceRepliesEnabled(OverlayService.this)) {
                        speakReplyAndContinue("Screenshot le liya", false);
                    } else {
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    }
                }
                return;
            }
            if ("read_screen".equals(action)) {
                String summary = summarizeReadScreen(resp);
                setOrbState(JellyOrbView.State.READ_SCREEN);
                if (resp.optBoolean("dry_run", false)) {
                    toast("Dry run: would " + resp.optString("would_run", "read_screen"));
                } else {
                    toast("Done: read_screen");
                }
                speakReplyAndContinue(summary);
                return;
            }
            if ("reply".equals(action)) {
                String reply = !hint.isEmpty() ? hint : resp.optString("reply", "");
                if (reply.trim().isEmpty()) {
                    reply = "Theek hai.";
                }
                setOrbState(JellyOrbView.State.DONE);
                speakReplyAndContinue(reply);
                return;
            }
            setOrbState(JellyOrbView.State.DONE);
            if (resp.optBoolean("dry_run", false)) {
                toast("Dry run: would " + resp.optString("would_run", resp.optString("action", "act")));
            } else {
                toast("Done: " + resp.optString("action", "voice"));
            }
            if (!hint.isEmpty()) {
                speakReplyAndContinue(hint);
            } else {
                continueAfterTurn(RESTART_BACKOFF_MS);
            }
            return;
        }
        setOrbState(JellyOrbView.State.ERROR);
        String error = resp.optString("error", "command failed");
        toast("SkyPilot: " + error);
        continueAfterTurn(RESTART_BACKOFF_MS);
    }

    private void logExecutedAction(JSONObject resp) {
        if (resp == null || !resp.optBoolean("ok", false)
                || resp.optBoolean("dry_run", false)) {
            return;
        }
        String action = resp.optString("action", "").trim();
        if (action.isEmpty() || "reply".equals(action) || "done".equals(action)
                || "voice".equals(action)) {
            return;
        }
        StringBuilder line = new StringBuilder(action);
        String matched = resp.optString("matched", "").trim();
        if (!matched.isEmpty()) {
            line.append(": ").append(SafetyGate.shortText(matched));
        } else if (resp.has("x") && resp.has("y")) {
            line.append(" (").append(resp.optInt("x")).append(',')
                    .append(resp.optInt("y")).append(')');
        } else {
            String target = resp.optString("text", "").trim();
            if (!target.isEmpty()) {
                line.append(": ").append(SafetyGate.shortText(target));
            }
        }
        ChatStore.logAction(this, line.toString());
    }

    private static String summarizeReadScreen(JSONObject resp) {
        String reply = resp.optString("reply", "").trim();
        if (!reply.isEmpty()) {
            return reply;
        }
        JSONArray elements = resp.optJSONArray("elements");
        if (elements == null || elements.length() == 0) {
            return "Screen par koi readable text nahi mila.";
        }
        ArrayList<String> labels = new ArrayList<>();
        for (int i = 0; i < elements.length() && labels.size() < 5; i++) {
            JSONObject el = elements.optJSONObject(i);
            if (el == null) {
                continue;
            }
            String label = el.optString("text", "").trim();
            if (label.isEmpty()) {
                label = el.optString("desc", "").trim();
            }
            if (label.isEmpty()) {
                continue;
            }
            label = label.replaceAll("\\s+", " ").trim();
            if (label.length() > 40) {
                label = label.substring(0, 40);
            }
            if (!labels.contains(label)) {
                labels.add(label);
            }
        }
        if (labels.isEmpty()) {
            return "Screen par koi readable text nahi mila.";
        }
        StringBuilder sb = new StringBuilder("Screen par ye dikh raha hai: ");
        for (int i = 0; i < labels.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(labels.get(i));
        }
        sb.append('.');
        return sb.toString();
    }

    /**
     * Speaks the reply only (Gemini TTS Aoede with Android TTS fallback),
     * pauses the speech recognizer, and resumes listening once playback
     * finishes. No floating text bubble is shown over apps.
     */
    private void speakReplyAndContinue(final String text) {
        speakReplyAndContinue(text, true);
    }

    private void speakReplyAndContinue(final String text, final boolean ignoredShowBubble) {
        final String reply = text == null ? "" : text.trim();
        if (reply.isEmpty()) {
            refreshBeepSilence();
            continueAfterTurn(SILENCE_RESTART_MS);
            return;
        }
        ChatStore.logReply(this, reply);
        cancelIdleTuck();
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = false;
        speaking = true;
        final int sequence = ++speechSequence;
        if (speechSafetyRunnable != null) {
            mainHandler.removeCallbacks(speechSafetyRunnable);
            speechSafetyRunnable = null;
        }
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        // Restore STREAM_MUSIC and all other silenced streams immediately
        // BEFORE VoiceSpeaker speaks any reply.
        refreshBeepSilence();
        if (!Prefs.isVoiceRepliesEnabled(this) || voiceSpeaker == null) {
            speaking = false;
            refreshBeepSilence();
            if (isPinnedOrSessionActive()) {
                if (micPinnedOn) {
                    sessionActive = true;
                    continuousListening = true;
                }
                if (bubble != null) {
                    setOrbState(JellyOrbView.State.LISTENING);
                }
                continueAfterTurn(RESTART_BACKOFF_MS);
            } else {
                setOrbState(JellyOrbView.State.IDLE);
                continueAfterTurn(RESTART_BACKOFF_MS);
            }
            return;
        }
        final boolean[] finished = {false};
        final Runnable finishSpeaking = () -> {
            if (finished[0] || sequence != speechSequence) {
                return;
            }
            finished[0] = true;
            if (speechSafetyRunnable != null) {
                mainHandler.removeCallbacks(speechSafetyRunnable);
                speechSafetyRunnable = null;
            }
            speaking = false;
            // Re-apply silence right after VoiceSpeaker finishes and before
            // listening resumes so the recognizer's end/timeout beep is muted.
            refreshBeepSilence();
            if (isPinnedOrSessionActive()) {
                if (micPinnedOn) {
                    sessionActive = true;
                    continuousListening = true;
                }
                if (bubble != null) {
                    setOrbState(JellyOrbView.State.LISTENING);
                }
                continueAfterTurn(450L);
            } else {
                setOrbState(JellyOrbView.State.IDLE);
            }
        };
        speechSafetyRunnable = () -> {
            if (finished[0] || sequence != speechSequence) {
                return;
            }
            Log.w(TAG, "VoiceSpeaker safety timeout, resuming mic");
            if (voiceSpeaker != null) {
                voiceSpeaker.stop();
            }
            finishSpeaking.run();
        };
        mainHandler.postDelayed(speechSafetyRunnable, SPEECH_SAFETY_TIMEOUT_MS);
        voiceSpeaker.speak(reply, finishSpeaking);
    }

    // ------------------------------------------------ idle auto-hide edge peek

    private void scheduleIdleTuck() {
        mainHandler.removeCallbacks(idleTuckRunnable);
        if (tucked || bubble == null || speaking || listening) {
            return;
        }
        mainHandler.postDelayed(idleTuckRunnable, IDLE_TUCK_DELAY_MS);
    }

    private void cancelIdleTuck() {
        mainHandler.removeCallbacks(idleTuckRunnable);
    }

    private void maybeTuckOrb() {
        if (tucked || bubble == null || bubbleParams == null) {
            return;
        }
        if (listening || speaking || sessionActive || micPinnedOn || confirmPanel != null) {
            return;
        }
        if (bubble.getState() != JellyOrbView.State.IDLE) {
            return;
        }
        tuckOrb();
    }

    private void tuckOrb() {
        if (tucked || bubble == null || bubbleParams == null) {
            return;
        }
        cancelIdleTuck();
        tucked = true;
        final boolean dockLeft = (bubbleParams.x + bubbleSize / 2) < screenWidth / 2;
        tuckedOnLeft = dockLeft;
        final int offX = dockLeft ? -bubbleSize : screenWidth;
        animateBubble(offX, 0f, 200L, () -> {
            if (tucked) {
                showEdgeTab(dockLeft);
            }
        });
    }

    private void untuckOrb(boolean startListeningAfter) {
        cancelIdleTuck();
        boolean wasTucked = tucked;
        boolean dockLeft = wasTucked ? tuckedOnLeft
                : (bubbleParams != null && (bubbleParams.x + bubbleSize / 2) < screenWidth / 2);
        tucked = false;
        removeEdgeTab();
        if (bubble == null || bubbleParams == null) {
            if (startListeningAfter) {
                onBubbleTapped();
            }
            return;
        }
        if (wasTucked) {
            bubbleParams.x = dockLeft ? -bubbleSize : screenWidth;
            bubble.setAlpha(0f);
            updateBubbleLayout();
        }
        int dockedX = dockLeft ? edgeMargin
                : Math.max(edgeMargin, screenWidth - bubbleSize - edgeMargin);
        animateBubble(dockedX, 1f, 220L, null);
        if (startListeningAfter) {
            onBubbleTapped();
        }
    }

    private void showEdgeTab(boolean dockLeft) {
        removeEdgeTab();
        if (windowManager == null) {
            return;
        }
        int tabWidth = dp(PEEK_WIDTH_DP);
        int tabHeight = dp(PEEK_HEIGHT_DP);
        View tab = new View(this) {
            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float w = getWidth();
                float h = getHeight();
                float density = getResources().getDisplayMetrics().density;
                float r = dp(6);
                RectF rect = new RectF(0.8f * density, 0.8f * density,
                        w - 0.8f * density, h - 0.8f * density);
                Path path = new Path();
                path.addRoundRect(rect, r, r, Path.Direction.CW);

                Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
                fill.setStyle(Paint.Style.FILL);
                fill.setShader(new LinearGradient(0f, 0f, w, h,
                        new int[]{0xF00B1220, 0xE60D2438, 0xF0111827},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawPath(path, fill);

                Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
                sheen.setStyle(Paint.Style.FILL);
                sheen.setColor(0x33E0F2FE);
                RectF sheenRect = new RectF(1.6f * density, 4f * density,
                        4.2f * density, h - 4f * density);
                canvas.drawRoundRect(sheenRect, 2f * density, 2f * density, sheen);

                Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(1.1f * density);
                stroke.setShader(new LinearGradient(0f, 0f, w, h,
                        new int[]{0xFF38BDF8, 0xFF67E8F9, 0xFFFB923C,
                                0xFFD9F99D, 0xFF2563EB},
                        new float[]{0f, 0.25f, 0.5f, 0.76f, 1f},
                        Shader.TileMode.CLAMP));
                canvas.drawPath(path, stroke);

                Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
                dot.setStyle(Paint.Style.FILL);
                dot.setColor(0xFF67E8F9);
                canvas.drawCircle(w * 0.58f, h * 0.5f, 1.5f * density, dot);
            }
        };
        tab.setClickable(true);
        tab.setContentDescription("SkyPilot hidden orb. Tap to open and speak.");
        tab.setOnClickListener(v -> onEdgeTabTapped());

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                tabWidth, tabHeight, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        int tabY = bubbleParams != null
                ? bubbleParams.y + (bubbleSize - tabHeight) / 2 : screenHeight / 3;
        lp.y = clamp(tabY, dp(8), Math.max(dp(8), screenHeight - tabHeight - dp(8)));
        lp.x = dockLeft ? 0 : Math.max(0, screenWidth - tabWidth);
        try {
            windowManager.addView(tab, lp);
            edgeTab = tab;
            edgeTabParams = lp;
        } catch (Exception e) {
            Log.w(TAG, "cannot show edge tab", e);
        }
    }

    private void removeEdgeTab() {
        if (edgeTab != null) {
            try {
                windowManager.removeView(edgeTab);
            } catch (Exception ignored) {
            }
            edgeTab = null;
            edgeTabParams = null;
        }
    }

    private void animateBubble(final int toX, final float toAlpha, long duration,
                               final Runnable end) {
        cancelSlideAnimation();
        if (bubble == null || bubbleParams == null) {
            if (end != null) {
                end.run();
            }
            return;
        }
        final int fromX = bubbleParams.x;
        final float fromAlpha = bubble.getAlpha();
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(Math.max(1L, duration));
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(animation -> {
            if (bubble == null || bubbleParams == null) {
                return;
            }
            float t = (Float) animation.getAnimatedValue();
            bubbleParams.x = Math.round(fromX + (toX - fromX) * t);
            bubble.setAlpha(fromAlpha + (toAlpha - fromAlpha) * t);
            updateBubbleLayout();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (slideAnimator != animation) {
                    return;
                }
                slideAnimator = null;
                if (bubble != null && bubbleParams != null) {
                    bubbleParams.x = toX;
                    bubble.setAlpha(toAlpha);
                    updateBubbleLayout();
                }
                if (end != null) {
                    end.run();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (slideAnimator == animation) {
                    slideAnimator = null;
                }
            }
        });
        slideAnimator = anim;
        anim.start();
    }

    private void cancelSlideAnimation() {
        if (slideAnimator != null) {
            ValueAnimator old = slideAnimator;
            slideAnimator = null;
            old.cancel();
        }
    }

    private void updateBubbleLayout() {
        if (bubble == null || bubbleParams == null) {
            return;
        }
        try {
            windowManager.updateViewLayout(bubble, bubbleParams);
        } catch (Exception ignored) {
        }
    }

    private void showConfirm(final String action, final String text, String reason,
                             final int x, final int y) {
        showConfirm(action, text, reason, x, y,
                () -> executeConfirmed(action, text, x, y),
                () -> {
                    setOrbState(JellyOrbView.State.IDLE);
                    toast("Cancelled");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                });
    }

    private void showConfirm(final String action, final String text, final String reason,
                             final int x, final int y, final Runnable onConfirm,
                             final Runnable onCancel) {
        mainHandler.post(() -> {
            if (!isPinnedOrSessionActive()) {
                if (onCancel != null) {
                    onCancel.run();
                }
                return;
            }
            removeConfirmView();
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

            boolean bankingBlocked = ScreenAgentService.isProtectedScreenActive()
                    || SafetyGate.isSensitiveLabel(text)
                    || (reason != null && SafetyGate.isSensitiveLabel(reason));
            boolean autoCountdown = !bankingBlocked
                    && SafetyGate.isSendPostDelete(action, text);
            TextView title = new TextView(this);
            title.setText(autoCountdown ? "SkyPilot will run this in 3s" : "Confirm this action?");
            title.setTextColor(0xFF111827);
            title.setTextSize(18);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            box.addView(title);

            TextView msg = new TextView(this);
            String baseMsg = "SkyPilot wants to run a risky action:\n\n" + reason
                    + "\n\nAction: " + action + "\nTarget: " + SafetyGate.shortText(text);
            if (autoCountdown) {
                baseMsg += "\n\nSend/Post/Delete auto-countdown started. Tap Cancel or say \"nahi\" to stop.";
            } else if (bankingBlocked) {
                baseMsg += "\n\nBanking/UPI/password protection: auto-run is blocked. Confirm manually or Cancel.";
            } else {
                baseMsg += "\n\nSay \"haan\"/\"yes\" or tap Confirm. Say \"nahi\"/\"cancel\" to abort.";
            }
            msg.setText(baseMsg);
            msg.setTextColor(0xFF374151);
            msg.setTextSize(14);
            msg.setPadding(0, dp(8), 0, dp(12));
            box.addView(msg);
            final TextView titleView = title;
            final TextView msgView = msg;
            final String baseMsgFinal = baseMsg;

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

            cancel.setOnClickListener(v -> resolveConfirm(false));
            confirm.setOnClickListener(v -> resolveConfirm(true));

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
                pendingConfirmAction = onConfirm;
                pendingCancelAction = onCancel;
                confirmPending = true;
                cancelConfirmCountdown();
                if (autoCountdown) {
                    final long started = SystemClock.elapsedRealtime();
                    Runnable tick = new Runnable() {
                        @Override
                        public void run() {
                            if (!confirmPending) {
                                confirmCountdownRunnable = null;
                                return;
                            }
                            long elapsed = SystemClock.elapsedRealtime() - started;
                            long remaining = 3000L - elapsed;
                            if (remaining <= 0L) {
                                confirmCountdownRunnable = null;
                                resolveConfirm(true);
                                return;
                            }
                            int secs = (int) Math.ceil(remaining / 1000.0);
                            titleView.setText("SkyPilot will run this in " + secs + "s");
                            msgView.setText(baseMsgFinal
                                    + "\n\nAuto-running in " + secs + "s...");
                            confirmCountdownRunnable = this;
                            mainHandler.postDelayed(this, 120L);
                        }
                    };
                    confirmCountdownRunnable = tick;
                    mainHandler.postDelayed(tick, 120L);
                }
                // Hands-free SafetyGate: keep listening while the panel is up
                // so the user can also say "haan"/"yes"/"ok" or "nahi"/"no".
                if (isPinnedOrSessionActive() && !listening && !speaking) {
                    startListening(false);
                }
            } catch (Exception e) {
                Log.e(TAG, "cannot show confirm panel", e);
                confirmPending = false;
                pendingConfirmAction = null;
                pendingCancelAction = null;
                toast("Could not show confirmation; action cancelled");
                if (onCancel != null) {
                    onCancel.run();
                }
            }
        });
    }

    private void cancelConfirmCountdown() {
        if (confirmCountdownRunnable != null) {
            mainHandler.removeCallbacks(confirmCountdownRunnable);
            confirmCountdownRunnable = null;
        }
    }

    private void resolveConfirm(boolean confirmed) {
        if (!confirmPending) {
            return;
        }
        cancelConfirmCountdown();
        confirmPending = false;
        Runnable cb = confirmed ? pendingConfirmAction : pendingCancelAction;
        pendingConfirmAction = null;
        pendingCancelAction = null;
        removeConfirmView();
        if (cb != null) {
            cb.run();
        }
    }

    private void removeConfirmView() {
        if (confirmPanel != null) {
            try {
                windowManager.removeView(confirmPanel);
            } catch (Exception ignored) {
            }
            confirmPanel = null;
        }
    }

    private void removeConfirm() {
        cancelConfirmCountdown();
        removeConfirmView();
        confirmPending = false;
        pendingConfirmAction = null;
        pendingCancelAction = null;
    }

    private void executeConfirmed(final String action, final String text, final int x, final int y) {
        setOrbState(JellyOrbView.State.THINKING);
        actionRunning = true;
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                String requestAction = action;
                if (("tap_number".equals(action) || "tap_id".equals(action))
                        && x >= 0 && y >= 0) {
                    // Numbered / Set-of-Mark badges are already resolved to exact
                    // coordinates; replay the confirmed click as a coordinate tap.
                    requestAction = "tap_xy";
                }
                req.put("action", requestAction);
                req.put("text", text);
                if (("tap_xy".equals(requestAction) || "tap_number".equals(action)
                        || "tap_id".equals(action)) && x >= 0 && y >= 0) {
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
                actionRunning = false;
                if (!isPinnedOrSessionActive()) {
                    return;
                }
                if (finalResp == null) {
                    setOrbState(JellyOrbView.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else if (finalResp.optBoolean("ok", false)) {
                    logExecutedAction(finalResp);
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
        }, "skypilot-confirm").start();
    }

    /**
     * Silences the Google SpeechRecognizer start chime and the low-pitched
     * end/timeout "BNUUUU" tone by muting STREAM_NOTIFICATION, STREAM_SYSTEM
     * and (when no other media is playing) STREAM_MUSIC while the mic is pinned
     * on. Originally muted streams are always preserved; STREAM_MUSIC is
     * restored before voice replies and when the user starts media playback.
     */
    private final class RecognizerBeepSilencer {
        private final AudioManager audioManager;
        private final StreamState musicState = new StreamState();
        private final StreamState notificationState = new StreamState();
        private final StreamState systemState = new StreamState();
        private boolean callbackRegistered = false;

        private final AudioManager.AudioPlaybackCallback playbackCallback =
                new AudioManager.AudioPlaybackCallback() {
                    @Override
                    public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                        mainHandler.post(() -> {
                            if (micPinnedOn && !isVoiceSpeaking()) {
                                applySilence();
                            }
                        });
                    }
                };

        RecognizerBeepSilencer() {
            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        }

        void applySilence() {
            if (audioManager == null) {
                return;
            }
            notificationState.mute(audioManager, AudioManager.STREAM_NOTIFICATION);
            systemState.mute(audioManager, AudioManager.STREAM_SYSTEM);
            try {
                if (!audioManager.isMusicActive()) {
                    musicState.mute(audioManager, AudioManager.STREAM_MUSIC);
                } else {
                    // The user started YouTube/music while mic is pinned on:
                    // immediately restore STREAM_MUSIC for their media unless
                    // they had muted it themselves.
                    musicState.restore(audioManager, AudioManager.STREAM_MUSIC);
                }
            } catch (Exception e) {
                Log.w(TAG, "could not check music playback state", e);
            }
            registerPlaybackCallback();
        }

        void restoreAllStreams() {
            musicState.restore(audioManager, AudioManager.STREAM_MUSIC);
            notificationState.restore(audioManager, AudioManager.STREAM_NOTIFICATION);
            systemState.restore(audioManager, AudioManager.STREAM_SYSTEM);
            unregisterPlaybackCallback();
        }

        void release() {
            restoreAllStreams();
            musicState.clear();
            notificationState.clear();
            systemState.clear();
        }

        private void registerPlaybackCallback() {
            if (callbackRegistered || audioManager == null
                    || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                return;
            }
            try {
                audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler);
                callbackRegistered = true;
            } catch (Exception e) {
                Log.w(TAG, "could not register audio playback callback", e);
            }
        }

        private void unregisterPlaybackCallback() {
            if (!callbackRegistered || audioManager == null) {
                callbackRegistered = false;
                return;
            }
            try {
                audioManager.unregisterAudioPlaybackCallback(playbackCallback);
            } catch (Exception ignored) {
            }
            callbackRegistered = false;
        }
    }

    private static final class StreamState {
        private int savedVolume = -1;
        private boolean originallyMuted = false;
        private boolean modified = false;

        void mute(AudioManager am, int stream) {
            if (am == null) {
                return;
            }
            try {
                if (savedVolume < 0) {
                    int volume = am.getStreamVolume(stream);
                    boolean muted = volume <= 0;
                    try {
                        muted = muted || am.isStreamMute(stream);
                    } catch (Exception ignored) {
                    }
                    savedVolume = Math.max(0, volume);
                    originallyMuted = muted;
                }
                if (!originallyMuted) {
                    int current = am.getStreamVolume(stream);
                    if (current != 0) {
                        am.setStreamVolume(stream, 0, 0);
                    }
                    modified = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "could not mute audio stream " + stream, e);
            }
        }

        void restore(AudioManager am, int stream) {
            try {
                if (am != null && modified && !originallyMuted && savedVolume > 0) {
                    am.setStreamVolume(stream, savedVolume, 0);
                }
            } catch (Exception e) {
                Log.w(TAG, "could not restore audio stream " + stream, e);
            }
            clear();
        }

        void clear() {
            savedVolume = -1;
            originallyMuted = false;
            modified = false;
        }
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
