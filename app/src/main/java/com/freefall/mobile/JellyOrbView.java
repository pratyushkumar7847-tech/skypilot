package com.freefall.mobile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * SkyPilot v1.0.0 Chrome Liquid-Glass 4-Star Orb.
 *
 * Rendered with plain Android Canvas layers (zero third-party dependencies):
 *   1. soft outer drop shadow,
 *   2. mirror-polished silver-chrome bezel (~3.8dp) built from a metallic
 *      SweepGradient (#FFFFFF, #D1D5DB, #1F2937, #F8FAFC, #374151) with only
 *      two tiny hairline chromatic glints (amber + cyan) on specular edges,
 *   3. smoky reflective mercury glass interior (#6B7280 -> #374151 -> #111827)
 *      with a subtle curved top reflection band,
 *   4. a plump, softly rounded-tip 4-point star (~42% of the orb diameter)
 *      filled with a diagonal warm-coral -> pure-white -> electric-blue
 *      gradient and a soft outer glow.
 *
 * All seven states (IDLE, LISTENING, READ_SCREEN, THINKING, DONE,
 * SAFETY_ALERT, ERROR) remain API compatible and animate the star pulse,
 * subtle bezel glint phase, completion ripple and warm alert aura.
 */
public class JellyOrbView extends View {

    public enum State {
        IDLE,
        LISTENING,
        READ_SCREEN,
        THINKING,
        DONE,
        SAFETY_ALERT,
        ERROR
    }

    private static final long AUTO_RETURN_MS = 1800L;

    // Mirror-polished silver-chrome bezel sweep (neutral, never a rainbow ring).
    private static final int[] CHROME_SWEEP_COLORS = {
            0xFFFFFFFF, 0xFFD1D5DB, 0xFF1F2937, 0xFFF8FAFC, 0xFF374151,
            0xFFE5E7EB, 0xFFFFFFFF
    };
    private static final float[] CHROME_SWEEP_POSITIONS = {
            0.00f, 0.16f, 0.34f, 0.52f, 0.70f, 0.86f, 1.00f
    };

    private State state = State.IDLE;

    // Continuous frame loop (pauses when hidden/detached/screen off).
    private ValueAnimator frameAnimator;
    private boolean loopRunning = false;
    private boolean screenInteractive = true;
    private long lastFrameMs = 0L;
    private float animTime = 0f;
    private float glintPhase = 0f;
    private float alertMix = 0f;
    private float inputLevel = 0f;
    private float inputGlow = 0f;
    private float doneStartTime = -10f;
    private ValueAnimator autoReturnAnimator;

    private float radius = 0f;
    private float bezelWidth = 0f;
    private float innerRadius = 0f;

    private final Path orbPath = new Path();
    private final Path innerPath = new Path();
    private final Path starPath = new Path();
    private final Path reflectionPath = new Path();
    private final RectF arcRect = new RectF();
    private final RectF reflectionRect = new RectF();

    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bezelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bezelRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bezelShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reflectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reflectionEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint alertAuraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint doneRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Shader bodyShader;
    private Shader vignetteShader;
    private Shader bezelShader;
    private Shader starShader;
    private Shader starGlowShader;
    private Shader alertAuraShader;
    private Shader reflectionShader;

    public JellyOrbView(Context context) {
        super(context);
        init();
    }

    public JellyOrbView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public JellyOrbView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        setBackgroundColor(Color.TRANSPARENT);
        setLayerType(LAYER_TYPE_HARDWARE, null);

        shadowPaint.setStyle(Paint.Style.FILL);
        bodyPaint.setStyle(Paint.Style.FILL);
        vignettePaint.setStyle(Paint.Style.FILL);
        bezelPaint.setStyle(Paint.Style.STROKE);
        bezelPaint.setStrokeCap(Paint.Cap.ROUND);
        bezelRimPaint.setStyle(Paint.Style.STROKE);
        bezelShadowPaint.setStyle(Paint.Style.STROKE);
        glintPaint.setStyle(Paint.Style.STROKE);
        glintPaint.setStrokeCap(Paint.Cap.ROUND);
        reflectionPaint.setStyle(Paint.Style.FILL);
        reflectionEdgePaint.setStyle(Paint.Style.STROKE);
        reflectionEdgePaint.setStrokeCap(Paint.Cap.ROUND);
        alertAuraPaint.setStyle(Paint.Style.FILL);
        starGlowPaint.setStyle(Paint.Style.FILL);
        starPaint.setStyle(Paint.Style.FILL);
        starRimPaint.setStyle(Paint.Style.STROKE);
        starRimPaint.setStrokeJoin(Paint.Join.ROUND);
        starRimPaint.setStrokeCap(Paint.Cap.ROUND);
        doneRingPaint.setStyle(Paint.Style.STROKE);
        doneRingPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    // ------------------------------------------------------------- public API

    public State getState() {
        return state;
    }

    public void setState(State newState) {
        if (newState == null) {
            newState = State.IDLE;
        }
        if (newState == state) {
            if (newState == State.DONE) {
                doneStartTime = animTime;
            }
            if (newState == State.DONE || newState == State.ERROR) {
                scheduleAutoReturn(newState);
            }
            invalidate();
            return;
        }
        cancelAutoReturn();
        state = newState;
        if (newState == State.DONE) {
            doneStartTime = animTime;
        }
        updateAnimationState();
        invalidate();
        if (newState == State.DONE || newState == State.ERROR) {
            scheduleAutoReturn(newState);
        }
    }

    /** Cycles to the next state, useful for the preview button / long press. */
    public State cycleState() {
        State[] values = State.values();
        State next = values[(state.ordinal() + 1) % values.length];
        setState(next);
        return next;
    }

    /**
     * Live microphone RMS glow (v1.0.0): 0..1 input level softly brightens
     * the existing star glow while listening. Orb shape/colors are unchanged.
     */
    public void setInputLevel(float level) {
        float clamped = level < 0f ? 0f : Math.min(1f, level);
        inputLevel = clamped;
        if (!loopRunning) {
            inputGlow = clamped;
            invalidate();
        }
    }

    /** Lets the host pause the continuous loop while the display is off. */
    public void setScreenInteractive(boolean interactive) {
        if (screenInteractive == interactive) {
            return;
        }
        screenInteractive = interactive;
        updateAnimationState();
    }

    /** Stops every animator immediately (called when the overlay is stopped). */
    public void releaseAnimations() {
        stopFrameLoop();
        cancelAutoReturn();
    }

    private void scheduleAutoReturn(final State target) {
        cancelAutoReturn();
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(AUTO_RETURN_MS);
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (autoReturnAnimator == animation) {
                    autoReturnAnimator = null;
                    if (state == target) {
                        setState(State.IDLE);
                    }
                }
            }
        });
        autoReturnAnimator = anim;
        anim.start();
    }

    private void cancelAutoReturn() {
        if (autoReturnAnimator != null) {
            ValueAnimator old = autoReturnAnimator;
            autoReturnAnimator = null;
            old.cancel();
        }
    }

    // ----------------------------------------------------------- frame loop

    private void updateAnimationState() {
        boolean shouldRun = screenInteractive
                && isAttachedToWindow()
                && isShown()
                && getWindowVisibility() == VISIBLE;
        if (shouldRun && !loopRunning) {
            startFrameLoop();
        } else if (!shouldRun && loopRunning) {
            stopFrameLoop();
        }
    }

    private void startFrameLoop() {
        if (frameAnimator == null) {
            frameAnimator = ValueAnimator.ofFloat(0f, 1f);
            frameAnimator.setDuration(1000L);
            frameAnimator.setRepeatCount(ValueAnimator.INFINITE);
            frameAnimator.setRepeatMode(ValueAnimator.RESTART);
            frameAnimator.setInterpolator(null);
            frameAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    long now = SystemClock.uptimeMillis();
                    float dt = lastFrameMs == 0L ? 0f : Math.min(0.05f, (now - lastFrameMs) / 1000f);
                    lastFrameMs = now;
                    if (dt > 0f) {
                        advance(dt);
                    }
                    invalidate();
                }
            });
        }
        lastFrameMs = 0L;
        frameAnimator.start();
        loopRunning = true;
    }

    private void stopFrameLoop() {
        if (frameAnimator != null) {
            frameAnimator.cancel();
        }
        loopRunning = false;
        lastFrameMs = 0L;
    }

    private void advance(float dt) {
        animTime += dt;
        float targetSpeed;
        switch (state) {
            case LISTENING:
                targetSpeed = (float) (Math.PI * 2.0 / 4.0);
                break;
            case READ_SCREEN:
            case THINKING:
                targetSpeed = (float) (Math.PI * 2.0 / 1.8);
                break;
            case DONE:
                targetSpeed = (float) (Math.PI * 2.0 / 1.4);
                break;
            case SAFETY_ALERT:
            case ERROR:
                targetSpeed = (float) (Math.PI * 2.0 / 2.4);
                break;
            case IDLE:
            default:
                targetSpeed = (float) (Math.PI * 2.0 / 12.0);
                break;
        }
        glintPhase += dt * targetSpeed;
        if (glintPhase > (float) (Math.PI * 2.0)) {
            glintPhase -= (float) (Math.PI * 2.0);
        }
        float targetAlert = (state == State.SAFETY_ALERT || state == State.ERROR) ? 1f : 0f;
        alertMix += (targetAlert - alertMix) * Math.min(1f, dt * 7f);
        inputGlow += (inputLevel - inputGlow) * Math.min(1f, dt * 12f);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimationState();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopFrameLoop();
        cancelAutoReturn();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateAnimationState();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateAnimationState();
    }

    // --------------------------------------------------------------- measure

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desired = Math.round(84f * getResources().getDisplayMetrics().density);
        int width = resolveSize(desired, widthMeasureSpec);
        int height = resolveSize(desired, heightMeasureSpec);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float half = Math.min(w, h) * 0.5f;
        // Body diameter is ~0.80 * window (~67dp inside the 84dp overlay),
        // leaving room for the ambient shadow.
        radius = half * 0.80f;
        bezelWidth = Math.min(dp(3.8f), radius * 0.15f);
        innerRadius = Math.max(1f, radius - bezelWidth * 0.92f);
        orbPath.reset();
        orbPath.addCircle(0f, 0f, radius, Path.Direction.CW);
        innerPath.reset();
        innerPath.addCircle(0f, 0f, innerRadius - bezelWidth * 0.35f, Path.Direction.CW);
        buildShaders();
    }

    private void buildShaders() {
        if (radius <= 0f) {
            return;
        }

        // 1. Soft diffused drop shadow beneath the sphere.
        shadowPaint.setShader(new RadialGradient(
                0f, 0f, radius * 1.10f,
                new int[]{0x99000000, 0x55000000, 0x00000000},
                new float[]{0.00f, 0.62f, 1.00f}, Shader.TileMode.CLAMP));

        // 2. Smoky reflective mercury glass interior.
        bodyShader = new RadialGradient(
                -radius * 0.28f, -radius * 0.34f, radius * 1.62f,
                new int[]{0xFF6B7280, 0xFF374151, 0xFF111827},
                new float[]{0.00f, 0.52f, 1.00f}, Shader.TileMode.CLAMP);
        bodyPaint.setShader(bodyShader);

        vignetteShader = new RadialGradient(
                0f, 0f, innerRadius,
                new int[]{0x00000000, 0x1F000000, 0x66000000},
                new float[]{0.48f, 0.80f, 1.00f}, Shader.TileMode.CLAMP);
        vignettePaint.setShader(vignetteShader);

        // 3. Mirror-polished silver-chrome bezel sweep.
        bezelShader = new SweepGradient(0f, 0f,
                CHROME_SWEEP_COLORS, CHROME_SWEEP_POSITIONS);
        bezelPaint.setShader(bezelShader);

        // 4. Subtle curved top reflection band on the glass dome.
        reflectionShader = new LinearGradient(
                0f, -innerRadius * 0.92f, 0f, -innerRadius * 0.10f,
                new int[]{0x66FFFFFF, 0x2EFFFFFF, 0x00FFFFFF},
                new float[]{0.00f, 0.55f, 1.00f}, Shader.TileMode.CLAMP);
        reflectionPaint.setShader(reflectionShader);

        // 5. Star diagonal coral-orange -> white -> electric-blue gradient.
        float r = starReach();
        starShader = new LinearGradient(
                -r, -r, r, r,
                new int[]{0xFFFF5E3A, 0xFFFF9A5A, 0xFFFDBA74,
                        0xFFFFFFFF, 0xFF60A5FA, 0xFF2563EB},
                new float[]{0.00f, 0.17f, 0.34f, 0.50f, 0.68f, 0.88f},
                Shader.TileMode.CLAMP);
        starPaint.setShader(starShader);

        starGlowShader = new RadialGradient(
                0f, 0f, r * 1.65f,
                new int[]{0x55FFFFFF, 0x30FF9A5A, 0x1860A5FA, 0x00000000},
                new float[]{0.00f, 0.38f, 0.68f, 1.00f}, Shader.TileMode.CLAMP);
        starGlowPaint.setShader(starGlowShader);

        alertAuraShader = new RadialGradient(
                0f, 0f, radius * 1.28f,
                new int[]{0x88F97316, 0x33FB923C, 0x00000000},
                new float[]{0.64f, 0.84f, 1.00f}, Shader.TileMode.CLAMP);
    }

    private float starReach() {
        // Star occupies ~42% of the orb diameter.
        return Math.max(0.5f, radius * 0.42f);
    }

    // --------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (radius <= 0f) {
            return;
        }
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float starR = starReach();

        float doneProgress = -1f;
        if (state == State.DONE) {
            doneProgress = (animTime - doneStartTime) / 0.90f;
            if (doneProgress < 0f) {
                doneProgress = 0f;
            }
        }
        float doneEnvelope = 0f;
        if (doneProgress >= 0f && doneProgress <= 1f) {
            doneEnvelope = (float) Math.sin(Math.PI * doneProgress);
        }
        boolean isListening = state == State.LISTENING;
        boolean isThinking = state == State.READ_SCREEN || state == State.THINKING;
        float starPulse = 0f;
        if (isListening) {
            starPulse = (float) Math.sin(animTime * 2.6f);
        } else if (isThinking) {
            starPulse = (float) Math.sin(animTime * 4.8f);
        } else if (state == State.SAFETY_ALERT || state == State.ERROR) {
            starPulse = (float) Math.sin(animTime * 5.2f) * 0.6f;
        }

        int save = canvas.save();
        canvas.translate(cx, cy);

        // Warm alert aura sits behind the chrome orb on risky/error states.
        if (alertMix > 0.01f) {
            alertAuraPaint.setShader(alertAuraShader);
            alertAuraPaint.setAlpha(clampInt((int) (175f * alertMix), 0, 255));
            canvas.drawCircle(0f, 0f, radius * 1.28f, alertAuraPaint);
        }

        // Layer 1: outer ambient drop shadow.
        canvas.save();
        canvas.translate(0f, radius * 0.075f);
        shadowPaint.setAlpha(205);
        canvas.drawCircle(0f, 0f, radius * 1.10f, shadowPaint);
        canvas.restore();

        // Layer 2: smoky reflective mercury glass dome.
        bodyPaint.setAlpha(255);
        canvas.drawPath(orbPath, bodyPaint);

        canvas.save();
        canvas.clipPath(innerPath);

        // Inner vignette for depth.
        vignettePaint.setAlpha(255);
        canvas.drawCircle(0f, 0f, innerRadius, vignettePaint);

        // Subtle curved top reflection band following the glass curvature.
        reflectionPath.reset();
        reflectionRect.set(-innerRadius * 0.78f, -innerRadius * 0.84f,
                innerRadius * 0.78f, -innerRadius * 0.12f);
        reflectionPath.addOval(reflectionRect, Path.Direction.CW);
        reflectionPaint.setAlpha(205);
        canvas.drawPath(reflectionPath, reflectionPaint);

        // Fine bright lower rim bounce inside the glass.
        reflectionEdgePaint.setColor(0x40E5E7EB);
        reflectionEdgePaint.setStrokeWidth(Math.max(dp(0.8f), radius * 0.035f));
        float bInset = reflectionEdgePaint.getStrokeWidth() * 0.6f;
        arcRect.set(-innerRadius + bInset, -innerRadius + bInset,
                innerRadius - bInset, innerRadius - bInset);
        canvas.drawArc(arcRect, 22f, 70f, false, reflectionEdgePaint);

        canvas.restore(); // end inner glass clip

        // Layer 3: mirror-polished silver-chrome bezel ring.
        float bezelRadius = Math.max(1f, radius - bezelWidth * 0.5f);
        // Dark outline under the bezel for crisp separation from any wallpaper.
        bezelShadowPaint.setColor(0xCC0B1220);
        bezelShadowPaint.setStrokeWidth(bezelWidth + dp(1.2f));
        canvas.drawCircle(0f, 0f, bezelRadius, bezelShadowPaint);

        canvas.save();
        canvas.rotate((float) Math.toDegrees(glintPhase * 0.25f), 0f, 0f);
        bezelPaint.setShader(bezelShader);
        bezelPaint.setStrokeWidth(bezelWidth);
        bezelPaint.setAlpha(255);
        canvas.drawCircle(0f, 0f, bezelRadius, bezelPaint);
        canvas.restore();

        // Crisp outer rim highlight.
        bezelRimPaint.setColor(0xCCF8FAFC);
        bezelRimPaint.setStrokeWidth(Math.max(dp(0.55f), dp(0.7f)));
        canvas.drawCircle(0f, 0f, radius - bezelRimPaint.getStrokeWidth() * 0.5f, bezelRimPaint);

        // Only two ultra-subtle hairline chromatic glints on specular edges.
        // Never a full rainbow ring.
        float glintAlpha = 0.55f + 0.45f * (0.5f + 0.5f
                * (float) Math.sin(glintPhase * 2.2f));
        float glintStroke = Math.max(dp(0.7f), dp(0.9f));
        glintPaint.setStrokeWidth(glintStroke);

        // Tiny amber fleck on the top-left specular edge.
        glintPaint.setColor(0xFFFB923C);
        glintPaint.setAlpha(clampInt((int) (115f * glintAlpha), 0, 255));
        arcRect.set(-bezelRadius, -bezelRadius, bezelRadius, bezelRadius);
        canvas.drawArc(arcRect, 214f, 14f, false, glintPaint);

        // Tiny cyan fleck on the bottom-right specular edge.
        glintPaint.setColor(0xFF38BDF8);
        glintPaint.setAlpha(clampInt((int) (120f * glintAlpha), 0, 255));
        canvas.drawArc(arcRect, 42f, 13f, false, glintPaint);

        // Alert ring tint (warm, only in SAFETY_ALERT / ERROR states).
        if (alertMix > 0.01f) {
            glintPaint.setColor(0xFFF97316);
            glintPaint.setAlpha(clampInt((int) (190f * alertMix), 0, 255));
            glintPaint.setStrokeWidth(Math.max(dp(1.2f), bezelWidth * 0.55f));
            canvas.drawCircle(0f, 0f, bezelRadius, glintPaint);
        }

        // Layer 4: plump softly rounded-tip 4-point star with soft outer glow.
        float scale = 1f;
        if (isListening) {
            scale += 0.035f + 0.035f * starPulse;
        } else if (isThinking) {
            scale += 0.035f + 0.045f * starPulse;
        } else if (state == State.SAFETY_ALERT || state == State.ERROR) {
            scale += 0.015f + 0.02f * starPulse;
        } else {
            scale += 0.012f * (float) Math.sin(animTime * 1.5f);
        }
        if (doneEnvelope > 0f) {
            scale += 0.20f * doneEnvelope;
        }
        float voiceGlow = isListening ? Math.max(0f, Math.min(1f, inputGlow)) : 0f;
        if (voiceGlow > 0f) {
            scale += 0.045f * voiceGlow;
        }
        float glowPulse = isListening
                ? 0.72f + 0.28f * (0.5f + 0.5f * starPulse)
                : (isThinking ? 0.78f + 0.22f * (0.5f + 0.5f * starPulse) : 0.76f);
        if (voiceGlow > 0f) {
            glowPulse = Math.min(1.55f, glowPulse + 0.42f * voiceGlow);
        }
        if (doneEnvelope > 0f) {
            glowPulse = Math.min(1.5f, glowPulse + 0.55f * doneEnvelope);
        }

        starGlowPaint.setAlpha(clampInt((int) (150f * glowPulse), 0, 255));
        canvas.drawCircle(0f, 0f, starR * 1.65f * scale, starGlowPaint);

        buildStarPath(starR * scale);
        starPaint.setAlpha(255);
        canvas.drawPath(starPath, starPaint);
        starRimPaint.setStrokeWidth(Math.max(dp(0.45f), radius * 0.018f));
        starRimPaint.setColor(0x90FFFFFF);
        starRimPaint.setAlpha(clampInt((int) (110f + 70f * glowPulse), 0, 255));
        canvas.drawPath(starPath, starRimPaint);

        // DONE burst ring ripple radiating outward.
        if (doneProgress >= 0f && doneProgress <= 1f) {
            float eased = 1f - (1f - doneProgress) * (1f - doneProgress);
            float ringR = radius * (0.70f + 0.58f * eased);
            int alpha = clampInt((int) (215f * (1f - doneProgress)), 0, 255);
            doneRingPaint.setColor(0xFFE0F2FE);
            doneRingPaint.setAlpha(alpha);
            doneRingPaint.setStrokeWidth(Math.max(dp(1f),
                    dp(2.2f) * (1f - doneProgress * 0.55f)));
            canvas.drawCircle(0f, 0f, ringR, doneRingPaint);
        }

        canvas.restoreToCount(save);
    }

    private void buildStarPath(float reach) {
        float r = Math.max(0.5f, reach);
        // Plump, softly rounded-tip 4-point star. Control points sit farther out
        // from the centre than a spiky star so the arms feel full and rounded.
        float c = r * 0.34f;
        float round = r * 0.055f;
        starPath.reset();

        // Top tip -> right tip
        starPath.moveTo(0f, -r + round);
        starPath.quadTo(0f, -r, round * 0.7f, -r + round * 0.3f);
        starPath.cubicTo(c * 0.55f, -r * 0.42f, r * 0.42f, -c * 0.55f,
                r - round * 0.3f, -round * 0.7f);
        starPath.quadTo(r, 0f, r - round * 0.3f, round * 0.7f);

        // Right tip -> bottom tip
        starPath.cubicTo(r * 0.42f, c * 0.55f, c * 0.55f, r * 0.42f,
                round * 0.7f, r - round * 0.3f);
        starPath.quadTo(0f, r, -round * 0.7f, r - round * 0.3f);

        // Bottom tip -> left tip
        starPath.cubicTo(-c * 0.55f, r * 0.42f, -r * 0.42f, c * 0.55f,
                -r + round * 0.3f, round * 0.7f);
        starPath.quadTo(-r, 0f, -r + round * 0.3f, -round * 0.7f);

        // Left tip -> top tip
        starPath.cubicTo(-r * 0.42f, -c * 0.55f, -c * 0.55f, -r * 0.42f,
                -round * 0.7f, -r + round * 0.3f);
        starPath.quadTo(0f, -r, 0f, -r + round);
        starPath.close();
    }

    // ---------------------------------------------------------------- helpers

    private static int clampInt(int value, int min, int max) {
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
