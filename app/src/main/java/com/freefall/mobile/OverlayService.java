package com.freefall.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Floating side-bubble + microphone.
 *
 * A small draggable mic bubble overlay that docks to the nearest screen edge.
 * Tapping it starts on-device speech recognition; the transcript is sent to
 * the local agent endpoint (POST /voice) which runs instant commands directly
 * and queues everything else for the Termux brain bridge. Risky actions pop
 * a confirm/cancel overlay on the phone, never silently acting.
 */
public class OverlayService extends Service {
    private static final String TAG = "FreefallOverlay";
    private static final String CHANNEL_ID = "freefall_overlay";
    private static final int NOTIFICATION_ID = 1001;
    private static final int REQ_RECORD_AUDIO = 11;

    private WindowManager windowManager;
    private FrameLayout bubble;
    private WindowManager.LayoutParams bubbleParams;
    private LinearLayout confirmPanel;
    private SpeechRecognizer speechRecognizer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private boolean listening = false;
    private int bubbleSize;
    private int edgeMargin;
    private int screenWidth;
    private int screenHeight;

    @Override
    public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        bubbleSize = dp(58);
        edgeMargin = dp(6);
        readScreenSize();
        createNotificationChannel();
        startAsForeground();
        addBubble();
        setupSpeech();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (bubble == null) {
            addBubble();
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
        removeConfirm();
        if (speechRecognizer != null) {
            try {
                speechRecognizer.destroy();
            } catch (Exception ignored) {
            }
            speechRecognizer = null;
        }
        if (bubble != null) {
            try {
                windowManager.removeView(bubble);
            } catch (Exception ignored) {
            }
            bubble = null;
        }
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
                    CHANNEL_ID, "Freefall floating mic", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Keeps the Freefall mic bubble ready for voice commands.");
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
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Freefall Mobile")
                .setContentText("Tap the side bubble to talk")
                .setContentIntent(pi)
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

    private GradientDrawable bubbleBackground(boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (active) {
            bg.setColors(new int[]{0xFFDC2626, 0xFFEA580C});
        } else {
            bg.setColors(new int[]{0xFF0F766E, 0xFF0D9488});
        }
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        return bg;
    }

    private void addBubble() {
        if (bubble != null) {
            return;
        }
        bubble = new FrameLayout(this);
        bubble.setBackground(bubbleBackground(false));
        bubble.setElevation(dp(10));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_mic);
        int iconSize = dp(28);
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize);
        iconLp.gravity = Gravity.CENTER;
        bubble.addView(icon, iconLp);
        bubble.setContentDescription("Freefall voice mic. Tap to speak.");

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
                        if (!moved && System.currentTimeMillis() - downTime < 450) {
                            onBubbleTapped();
                        } else {
                            snapToEdge();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            windowManager.addView(bubble, bubbleParams);
        } catch (Exception e) {
            Log.e(TAG, "cannot add bubble (overlay permission?)", e);
            bubble = null;
            toast("Overlay permission missing - open Freefall Mobile");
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

    private void onBubbleTapped() {
        if (listening) {
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed - opening Freefall Mobile");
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
        listening = true;
        setBubbleActive(true);
        toast("Listening...");
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            speechRecognizer.startListening(intent);
        } catch (Exception e) {
            Log.e(TAG, "speech start failed", e);
            listening = false;
            setBubbleActive(false);
            toast("Speech recognition failed to start");
        }
    }

    private void setBubbleActive(boolean active) {
        if (bubble != null) {
            bubble.setBackground(bubbleBackground(active));
        }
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
                    listening = false;
                    setBubbleActive(false);
                    String message;
                    switch (error) {
                        case SpeechRecognizer.ERROR_NO_MATCH:
                        case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                            message = "Didn't catch that";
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
                }

                @Override
                public void onResults(android.os.Bundle results) {
                    listening = false;
                    setBubbleActive(false);
                    ArrayList<String> matches = results == null ? null
                            : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches == null || matches.isEmpty() || matches.get(0).trim().isEmpty()) {
                        toast("Didn't catch that");
                        return;
                    }
                    sendVoice(matches.get(0).trim());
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
        new Thread(() -> {
            JSONObject resp;
            try {
                JSONObject req = new JSONObject();
                req.put("text", text);
                req.put("dry_run", Prefs.isDryRun(OverlayService.this));
                resp = AgentClient.post("/voice", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> handleVoiceResponse(text, finalResp));
        }, "freefall-voice").start();
    }

    private void handleVoiceResponse(String transcript, JSONObject resp) {
        if (resp == null) {
            toast("Screen Agent not reachable - enable Freefall Screen Agent in Accessibility");
            return;
        }
        if (resp.optBoolean("needs_confirmation", false)) {
            String action = resp.optString("action", "");
            String target = resp.optString("text", transcript);
            String reason = resp.optString("reason", "risky action");
            int x = resp.optInt("x", -1);
            int y = resp.optInt("y", -1);
            showConfirm(action, target, reason, x, y);
            return;
        }
        if (resp.optBoolean("queued", false)) {
            toast("Sent to brain: " + transcript);
            return;
        }
        if (resp.optBoolean("ok", false)) {
            if (resp.optBoolean("dry_run", false)) {
                toast("Dry run: would " + resp.optString("would_run", resp.optString("action", "act")));
            } else {
                toast("Done: " + resp.optString("action", "voice"));
            }
            return;
        }
        String error = resp.optString("error", "command failed");
        toast("Freefall: " + error);
    }

    private void showConfirm(final String action, final String text, String reason,
                             final int x, final int y) {
        mainHandler.post(() -> {
            removeConfirm();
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
            msg.setText("Freefall wants to run a risky action:\n\n" + reason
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
                toast("Cancelled");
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
                resp = AgentClient.post("/command", req);
            } catch (Exception e) {
                resp = null;
            }
            final JSONObject finalResp = resp;
            mainHandler.post(() -> {
                if (finalResp == null) {
                    toast("Screen Agent not reachable");
                } else if (finalResp.optBoolean("ok", false)) {
                    toast(finalResp.optBoolean("dry_run", false)
                            ? "Dry run: would " + finalResp.optString("would_run", action)
                            : "Confirmed and done: " + action);
                } else {
                    toast("Failed: " + finalResp.optString("error", "unknown error"));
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
