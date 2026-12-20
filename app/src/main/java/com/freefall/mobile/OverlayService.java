package com.freefall.mobile;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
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
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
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
 * Stardive floating status-bar pill + always-on voice mic.
 *
 * A compact 132dp x 32dp status-bar pill pinned at the top center of the
 * screen. Tapping it starts on-device speech recognition; the transcript is
 * sent to the local agent endpoint (POST /voice) which runs instant commands
 * directly and queues everything else for the Termux brain bridge. When the
 * bridge is not reachable, saved vault keys or BYOK provider settings enable
 * direct HTTPS failover. Risky actions pop a confirm/cancel overlay on the
 * phone, never silently acting. Tap the pill to expand the spring morph with
 * Mute and Stop controls; tap outside or Stop to collapse. The pill animates
 * through its 7 live states as commands move through the agent. SafetyGate
 * confirmation accepts tap or hands-free voice yes/no.
 */
public class OverlayService extends Service {
    private static final String TAG = "StardiveOverlay";
    public static final String ACTION_RUN_ROUTINE = "com.freefall.mobile.action.RUN_ROUTINE";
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
    private static final long DONE_AUTO_RETURN_MS = 1900L;
    public static final String ACTION_PREVIEW_STATE = "com.freefall.mobile.action.PREVIEW_STATE";
    public static final String ACTION_STOP_MIC = "com.freefall.mobile.action.STOP_MIC";
    public static final String ACTION_STOP_ALL_OVERLAYS = "com.freefall.mobile.action.STOP_ALL_OVERLAYS";
    public static final String ACTION_START_LISTENING = "com.freefall.mobile.action.START_LISTENING";
    public static final String ACTION_REPOSITION_PILL = "com.freefall.mobile.action.REPOSITION_PILL";
    public static final String ACTION_RUN_COMMAND = "com.freefall.mobile.RUN_COMMAND";
    public static final String EXTRA_COMMAND = "command";
    public static final String EXTRA_PILL_STATE = "pill_state";

    private static volatile OverlayService activeInstance;
    private static volatile boolean serviceRunning = false;

    private WindowManager windowManager;
    private StatusBarIslandOverlay pill;
    private WindowManager.LayoutParams pillParams;
    private LinearLayout confirmPanel;
    private boolean confirmPending = false;
    private Runnable pendingConfirmAction;
    private Runnable pendingCancelAction;
    private Runnable confirmCountdownRunnable;
    private String earlyLaunchApp = "";
    private String earlyLaunchPending = "";
    private SpeechRecognizer speechRecognizer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Hard user-intent lock: ONLY the pill Stop tap, notification STOP MIC,
    // STOP ALL OVERLAYS, the 3x Volume Down hardware kill switch, or
    // onDestroy() may clear this flag. No error, timeout, TTS finish, or agent
    // finish may ever turn the pinned microphone off.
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
    private boolean micMutedByPill = false;
    private VoiceSpeaker voiceSpeaker;
    private AgentRunner activeAgentRunner;
    private LiveAudioSocketClient liveAudioClient;
    private int screenWidth;
    private int screenHeight;

    public static boolean isRunning() {
        return serviceRunning;
    }

