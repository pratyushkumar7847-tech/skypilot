package com.freefall.mobile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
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
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

/**
 * SkyPilot's living jelly blob mascot.
 *
 * Plain Android Canvas + cubic-Bezier organic Path morphing, LinearGradient /
 * RadialGradient fills, ArgbEvaluator palette transitions and ValueAnimator
 * driven state morphs. No third-party libraries.
 *
 * Seven live states: IDLE, LISTENING, READ_SCREEN, THINKING, DONE,
 * SAFETY_ALERT and ERROR. The continuous 60fps loop pauses automatically when
 * the view is detached, hidden, stopped or the screen is off.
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

    private static final int STATE_MORPH_MS = 480;
    private static final long AUTO_RETURN_MS = 1800L;
    private static final int POINT_COUNT = 14;

    private static final int[][] PALETTES = {
            // IDLE: soft sky-blue -> periwinkle
            {0xFF5CA8FF, 0xFF6D91FF, 0xFF7E7BFF},
            // LISTENING: aqua-blue -> ghost blue
            {0xFF3AC8FF, 0xFF53A2FF, 0xFF6C7CFF},
            // READ_SCREEN: blue -> violet
            {0xFF5A8BFF, 0xFF8081FF, 0xFFA678FF},
            // THINKING: pink -> orange/peach
            {0xFFFF78B4, 0xFFFF8E88, 0xFFFFA45C},
            // DONE: sparkling blue -> lavender
            {0xFF5CB8FF, 0xFF75AAFF, 0xFF8F9DFF},
            // SAFETY_ALERT: coral pink -> orange -> yellow
            {0xFFFF5E7E, 0xFFFF9A44, 0xFFFFD55E},
            // ERROR: electric blue -> indigo
            {0xFF3B7BFF, 0xFF4B6BFF, 0xFF5B5BFF}
    };

    /** Numeric look of a state; every field is interpolated during a morph. */
    private static final class Look {
        float rx = 0.98f;
        float ry = 0.96f;
        float wobble = 0.055f;
        float wobbleRate = 1.0f;
        float breathe = 0.035f;
        float breatheRate = 1.7f;
        float bob = 0.025f;
        float bobRate = 1.5f;
        float tilt = 0.0f;
        float spiky = 0.0f;
        float flame = 0.0f;
        float ghost = 0.0f;
        float glow = 0.15f;
        float eyeW = 0.072f;
        float eyeH = 0.185f;
        float eyeX = 0.195f;
        float eyeY = 0.0f;
        float eyeTilt = 0.0f;
        float eyeCross = 0.0f;
        float happyEye = 0.0f;
        float blink = 1.0f;
        float magnifier = 0.0f;
        float sideMarks = 0.0f;
        float questions = 0.0f;
        float doneSparkles = 0.0f;
        float idleSparkles = 1.0f;
        float alertMark = 0.0f;
        float lightning = 0.0f;

        void copyFrom(Look o) {
            rx = o.rx;
            ry = o.ry;
            wobble = o.wobble;
            wobbleRate = o.wobbleRate;
            breathe = o.breathe;
            breatheRate = o.breatheRate;
            bob = o.bob;
            bobRate = o.bobRate;
            tilt = o.tilt;
            spiky = o.spiky;
            flame = o.flame;
            ghost = o.ghost;
            glow = o.glow;
            eyeW = o.eyeW;
            eyeH = o.eyeH;
            eyeX = o.eyeX;
            eyeY = o.eyeY;
            eyeTilt = o.eyeTilt;
            eyeCross = o.eyeCross;
            happyEye = o.happyEye;
            blink = o.blink;
            magnifier = o.magnifier;
            sideMarks = o.sideMarks;
            questions = o.questions;
            doneSparkles = o.doneSparkles;
            idleSparkles = o.idleSparkles;
            alertMark = o.alertMark;
            lightning = o.lightning;
        }

        void lerp(Look a, Look b, float t) {
            rx = mix(a.rx, b.rx, t);
            ry = mix(a.ry, b.ry, t);
            wobble = mix(a.wobble, b.wobble, t);
            wobbleRate = mix(a.wobbleRate, b.wobbleRate, t);
            breathe = mix(a.breathe, b.breathe, t);
            breatheRate = mix(a.breatheRate, b.breatheRate, t);
            bob = mix(a.bob, b.bob, t);
            bobRate = mix(a.bobRate, b.bobRate, t);
            tilt = mix(a.tilt, b.tilt, t);
            spiky = mix(a.spiky, b.spiky, t);
            flame = mix(a.flame, b.flame, t);
            ghost = mix(a.ghost, b.ghost, t);
            glow = mix(a.glow, b.glow, t);
            eyeW = mix(a.eyeW, b.eyeW, t);
            eyeH = mix(a.eyeH, b.eyeH, t);
            eyeX = mix(a.eyeX, b.eyeX, t);
            eyeY = mix(a.eyeY, b.eyeY, t);
            eyeTilt = mix(a.eyeTilt, b.eyeTilt, t);
            eyeCross = mix(a.eyeCross, b.eyeCross, t);
            happyEye = mix(a.happyEye, b.happyEye, t);
            blink = mix(a.blink, b.blink, t);
            magnifier = mix(a.magnifier, b.magnifier, t);
            sideMarks = mix(a.sideMarks, b.sideMarks, t);
            questions = mix(a.questions, b.questions, t);
            doneSparkles = mix(a.doneSparkles, b.doneSparkles, t);
            idleSparkles = mix(a.idleSparkles, b.idleSparkles, t);
            alertMark = mix(a.alertMark, b.alertMark, t);
            lightning = mix(a.lightning, b.lightning, t);
        }

        private static float mix(float a, float b, float t) {
            return a + (b - a) * t;
        }
    }

    private static final Look[] LOOKS = buildLooks();

    private static Look[] buildLooks() {
        Look[] looks = new Look[State.values().length];

        // IDLE: gentle breathing wobble, vertical pill eyes, tiny sparkles.
        looks[State.IDLE.ordinal()] = new Look();

        // LISTENING: taller fluid ghost blob, brighter glow, wider eyes, pulse.
        Look listening = new Look();
        listening.rx = 0.90f;
        listening.ry = 1.10f;
        listening.wobble = 0.066f;
        listening.wobbleRate = 1.35f;
        listening.breathe = 0.070f;
        listening.breatheRate = 3.4f;
        listening.bob = 0.032f;
        listening.bobRate = 1.9f;
        listening.ghost = 0.65f;
        listening.glow = 0.95f;
        listening.eyeW = 0.098f;
        listening.eyeH = 0.195f;
        listening.eyeX = 0.190f;
        listening.eyeY = -0.025f;
        listening.blink = 0.0f;
        listening.idleSparkles = 0.0f;
        listening.sideMarks = 1.0f;
        looks[State.LISTENING.ordinal()] = listening;

        // READ_SCREEN: blue-violet jelly bobbing with a tiny magnifier.
        Look read = new Look();
        read.rx = 0.99f;
        read.ry = 0.95f;
        read.wobble = 0.042f;
        read.wobbleRate = 1.0f;
        read.breathe = 0.030f;
        read.breatheRate = 1.5f;
        read.bob = 0.050f;
        read.bobRate = 2.2f;
        read.glow = 0.28f;
        read.eyeY = 0.015f;
        read.blink = 0.0f;
        read.idleSparkles = 0.0f;
        read.magnifier = 1.0f;
        looks[State.READ_SCREEN.ordinal()] = read;

        // THINKING: pink-orange morphing blob, tilted curious eyes, "?" drift.
        Look thinking = new Look();
        thinking.rx = 0.95f;
        thinking.ry = 0.99f;
        thinking.wobble = 0.078f;
        thinking.wobbleRate = 1.9f;
        thinking.breathe = 0.050f;
        thinking.breatheRate = 2.7f;
        thinking.bob = 0.032f;
        thinking.bobRate = 2.4f;
        thinking.tilt = -0.07f;
        thinking.glow = 0.38f;
        thinking.eyeW = 0.070f;
        thinking.eyeH = 0.178f;
        thinking.eyeY = -0.015f;
        thinking.eyeTilt = -16.0f;
        thinking.blink = 0.0f;
        thinking.idleSparkles = 0.0f;
        thinking.questions = 1.0f;
        looks[State.THINKING.ordinal()] = thinking;

        // DONE: chipper bobbing blob, happy curved "^ ^" eyes + 3 sparkles.
        Look done = new Look();
        done.rx = 1.0f;
        done.ry = 0.99f;
        done.wobble = 0.060f;
        done.wobbleRate = 1.65f;
        done.breathe = 0.045f;
        done.breatheRate = 2.5f;
        done.bob = 0.050f;
        done.bobRate = 3.0f;
        done.glow = 0.48f;
        done.happyEye = 1.0f;
        done.eyeW = 0.075f;
        done.eyeH = 0.168f;
        done.eyeX = 0.205f;
        done.eyeY = 0.0f;
        done.blink = 0.0f;
        done.idleSparkles = 0.0f;
        done.doneSparkles = 1.0f;
        looks[State.DONE.ordinal()] = done;

        // SAFETY_ALERT: stretched flame blob, alert eyes + floating "!".
        Look alert = new Look();
        alert.rx = 0.90f;
        alert.ry = 0.98f;
        alert.wobble = 0.050f;
        alert.wobbleRate = 1.8f;
        alert.breathe = 0.040f;
        alert.breatheRate = 3.0f;
        alert.bob = 0.025f;
        alert.bobRate = 2.5f;
        alert.flame = 1.0f;
        alert.glow = 0.62f;
        alert.eyeW = 0.086f;
        alert.eyeH = 0.230f;
        alert.eyeX = 0.190f;
        alert.eyeY = -0.035f;
        alert.blink = 0.0f;
        alert.idleSparkles = 0.0f;
        alert.alertMark = 1.0f;
        looks[State.SAFETY_ALERT.ordinal()] = alert;

        // ERROR: slightly spiky electric blob, angled eyes, 2 lightning ticks.
        Look error = new Look();
        error.rx = 0.97f;
        error.ry = 0.95f;
        error.wobble = 0.035f;
        error.wobbleRate = 1.5f;
        error.breathe = 0.030f;
        error.breatheRate = 2.2f;
        error.bob = 0.020f;
        error.bobRate = 2.0f;
        error.spiky = 1.0f;
        error.glow = 0.35f;
        error.eyeW = 0.075f;
        error.eyeH = 0.188f;
        error.eyeCross = 22.0f;
        error.blink = 0.0f;
        error.idleSparkles = 0.0f;
        error.lightning = 1.0f;
        looks[State.ERROR.ordinal()] = error;

        return looks;
    }

    private final ArgbEvaluator argbEvaluator = new ArgbEvaluator();

    private State state = State.IDLE;
    private final Look currentLook = new Look();
    private final Look fromLook = new Look();
    private Look toLook = LOOKS[State.IDLE.ordinal()];
    private final int[] currentColors = new int[3];
    private final int[] fromColors = new int[3];
    private int[] toColors = PALETTES[State.IDLE.ordinal()];
    private float transitionT = 1.0f;
    private ValueAnimator transitionAnimator;
    private ValueAnimator autoReturnAnimator;

    // Continuous frame loop (pauses when hidden/detached/screen off).
    private ValueAnimator frameAnimator;
    private boolean loopRunning = false;
    private boolean screenInteractive = true;
    private long lastFrameMs = 0L;
    private float animTime = 0f;
    private float wobblePhase = 0f;
    private float bobPhase = 0f;
    private float breathePhase = 0f;

    // Geometry / paints (reused, no per-frame allocations).
    private float radius = 0f;
    private final Path bodyPath = new Path();
    private final Path eyePath = new Path();
    private final Path sparklePath = new Path();
    private final Path boltPath = new Path();
    private final RectF shapeRect = new RectF();
    private final float[] pointX = new float[POINT_COUNT];
    private final float[] pointY = new float[POINT_COUNT];

    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillAuraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eyePathPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint featurePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparklePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Shader bodyShader;
    private Shader haloShader;
    private Shader rimShader;
    private Shader innerGlowShader;
    private Shader streakShader;
    private Shader pearlShader;
    private boolean paletteDirty = true;
    private int builtColor0;
    private int builtColor1;
    private int builtColor2;
    private boolean paletteBuilt = false;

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
        currentLook.copyFrom(LOOKS[State.IDLE.ordinal()]);
        fromLook.copyFrom(currentLook);
        System.arraycopy(PALETTES[State.IDLE.ordinal()], 0, currentColors, 0, 3);
        System.arraycopy(currentColors, 0, fromColors, 0, 3);
        toLook = LOOKS[State.IDLE.ordinal()];
        toColors = PALETTES[State.IDLE.ordinal()];

        bodyPaint.setStyle(Paint.Style.FILL);
        haloPaint.setStyle(Paint.Style.FILL);
        highlightPaint.setStyle(Paint.Style.FILL);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(Math.max(1f, dp(0.8f)));
        outlinePaint.setColor(0x38FFFFFF);
        pillPaint.setStyle(Paint.Style.FILL);
        pillAuraPaint.setStyle(Paint.Style.FILL);
        eyePathPaint.setStyle(Paint.Style.FILL);
        featurePaint.setStrokeCap(Paint.Cap.ROUND);
        featurePaint.setStrokeJoin(Paint.Join.ROUND);
        sparklePaint.setStyle(Paint.Style.FILL);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setStyle(Paint.Style.FILL);
        glyphStrokePaint.setTypeface(Typeface.DEFAULT_BOLD);
        glyphStrokePaint.setTextAlign(Paint.Align.CENTER);
        glyphStrokePaint.setStyle(Paint.Style.STROKE);
        glyphStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        glyphStrokePaint.setStrokeCap(Paint.Cap.ROUND);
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
                scheduleAutoReturn(newState);
            }
            return;
        }
        cancelAutoReturn();
        state = newState;

        if (transitionAnimator != null) {
            ValueAnimator old = transitionAnimator;
            transitionAnimator = null;
            old.cancel();
        }

        // Snapshot whatever is on screen right now so an interrupted morph
        // continues smoothly from its current shape and colors.
        fromLook.copyFrom(currentLook);
        System.arraycopy(currentColors, 0, fromColors, 0, 3);
        toLook = LOOKS[newState.ordinal()];
        toColors = PALETTES[newState.ordinal()];
        transitionT = 0f;

        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(STATE_MORPH_MS);
        anim.setInterpolator(new AccelerateDecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                transitionT = (Float) animation.getAnimatedValue();
                applyTransition();
                invalidate();
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (transitionAnimator == animation) {
                    transitionT = 1f;
                    applyTransition();
                    transitionAnimator = null;
                    invalidate();
                }
            }
        });
        transitionAnimator = anim;
        anim.start();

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

    /** Lets the host pause the 60fps loop while the display is off. */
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
        if (transitionAnimator != null) {
            ValueAnimator old = transitionAnimator;
            transitionAnimator = null;
            old.cancel();
        }
        transitionT = 1f;
        applyTransition();
    }

    // -------------------------------------------------------- state / palettes

    private void applyTransition() {
        currentLook.lerp(fromLook, toLook, transitionT);
        for (int i = 0; i < 3; i++) {
            Object value = argbEvaluator.evaluate(transitionT, fromColors[i], toColors[i]);
            currentColors[i] = ((Integer) value).intValue();
        }
        paletteDirty = true;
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

    // ------------------------------------------------------------ frame loop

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
        wobblePhase += dt * currentLook.wobbleRate * 2.0f;
        bobPhase += dt * currentLook.bobRate * 1.8f;
        breathePhase += dt * currentLook.breatheRate;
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
        if (transitionAnimator != null) {
            ValueAnimator old = transitionAnimator;
            transitionAnimator = null;
            old.cancel();
        }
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
        radius = half * 0.72f;
        buildStaticShaders();
        paletteDirty = true;
    }

    private void buildStaticShaders() {
        if (radius <= 0f) {
            return;
        }
        innerGlowShader = new RadialGradient(
                0f, 0f, radius * 1.02f,
                new int[]{0x66FFFFFF, 0x24FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        // Radial gradient drawn inside a 2.8x horizontal scale for the streak.
        streakShader = new RadialGradient(
                0f, 0f, radius * 0.115f,
                new int[]{0xD8FFFFFF, 0x66FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        pearlShader = new RadialGradient(
                0f, 0f, radius * 0.14f,
                new int[]{0xF2FFFFFF, 0x66FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
    }

    private void ensurePaletteShaders() {
        if (radius <= 0f) {
            return;
        }
        if (!paletteDirty && paletteBuilt
                && builtColor0 == currentColors[0]
                && builtColor1 == currentColors[1]
                && builtColor2 == currentColors[2]) {
            return;
        }
        builtColor0 = currentColors[0];
        builtColor1 = currentColors[1];
        builtColor2 = currentColors[2];
        paletteBuilt = true;
        paletteDirty = false;

        bodyShader = new LinearGradient(
                -radius * 0.85f, -radius * 0.95f,
                radius * 0.85f, radius * 0.95f,
                currentColors, null, Shader.TileMode.CLAMP);
        haloShader = new RadialGradient(
                0f, 0f, radius * 1.38f,
                new int[]{
                        withAlpha(currentColors[0], 255),
                        withAlpha(currentColors[1], 200),
                        withAlpha(currentColors[2], 0)
                },
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        int brightEnd = lighten(currentColors[2], 0.45f);
        rimShader = new RadialGradient(
                radius * 0.30f, radius * 0.42f, radius * 0.98f,
                new int[]{withAlpha(brightEnd, 140), withAlpha(currentColors[2], 36), 0},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (radius <= 0f) {
            return;
        }
        ensurePaletteShaders();
        Look look = currentLook;

        float bobY = (float) Math.sin(bobPhase) * look.bob * radius;
        float shiftX = -look.alertMark * radius * 0.10f;
        int save = canvas.save();
        canvas.translate(getWidth() * 0.5f + shiftX, getHeight() * 0.5f + bobY);

        drawHalo(canvas, look);

        buildBodyPath(look);
        bodyPaint.setShader(bodyShader);
        bodyPaint.setAlpha(255);
        canvas.drawPath(bodyPath, bodyPaint);

        int clip = canvas.save();
        canvas.clipPath(bodyPath);
        drawInnerHighlights(canvas);
        canvas.restoreToCount(clip);

        canvas.drawPath(bodyPath, outlinePaint);

        drawEyes(canvas, look);
        drawAccessories(canvas, look);

        canvas.restoreToCount(save);
    }

    private void drawHalo(Canvas canvas, Look look) {
        haloPaint.setShader(haloShader);
        haloPaint.setAlpha(clampInt((int) (88 + look.glow * 125f), 0, 255));
        canvas.drawCircle(0f, 0f, radius * 1.38f, haloPaint);
        if (look.glow > 0.10f) {
            haloPaint.setAlpha(clampInt((int) (look.glow * 82f), 0, 255));
            canvas.drawCircle(0f, 0f, radius * 1.38f, haloPaint);
        }
    }

    private void buildBodyPath(Look look) {
        final float n = POINT_COUNT;
        final float twoPi = (float) (Math.PI * 2.0);
        float tilt = look.tilt;
        float cosTilt = (float) Math.cos(tilt);
        float sinTilt = (float) Math.sin(tilt);
        float breathe = 1f + look.breathe * (float) Math.sin(breathePhase);

        for (int i = 0; i < POINT_COUNT; i++) {
            float theta = (float) (-Math.PI / 2.0 + i * twoPi / n);
            float cos = (float) Math.cos(theta);
            float sin = (float) Math.sin(theta);

            float organ =
                    (float) (Math.sin(theta * 3f + wobblePhase) * 0.50
                            + Math.sin(theta * 2f - wobblePhase * 0.72f + 1.3) * 0.32
                            + Math.sin(theta * 5f + wobblePhase * 1.55f) * 0.18);
            float radial = 1f + look.wobble * organ;
            if (look.spiky > 0.01f) {
                float spike = (i % 2 == 0) ? 1f : -0.55f;
                float flutter = 0.75f + 0.25f * (float) Math.sin(wobblePhase * 1.4f + i * 0.9f);
                radial += look.spiky * 0.17f * spike * flutter;
            }

            float px = cos * look.rx * radial * breathe;
            float py = sin * look.ry * radial * breathe;

            // Taller fluid ghost blob: wavy bottom lobes.
            if (look.ghost > 0.01f) {
                float bottom = Math.max(0f, py);
                px += look.ghost * 0.075f * bottom
                        * (float) Math.sin(theta * 5f + wobblePhase * 2.0f);
                py += look.ghost * 0.045f * bottom
                        * (float) Math.cos(theta * 4f + wobblePhase * 1.2f);
            }

            // Flame-like upward stretch with a flickering tip.
            if (look.flame > 0.01f) {
                float ny = py / Math.max(0.001f, look.ry);
                float top = Math.max(0f, -ny);
                float top2 = top * top;
                px *= 1f + look.flame
                        * (0.08f * Math.max(0f, ny) - 0.40f * top2);
                py *= 1f + look.flame * 0.30f * top * (0.65f + 0.35f * top);
                px += look.flame * 0.16f * top2 * (float) Math.sin(wobblePhase * 3.0f);
                py -= look.flame * 0.035f * top2
                        * (0.5f + 0.5f * (float) Math.sin(wobblePhase * 3.7f));
            }

            if (tilt != 0f) {
                float rx = px * cosTilt - py * sinTilt;
                float ry = px * sinTilt + py * cosTilt;
                px = rx;
                py = ry;
            }

            pointX[i] = px * radius;
            pointY[i] = py * radius;
        }

        float tension = (1f - 0.45f * look.spiky) / 6f;
        bodyPath.reset();
        bodyPath.moveTo(pointX[0], pointY[0]);
        for (int i = 0; i < POINT_COUNT; i++) {
            int prev = (i + POINT_COUNT - 1) % POINT_COUNT;
            int next = (i + 1) % POINT_COUNT;
            int next2 = (i + 2) % POINT_COUNT;
            float c1x = pointX[i] + (pointX[next] - pointX[prev]) * tension;
            float c1y = pointY[i] + (pointY[next] - pointY[prev]) * tension;
            float c2x = pointX[next] - (pointX[next2] - pointX[i]) * tension;
            float c2y = pointY[next] - (pointY[next2] - pointY[i]) * tension;
            bodyPath.cubicTo(c1x, c1y, c2x, c2y, pointX[next], pointY[next]);
        }
        bodyPath.close();
    }

    private void drawInnerHighlights(Canvas canvas) {
        // 1. Broad soft radial glow from the top-left.
        highlightPaint.setShader(innerGlowShader);
        canvas.drawCircle(0f, 0f, radius * 1.15f, highlightPaint);

        // 2. Glossy specular streak (scaled radial gradient, rotated -26 deg).
        canvas.save();
        canvas.translate(-radius * 0.30f, -radius * 0.40f);
        canvas.rotate(-26f);
        canvas.scale(2.8f, 1f);
        highlightPaint.setShader(streakShader);
        canvas.drawCircle(0f, 0f, radius * 0.115f, highlightPaint);
        canvas.restore();

        // 3. Tiny bright specular pearl.
        canvas.save();
        canvas.translate(-radius * 0.41f, -radius * 0.48f);
        highlightPaint.setShader(pearlShader);
        canvas.drawCircle(0f, 0f, radius * 0.14f, highlightPaint);
        canvas.restore();

        // Colored bounce light hugging the lower-right rim.
        highlightPaint.setShader(rimShader);
        canvas.drawCircle(0f, 0f, radius * 1.15f, highlightPaint);
    }

    private void drawEyes(Canvas canvas, Look look) {
        float blinkScale = 1f;
        if (look.blink > 0.01f) {
            float cycle = (animTime + 0.8f) % 3.5f;
            if (cycle < 0.16f) {
                float p = cycle / 0.16f;
                blinkScale = 1f - (float) Math.sin(p * Math.PI) * 0.92f * look.blink;
            }
        }

        float hw = look.eyeW * radius;
        float hh = Math.max(radius * 0.018f, look.eyeH * radius * blinkScale);
        float ox = look.eyeX * radius;
        float oy = look.eyeY * radius;

        float pillAlpha = 1f - look.happyEye;
        if (pillAlpha > 0.01f) {
            pillPaint.setColor(0xFFFFFFFF);
            pillPaint.setAlpha(clampInt((int) (252f * pillAlpha), 0, 255));
            float leftTilt = look.eyeTilt - look.eyeCross;
            float rightTilt = look.eyeTilt + look.eyeCross;
            if (look.alertMark > 0.05f) {
                pillAuraPaint.setColor(0xFFFFFFFF);
                pillAuraPaint.setAlpha(clampInt((int) (75f * look.alertMark * pillAlpha), 0, 255));
            }
            drawPill(canvas, -ox, oy, hw, hh, leftTilt, look.alertMark * pillAlpha);
            drawPill(canvas, ox, oy, hw, hh, rightTilt, look.alertMark * pillAlpha);
        }

        if (look.happyEye > 0.01f) {
            eyePathPaint.setColor(0xFFFFFFFF);
            eyePathPaint.setAlpha(clampInt((int) (252f * look.happyEye), 0, 255));
            eyePathPaint.setStyle(Paint.Style.STROKE);
            eyePathPaint.setStrokeWidth(radius * 0.105f);
            eyePathPaint.setStrokeCap(Paint.Cap.ROUND);
            eyePathPaint.setStrokeJoin(Paint.Join.ROUND);
            drawHappyEye(canvas, -ox, oy, hw, hh);
            drawHappyEye(canvas, ox, oy, hw, hh);
            eyePathPaint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawPill(Canvas canvas, float cx, float cy, float hw, float hh,
                          float angleDeg, float auraAmount) {
        canvas.save();
        canvas.translate(cx, cy);
        if (angleDeg != 0f) {
            canvas.rotate(angleDeg);
        }
        if (auraAmount > 0.05f) {
            shapeRect.set(-hw * 1.55f, -hh * 1.18f, hw * 1.55f, hh * 1.18f);
            float auraRadius = Math.min(hw * 1.55f, hh * 1.18f);
            canvas.drawRoundRect(shapeRect, auraRadius, auraRadius, pillAuraPaint);
        }
        shapeRect.set(-hw, -hh, hw, hh);
        float r = Math.min(hw, hh);
        canvas.drawRoundRect(shapeRect, r, r, pillPaint);
        canvas.restore();
    }

    private void drawHappyEye(Canvas canvas, float cx, float cy, float hw, float hh) {
        float w = hw * 1.35f;
        float h = hh * 0.95f;
        eyePath.reset();
        eyePath.moveTo(cx - w, cy + h * 0.35f);
        eyePath.quadTo(cx, cy - h * 0.95f, cx + w, cy + h * 0.35f);
        canvas.drawPath(eyePath, eyePathPaint);
    }

    // -------------------------------------------------------------- features

    private void drawAccessories(Canvas canvas, Look look) {
        if (look.magnifier > 0.01f) {
            drawMagnifier(canvas, look);
        }
        if (look.sideMarks > 0.01f) {
            drawSideMarks(canvas, look);
        }
        if (look.questions > 0.01f) {
            drawQuestions(canvas, look);
        }
        if (look.doneSparkles > 0.01f) {
            drawDoneSparkles(canvas, look);
        }
        if (look.idleSparkles > 0.01f) {
            drawIdleSparkles(canvas, look);
        }
        if (look.alertMark > 0.01f) {
            drawAlertMark(canvas, look);
        }
        if (look.lightning > 0.01f) {
            drawLightning(canvas, look);
        }
    }

    private void drawMagnifier(Canvas canvas, Look look) {
        float alpha = look.magnifier;
        canvas.save();
        float bob = (float) Math.sin(animTime * 2.1f) * radius * 0.025f;
        canvas.translate(-radius * 0.64f, radius * 0.60f + bob);
        canvas.rotate(-8f);

        float lensR = radius * 0.20f;
        featurePaint.setStyle(Paint.Style.STROKE);
        featurePaint.setStrokeCap(Paint.Cap.ROUND);

        // Soft dark backing for contrast on bright screens.
        featurePaint.setColor(0xFF16245C);
        featurePaint.setAlpha(clampInt((int) (110f * alpha), 0, 255));
        featurePaint.setStrokeWidth(radius * 0.105f);
        canvas.drawCircle(0f, 0f, lensR, featurePaint);
        canvas.drawLine(lensR * 0.72f, lensR * 0.72f,
                lensR * 1.55f, lensR * 1.55f, featurePaint);

        featurePaint.setColor(0xFFFFFFFF);
        featurePaint.setAlpha(clampInt((int) (245f * alpha), 0, 255));
        featurePaint.setStrokeWidth(radius * 0.065f);
        canvas.drawCircle(0f, 0f, lensR, featurePaint);
        canvas.drawLine(lensR * 0.72f, lensR * 0.72f,
                lensR * 1.55f, lensR * 1.55f, featurePaint);

        // Lens glint.
        featurePaint.setStyle(Paint.Style.FILL);
        featurePaint.setColor(0xFFFFFFFF);
        featurePaint.setAlpha(clampInt((int) (210f * alpha), 0, 255));
        canvas.drawCircle(-lensR * 0.34f, -lensR * 0.34f, lensR * 0.16f, featurePaint);
        canvas.restore();
    }

    private void drawSideMarks(Canvas canvas, Look look) {
        float pulse = 0.55f + 0.45f * (float) Math.sin(animTime * 3.8f);
        int alpha = clampInt((int) (232f * look.sideMarks * pulse), 0, 255);
        float len = radius * (0.13f + 0.05f * pulse);
        float x = radius * (1.05f + 0.06f * pulse);

        featurePaint.setStyle(Paint.Style.STROKE);
        featurePaint.setStrokeCap(Paint.Cap.ROUND);
        featurePaint.setColor(0xFFFFFFFF);
        featurePaint.setAlpha(alpha);
        featurePaint.setStrokeWidth(radius * 0.065f);
        canvas.drawLine(-x, -radius * 0.06f, -x, -radius * 0.06f - len, featurePaint);
        canvas.drawLine(x, -radius * 0.06f, x, -radius * 0.06f - len, featurePaint);

        featurePaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(-x - radius * 0.02f, radius * 0.18f, radius * 0.045f, featurePaint);
        canvas.drawCircle(x + radius * 0.02f, radius * 0.18f, radius * 0.045f, featurePaint);
    }

    private void drawQuestions(Canvas canvas, Look look) {
        float size = radius * 0.58f;
        textPaint.setTextSize(size);
        glyphStrokePaint.setTextSize(size);
        glyphStrokePaint.setStrokeWidth(radius * 0.045f);
        textPaint.setStyle(Paint.Style.FILL);
        glyphStrokePaint.setStyle(Paint.Style.STROKE);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baselineOffset = -(fm.ascent + fm.descent) * 0.5f;

        for (int i = 0; i < 2; i++) {
            float phase = (animTime * 0.33f + i * 0.5f) % 1f;
            float env = (float) Math.sin(Math.PI * phase) * look.questions;
            if (env <= 0.01f) {
                continue;
            }
            float x = (i == 0 ? -0.72f : 0.78f) * radius
                    + (float) Math.sin(animTime * 2.1f + i * 2.4f) * radius * 0.06f;
            float y = radius * (0.42f - phase * 1.05f) + baselineOffset;
            int alpha = clampInt((int) (250f * env), 0, 255);

            glyphStrokePaint.setColor(0xFF8A215B);
            glyphStrokePaint.setAlpha(clampInt((int) (alpha * 0.45f), 0, 255));
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setAlpha(alpha);
            canvas.drawText("?", x, y, glyphStrokePaint);
            canvas.drawText("?", x, y, textPaint);
        }
    }

    private void drawSparkle(Canvas canvas, float x, float y, float size, int alpha) {
        if (alpha <= 2 || size <= 0.1f) {
            return;
        }
        float k = size * 0.16f;
        sparklePath.reset();
        sparklePath.moveTo(x, y - size);
        sparklePath.quadTo(x + k, y - k, x + size, y);
        sparklePath.quadTo(x + k, y + k, x, y + size);
        sparklePath.quadTo(x - k, y + k, x - size, y);
        sparklePath.quadTo(x - k, y - k, x - size, y);
        sparklePath.close();
        sparklePaint.setColor(0xFFFFFFFF);
        sparklePaint.setAlpha(clampInt(alpha, 0, 255));
        canvas.drawPath(sparklePath, sparklePaint);
    }

    private void drawDoneSparkles(Canvas canvas, Look look) {
        float[] px = {0.74f, -0.84f, 0.64f};
        float[] py = {-0.70f, -0.22f, 0.68f};
        float[] phases = {0f, 2.1f, 4.2f};
        for (int i = 0; i < 3; i++) {
            float twinkle = 0.55f + 0.45f * (float) Math.sin(animTime * 7.4f + phases[i]);
            float size = radius * (0.09f + 0.075f * twinkle);
            int alpha = clampInt((int) (255f * look.doneSparkles * twinkle), 0, 255);
            drawSparkle(canvas, radius * px[i], radius * py[i], size, alpha);
        }
    }

    private void drawIdleSparkles(Canvas canvas, Look look) {
        for (int i = 0; i < 2; i++) {
            float period = i == 0 ? 3.1f : 4.3f;
            float offset = i == 0 ? 0.4f : 2.1f;
            float phase = ((animTime + offset) % period) / period;
            if (phase < 0.24f) {
                float p = phase / 0.24f;
                float env = (float) Math.sin(Math.PI * p) * look.idleSparkles;
                if (env > 0.01f) {
                    float size = radius * (0.07f + 0.04f * env);
                    int alpha = clampInt((int) (225f * env), 0, 255);
                    float x = (i == 0 ? 0.70f : -0.78f) * radius;
                    float y = (i == 0 ? -0.66f : 0.36f) * radius;
                    drawSparkle(canvas, x, y, size, alpha);
                }
            }
        }
    }

    private void drawAlertMark(Canvas canvas, Look look) {
        float mark = Math.min(1f, look.alertMark);
        float popScale = 0.55f + 0.45f * mark
                + 0.06f * (float) Math.sin(animTime * 7.5f) * mark;
        float x = radius * 0.86f;
        float y = -radius * 0.36f
                + (float) Math.sin(animTime * 6.2f) * radius * 0.055f;
        int alpha = clampInt((int) (255f * mark), 0, 255);

        canvas.save();
        canvas.translate(x, y);
        canvas.scale(popScale, popScale);
        float size = radius * 0.82f;
        textPaint.setTextSize(size);
        textPaint.setStyle(Paint.Style.FILL);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setAlpha(alpha);
        glyphStrokePaint.setTextSize(size);
        glyphStrokePaint.setStrokeWidth(radius * 0.11f);
        glyphStrokePaint.setStyle(Paint.Style.STROKE);
        glyphStrokePaint.setColor(0xFF7A1F4B);
        glyphStrokePaint.setAlpha(clampInt((int) (235f * mark), 0, 255));
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = -(fm.ascent + fm.descent) * 0.5f;
        canvas.drawText("!", 0f, baseline, glyphStrokePaint);
        canvas.drawText("!", 0f, baseline, textPaint);
        canvas.restore();
    }

    private void drawLightning(Canvas canvas, Look look) {
        float pulse = 0.75f + 0.25f * (float) Math.sin(animTime * 10f);
        int alpha = clampInt((int) (250f * look.lightning * pulse), 0, 255);
        float jitter = (float) Math.sin(animTime * 13f) * radius * 0.015f;
        drawBolt(canvas, -radius * 0.78f + jitter, -radius * 0.52f, radius * 0.24f, -12f, alpha);
        drawBolt(canvas, radius * 0.78f - jitter, radius * 0.50f, radius * 0.21f, 18f,
                clampInt((int) (alpha * 0.9f), 0, 255));
    }

    private void drawBolt(Canvas canvas, float x, float y, float size, float rotation, int alpha) {
        if (alpha <= 2) {
            return;
        }
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(rotation);
        boltPath.reset();
        boltPath.moveTo(size * 0.10f, -size);
        boltPath.lineTo(-size * 0.45f, size * 0.05f);
        boltPath.lineTo(-size * 0.05f, size * 0.05f);
        boltPath.lineTo(-size * 0.25f, size);
        featurePaint.setStyle(Paint.Style.STROKE);
        featurePaint.setStrokeCap(Paint.Cap.ROUND);
        featurePaint.setStrokeJoin(Paint.Join.ROUND);
        featurePaint.setColor(0xFFFFE66D);
        featurePaint.setAlpha(alpha);
        featurePaint.setStrokeWidth(radius * 0.075f);
        canvas.drawPath(boltPath, featurePaint);
        canvas.restore();
    }

    // ---------------------------------------------------------------- helpers

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (clampInt(alpha, 0, 255) << 24);
    }

    private static int lighten(int color, float amount) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        r = clampInt((int) (r + (255 - r) * amount), 0, 255);
        g = clampInt((int) (g + (255 - g) * amount), 0, 255);
        b = clampInt((int) (b + (255 - b) * amount), 0, 255);
        return Color.rgb(r, g, b);
    }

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
