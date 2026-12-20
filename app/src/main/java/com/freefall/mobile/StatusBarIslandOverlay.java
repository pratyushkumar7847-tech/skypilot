package com.freefall.mobile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

/**
 * Stardive status-bar dynamic island pill.
 *
 * Collapsed: exact 132dp x 32dp flat OLED #000000 capsule (radius 16dp) with
 * zero border, glow or shadow; left VoiceWaveIconView 16.875dp x 15.95dp
 * (translationY -0.45dp), right "Stardive" label, padding left 11.75dp and
 * right 10.5dp, vertically centered space-between layout.
 *
 * Tap morphs with spring physics to 280dp x 60dp (radius 30dp) showing the
 * voice icon + status on the left and two crisp circular buttons on the right:
 * dark-gray (#23252B) mic mute toggle and red (#FF3B30) Stop (x).
 */
public class StatusBarIslandOverlay extends ViewGroup {
    public enum State {
        IDLE, LISTENING, READ_SCREEN, THINKING, DONE, SAFETY_ALERT, ERROR
    }

    public interface Listener {
        void onPillTapped();

        void onOutsideTapped();

        void onMicMuteTapped();

        void onStopTapped();
    }

    private final float density;
    private final int collapsedWidth;
    private final int collapsedHeight;
    private final int expandedWidth;
    private final int expandedHeight;
    private final float iconWidth;
    private final float iconHeight;
    private final int buttonSize;
    private final int buttonGap;
    private final int collapsedLeftPad;
    private final int collapsedRightPad;
    private final int expandedLeftPad;
    private final int expandedRightPad;
    private final int contentGap;

    private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final VoiceWaveIconView icon;
    private final TextView label;
    private final TextView statusText;
    private final CircleIconButton micButton;
    private final CircleIconButton stopButton;

    private Listener listener;
    private boolean expanded = false;
    private float morph = 0f;
    private int currentWidth;
    private int currentHeight;
    private State state = State.IDLE;
    private boolean muted = false;
    private boolean waveActive = false;
    private String draftStatus = "";
    private ValueAnimator morphAnimator;

    public StatusBarIslandOverlay(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        collapsedWidth = Math.round(132f * density);
        collapsedHeight = Math.round(32f * density);
        expandedWidth = Math.round(280f * density);
        expandedHeight = Math.round(60f * density);
        iconWidth = 16.875f * density;
        iconHeight = 15.95f * density;
        buttonSize = Math.round(36f * density);
        buttonGap = Math.round(8f * density);
        collapsedLeftPad = Math.round(11.75f * density);
        collapsedRightPad = Math.round(10.5f * density);
        expandedLeftPad = Math.round(16f * density);
        expandedRightPad = Math.round(12f * density);
        contentGap = Math.round(8f * density);
        currentWidth = collapsedWidth;
        currentHeight = collapsedHeight;

        backgroundPaint.setColor(0xFF000000);
        backgroundPaint.setStyle(Paint.Style.FILL);
        setWillNotDraw(false);
        setClickable(true);
        setFocusable(false);
        setBackground(null);
        setElevation(0f);
        setContentDescription("Stardive status bar pill");

        icon = new VoiceWaveIconView(context);
        icon.setTranslationY(-0.45f * density);
        addView(icon);

        label = new TextView(context);
        label.setText("Stardive");
        label.setTextColor(Color.WHITE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            label.setTypeface(Typeface.create(medium, 600, false));
        } else {
            label.setTypeface(medium);
        }
        label.setSingleLine(true);
        label.setIncludeFontPadding(false);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(0, 0, 0, 0);
        addView(label);

        statusText = new TextView(context);
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            statusText.setTypeface(Typeface.create(medium, 600, false));
        } else {
            statusText.setTypeface(medium);
        }
        statusText.setSingleLine(true);
        statusText.setIncludeFontPadding(false);
        statusText.setGravity(Gravity.CENTER_VERTICAL);
        statusText.setAlpha(0f);
        statusText.setVisibility(INVISIBLE);
        addView(statusText);

        micButton = new CircleIconButton(context, CircleIconButton.KIND_MIC);
        micButton.setContentDescription("Mute microphone");
        micButton.setAlpha(0f);
        micButton.setVisibility(INVISIBLE);
        micButton.setOnClickListener(v -> {
            if (listener != null) {
                listener.onMicMuteTapped();
            }
        });
        addView(micButton);

        stopButton = new CircleIconButton(context, CircleIconButton.KIND_STOP);
        stopButton.setContentDescription("Stop and collapse Stardive");
        stopButton.setAlpha(0f);
        stopButton.setVisibility(INVISIBLE);
        stopButton.setOnClickListener(v -> {
            if (listener != null) {
                listener.onStopTapped();
            }
        });
        addView(stopButton);