    private final Runnable restartListeningRunnable = () -> {
        if (!isPinnedOrSessionActive() || listening || speaking || actionRunning) {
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
            if (isLiveAudioActive()) {
                lastRecognizerEventMs = SystemClock.elapsedRealtime();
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
                if (pill != null) {
                    setPillState(StatusBarIslandOverlay.State.LISTENING);
                }
                startListening(false);
            }
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        serviceRunning = true;
        requestTileRefresh();
        SkyPilotWidgetProvider.updateAll(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        readScreenSize();
        createNotificationChannel();
        startAsForeground();
        addPill();
        beepSilencer = new RecognizerBeepSilencer();
        setupSpeech();
        voiceSpeaker = new VoiceSpeaker(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (pill == null) {
            addPill();
        }
        if (intent != null && ACTION_STOP_ALL_OVERLAYS.equals(intent.getAction())) {
            emergencyStopAllOverlays();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP_MIC.equals(intent.getAction())) {
            stopListeningSession();
            return START_STICKY;
        }
        if (intent != null && ACTION_START_LISTENING.equals(intent.getAction())) {
            mainHandler.post(() -> OverlayService.this.onPillTapped());
            return START_STICKY;
        }
        if (intent != null && ACTION_RUN_COMMAND.equals(intent.getAction())) {
            String cmd = intent.getStringExtra(EXTRA_COMMAND);
            if (cmd != null && !cmd.trim().isEmpty()) {
                final String trimmedCmd = cmd.trim();
                mainHandler.post(() -> startAgent(trimmedCmd));
            }
            return START_STICKY;
        }
        if (intent != null && ACTION_REPOSITION_PILL.equals(intent.getAction())) {
            if (pill != null && pillParams != null && windowManager != null) {
                pillParams.y = dp(4);
        if (Prefs.isPillBelowStatusBar(this)) {
            pillParams.y = dp(38);
        }
                try {
                    windowManager.updateViewLayout(pill, pillParams);
                } catch (Exception ignored) {
                }
            }
            return START_STICKY;
        }
        if (intent != null && ACTION_RUN_ROUTINE.equals(intent.getAction())) {
            String task = intent.getStringExtra(RoutineScheduler.EXTRA_ROUTINE_TASK);
            if (task != null && !task.trim().isEmpty()) {
                String lowerTask = task.toLowerCase(Locale.ROOT);
                String spoken = lowerTask.contains("notification")
                        ? "Routine: " + StardiveNotificationService.summarizeRecent(5)
                        : "Routine reminder: " + task.trim();
                toast(spoken);
                if (voiceSpeaker != null && Prefs.isVoiceRepliesEnabled(this)) {
                    voiceSpeaker.speak(spoken, null);
                }
            }
            return START_STICKY;
        }
        if (intent != null && ACTION_PREVIEW_STATE.equals(intent.getAction())) {
            String stateName = intent.getStringExtra(EXTRA_PILL_STATE);
            if (stateName != null) {
                try {
                    StatusBarIslandOverlay.State preview =
                            StatusBarIslandOverlay.State.valueOf(stateName);
                    setPillState(preview);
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
        if (pill != null && pillParams != null) {
            updatePillLayout();
        }
        PointerOverlay.onDisplayChanged();
    }

    @Override
    public void onDestroy() {
        abortActiveAgent();
        stopLiveAudioMode();
        try {
            CoachModeController.getInstance(this).stop();
        } catch (Throwable ignored) {
        }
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
        destroySpeechRecognizer();
        if (pill != null) {
            pill.setWaveActive(false);
            pill.releaseAnimations();
            try {
                windowManager.removeView(pill);
            } catch (Exception ignored) {
            }
            pill = null;
            pillParams = null;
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
                    CHANNEL_ID, "Stardive floating mic", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Keeps the Stardive status-bar pill ready for voice commands.");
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
        Intent stopAll = new Intent(this, OverlayService.class);
        stopAll.setAction(ACTION_STOP_ALL_OVERLAYS);
        PendingIntent stopAllPi = PendingIntent.getService(this, 2, stopAll, piFlags);
        Notification.Action stopAllAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stat), "STOP ALL OVERLAYS", stopAllPi).build();
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Stardive")
                .setContentText("Tap the Stardive status pill to talk")
                .setContentIntent(pi)
                .addAction(stopAction)
                .addAction(stopAllAction)
                .setOngoing(true)
                .build();
    }

    private int foregroundTypes() {
        boolean hasMic = Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (hasMic) {
            return ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        if (Build.VERSION.SDK_INT >= 34) {
            return ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        }
        return 0;
    }

    private void startAsForeground() {
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            int primaryType = foregroundTypes();
            if (primaryType != 0) {
                try {
                    startForeground(NOTIFICATION_ID, notification, primaryType);
                    return;
                } catch (Exception e) {
                    Log.w(TAG, "primary typed startForeground failed, retrying with specialUse", e);
                }
            }
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    startForeground(NOTIFICATION_ID, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                    return;
                } catch (Exception e) {
                    Log.e(TAG, "specialUse startForeground failed", e);
                }
            }
        }
        try {
            startForeground(NOTIFICATION_ID, notification);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    private void requestTileRefresh() {
        try {
            TileService.requestListeningState(this,
                    new ComponentName(this, StardiveTileService.class));
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------- status-bar pill

    private void readScreenSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenWidth = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        screenHeight = dm.heightPixels > 0 ? dm.heightPixels : 1920;
    }

    private void addPill() {
        if (pill != null) {
            return;
        }
        pill = new StatusBarIslandOverlay(this);
        pill.setListener(new StatusBarIslandOverlay.Listener() {
            @Override
            public void onPillTapped() {
                OverlayService.this.onPillTapped();
            }

            @Override
            public void onOutsideTapped() {
                if (pill != null) {
                    pill.setExpanded(false, true);
                }
            }

            @Override
            public void onMicMuteTapped() {
                toggleMicMuteFromPill();
            }

            @Override
            public void onStopTapped() {
                if (pill != null) {
                    pill.setExpanded(false, true);
                }
                stopListeningSession();
            }
        });

        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        pillParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type, flags, PixelFormat.TRANSLUCENT);
        pillParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        pillParams.x = 0;
        pillParams.y = Prefs.isPillBelowStatusBar(this) ? dp(38) : dp(4);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pillParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }

        try {
            windowManager.addView(pill, pillParams);
        } catch (Exception e) {
            Log.e(TAG, "cannot add status pill (overlay permission?)", e);
            pill = null;
            toast("Overlay permission missing - open Stardive");
            return;
        }
    }

    private void setPillState(StatusBarIslandOverlay.State state) {
        if (pill != null) {
            pill.setState(state);
        }
    }

    /**
     * v1.3.0 Quick Write: show a brief "Listening..." / "Writing..." status on
     * the collapsed 132dp x 32dp Stardive status-bar pill. Pass empty to restore.
     */
    public static void setQuickWritePillStatus(final String status) {
        final OverlayService svc = activeInstance;
        if (svc == null || svc.mainHandler == null) {
            return;
        }
        svc.mainHandler.post(() -> {
            if (svc.pill != null) {
                svc.pill.setDraftStatus(status);
            }
        });
    }

    private void toggleMicMuteFromPill() {
        micMutedByPill = !micMutedByPill;
        if (pill != null) {
            pill.setMuted(micMutedByPill);
        }
        if (micMutedByPill) {
            listening = false;
            speaking = false;
            stopLiveAudioMode();
            if (pill != null) {
                pill.setWaveActive(false);
            }
            if (speechRecognizer != null) {
                try {
                    speechRecognizer.cancel();
                } catch (Exception ignored) {
                }
            }
            if (voiceSpeaker != null) {
                voiceSpeaker.stop();
            }
            speaking = false;
            toast("Microphone muted");
        } else {
            toast("Microphone unmuted");
            if (isPinnedOrSessionActive() && !speaking && !actionRunning) {
                if (Prefs.isLiveVoiceMode(this)) {
                    startLiveAudioMode();
                } else {
                    startListening(false);
                }
            }
        }
    }

    public static void emergencyStopAll() {
        final OverlayService svc = activeInstance;
        if (svc == null) {
            PointerOverlay.hideNow();
            NumberOverlay.hideNow();
            return;
        }
        svc.mainHandler.post(svc::emergencyStopAllOverlays);
    }

    private void emergencyStopAllOverlays() {
        abortActiveAgent();
        stopLiveAudioMode();
        Prefs.setCoachMode(this, false);
        try {
            CoachModeController.getInstance(this).stop();
        } catch (Throwable ignored) {
        }
        micPinnedOn = false;
        sessionActive = false;
        continuousListening = false;
        listening = false;
        speaking = false;
        actionRunning = false;
        dictationMode = false;
        if (pill != null) {
            pill.setWaveActive(false);
            pill.setDraftStatus("");
        }
        speechSequence++;
        if (voiceSpeaker != null) {
            voiceSpeaker.stop();
        }
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        removeConfirm();
        PointerOverlay.hideNow();
        NumberOverlay.hideNow();
        if (pill != null) {
            pill.releaseAnimations();
            try {
                windowManager.removeView(pill);
            } catch (Exception ignored) {
            }
            pill = null;
            pillParams = null;
        }
        toast("All overlays stopped");
        stopSelf();
    }

    private void onPillTapped() {
        if (pill != null) {
            pill.setExpanded(true, true);
        }
        if (micPinnedOn || sessionActive) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening Stardive");
            openMainActivity();
            return;
        }
        onDeviceFailedForSession = false;
        hardErrorBackoffIndex = 0;
        micPinnedOn = true;
        sessionActive = true;
        continuousListening = true;
        micMutedByPill = false;
        if (pill != null) {
            pill.setMuted(false);
        }
        ChatStore.startSession(this);
        listening = false;
        speaking = false;
        actionRunning = false;
        lastRecognizerEventMs = SystemClock.elapsedRealtime();
        refreshBeepSilence();
        startWatchdog();
        if (Prefs.isLiveVoiceMode(this)) {
            startLiveAudioMode();
            return;
        }
        if (speechRecognizer != null) {
            destroySpeechRecognizer();
        }
        setupSpeech();
        if (speechRecognizer == null) {
            toast("No on-device speech recognizer is available on this device");
            micPinnedOn = false;
            sessionActive = false;
            continuousListening = false;
            return;
        }
        startListening(true);
    }

    /**
     * Explicit user stop only: called from the pill Stop button and the
     * notification STOP MIC action. This is one of the only places that clears
     * micPinnedOn.
     */
    private void stopListeningSession() {
        abortActiveAgent();
        stopLiveAudioMode();
        boolean wasContinuous = continuousListening;
        boolean wasDictation = dictationMode;
        micPinnedOn = false;
        sessionActive = false;
        continuousListening = false;
        listening = false;
        speaking = false;
        actionRunning = false;
        dictationMode = false;
        micMutedByPill = false;
        if (pill != null) {
            pill.setMuted(false);
            pill.setWaveActive(false);
            pill.setExpanded(false, true);
        }
        speechSequence++;
        ChatStore.endSession();
        if (voiceSpeaker != null) {
            voiceSpeaker.stop();
        }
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
        setPillState(StatusBarIslandOverlay.State.IDLE);
        toast(wasDictation ? "Dictation and mic off" : (wasContinuous ? "Continuous mic off" : "Mic off"));
    }

    private void startWatchdog() {
        mainHandler.removeCallbacks(watchdogRunnable);
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS);
    }

    private void startListening(boolean announce) {
        if (!isPinnedOrSessionActive()) {
            return;
        }
        if (isLiveAudioActive()) {
            return;
        }
        if (listening || speaking || actionRunning) {
            return;
        }
        if (micPinnedOn) {
            sessionActive = true;
            continuousListening = true;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening Stardive");
            openMainActivity();
            listening = false;
            setPillState(StatusBarIslandOverlay.State.ERROR);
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
            setPillState(StatusBarIslandOverlay.State.ERROR);
            if (!micPinnedOn) {
                continuousListening = false;
                sessionActive = false;
            }
            return;
        }
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = true;
        lastRecognizerEventMs = SystemClock.elapsedRealtime();
        setPillState(activeListenState());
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
            long silenceMs = Prefs.isStreamingTtsEnabled(this)
                    ? FastVadStreamingVoice.VAD_SILENCE_MS : 8000L;
            long minSpeechMs = Prefs.isStreamingTtsEnabled(this)
                    ? FastVadStreamingVoice.VAD_MIN_SPEECH_MS : 1500L;
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, minSpeechMs);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            earlyLaunchPending = "";
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Log.e(TAG, "speech start failed", e);
            listening = false;
            setPillState(StatusBarIslandOverlay.State.ERROR);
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
        if (micMutedByPill) {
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
                    if (pill != null && generation == recognizerGeneration) {
                        pill.setInputLevel(level);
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
                    setPillState(StatusBarIslandOverlay.State.ERROR);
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
                        if (pill != null
                                && pill.getState() != activeListenState()) {
                            setPillState(activeListenState());
                        }
                        continueAfterTurn(SILENCE_RESTART_MS);
                        return;
                    }
                    long delay = nextHardErrorBackoff();
                    recreateSpeechRecognizer();
                    if (pill != null && pill.getState() != activeListenState()) {
                        setPillState(activeListenState());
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
                        if (pill != null
                                && pill.getState() != activeListenState()) {
                            setPillState(activeListenState());
                        }
                        continueAfterTurn(SILENCE_RESTART_MS);
                        return;
                    }
                    setPillState(StatusBarIslandOverlay.State.ERROR);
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
                    if (pill != null && pill.getState() != activeListenState()) {
                        setPillState(activeListenState());
                    }
                    continueAfterTurn(delay);
                    return;
                }
                setPillState(StatusBarIslandOverlay.State.ERROR);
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
                        if (pill != null
                                && pill.getState() != activeListenState()) {
                            setPillState(activeListenState());
                        }
                        continueAfterTurn(SILENCE_RESTART_MS);
                    } else {
                        setPillState(StatusBarIslandOverlay.State.ERROR);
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
        if (pill != null) {
            pill.setInputLevel(0f);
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
                setPillState(StatusBarIslandOverlay.State.THINKING);
                continueAfterTurn(SILENCE_RESTART_MS);
                return;
            }
            toast("Stardive kaam kar raha hai...");
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        ChatStore.logUser(this, trimmed);
        if (isVoiceHideAlias(trimmed)) {
            hidePillByVoice();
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
                    setPillState(StatusBarIslandOverlay.State.DONE);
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
                // pin is cleared solely by pill Stop tap, notification STOP MIC, or kill switch.
                toast("Dictation off");
                if (micPinnedOn) {
                    setPillState(StatusBarIslandOverlay.State.LISTENING);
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

    private void hidePillByVoice() {
        toast("Stardive stays pinned in the status bar");
        continueAfterTurn(SILENCE_RESTART_MS);
    }

    private StatusBarIslandOverlay.State activeListenState() {
        return confirmPending ? StatusBarIslandOverlay.State.SAFETY_ALERT
                : StatusBarIslandOverlay.State.LISTENING;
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
        if (!GeminiClient.hasAnyKey(this) && !ProviderEngine.isConfigured(this)) {
            // No saved vault/provider key: keep the existing Termux bridge queue path.
            sendVoice(goal);
            return;
        }
        if (startStreamingByokReply(goal)) {
            return;
        }
        startAgentRunner(goal);
    }

    private void startAgentRunner(final String goal) {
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
        setPillState(StatusBarIslandOverlay.State.THINKING);
        AgentRunner runner = new AgentRunner(this, goal, new AgentRunner.Listener() {
            @Override
            public void onThinking(int step, int maxSteps) {
                if (isPinnedOrSessionActive() && activeAgentRunner != null) {
                    setPillState(StatusBarIslandOverlay.State.THINKING);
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
                setPillState(StatusBarIslandOverlay.State.SAFETY_ALERT);
                showConfirm(action, text, reason, x, y,
                        () -> {
                            setPillState(StatusBarIslandOverlay.State.THINKING);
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
                setPillState(StatusBarIslandOverlay.State.DONE);
                speakReplyAndContinue(reply);
            }

            @Override
            public void onError(String error) {
                if (!isPinnedOrSessionActive()) {
                    return;
                }
                activeAgentRunner = null;
                actionRunning = false;
                setPillState(StatusBarIslandOverlay.State.ERROR);
                toast("Stardive: " + error);
                continueAfterTurn(RESTART_BACKOFF_MS);
            }

            @Override
            public void onAborted() {
                // stopListeningSession already reset the pill and confirm UI.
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
                    setPillState(StatusBarIslandOverlay.State.DONE);
                }
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("delete_macro".equals(action)) {
                boolean deleted = VoiceMacros.delete(this, params.optString("name", ""));
                toast(deleted ? "Macro deleted" : "Macro not found");
                setPillState(deleted ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("run_macro".equals(action)) {
                String name = params.optString("name", "");
                JSONObject plan = VoiceMacros.planFor(this, name);
                if (plan == null) {
                    toast("Macro not found: " + name);
                    setPillState(StatusBarIslandOverlay.State.ERROR);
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
                setPillState(result.ok ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("study_mode_on".equals(action) || "study_mode_off".equals(action)) {
                boolean on = "study_mode_on".equals(action);
                Prefs.setStudyMode(this, on);
                toast(on ? "Study Mode ON - say \"note ...\"" : "Study Mode OFF");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("set_gesture_mode".equals(action)) {
                String mode = HumanGestureEngine.normalizeMode(params.optString("mode", ""));
                Prefs.setGestureMode(this, mode);
                toast("Gesture mode: " + mode);
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("pin_visual_memory".equals(action)) {
                final String note = params.optString("note", "");
                setPillState(StatusBarIslandOverlay.State.THINKING);
                new Thread(() -> {
                    String img = ScreenAgentService.takeScreenshot();
                    if (img == null || img.isEmpty()) {
                        img = LiveScreenCache.getLatestFrameBase64();
                    }
                    String pkg = LiveScreenCache.getForegroundPackage();
                    final boolean ok = VisualMemoryStore.pin(OverlayService.this, img, note, pkg);
                    mainHandler.post(() -> {
                        if (ok) {
                            ChatStore.logAction(OverlayService.this, "Pinned UI visual memory");
                            toast("UI yaad rakh liya! Ab kisi bhi editor me boliye: uska code daal do");
                            setPillState(StatusBarIslandOverlay.State.DONE);
                        } else {
                            toast("UI capture fail hua — Accessibility check karein");
                            setPillState(StatusBarIslandOverlay.State.ERROR);
                        }
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    });
                }, "stardive-pin-ui").start();
                return true;
            }
            if ("clear_visual_memory".equals(action)) {
                VisualMemoryStore.clear(this);
                ChatStore.logAction(this, "Cleared UI visual memory");
                toast("Visual memory clear ho gaya");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("save_flow".equals(action)) {
                String name = params.optString("name", "");
                boolean saved = FlowRecorder.saveLastFlow(this, name);
                toast(saved ? "Flow saved (0-LLM replay ready): " + name
                        : "Save karne ke liye koi recent flow nahi hai");
                setPillState(saved ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("delete_flow".equals(action)) {
                String name = params.optString("name", "");
                boolean deleted = FlowRecorder.deleteFlow(this, name);
                toast(deleted ? "Flow deleted: " + name : "Flow nahi mila: " + name);
                setPillState(deleted ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("list_flows".equals(action)) {
                List<String> names = FlowRecorder.listFlowNames(this);
                toast(names.isEmpty() ? "Koi saved flow nahi hai" : "Flows: " + String.join(", ", names));
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("remember_rule".equals(action)) {
                String pkg = LiveScreenCache.getForegroundPackage();
                String rule = params.optString("rule", "");
                boolean ok = AppMemoryStore.addRule(this, pkg, rule);
                toast(ok ? "Rule saved for " + pkg : "Rule save nahi ho paya");
                setPillState(ok ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("list_rules".equals(action)) {
                String pkg = LiveScreenCache.getForegroundPackage();
                List<String> rules = AppMemoryStore.rulesForPackage(this, pkg);
                toast(rules.isEmpty() ? "Is app ke liye koi saved rule nahi hai"
                        : "Rules (" + rules.size() + "): " + String.join("; ", rules));
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("clear_rules".equals(action)) {
                String pkg = LiveScreenCache.getForegroundPackage();
                boolean cleared = AppMemoryStore.clearPackage(this, pkg);
                toast(cleared ? "App rules cleared" : "Is app me koi rule nahi tha");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("read_notifications".equals(action)) {
                if (!StardiveNotificationService.isListenerEnabled(this)) {
                    toast("Pehle MainActivity Section 5 me Notification Brain ON karein");
                    setPillState(StatusBarIslandOverlay.State.ERROR);
                    continueAfterTurn(RESTART_BACKOFF_MS);
                    return true;
                }
                String summary = StardiveNotificationService.summarizeRecent(5);
                ChatStore.logReply(this, summary);
                toast(summary);
                setPillState(StatusBarIslandOverlay.State.DONE);
                if (voiceSpeaker != null && Prefs.isVoiceRepliesEnabled(this)) {
                    voiceSpeaker.speak(summary, () -> continueAfterTurn(RESTART_BACKOFF_MS));
                } else {
                    continueAfterTurn(RESTART_BACKOFF_MS);
                }
                return true;
            }
            if ("clear_notifications_memory".equals(action)) {
                StardiveNotificationService.clear();
                toast("Notification memory cleared");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("schedule_routine".equals(action)) {
                int hour = params.optInt("hour", -1);
                int minute = params.optInt("minute", 0);
                String task = params.optString("task", "");
                boolean ok = RoutineScheduler.scheduleDaily(this, hour, minute, task);
                toast(ok ? String.format(Locale.ROOT, "Daily routine set: %02d:%02d - %s", hour, minute, task)
                        : "Routine set nahi ho paya");
                setPillState(ok ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("list_routines".equals(action)) {
                List<String> items = RoutineScheduler.listLabels(this);
                toast(items.isEmpty() ? "Koi scheduled routine nahi hai"
                        : "Routines: " + String.join(" | ", items));
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("clear_routines".equals(action)) {
                RoutineScheduler.clearAll(this);
                toast("Saare scheduled routines clear ho gaye");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("pin_visual_slot".equals(action)) {
                final String slot = params.optString("slot", VisualMemoryStore.DEFAULT_SLOT);
                setPillState(StatusBarIslandOverlay.State.THINKING);
                new Thread(() -> {
                    String img = ScreenAgentService.takeScreenshot();
                    if (img == null || img.isEmpty()) {
                        img = LiveScreenCache.getLatestFrameBase64();
                    }
                    final boolean ok = VisualMemoryStore.pinSlot(
                            OverlayService.this, slot, img, "", LiveScreenCache.getForegroundPackage());
                    mainHandler.post(() -> {
                        toast(ok ? "UI pinned in " + VisualMemoryStore.normalizeSlot(slot)
                                : "UI capture fail hua");
                        setPillState(ok ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    });
                }, "stardive-pin-slot").start();
                return true;
            }
            if ("list_visual_slots".equals(action)) {
                List<String> slots = VisualMemoryStore.listSlots(this);
                toast(slots.isEmpty() ? "Koi UI slot pinned nahi hai"
                        : "UI Slots: " + String.join(" | ", slots));
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("inject_slot_code".equals(action)) {
                final String slot = params.optString("slot", VisualMemoryStore.DEFAULT_SLOT);
                final String extraPrompt = params.optString("prompt", "");
                setPillState(StatusBarIslandOverlay.State.THINKING);
                toast("Generating code from " + slot + "...");
                new Thread(() -> {
                    final CodeInjector.Result res = CodeInjector.generateAndInjectFromSlot(
                            OverlayService.this, extraPrompt, slot);
                    mainHandler.post(() -> {
                        if (res.ok) {
                            ChatStore.logAction(OverlayService.this,
                                    "Injected code from " + slot + " (" + res.tier + ")");
                            toast(CodeInjector.TIER_CLIPBOARD.equals(res.tier)
                                    ? "Code Ready (Paste) from " + slot
                                    : res.statusLabel);
                            setPillState(StatusBarIslandOverlay.State.DONE);
                        } else {
                            toast(res.error.isEmpty() ? "Slot code inject fail hua" : res.error);
                            setPillState(StatusBarIslandOverlay.State.ERROR);
                        }
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    });
                }, "stardive-slot-code").start();
                return true;
            }
            if ("dev_command".equals(action)) {
                final String cmdKey = params.optString("command", "");
                setPillState(StatusBarIslandOverlay.State.THINKING);
                toast("Termux dev: " + cmdKey + "...");
                new Thread(() -> {
                    final TermuxDevRunner.DevResult res = TermuxDevRunner.runAllowlisted(cmdKey);
                    mainHandler.post(() -> {
                        String msg = res.ok
                                ? (res.output.isEmpty() ? (cmdKey + " OK") : res.output)
                                : res.error;
                        if (msg.length() > 160) {
                            msg = msg.substring(0, 160) + "...";
                        }
                        ChatStore.logAction(OverlayService.this, "Dev " + cmdKey + ": " + msg);
                        toast(msg);
                        setPillState(res.ok ? StatusBarIslandOverlay.State.DONE : StatusBarIslandOverlay.State.ERROR);
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    });
                }, "stardive-dev-cmd").start();
                return true;
            }
            if ("run_flow".equals(action)) {
                final String name = params.optString("name", "");
                setPillState(StatusBarIslandOverlay.State.THINKING);
                toast("0-LLM Replay: " + name);
                new Thread(() -> {
                    final FlowRecorder.ReplayResult res = FlowRecorder.replayFlow(
                            OverlayService.this, name);
                    mainHandler.post(() -> {
                        if (res.ok) {
                            ChatStore.logAction(OverlayService.this,
                                    "Replayed flow '" + res.flowName + "' (" + res.completedSteps + " steps, 0 LLM calls)");
                            toast("Flow done (" + res.completedSteps + " steps, 0 AI calls)");
                            setPillState(StatusBarIslandOverlay.State.DONE);
                            continueAfterTurn(RESTART_BACKOFF_MS);
                        } else if (res.diverged && !res.repairGoal.isEmpty()) {
                            ChatStore.logAction(OverlayService.this,
                                    "Flow '" + res.flowName + "' diverged at step "
                                            + (res.completedSteps + 1) + " -> AI Auto-Repair");
                            toast("UI badal gaya — AI auto-repair kar raha hai...");
                            startAgent(res.repairGoal);
                        } else {
                            toast(res.error.isEmpty() ? "Flow failed" : res.error);
                            setPillState(StatusBarIslandOverlay.State.ERROR);
                            continueAfterTurn(RESTART_BACKOFF_MS);
                        }
                    });
                }, "stardive-flow-replay").start();
                return true;
            }
            if ("inject_code".equals(action)) {
                final String codePrompt = params.optString("prompt", "");
                final boolean usePinned = params.optBoolean("use_pinned_ui", false);
                setPillState(StatusBarIslandOverlay.State.THINKING);
                toast(usePinned ? "Pinned UI se code bana raha hoon..." : "Code bana raha hoon...");
                new Thread(() -> {
                    final CodeInjector.Result res = CodeInjector.generateAndInject(
                            OverlayService.this, codePrompt, usePinned);
                    mainHandler.post(() -> {
                        if (res.ok) {
                            ChatStore.logAction(OverlayService.this,
                                    "Code injected (" + res.tier + "): " + res.statusLabel);
                            toast(CodeInjector.TIER_CLIPBOARD.equals(res.tier)
                                    ? "Code Ready (Paste) — clipboard me copy ho gaya"
                                    : res.statusLabel);
                            setPillState(StatusBarIslandOverlay.State.DONE);
                        } else {
                            toast(res.error.isEmpty() ? "Code inject nahi ho paya" : res.error);
                            setPillState(StatusBarIslandOverlay.State.ERROR);
                        }
                        continueAfterTurn(RESTART_BACKOFF_MS);
                    });
                }, "stardive-code-inject").start();
                return true;
            }
            if ("set_live_mode".equals(action)) {
                boolean on = params.optBoolean("enabled", true);
                Prefs.setLiveVoiceMode(this, on);
                if (on && isPinnedOrSessionActive() && !isLiveAudioActive()) {
                    if (speechRecognizer != null) {
                        try {
                            speechRecognizer.cancel();
                        } catch (Exception ignored) {
                        }
                    }
                    listening = false;
                    startLiveAudioMode();
                } else if (!on && isLiveAudioActive()) {
                    stopLiveAudioMode();
                    if (isPinnedOrSessionActive()) {
                        startListening(false);
                    }
                }
                toast(on ? "Live voice mode ON" : "Live voice mode OFF");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("set_quick_write".equals(action)) {
                boolean on = params.optBoolean("enabled", true);
                Prefs.setQuickWriteEnabled(this, on);
                toast(on ? "Quick Write ON - double Volume Up in a text field"
                        : "Quick Write OFF");
                setPillState(StatusBarIslandOverlay.State.DONE);
                continueAfterTurn(RESTART_BACKOFF_MS);
                return true;
            }
            if ("set_coach_mode".equals(action)) {
                boolean on = params.optBoolean("enabled", true);
                Prefs.setCoachMode(this, on);
                if (on) {
                    abortActiveAgent();
                    PointerOverlay.hideNow();
                    NumberOverlay.hideNow();
                    CoachModeController.getInstance(this).start();
                } else {
                    CoachModeController.getInstance(this).stop();
                }
                toast(on ? "Coach mode ON - watch-only, touch blocked"
                        : "Coach mode OFF");
                setPillState(StatusBarIslandOverlay.State.DONE);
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
        setPillState(StatusBarIslandOverlay.State.THINKING);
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
            if (bridgeUnavailable && (GeminiClient.hasAnyKey(OverlayService.this)
                    || ProviderEngine.isConfigured(OverlayService.this))) {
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
                    setPillState(StatusBarIslandOverlay.State.ERROR);
                    toast("Provider: " + finalDirectError);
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
            setPillState(StatusBarIslandOverlay.State.DONE);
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
                setPillState(StatusBarIslandOverlay.State.DONE);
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
        setPillState(StatusBarIslandOverlay.State.THINKING);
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
                    setPillState(StatusBarIslandOverlay.State.ERROR);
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
            setPillState(StatusBarIslandOverlay.State.DONE);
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
            setPillState(StatusBarIslandOverlay.State.SAFETY_ALERT);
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
                    setPillState(StatusBarIslandOverlay.State.ERROR);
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
            setPillState(StatusBarIslandOverlay.State.ERROR);
            toast("Screen Agent not reachable - enable Stardive Screen Agent in Accessibility");
            continueAfterTurn(RESTART_BACKOFF_MS);
            return;
        }
        if (resp.optBoolean("hand_to_user", false) || resp.optBoolean("paused", false)) {
            setPillState(StatusBarIslandOverlay.State.SAFETY_ALERT);
            String msg = resp.optString("message", "Stardive paused: please complete this sensitive step yourself.");
            toast("Stardive paused - aap is step ko khud complete karein");
            speakReplyAndContinue(msg);
            return;
        }
        if (resp.optBoolean("needs_confirmation", false)) {
            setPillState(StatusBarIslandOverlay.State.SAFETY_ALERT);
            String action = resp.optString("action", "");
            String target = resp.optString("text", transcript);
            String reason = resp.optString("reason", "risky action");
            int x = resp.optInt("x", -1);
            int y = resp.optInt("y", -1);
            showConfirm(action, target, reason, x, y);
            return;
        }
        if (resp.optBoolean("queued", false)) {
            setPillState(StatusBarIslandOverlay.State.THINKING);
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
                    setPillState(StatusBarIslandOverlay.State.DONE);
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
                setPillState(StatusBarIslandOverlay.State.READ_SCREEN);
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
                setPillState(StatusBarIslandOverlay.State.DONE);
                speakReplyAndContinue(reply);
                return;
            }
            setPillState(StatusBarIslandOverlay.State.DONE);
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
        setPillState(StatusBarIslandOverlay.State.ERROR);
        String error = resp.optString("error", "command failed");
        toast("Stardive: " + error);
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
     * finishes. No floating text pill is shown over apps.
     */
    private void speakReplyAndContinue(final String text) {
        speakReplyAndContinue(text, true);
    }

    private void speakReplyAndContinue(final String text, final boolean ignoredLegacyBubble) {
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
        if (pill != null) {
            pill.setWaveActive(true);
        }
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
            if (pill != null) {
                pill.setWaveActive(false);
            }
            refreshBeepSilence();
            if (isPinnedOrSessionActive()) {
                if (micPinnedOn) {
                    sessionActive = true;
                    continuousListening = true;
                }
                if (pill != null) {
                    setPillState(StatusBarIslandOverlay.State.LISTENING);
                }
                continueAfterTurn(RESTART_BACKOFF_MS);
            } else {
                setPillState(StatusBarIslandOverlay.State.IDLE);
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
            if (pill != null) {
                pill.setWaveActive(false);
            }
            // Re-apply silence right after VoiceSpeaker finishes and before
            // listening resumes so the recognizer's end/timeout beep is muted.
            refreshBeepSilence();
            if (isPinnedOrSessionActive()) {
                if (micPinnedOn) {
                    sessionActive = true;
                    continuousListening = true;
                }
                if (pill != null) {
                    setPillState(StatusBarIslandOverlay.State.LISTENING);
                }
                continueAfterTurn(450L);
            } else {
                setPillState(StatusBarIslandOverlay.State.IDLE);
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
        if (Prefs.isStreamingTtsEnabled(this)) {
            VoiceSpeaker.StreamingSession session = voiceSpeaker.startStreaming(finishSpeaking);
            if (session == null) {
                finishSpeaking.run();
                return;
            }
            java.util.List<String> clauses = FastVadStreamingVoice.splitClauses(reply);
            if (clauses.isEmpty()) {
                session.enqueueClause(reply);
            } else {
                for (String clause : clauses) {
                    session.enqueueClause(clause);
                }
            }
            session.finish();
        } else {
            voiceSpeaker.speak(reply, finishSpeaking);
        }
    }

    // ------------------------------------------------ v1.2.0 live audio (Mode A)

    private boolean isLiveAudioActive() {
        LiveAudioSocketClient client = liveAudioClient;
        return client != null && client.isRunning();
    }

    private void stopLiveAudioMode() {
        LiveAudioSocketClient old = liveAudioClient;
        liveAudioClient = null;
        if (old != null) {
            try {
                old.stop();
            } catch (Exception ignored) {
            }
        }
    }

    private void startLiveAudioMode() {
        if (isLiveAudioActive()) {
            return;
        }
        String key1 = SecureVault.getKey(this, SecureVault.KEY_1);
        String key2 = SecureVault.getKey(this, SecureVault.KEY_2);
        String key = key1 != null && !key1.isEmpty() ? key1
                : (key2 == null ? "" : key2);
        if (key.isEmpty()) {
            toast("Gemini key needed for Live voice - add in Section 5");
            micPinnedOn = false;
            sessionActive = false;
            continuousListening = false;
            setPillState(StatusBarIslandOverlay.State.ERROR);
            return;
        }
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        listening = false;
        setPillState(StatusBarIslandOverlay.State.LISTENING);
        if (pill != null) {
            pill.setWaveActive(true);
        }
        final LiveAudioSocketClient[] clientRef = new LiveAudioSocketClient[1];
        final LiveAudioSocketClient client = new LiveAudioSocketClient(this, key,
                new LiveAudioSocketClient.ToolHandler() {
                    @Override
                    public void onToolCall(final String name, final JSONObject args,
                                           final LiveAudioSocketClient.ToolResultCallback callback) {
                        executeLiveTool(name, args, callback);
                    }
                }, new LiveAudioSocketClient.StateListener() {
                    @Override
                    public void onState(final String state) {
                        mainHandler.post(() -> {
                            if (liveAudioClient != clientRef[0] || !isPinnedOrSessionActive()) {
                                return;
                            }
                            if ("speaking".equals(state)) {
                                setPillState(StatusBarIslandOverlay.State.DONE);
                                if (pill != null) {
                                    pill.setWaveActive(true);
                                }
                            } else if ("listening".equals(state) || "connecting".equals(state)) {
                                setPillState(StatusBarIslandOverlay.State.LISTENING);
                                if (pill != null) {
                                    pill.setWaveActive(true);
                                }
                            } else if ("closed".equals(state) && pill != null) {
                                pill.setWaveActive(false);
                            }
                        });
                    }

                    @Override
                    public void onTranscript(final String role, final String text) {
                        if (text == null || text.trim().isEmpty()) {
                            return;
                        }
                        if ("user".equals(role)) {
                            ChatStore.logUser(OverlayService.this, text.trim());
                        } else {
                            ChatStore.logReply(OverlayService.this, text.trim());
                        }
                    }

                    @Override
                    public void onError(final String error) {
                        mainHandler.post(() -> {
                            if (liveAudioClient != clientRef[0]) {
                                return;
                            }
                            toast("Live voice: " + error);
                            stopLiveAudioMode();
                            if (isPinnedOrSessionActive()) {
                                setPillState(StatusBarIslandOverlay.State.LISTENING);
                                if (pill != null) {
                                    pill.setWaveActive(false);
                                }
                                mainHandler.postDelayed(() -> {
                                    if (isPinnedOrSessionActive() && !isLiveAudioActive()) {
                                        startListening(false);
                                    }
                                }, 300L);
                            }
                        });
                    }
                });
        clientRef[0] = client;
        liveAudioClient = client;
        client.start();
    }

    private void executeLiveTool(final String name, final JSONObject args,
                                 final LiveAudioSocketClient.ToolResultCallback callback) {
        new Thread(() -> {
            JSONObject result = new JSONObject();
            JSONObject resp = null;
            try {
                JSONObject req = new JSONObject();
                if ("scroll".equals(name)) {
                    req.put("action", "scroll");
                    req.put("direction", args.optString("direction", "down"));
                } else if ("tap_id".equals(name)) {
                    req.put("action", "tap_id");
                    req.put("id", args.optInt("id", -1));
                } else if ("open_app".equals(name)) {
                    req.put("action", "open_app");
                    req.put("app", args.optString("app", ""));
                } else if ("open_deep_link".equals(name)) {
                    req.put("action", "open_deep_link");
                    req.put("url", args.optString("url", ""));
                } else if ("tap_text".equals(name)) {
                    req.put("action", "tap_text");
                    req.put("text", args.optString("text", ""));
                } else if ("press_enter".equals(name)) {
                    req.put("action", "press_enter");
                } else if ("back".equals(name)) {
                    req.put("action", "back");
                } else if ("home".equals(name)) {
                    req.put("action", "home");
                } else if ("read_screen".equals(name)) {
                    result.put("ok", true);
                    result.put("action", "read_screen");
                    result.put("foreground_app", LiveScreenCache.getForegroundPackage());
                    result.put("screen_elements", LiveScreenCache.getElementsLine());
                    callback.onResult(result);
                    return;
                } else if ("run_actions".equals(name)) {
                    String rawSteps = args.optString("steps_json", "[]").trim();
                    org.json.JSONArray steps = new org.json.JSONArray(rawSteps);
                    int limit = Math.min(steps.length(), 4);
                    int completed = 0;
                    boolean allOk = true;
                    String lastErr = "";
                    for (int i = 0; i < limit; i++) {
                        JSONObject stepObj = steps.optJSONObject(i);
                        if (stepObj == null) {
                            continue;
                        }
                        String act = stepObj.optString("action", "").trim();
                        if (act.isEmpty()) {
                            continue;
                        }
                        JSONObject sReq = new JSONObject(stepObj.toString());
                        if ("human_tap".equals(act) || "tap_xy".equals(act)) {
                            int rx = sReq.optInt("x", -1);
                            int ry = sReq.optInt("y", -1);
                            int[] realSize = ScreenPixelMapper.getRealScreenSize(OverlayService.this);
                            if (sReq.optBoolean("normalized", true) && rx >= 0 && rx <= 1000 && ry >= 0 && ry <= 1000) {
                                int[] mapped = ScreenPixelMapper.normalizedToPhysical(rx, ry, realSize[0], realSize[1]);
                                rx = mapped[0];
                                ry = mapped[1];
                            } else {
                                rx = ScreenPixelMapper.clampPixel(rx, realSize[0]);
                                ry = ScreenPixelMapper.clampPixel(ry, realSize[1]);
                            }
                            int[] sn = LineActionParser.snapCoordinates(rx, ry, LiveScreenCache.getLiveElements());
                            sReq.put("x", sn[0]);
                            sReq.put("y", sn[1]);
                        }
                        sReq.put("dry_run", Prefs.isDryRun(OverlayService.this));
                        sReq.put("confirm", false);
                        JSONObject sResp = AgentClient.post(OverlayService.this, "/command", sReq);
                        if (sResp == null || !sResp.optBoolean("ok", false)) {
                            allOk = false;
                            lastErr = sResp != null ? sResp.optString("error", "step failed") : "Screen Agent unreachable";
                            break;
                        }
                        completed++;
                        if (i + 1 < limit) {
                            try {
                                Thread.sleep(180L);
                            } catch (InterruptedException ignoredStepSleep) {
                            }
                        }
                    }
                    LiveAudioSocketClient activeClient = liveAudioClient;
                    if (activeClient != null) {
                        activeClient.pushImmediateScreenFrame();
                    }
                    result.put("ok", allOk);
                    result.put("action", "run_actions");
                    result.put("completed", completed);
                    if (!lastErr.isEmpty()) {
                        result.put("error", lastErr);
                    }
                    result.put("foreground_app", LiveScreenCache.getForegroundPackage());
                    String line = LiveScreenCache.getElementsLine();
                    if (line != null && !line.isEmpty()) {
                        result.put("screen_elements", line.length() > 900 ? line.substring(0, 900) : line);
                    }
                    callback.onResult(result);
                    return;
                } else if ("human_tap".equals(name)) {
                    req.put("action", "human_tap");
                    int rawX = args.optInt("x", -1);
                    int rawY = args.optInt("y", -1);
                    boolean isNorm = args.optBoolean("normalized", true);
                    int[] realSize = ScreenPixelMapper.getRealScreenSize(OverlayService.this);
                    if (isNorm && rawX >= 0 && rawX <= 1000 && rawY >= 0 && rawY <= 1000) {
                        int[] mapped = ScreenPixelMapper.normalizedToPhysical(rawX, rawY, realSize[0], realSize[1]);
                        rawX = mapped[0];
                        rawY = mapped[1];
                    } else {
                        rawX = ScreenPixelMapper.clampPixel(rawX, realSize[0]);
                        rawY = ScreenPixelMapper.clampPixel(rawY, realSize[1]);
                    }
                    int[] snapped = LineActionParser.snapCoordinates(
                            rawX, rawY, LiveScreenCache.getLiveElements());
                    req.put("x", snapped[0]);
                    req.put("y", snapped[1]);
                    if (args.has("mode")) {
                        req.put("mode", args.optString("mode", ""));
                    }
                } else if ("human_swipe".equals(name)) {
                    req.put("action", "human_swipe");
                    req.put("x1", args.optInt("x1", -1));
                    req.put("y1", args.optInt("y1", -1));
                    req.put("x2", args.optInt("x2", -1));
                    req.put("y2", args.optInt("y2", -1));
                    if (args.has("duration_ms")) {
                        req.put("duration_ms", args.optInt("duration_ms", 300));
                    }
                    if (args.has("mode")) {
                        req.put("mode", args.optString("mode", ""));
                    }
                } else if ("type_text".equals(name)) {
                    req.put("action", "type_text");
                    req.put("text", args.optString("text", ""));
                } else if ("open_adfree_browser".equals(name)) {
                    req.put("action", "open_adfree_browser");
                    req.put("url", args.optString("url", ""));
                } else if ("pin_visual_memory".equals(name)) {
                    String img = ScreenAgentService.takeScreenshot();
                    if (img == null || img.isEmpty()) {
                        img = LiveScreenCache.getLatestFrameBase64();
                    }
                    boolean ok = VisualMemoryStore.pin(OverlayService.this, img,
                            args.optString("note", ""), LiveScreenCache.getForegroundPackage());
                    result.put("ok", ok);
                    result.put("action", "pin_visual_memory");
                    if (!ok) {
                        result.put("error", "Could not capture screen");
                    }
                    callback.onResult(result);
                    return;
                } else if ("clear_visual_memory".equals(name)) {
                    VisualMemoryStore.clear(OverlayService.this);
                    result.put("ok", true);
                    result.put("action", "clear_visual_memory");
                    callback.onResult(result);
                    return;
                } else if ("inject_code".equals(name)) {
                    CodeInjector.Result res = CodeInjector.generateAndInject(
                            OverlayService.this,
                            args.optString("prompt", ""),
                            args.optBoolean("use_pinned_ui", false));
                    result.put("ok", res.ok);
                    result.put("action", "inject_code");
                    result.put("tier", res.tier);
                    result.put("status", res.statusLabel);
                    if (!res.ok) {
                        result.put("error", res.error);
                    }
                    callback.onResult(result);
                    return;
                } else {
                    result.put("ok", false);
                    result.put("error", "unknown tool: " + name);
                    callback.onResult(result);
                    return;
                }
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                req.put("confirm", false);
                resp = AgentClient.post(OverlayService.this, "/command", req);
                if (resp == null) {
                    result.put("ok", false);
                    result.put("error", "Screen Agent not reachable");
                } else {
                    result.put("ok", resp.optBoolean("ok", false));
                    result.put("action", resp.optString("action", req.optString("action", name)));
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException ignoredSleep) {
                    }
                    LiveAudioSocketClient activeClient = liveAudioClient;
                    if (activeClient != null) {
                        activeClient.pushImmediateScreenFrame();
                    }
                    result.put("foreground_app", LiveScreenCache.getForegroundPackage());
                    String liveLine = LiveScreenCache.getElementsLine();
                    if (liveLine != null && !liveLine.isEmpty()) {
                        result.put("screen_elements",
                                liveLine.length() > 900 ? liveLine.substring(0, 900) : liveLine);
                    }
                    if (resp.has("error")) {
                        result.put("error", resp.optString("error", ""));
                    }
                    if (resp.optBoolean("needs_confirmation", false)) {
                        result.put("needs_confirmation", true);
                    }
                    if (resp.has("matched")) {
                        result.put("matched", resp.optString("matched", ""));
                    }
                    if (resp.has("gesture_mode")) {
                        result.put("gesture_mode", resp.optString("gesture_mode", ""));
                    }
                }
            } catch (Exception e) {
                try {
                    result.put("ok", false);
                    result.put("error", e.getMessage() == null ? "tool failed" : e.getMessage());
                } catch (Exception ignored) {
                }
            }
            final JSONObject finalResp = resp;
            if (finalResp != null && finalResp.optBoolean("ok", false)) {
                mainHandler.post(() -> {
                    if (isPinnedOrSessionActive()) {
                        logExecutedAction(finalResp);
                    }
                });
            }
            callback.onResult(result);
        }, "stardive-live-tool").start();
    }

    // ------------------------------------------- v1.2.0 streaming BYOK (Mode B)

    private static boolean looksLikeConversationalQuestion(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return false;
        }
        if (lower.endsWith("?")) {
            return true;
        }
        String[] prefixes = {
                "what ", "what's ", "who ", "why ", "how ", "when ", "where ",
                "which ", "tell me", "explain", "define ", "translate ",
                "batao", "bata do", "kya ", "kaise ", "kaun ", "kitna ",
                "kab ", "kahan ", "kyun ", "samjhao", "samjha do", "joke"
        };
        for (String prefix : prefixes) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private boolean startStreamingByokReply(final String goal) {
        if (voiceSpeaker == null || !Prefs.isStreamingTtsEnabled(this)
                || !looksLikeConversationalQuestion(goal)) {
            return false;
        }
        final ProviderEngine.Config cfg = ProviderEngine.load(this);
        if (cfg.isGemini() || cfg.isGuiGrounding() || !ProviderEngine.isConfigured(this)) {
            return false;
        }
        abortActiveAgent();
        cancelIdleTuck();
        mainHandler.removeCallbacks(restartListeningRunnable);
        listening = false;
        speaking = true;
        actionRunning = true;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) {
            }
        }
        setPillState(StatusBarIslandOverlay.State.THINKING);
        final int sequence = ++speechSequence;
        final boolean voiceReplies = Prefs.isVoiceRepliesEnabled(this);
        final VoiceSpeaker.StreamingSession[] sessionRef = new VoiceSpeaker.StreamingSession[1];
        final boolean[] finished = {false};
        final Runnable finishStreaming = () -> mainHandler.post(() -> {
            if (finished[0] || sequence != speechSequence) {
                return;
            }
            finished[0] = true;
            actionRunning = false;
            speaking = false;
            if (pill != null) {
                pill.setWaveActive(false);
            }
            refreshBeepSilence();
            if (isPinnedOrSessionActive()) {
                if (micPinnedOn) {
                    sessionActive = true;
                    continuousListening = true;
                }
                if (pill != null) {
                    setPillState(StatusBarIslandOverlay.State.LISTENING);
                }
                continueAfterTurn(450L);
            } else {
                setPillState(StatusBarIslandOverlay.State.IDLE);
            }
        });
        if (voiceReplies) {
            sessionRef[0] = voiceSpeaker.startStreaming(finishStreaming);
        }
        final FastVadStreamingVoice.StreamingTtsBuffer ttsBuffer =
                new FastVadStreamingVoice.StreamingTtsBuffer();
        final StringBuilder full = new StringBuilder();
        final boolean[] firstClauseSpoken = {false};
        new Thread(() -> {
            String streamError = null;
            try {
                String imageBase64 = "";
                try {
                    if (GeminiClient.needsVisualContext(goal)) {
                        imageBase64 = ScreenAgentService.takeScreenshot();
                        if (imageBase64 == null) {
                            imageBase64 = "";
                        }
                    }
                } catch (Exception ignored) {
                    imageBase64 = "";
                }
                String systemPrompt = "You are Stardive, a helpful Android voice assistant. "
                        + "Reply briefly and naturally in Hindi/Hinglish/English in one or two "
                        + "short sentences. Never output JSON, markdown, or code fences.";
                String userText = "User request: " + goal;
                ProviderEngine.streamOpenAi(cfg, cfg.apiKey, systemPrompt, userText,
                        imageBase64, delta -> {
                            synchronized (full) {
                                full.append(delta);
                            }
                            synchronized (ttsBuffer) {
                                java.util.List<String> ready = ttsBuffer.append(delta);
                                if (sessionRef[0] != null) {
                                    for (String clause : ready) {
                                        sessionRef[0].enqueueClause(clause);
                                        firstClauseSpoken[0] = true;
                                    }
                                }
                            }
                            if (firstClauseSpoken[0]) {
                                mainHandler.post(() -> {
                                    if (sequence == speechSequence && !finished[0]) {
                                        setPillState(StatusBarIslandOverlay.State.DONE);
                                        if (pill != null) {
                                            pill.setWaveActive(true);
                                        }
                                    }
                                });
                            }
                        });
            } catch (Exception e) {
                streamError = e.getMessage() == null ? "stream failed" : e.getMessage();
            }
            final String error = streamError;
            final String reply;
            synchronized (full) {
                reply = full.toString().trim();
            }
            mainHandler.post(() -> {
                if (sequence != speechSequence) {
                    return;
                }
                if (reply.isEmpty()) {
                    if (sessionRef[0] != null) {
                        voiceSpeaker.stop();
                    }
                    actionRunning = false;
                    speaking = false;
                    if (pill != null) {
                        pill.setWaveActive(false);
                    }
                    if (error != null) {
                        toast("Provider: " + error);
                    }
                    startAgentRunner(goal);
                    return;
                }
                ChatStore.logReply(OverlayService.this, reply);
                if (sessionRef[0] != null) {
                    synchronized (ttsBuffer) {
                        for (String clause : ttsBuffer.flush()) {
                            sessionRef[0].enqueueClause(clause);
                        }
                    }
                    sessionRef[0].finish();
                } else {
                    finishStreaming.run();
                }
            });
        }, "stardive-byok-stream").start();
        return true;
    }

    private void updatePillLayout() {
        if (pill == null || pillParams == null) {
            return;
        }
        try {
            windowManager.updateViewLayout(pill, pillParams);
        } catch (Exception ignored) {
        }
    }

    private void showConfirm(final String action, final String text, String reason,
                             final int x, final int y) {
        showConfirm(action, text, reason, x, y,
                () -> executeConfirmed(action, text, x, y),
                () -> {
                    setPillState(StatusBarIslandOverlay.State.IDLE);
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
            setPillState(StatusBarIslandOverlay.State.SAFETY_ALERT);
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
            title.setText(autoCountdown ? "Stardive will run this in 3s" : "Confirm this action?");
            title.setTextColor(0xFF111827);
            title.setTextSize(18);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            box.addView(title);

            TextView msg = new TextView(this);
            String baseMsg = "Stardive wants to run a risky action:\n\n" + reason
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
                            titleView.setText("Stardive will run this in " + secs + "s");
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
        setPillState(StatusBarIslandOverlay.State.THINKING);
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
                    setPillState(StatusBarIslandOverlay.State.ERROR);
                    toast("Screen Agent not reachable");
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else if (finalResp.optBoolean("ok", false)) {
                    logExecutedAction(finalResp);
                    setPillState(StatusBarIslandOverlay.State.DONE);
                    toast(finalResp.optBoolean("dry_run", false)
                            ? "Dry run: would " + finalResp.optString("would_run", action)
                            : "Confirmed and done: " + action);
                    continueAfterTurn(RESTART_BACKOFF_MS);
                } else {
                    setPillState(StatusBarIslandOverlay.State.ERROR);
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

    private void cancelIdleTuck() {
        // Status-bar pill stays pinned; no edge auto-hide.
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
