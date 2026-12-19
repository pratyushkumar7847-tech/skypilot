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
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.Build;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

/**
 * SkyPilot's flagship Dark Metallic Liquid-Glass 4-Star Orb.
 *
 * A compact circular obsidian-glass orb rendered with plain Android Canvas
 * layers (plus an Android 13+ RuntimeShader AGSL glass highlight when
 * available):
 *   1. soft outer ambient drop shadow,
 *   2. deep obsidian radial metallic-glass body with inner dark vignette,
 *   3. animated iridescent chromatic rim refraction (SweepGradient),
 *   4. crisp top-left glossy crescent + bottom-right blue bounce rim,
 *   5. centered glowing 4-point AI star with chromatic bloom and ice-white core.
 *
 * All seven original states (IDLE, LISTENING, READ_SCREEN, THINKING, DONE,
 * SAFETY_ALERT, ERROR) remain API compatible and animate the rim speed, star
 * pulse, completion ripple and warm alert glow.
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
    private static final int INK_BLUE = 0xFF38BDF8;
    private static final int INK_CYAN = 0xFF67E8F9;
    private static final int INK_AMBER = 0xFFFB923C;
    private static final int INK_LIME = 0xFFD9F99D;
    private static final int INK_COBALT = 0xFF2563EB;
    private static final int INK_GLASS = 0xFF0C1424;

    private static final int[] RIM_COLORS = {
            INK_BLUE, INK_CYAN, INK_AMBER, INK_LIME, INK_COBALT, INK_GLASS, INK_BLUE
    };
    private static final float[] RIM_POSITIONS = {
            0.00f, 0.17f, 0.34f, 0.50f, 0.66f, 0.83f, 1.00f
    };
    private static final int[] ALERT_SWEEP_COLORS = {
            0xFFF97316, 0xFFFDE68A, 0xFFEF4444, 0xFFFB923C, 0xFFF97316
    };
    private static final float[] ALERT_SWEEP_POSITIONS = {
            0.00f, 0.24f, 0.50f, 0.76f, 1.00f
    };

    private static final String GLASS_AGSL =
            "uniform float uRadius;\n"
            + "uniform float uPhase;\n"
            + "uniform float uAlert;\n"
            + "half4 main(float2 fragCoord) {\n"
            + "  float2 p = fragCoord / max(uRadius, 1.0);\n"
            + "  float r = length(p);\n"
            + "  float inside = 1.0 - smoothstep(0.94, 1.0, r);\n"
            + "  float ang = atan(p.y, p.x);\n"
            + "  float band = smoothstep(0.70, 0.92, r) * (1.0 - smoothstep(0.965, 1.0, r));\n"
            + "  float wave = 0.55 + 0.45 * sin(ang * 3.0 + uPhase * 2.0);\n"
            + "  float cr = 0.5 + 0.5 * cos(ang + uPhase);\n"
            + "  float cg = 0.5 + 0.5 * cos(ang + uPhase + 2.094);\n"
            + "  float cb = 0.5 + 0.5 * cos(ang + uPhase + 4.188);\n"
            + "  float3 irid = float3(cr, cg, cb);\n"
            + "  float3 warm = float3(1.0, 0.45, 0.16);\n"
            + "  float3 cool = float3(0.95, 0.25, 0.22);\n"
            + "  float3 rimTint = mix(irid, mix(warm, cool, clamp(uAlert * 1.1 - 0.35, 0.0, 1.0)), uAlert);\n"
            + "  float rimGlow = band * (0.34 + 0.22 * wave);\n"
            + "  float crescent = (1.0 - smoothstep(0.12, 0.62, length(p - float2(-0.36, -0.42)))) * inside * 0.26;\n"
            + "  float pearl = (1.0 - smoothstep(0.0, 0.20, length(p - float2(-0.42, -0.47)))) * inside * 0.34;\n"
            + "  float sheen = (1.0 - smoothstep(0.15, 0.72, length(p - float2(-0.25, -0.32)))) * inside * 0.07;\n"
            + "  float whiteMix = clamp(crescent + pearl + sheen, 0.0, 1.0);\n"
            + "  float3 col = mix(rimTint, float3(1.0, 1.0, 1.0), whiteMix);\n"
            + "  float alpha = clamp(rimGlow + whiteMix, 0.0, 0.82) * inside;\n"
            + "  return half4(col * alpha, alpha);\n"
            + "}\n";

    private State state = State.IDLE;

    // Continuous frame loop (pauses when hidden/detached/screen off).
    private ValueAnimator frameAnimator;
    private boolean loopRunning = false;
    private boolean screenInteractive = true;
    private long lastFrameMs = 0L;
    private float animTime = 0f;
    private float rimPhase = 0f;
    private float rimSpeed = (float) (Math.PI * 2.0 / 12.0);
    private float alertMix = 0f;
    private float doneStartTime = -10f;
    private ValueAnimator autoReturnAnimator;

    private float radius = 0f;

    private final Path orbPath = new Path();
    private final Path starPath = new Path();
    private final RectF arcRect = new RectF();

    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint alertPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint alertGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bouncePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glassOverlayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starBloomBluePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starBloomAmberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint doneRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Shader rimShader;
    private Shader alertSweepShader;
    private Shader alertGlowAmberShader;
    private Shader alertGlowCrimsonShader;
    private Shader specularFadeShader;
    private Shader glassFallbackShader;
    private Shader glassAgslShader;
    private boolean glassAgslTried = false;
    private boolean glassAgslReady = false;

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
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeCap(Paint.Cap.ROUND);
        rimGlowPaint.setStyle(Paint.Style.STROKE);
        rimGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        alertPaint.setStyle(Paint.Style.STROKE);
        alertPaint.setStrokeCap(Paint.Cap.ROUND);
        alertGlowPaint.setStyle(Paint.Style.STROKE);
        alertGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        highlightPaint.setStyle(Paint.Style.STROKE);
        highlightPaint.setStrokeCap(Paint.Cap.ROUND);
        bouncePaint.setStyle(Paint.Style.STROKE);
        bouncePaint.setStrokeCap(Paint.Cap.ROUND);
        glassOverlayPaint.setStyle(Paint.Style.FILL);
        starBloomBluePaint.setStyle(Paint.Style.FILL);
        starBloomAmberPaint.setStyle(Paint.Style.FILL);
        starCorePaint.setStyle(Paint.Style.FILL);
        starEdgePaint.setStyle(Paint.Style.STROKE);
        starEdgePaint.setStrokeJoin(Paint.Join.ROUND);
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
            if (newState == State.DONE || newState == State.ERROR) {
                if (newState == State.DONE) {
                    doneStartTime = animTime;
                }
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
        rimSpeed += (targetSpeed - rimSpeed) * Math.min(1f, dt * 5f);
        rimPhase += dt * rimSpeed;
        if (rimPhase > (float) (Math.PI * 2.0)) {
            rimPhase -= (float) (Math.PI * 2.0);
        }
        float targetAlert = (state == State.SAFETY_ALERT || state == State.ERROR) ? 1f : 0f;
        alertMix += (targetAlert - alertMix) * Math.min(1f, dt * 7f);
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
        // leaving room for the ambient shadow and chromatic outer glow.
        radius = half * 0.80f;
        orbPath.reset();
        orbPath.addCircle(0f, 0f, radius, Path.Direction.CW);
        buildShaders();
    }

    private void buildShaders() {
        if (radius <= 0f) {
            return;
        }
        // Layer 1: soft diffused dark ambient drop shadow beneath the sphere.
        shadowPaint.setShader(new RadialGradient(
                0f, 0f, radius * 1.12f,
                new int[]{0x99000000, 0x66000000, 0x00000000},
                new float[]{0.00f, 0.58f, 1.00f}, Shader.TileMode.CLAMP));

        // Layer 2: deep obsidian metallic glass body, off-center top-left light.
        bodyPaint.setShader(new RadialGradient(
                -radius * 0.30f, -radius * 0.34f, radius * 1.72f,
                new int[]{0xFF222938, 0xFF111622, 0xFF070A10},
                new float[]{0.00f, 0.54f, 1.00f}, Shader.TileMode.CLAMP));

        vignettePaint.setShader(new RadialGradient(
                0f, 0f, radius,
                new int[]{0x00000000, 0x22000000, 0x73000000},
                new float[]{0.46f, 0.78f, 1.00f}, Shader.TileMode.CLAMP));

        // Layer 3: iridescent chromatic rim refraction.
        rimShader = new SweepGradient(0f, 0f, RIM_COLORS, RIM_POSITIONS);
        alertSweepShader = new SweepGradient(0f, 0f,
                ALERT_SWEEP_COLORS, ALERT_SWEEP_POSITIONS);
        alertGlowAmberShader = new RadialGradient(
                0f, 0f, radius * 1.30f,
                new int[]{0x88F97316, 0x33FB923C, 0x00000000},
                new float[]{0.62f, 0.84f, 1.00f}, Shader.TileMode.CLAMP);
        alertGlowCrimsonShader = new RadialGradient(
                0f, 0f, radius * 1.30f,
                new int[]{0x88EF4444, 0x33F97316, 0x00000000},
                new float[]{0.62f, 0.84f, 1.00f}, Shader.TileMode.CLAMP);

        // Layer 4: white top-left glossy fade (#FFFFFF 65% -> 0%).
        specularFadeShader = new LinearGradient(
                0f, -radius * 0.95f, 0f, radius * 0.10f,
                new int[]{0xA6FFFFFF, 0x4DFFFFFF, 0x00FFFFFF},
                new float[]{0.00f, 0.55f, 1.00f}, Shader.TileMode.CLAMP);

        // Near-identical Canvas fallback for the AGSL chromatic glass highlight.
        glassFallbackShader = new RadialGradient(
                -radius * 0.34f, -radius * 0.40f, radius * 1.30f,
                new int[]{0x59FFFFFF, 0x2EFFFFFF, 0x14BAE6FD,
                        0x16FB923C, 0x00FFFFFF},
                new float[]{0.00f, 0.30f, 0.58f, 0.80f, 1.00f},
                Shader.TileMode.CLAMP);

        // Layer 5: dual chromatic bloom + white-to-ice-blue star core.
        float starR = radius * 0.56f;
        starBloomBluePaint.setShader(new RadialGradient(
                -radius * 0.04f, -radius * 0.04f, starR * 1.55f,
                new int[]{0xAA38BDF8, 0x5538BDF8, 0x002563EB},
                new float[]{0.00f, 0.50f, 1.00f}, Shader.TileMode.CLAMP));
        starBloomAmberPaint.setShader(new RadialGradient(
                radius * 0.05f, radius * 0.05f, starR * 1.45f,
                new int[]{0x88FB923C, 0x44FB923C, 0x00FB923C},
                new float[]{0.00f, 0.50f, 1.00f}, Shader.TileMode.CLAMP));
        starCorePaint.setShader(new RadialGradient(
                0f, 0f, starR * 1.02f,
                new int[]{0xFFFFFFFF, 0xFFE0F2FE, 0xFFBAE6FD},
                new float[]{0.00f, 0.48f, 1.00f}, Shader.TileMode.CLAMP));
        starEdgePaint.setColor(0xD8FFFFFF);

        ensureAgslGlass();
    }

    private void ensureAgslGlass() {
        if (glassAgslReady || glassAgslTried) {
            return;
        }
        glassAgslTried = true;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        try {
            glassAgslShader = Api33Glass.create(GLASS_AGSL);
            glassAgslReady = glassAgslShader != null;
        } catch (Throwable ignored) {
            glassAgslShader = null;
            glassAgslReady = false;
        }
    }

    // --------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (radius <= 0f) {
            return;
        }
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float starR = radius * 0.56f;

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

        // Outer warm alert aura (sits behind the glass, visible on any app).
        if (alertMix > 0.01f) {
            alertGlowPaint.setShader(state == State.ERROR
                    ? alertGlowCrimsonShader : alertGlowAmberShader);
            alertGlowPaint.setAlpha(clampInt((int) (185f * alertMix), 0, 255));
            canvas.drawCircle(0f, 0f, radius * 1.30f, alertGlowPaint);
        }

        // Layer 1: outer ambient drop shadow.
        canvas.save();
        canvas.translate(0f, radius * 0.075f);
        shadowPaint.setAlpha(210);
        canvas.drawCircle(0f, 0f, radius * 1.12f, shadowPaint);
        canvas.restore();

        // Layer 2: dark metallic glass sphere.
        bodyPaint.setAlpha(255);
        canvas.drawPath(orbPath, bodyPaint);
        canvas.save();
        canvas.clipPath(orbPath);
        vignettePaint.setAlpha(255);
        canvas.drawCircle(0f, 0f, radius, vignettePaint);

        // Layer 3: animated iridescent chromatic rim refraction (inset bevel).
        float rimStroke = Math.min(dp(2.5f), radius * 0.14f);
        float rimRadius = radius - rimStroke * 0.72f;
        rimGlowPaint.setShader(rimShader);
        rimGlowPaint.setStrokeWidth(rimStroke * 2.55f);
        rimGlowPaint.setAlpha(clampInt((int) (54f + 26f * Math.max(0f, starPulse)), 0, 255));
        canvas.save();
        canvas.rotate((float) Math.toDegrees(rimPhase), 0f, 0f);
        canvas.drawCircle(0f, 0f, rimRadius, rimGlowPaint);
        rimPaint.setShader(rimShader);
        rimPaint.setStrokeWidth(rimStroke);
        rimPaint.setAlpha(240);
        canvas.drawCircle(0f, 0f, rimRadius, rimPaint);
        canvas.restore();

        // Warm amber / crimson alert rim glow over the glass bevel.
        if (alertMix > 0.01f) {
            float alertStroke = Math.min(dp(2.8f), radius * 0.16f);
            alertGlowPaint.setShader(alertSweepShader);
            alertGlowPaint.setStrokeWidth(alertStroke * 2.8f);
            alertGlowPaint.setAlpha(clampInt((int) (120f * alertMix), 0, 255));
            canvas.save();
            canvas.rotate((float) Math.toDegrees(rimPhase * 0.82f), 0f, 0f);
            canvas.drawCircle(0f, 0f, rimRadius, alertGlowPaint);
            alertPaint.setShader(alertSweepShader);
            alertPaint.setStrokeWidth(alertStroke);
            alertPaint.setAlpha(clampInt((int) (250f * alertMix), 0, 255));
            canvas.drawCircle(0f, 0f, rimRadius, alertPaint);
            canvas.restore();
        }

        // Layer 4: crisp top-left specular crescent + bottom-right bounce rim.
        highlightPaint.setShader(specularFadeShader);
        highlightPaint.setStrokeWidth(Math.max(dp(1.4f), radius * 0.115f));
        float inset = highlightPaint.getStrokeWidth() * 0.55f;
        arcRect.set(-radius + inset, -radius + inset, radius - inset, radius - inset);
        highlightPaint.setAlpha(255);
        canvas.drawArc(arcRect, 198f, 58f, false, highlightPaint);

        bouncePaint.setColor(0xFF93C5FD);
        bouncePaint.setAlpha(89); // 35% alpha
        bouncePaint.setStrokeWidth(Math.max(dp(0.9f), radius * 0.045f));
        float bInset = bouncePaint.getStrokeWidth() * 0.60f;
        arcRect.set(-radius + bInset, -radius + bInset,
                radius - bInset, radius - bInset);
        canvas.drawArc(arcRect, 18f, 72f, false, bouncePaint);

        // Android 13+ AGSL RuntimeShader glass highlight, or Canvas fallback.
        if (glassAgslReady && glassAgslShader != null
                && updateAgslGlass(radius, rimPhase, alertMix)) {
            glassOverlayPaint.setShader(glassAgslShader);
            glassOverlayPaint.setAlpha(255);
            canvas.drawCircle(0f, 0f, radius, glassOverlayPaint);
        } else {
            glassOverlayPaint.setShader(glassFallbackShader);
            glassOverlayPaint.setAlpha(clampInt((int) (168f + 28f * doneEnvelope), 0, 255));
            canvas.drawCircle(0f, 0f, radius, glassOverlayPaint);
        }
        canvas.restore(); // end orb clip

        // Layer 5: centered glowing 4-point AI star.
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
            scale += 0.28f * doneEnvelope;
        }
        float glowPulse = isListening
                ? 0.72f + 0.28f * (0.5f + 0.5f * starPulse)
                : (isThinking ? 0.78f + 0.22f * (0.5f + 0.5f * starPulse) : 0.76f);
        if (doneEnvelope > 0f) {
            glowPulse = Math.min(1.6f, glowPulse + 0.75f * doneEnvelope);
        }

        int bloomAlpha = clampInt((int) (195f * glowPulse), 0, 255);
        starBloomBluePaint.setAlpha(bloomAlpha);
        canvas.drawCircle(0f, 0f, starR * 1.62f, starBloomBluePaint);
        starBloomAmberPaint.setAlpha(clampInt((int) (150f * glowPulse), 0, 255));
        canvas.drawCircle(0f, 0f, starR * 1.52f, starBloomAmberPaint);

        buildStarPath(starR * scale);
        starCorePaint.setAlpha(255);
        canvas.drawPath(starPath, starCorePaint);
        starEdgePaint.setStrokeWidth(Math.max(dp(0.55f), radius * 0.025f));
        starEdgePaint.setAlpha(clampInt((int) (150f + 80f * glowPulse), 0, 255));
        canvas.drawPath(starPath, starEdgePaint);
        if (doneEnvelope > 0.02f) {
            starEdgePaint.setStrokeWidth(Math.max(dp(1f), radius * 0.05f));
            starEdgePaint.setColor(0xFFE0F2FE);
            starEdgePaint.setAlpha(clampInt((int) (210f * doneEnvelope), 0, 255));
            canvas.drawPath(starPath, starEdgePaint);
        }

        // DONE burst ring ripple radiating outward.
        if (doneProgress >= 0f && doneProgress <= 1f) {
            float eased = 1f - (1f - doneProgress) * (1f - doneProgress);
            float ringR = radius * (0.72f + 0.62f * eased);
            int alpha = clampInt((int) (225f * (1f - doneProgress)), 0, 255);
            doneRingPaint.setColor(doneProgress < 0.45f ? 0xFFE0F2FE : 0xFF67E8F9);
            doneRingPaint.setAlpha(alpha);
            doneRingPaint.setStrokeWidth(Math.max(dp(1f),
                    dp(2.4f) * (1f - doneProgress * 0.55f)));
            canvas.drawCircle(0f, 0f, ringR, doneRingPaint);
            doneRingPaint.setAlpha(clampInt(alpha / 3, 0, 255));
            doneRingPaint.setStrokeWidth(dp(5f) * (1f - doneProgress * 0.5f));
            canvas.drawCircle(0f, 0f, ringR, doneRingPaint);
        }

        canvas.restoreToCount(save);
    }

    private void buildStarPath(float reach) {
        float r = Math.max(0.5f, reach);
        float c = r * 0.16f;
        starPath.reset();
        starPath.moveTo(0f, -r);
        starPath.cubicTo(0f, -c, c, 0f, r, 0f);
        starPath.cubicTo(c, 0f, 0f, c, 0f, r);
        starPath.cubicTo(0f, c, -c, 0f, -r, 0f);
        starPath.cubicTo(-c, 0f, 0f, -c, 0f, -r);
        starPath.close();
    }

    private boolean updateAgslGlass(float r, float phase, float alert) {
        if (!glassAgslReady || glassAgslShader == null) {
            return false;
        }
        try {
            Api33Glass.update(glassAgslShader, r, phase, alert);
            return true;
        } catch (Throwable ignored) {
            glassAgslReady = false;
            return false;
        }
    }

    /**
     * Isolates the Android 13+ RuntimeShader reference so the class loads and
     * runs unchanged on older Android versions with the Canvas fallback.
     */
    private static final class Api33Glass {
        static Shader create(String agsl) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                return null;
            }
            RuntimeShader shader = new RuntimeShader(agsl);
            shader.setFloatUniform("uRadius", 1f);
            shader.setFloatUniform("uPhase", 0f);
            shader.setFloatUniform("uAlert", 0f);
            return shader;
        }

        static void update(Shader shader, float radius, float phase, float alert) {
            if (!(shader instanceof RuntimeShader)) {
                return;
            }
            RuntimeShader rs = (RuntimeShader) shader;
            rs.setFloatUniform("uRadius", radius);
            rs.setFloatUniform("uPhase", phase);
            rs.setFloatUniform("uAlert", alert);
        }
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