        setOnClickListener(v -> {
            if (!expanded && listener != null) {
                listener.onPillTapped();
            }
        });
        updateStatusLabel();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public boolean isExpanded() {
        return expanded;
    }

    public void releaseAnimations() {
        if (morphAnimator != null) {
            morphAnimator.cancel();
            morphAnimator = null;
        }
    }

    public void setExpanded(boolean expand, boolean animate) {
        if (expanded == expand && morphAnimator == null) {
            return;
        }
        expanded = expand;
        if (morphAnimator != null) {
            morphAnimator.cancel();
            morphAnimator = null;
        }
        float start = morph;
        final float end = expand ? 1f : 0f;
        if (!animate) {
            morph = end;
            applyMorph();
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(start, end);
        anim.setDuration(340L);
        anim.setInterpolator(new OvershootInterpolator(0.85f));
        anim.addUpdateListener(animation -> {
            float value = (Float) animation.getAnimatedValue();
            if (value < 0f) {
                value = 0f;
            }
            if (value > 1.06f) {
                value = 1.06f;
            }
            morph = value;
            applyMorph();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (morphAnimator == animation) {
                    morphAnimator = null;
                    morph = end;
                    applyMorph();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (morphAnimator == animation) {
                    morphAnimator = null;
                }
            }
        });
        morphAnimator = anim;
        anim.start();
    }

    public void setState(State newState) {
        state = newState == null ? State.IDLE : newState;
        updateStatusLabel();
        updateWaveActivity();
        invalidate();
    }

    public State getState() {
        return state;
    }

    public void setInputLevel(float level) {
        icon.setInputLevel(level);
    }

    public void setWaveActive(boolean active) {
        waveActive = active;
        icon.setWaveActive(active);
    }

    public void setMuted(boolean isMuted) {
        muted = isMuted;
        micButton.setMuted(isMuted);
        micButton.setContentDescription(isMuted ? "Unmute microphone" : "Mute microphone");
        updateStatusLabel();
    }

    public boolean isMuted() {
        return muted;
    }

    /**
     * Brief Quick Write drafting status shown on the collapsed 132dp x 32dp
     * Stardive pill ("Listening..." / "Writing..."). Pass null/empty to
     * restore the default "Stardive" label.
     */
    public void setDraftStatus(String status) {
        draftStatus = status == null ? "" : status.trim();
        if (label != null) {
            label.setText(draftStatus.isEmpty() ? "Stardive" : draftStatus);
        }
        updateStatusLabel();
        requestLayout();
        invalidate();
    }

    public String getDraftStatus() {
        return draftStatus;
    }

    private void updateWaveActivity() {
        boolean active = waveActive || state == State.LISTENING;
        icon.setWaveActive(active);
    }

    private void updateStatusLabel() {
        if (statusText == null) {
            return;
        }
        String text;
        if (muted) {
            text = "Muted";
        } else {
            switch (state) {
                case LISTENING:
                    text = "Listening...";
                    break;
                case THINKING:
                case READ_SCREEN:
                case SAFETY_ALERT:
                    text = "Working...";
                    break;
                case DONE:
                    text = "Done";
                    break;
                case ERROR:
                    text = "Error";
                    break;
                case IDLE:
                default:
                    text = "Ready";
                    break;
            }
        }
        statusText.setText(draftStatus.isEmpty() ? text : draftStatus);
    }

    private void applyMorph() {
        float t = Math.max(0f, Math.min(1.06f, morph));
        currentWidth = Math.round(collapsedWidth + (expandedWidth - collapsedWidth) * t);
        currentHeight = Math.round(collapsedHeight + (expandedHeight - collapsedHeight) * t);
        if (currentWidth < 1) {
            currentWidth = 1;
        }
        if (currentHeight < 1) {
            currentHeight = 1;
        }
        float controlsAlpha = Math.max(0f, Math.min(1f, (morph - 0.15f) / 0.55f));
        label.setAlpha(Math.max(0f, 1f - morph * 1.8f));
        statusText.setAlpha(controlsAlpha);
        micButton.setAlpha(controlsAlpha);
        stopButton.setAlpha(controlsAlpha);
        label.setVisibility(label.getAlpha() > 0.01f ? VISIBLE : INVISIBLE);
        statusText.setVisibility(controlsAlpha > 0.01f ? VISIBLE : INVISIBLE);
        micButton.setVisibility(controlsAlpha > 0.01f ? VISIBLE : INVISIBLE);
        stopButton.setVisibility(controlsAlpha > 0.01f ? VISIBLE : INVISIBLE);
        requestLayout();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event != null && event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
            if (expanded && listener != null) {
                listener.onOutsideTapped();
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = currentWidth > 0 ? currentWidth : collapsedWidth;
        int height = currentHeight > 0 ? currentHeight : collapsedHeight;
        setMeasuredDimension(width, height);

        icon.measure(MeasureSpec.makeMeasureSpec(Math.round(iconWidth), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.round(iconHeight), MeasureSpec.EXACTLY));
        label.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST));
        int maxStatus = Math.max(0, width - expandedLeftPad
                - Math.round(iconWidth) - contentGap - buttonSize * 2 - buttonGap - expandedRightPad);
        statusText.measure(MeasureSpec.makeMeasureSpec(maxStatus, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST));
        int buttonSpec = MeasureSpec.makeMeasureSpec(buttonSize, MeasureSpec.EXACTLY);
        micButton.measure(buttonSpec, buttonSpec);
        stopButton.measure(buttonSpec, buttonSpec);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l;
        int height = b - t;
        float tMorph = Math.max(0f, Math.min(1f, morph));

        int leftPad = Math.round(collapsedLeftPad + (expandedLeftPad - collapsedLeftPad) * tMorph);
        int rightPad = Math.round(collapsedRightPad + (expandedRightPad - collapsedRightPad) * tMorph);
        int iw = Math.round(iconWidth);
        int ih = Math.round(iconHeight);
        int iconLeft = leftPad;
        int iconTop = Math.max(0, (height - ih) / 2);
        icon.layout(iconLeft, iconTop, iconLeft + iw, iconTop + ih);

        int labelW = label.getMeasuredWidth();
        int labelH = label.getMeasuredHeight();
        int labelLeft = Math.max(0, width - rightPad - labelW);
        int labelTop = Math.max(0, (height - labelH) / 2);
        label.layout(labelLeft, labelTop, labelLeft + labelW, labelTop + labelH);

        int statusLeft = iconLeft + iw + contentGap;
        int statusW = statusText.getMeasuredWidth();
        int statusH = statusText.getMeasuredHeight();
        int statusTop = Math.max(0, (height - statusH) / 2);
        statusText.layout(statusLeft, statusTop, statusLeft + statusW, statusTop + statusH);

        int stopLeft = Math.max(0, width - rightPad - buttonSize);
        int buttonTop = Math.max(0, (height - buttonSize) / 2);
        stopButton.layout(stopLeft, buttonTop, stopLeft + buttonSize, buttonTop + buttonSize);
        int micLeft = Math.max(0, stopLeft - buttonGap - buttonSize);
        micButton.layout(micLeft, buttonTop, micLeft + buttonSize, buttonTop + buttonSize);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float t = Math.max(0f, Math.min(1f, morph));
        float radius = (16f + (30f - 16f) * t) * density;
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, backgroundPaint);
    }

    private static final class CircleIconButton extends View {
        static final int KIND_MIC = 0;
        static final int KIND_STOP = 1;
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private boolean muted = false;

        CircleIconButton(Context context, int kind) {
            super(context);
            this.kind = kind;
            density = context.getResources().getDisplayMetrics().density;
            setClickable(true);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void setMuted(boolean muted) {
            this.muted = muted;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(w, h) / 2f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(kind == KIND_STOP ? 0xFFFF3B30 : 0xFF23252B);
            canvas.drawCircle(cx, cy, r, paint);

            paint.setColor(Color.WHITE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            float unit = density;

            if (kind == KIND_STOP) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.9f * unit);
                float a = 4.2f * unit;
                canvas.drawLine(cx - a, cy - a, cx + a, cy + a, paint);
                canvas.drawLine(cx + a, cy - a, cx - a, cy + a, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                float micW = 4.2f * unit;
                float micH = 8.2f * unit;
                float micTop = cy - 6.2f * unit;
                canvas.drawRoundRect(cx - micW / 2f, micTop,
                        cx + micW / 2f, micTop + micH, micW / 2f, micW / 2f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f * unit);
                canvas.drawArc(cx - 4.3f * unit, cy - 3.2f * unit,
                        cx + 4.3f * unit, cy + 4.2f * unit, 0f, 180f, false, paint);
                canvas.drawLine(cx, cy + 4.2f * unit, cx, cy + 6.6f * unit, paint);
                canvas.drawLine(cx - 2.6f * unit, cy + 6.6f * unit,
                        cx + 2.6f * unit, cy + 6.6f * unit, paint);
                if (muted) {
                    paint.setStrokeWidth(1.8f * unit);
                    float a = 5.2f * unit;
                    canvas.drawLine(cx - a, cy - a, cx + a, cy + a, paint);
                }
            }
        }
    }
}
