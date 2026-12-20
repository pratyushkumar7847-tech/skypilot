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
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.Handler;
import android.util.DisplayMetrics;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

/**
 * Live virtual mouse pointer overlay.
 *
 * A full-screen, fully pass-through (not focusable, not touchable) overlay
 * that shows a cute chubby dark metallic liquid-glass arrow cursor:
 * glossy #111622 rounded body, iridescent blue/amber rim bevel, crisp top
 * specular highlight, a tiny 4-point star glint near the tail, an expanding
 * cyan tap ripple ring and a soft swipe trail. Floating text labels/pills are
 * intentionally removed for a clean voice-only screen.
 */
public final class PointerOverlay {
    private static final long HIDE_SOON_MS = 1500L;
    private static final long AUTO_HIDE_MS = 4500L;
    private static final long GLIDE_MS = 250L;
    private static final long SWIPE_MS = 330L;
    private static final long RIPPLE_MS = 560L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static PointerOverlay instance;

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PointerView view;
    private boolean attached;
    private final Runnable hideRunnable = new Runnable() {
        @Override
        public void run() {
            fadeOutAndRemove();
        }
    };

    private PointerOverlay(Context context) {
        appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
    }

    private static PointerOverlay get(Context context) {
        if (instance == null) {
            instance = new PointerOverlay(context);
        }
        return instance;
    }

    // --------------------------------------------------------------- public API

    /** Smoothly glides the virtual cursor to (x, y) and fires a cyan ripple. */
    public static void showTap(final Context context, final float x, final float y,
                               final String label) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).handleTap(x, y));
    }

    /** Convenience overload using the active ScreenAgentService context. */
    public static void showTap(final float x, final float y, final String label) {
        ScreenAgentService service = ScreenAgentService.getInstance();
        if (service != null) {
            showTap(service, x, y, label);
        }
    }

    /** Glides the virtual cursor along a swipe path with a glow trail. */
    public static void showSwipe(final Context context, final float x1, final float y1,
                                 final float x2, final float y2, final String label) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).handleSwipe(x1, y1, x2, y2));
    }

    /** Convenience overload using the active ScreenAgentService context. */
    public static void showSwipe(final float x1, final float y1,
                                 final float x2, final float y2, final String label) {
        ScreenAgentService service = ScreenAgentService.getInstance();
        if (service != null) {
            showSwipe(service, x1, y1, x2, y2, label);
        }
    }

    /** Fades the pointer out cleanly ~1500 ms after the task ends or aborts. */
    public static void hideSoon(final Context context) {
        MAIN.post(() -> {
            if (instance != null) {
                instance.scheduleHide(HIDE_SOON_MS);
            }
        });
    }

    public static void hideSoon() {
        hideSoon(null);
    }

    /** Immediately removes the overlay (used when the owning service stops). */
    public static void hideNow() {
        MAIN.post(() -> {
            if (instance != null) {
                instance.handler.removeCallbacks(instance.hideRunnable);
                instance.fadeOutAndRemove();
            }
        });
    }

    /**
     * Re-reads the display bounds after a rotation/config change so the Bezier
     * cursor and tap ripples stay clamped inside the new screen rectangle.
     */
    public static void onDisplayChanged() {
        MAIN.post(() -> {
            if (instance != null && instance.view != null) {
                instance.view.updateBounds();
            }
        });
    }

    // ------------------------------------------------------------- main thread

    private void handleTap(float x, float y) {
        if (!ensureView()) {
            return;
        }
        handler.removeCallbacks(hideRunnable);
        view.setAlpha(1f);
        view.showTap(x, y);
        scheduleHide(AUTO_HIDE_MS);
    }

    private void handleSwipe(float x1, float y1, float x2, float y2) {
        if (!ensureView()) {
            return;
        }
        handler.removeCallbacks(hideRunnable);
        view.setAlpha(1f);
        view.showSwipe(x1, y1, x2, y2);
        scheduleHide(AUTO_HIDE_MS);
    }

    private void scheduleHide(long delayMs) {
        handler.removeCallbacks(hideRunnable);
        if (view == null || !attached) {
            return;
        }
        handler.postDelayed(hideRunnable, delayMs);
    }

    private boolean ensureView() {
        if (windowManager == null) {
            return false;
        }
        if (attached && view != null) {
            return true;
        }
        PointerView created = new PointerView(appContext);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        // Android 12+ drops passthrough touches above 0.8f window opacity.
        lp.alpha = 0.75f;
        try {
            windowManager.addView(created, lp);
            view = created;
            attached = true;
            return true;
        } catch (Exception ignored) {
            view = null;
            attached = false;
            return false;
        }
    }

    private void fadeOutAndRemove() {
        handler.removeCallbacks(hideRunnable);
        if (view == null || !attached) {
            return;
        }
        final PointerView fading = view;
        attached = false;
        fading.fadeOut(() -> {
            try {
                windowManager.removeView(fading);
            } catch (Exception ignored) {
            }
            if (view == fading) {
                view = null;
            }
        });
    }

    // ---------------------------------------------------------------- overlay

    private static final class PointerView extends View {
        private boolean lastCurveUp = false;
        private int screenW;
        private int screenH;
        private final float density;

        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bevelBasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint specPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glintGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glintCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rippleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path cursorPath = new Path();
        private final Path specPath = new Path();
        private final Path glintPath = new Path();

        private float cursorX;
        private float cursorY;
        private ValueAnimator cursorAnimator;
        private ValueAnimator rippleAnimator;
        private ValueAnimator trailAnimator;
        private ValueAnimator fadeAnimator;

        private boolean rippleActive;
        private float rippleX;
        private float rippleY;
        private float rippleProgress;

        private boolean swipeActive;
        private float swipeX1;
        private float swipeY1;
        private float swipeX2;
        private float swipeY2;
        private float swipeProgress;
        private float trailAlpha;

        PointerView(Context context) {
            super(context);
            density = getResources().getDisplayMetrics().density;
            screenW = getResources().getDisplayMetrics().widthPixels;
            screenH = getResources().getDisplayMetrics().heightPixels;
            setBackgroundColor(Color.TRANSPARENT);
            setWillNotDraw(false);
            setClickable(false);
            setFocusable(false);

            cursorX = screenW * 0.5f;
            cursorY = screenH * 0.55f;

            bodyPaint.setStyle(Paint.Style.FILL);
            bevelBasePaint.setStyle(Paint.Style.STROKE);
            bevelBasePaint.setStrokeJoin(Paint.Join.ROUND);
            bevelBasePaint.setStrokeCap(Paint.Cap.ROUND);
            bevelBasePaint.setStrokeWidth(dp(4.4f));
            bevelBasePaint.setColor(0xCC070A12);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeJoin(Paint.Join.ROUND);
            rimPaint.setStrokeCap(Paint.Cap.ROUND);
            rimPaint.setStrokeWidth(dp(1.9f));
            specPaint.setStyle(Paint.Style.STROKE);
            specPaint.setStrokeCap(Paint.Cap.ROUND);
            specPaint.setStrokeJoin(Paint.Join.ROUND);
            specPaint.setStrokeWidth(dp(1.35f));
            specPaint.setColor(0xF2FFFFFF);
            glossPaint.setStyle(Paint.Style.FILL);
            glintGlowPaint.setStyle(Paint.Style.FILL);
            glintPaint.setStyle(Paint.Style.FILL);
            glintCorePaint.setStyle(Paint.Style.FILL);
            glintCorePaint.setColor(0xFFFFFFFF);
            haloPaint.setStyle(Paint.Style.FILL);

            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeCap(Paint.Cap.ROUND);
            rippleFill.setStyle(Paint.Style.FILL);

            trailPaint.setStyle(Paint.Style.STROKE);
            trailPaint.setStrokeCap(Paint.Cap.ROUND);
            trailPaint.setStrokeJoin(Paint.Join.ROUND);

            buildCursorPath();
            buildSpecularPath();
            buildGlintPath();
        }

        private float dp(float v) {
            return v * density;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && h > 0) {
                screenW = w;
                screenH = h;
            }
            cursorX = clampX(cursorX);
            cursorY = clampY(cursorY);
        }

        void updateBounds() {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            if (getWidth() > 0 && getHeight() > 0) {
                screenW = getWidth();
                screenH = getHeight();
            } else if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                screenW = dm.widthPixels;
                screenH = dm.heightPixels;
            }
            cursorX = clampX(cursorX);
            cursorY = clampY(cursorY);
            invalidate();
        }

        private float clampX(float x) {
            return Math.max(0f, Math.min(Math.max(0, screenW), x));
        }

        private float clampY(float y) {
            return Math.max(0f, Math.min(Math.max(0, screenH), y));
        }

        private void buildCursorPath() {
            // Cute chubby rounded arrow; origin is the cursor tip.
            cursorPath.reset();
            cursorPath.moveTo(dp(1.2f), dp(0.8f));
            cursorPath.cubicTo(dp(0.3f), dp(1.2f), dp(0.0f), dp(2.2f), dp(0.2f), dp(3.2f));
            cursorPath.lineTo(dp(1.0f), dp(13.6f));
            cursorPath.cubicTo(dp(1.1f), dp(15.5f), dp(3.2f), dp(16.5f), dp(4.7f), dp(15.3f));
            cursorPath.lineTo(dp(6.7f), dp(13.6f));
            cursorPath.lineTo(dp(9.0f), dp(19.2f));
            cursorPath.cubicTo(dp(9.8f), dp(21.0f), dp(12.3f), dp(21.6f), dp(13.8f), dp(20.5f));
            cursorPath.cubicTo(dp(15.0f), dp(19.7f), dp(15.3f), dp(18.3f), dp(14.7f), dp(17.0f));
            cursorPath.lineTo(dp(12.3f), dp(11.7f));
            cursorPath.lineTo(dp(15.0f), dp(11.5f));
            cursorPath.cubicTo(dp(16.8f), dp(11.4f), dp(17.6f), dp(9.3f), dp(16.4f), dp(7.9f));
            cursorPath.lineTo(dp(3.6f), dp(0.8f));
            cursorPath.cubicTo(dp(2.9f), dp(0.3f), dp(2.0f), dp(0.4f), dp(1.2f), dp(0.8f));
            cursorPath.close();
        }

        private void buildSpecularPath() {
            specPath.reset();
            specPath.moveTo(dp(2.4f), dp(2.5f));
            specPath.cubicTo(dp(4.6f), dp(2.6f), dp(8.6f), dp(4.1f), dp(12.5f), dp(6.7f));
            specPath.moveTo(dp(2.7f), dp(5.0f));
            specPath.cubicTo(dp(2.8f), dp(7.0f), dp(3.1f), dp(9.4f), dp(3.4f), dp(11.2f));
        }

        private void buildGlintPath() {
            // Tiny 4-point star glint near the arrow tail.
            float cx = dp(14.4f);
            float cy = dp(19.8f);
            float r = dp(3.5f);
            float inner = r * 0.16f;
            glintPath.reset();
            glintPath.moveTo(cx, cy - r);
            glintPath.quadTo(cx + inner, cy - inner, cx + r, cy);
            glintPath.quadTo(cx + inner, cy + inner, cx, cy + r);
            glintPath.quadTo(cx - inner, cy + inner, cx - r, cy);
            glintPath.quadTo(cx - inner, cy - inner, cx, cy - r);
            glintPath.close();
        }

        void showTap(float rawX, float rawY) {
            cancelAnimations();
            setAlpha(1f);

            final float targetX = clampX(rawX);
            final float targetY = clampY(rawY);
            final float fromX = clampX(cursorX);
            final float fromY = clampY(cursorY);

            // Natural curved quadratic Bezier glide (~250ms); every control
            // point and the final target are strictly clamped inside the screen.
            final float midX = (fromX + targetX) * 0.5f;
            final float midY = (fromY + targetY) * 0.5f;
            final float dx = targetX - fromX;
            final float dy = targetY - fromY;
            final float dist = (float) Math.hypot(dx, dy);
            final float bow = Math.min(dist * 0.16f, dp(60f));
            float nx = -dy / Math.max(1f, dist);
            float ny = dx / Math.max(1f, dist);
            if (dist < dp(1.5f)) {
                nx = 0f;
                ny = 0f;
            }
            lastCurveUp = !lastCurveUp;
            float sign = lastCurveUp ? 1f : -1f;
            final float ctrlX = clampX(midX + nx * bow * sign);
            final float ctrlY = clampY(midY + ny * bow * sign);

            cursorAnimator = ValueAnimator.ofFloat(0f, 1f);
            cursorAnimator.setDuration(GLIDE_MS);
            cursorAnimator.setInterpolator(new DecelerateInterpolator());
            cursorAnimator.addUpdateListener(animation -> {
                float t = (Float) animation.getAnimatedValue();
                float u = 1f - t;
                float x = u * u * fromX + 2f * u * t * ctrlX + t * t * targetX;
                float y = u * u * fromY + 2f * u * t * ctrlY + t * t * targetY;
                cursorX = clampX(x);
                cursorY = clampY(y);
                invalidate();
            });
            cursorAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (cursorAnimator == animation) {
                        cursorX = targetX;
                        cursorY = targetY;
                        invalidate();
                    }
                }
            });
            cursorAnimator.start();

            startRipple(targetX, targetY);
            invalidate();
        }

        void showSwipe(float rawX1, float rawY1, float rawX2, float rawY2) {
            cancelAnimations();
            setAlpha(1f);
            final float x1 = clampX(rawX1);
            final float y1 = clampY(rawY1);
            final float x2 = clampX(rawX2);
            final float y2 = clampY(rawY2);
            swipeActive = true;
            swipeX1 = x1;
            swipeY1 = y1;
            swipeX2 = x2;
            swipeY2 = y2;
            swipeProgress = 0f;
            trailAlpha = 1f;
            cursorX = x1;
            cursorY = y1;

            cursorAnimator = ValueAnimator.ofFloat(0f, 1f);
            cursorAnimator.setDuration(SWIPE_MS);
            cursorAnimator.setInterpolator(new LinearInterpolator());
            cursorAnimator.addUpdateListener(animation -> {
                float t = (Float) animation.getAnimatedValue();
                swipeProgress = t;
                cursorX = clampX(swipeX1 + (swipeX2 - swipeX1) * t);
                cursorY = clampY(swipeY1 + (swipeY2 - swipeY1) * t);
                invalidate();
            });
            cursorAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (cursorAnimator != animation) {
                        return;
                    }
                    swipeProgress = 1f;
                    cursorX = swipeX2;
                    cursorY = swipeY2;
                    trailAnimator = ValueAnimator.ofFloat(1f, 0f);
                    trailAnimator.setDuration(320L);
                    trailAnimator.addUpdateListener(a -> {
                        trailAlpha = (Float) a.getAnimatedValue();
                        invalidate();
                    });
                    trailAnimator.start();
                }
            });
            cursorAnimator.start();
            startRipple(x2, y2);
            invalidate();
        }

        private void startRipple(float rawX, float rawY) {
            float x = clampX(rawX);
            float y = clampY(rawY);
            if (rippleAnimator != null) {
                rippleAnimator.cancel();
            }
            rippleActive = true;
            rippleX = x;
            rippleY = y;
            rippleProgress = 0f;
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f);
            rippleAnimator.setDuration(RIPPLE_MS);
            rippleAnimator.setInterpolator(new DecelerateInterpolator());
            rippleAnimator.addUpdateListener(animation -> {
                rippleProgress = (Float) animation.getAnimatedValue();
                invalidate();
            });
            rippleAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (rippleAnimator == animation) {
                        rippleActive = false;
                        rippleProgress = 1f;
                        invalidate();
                    }
                }
            });
            rippleAnimator.start();
        }

        void fadeOut(Runnable endAction) {
            if (fadeAnimator != null) {
                fadeAnimator.cancel();
            }
            final float start = getAlpha();
            fadeAnimator = ValueAnimator.ofFloat(start, 0f);
            fadeAnimator.setDuration(220L);
            fadeAnimator.addUpdateListener(a -> setAlpha((Float) a.getAnimatedValue()));
            fadeAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (endAction != null) {
                        endAction.run();
                    }
                }
            });
            fadeAnimator.start();
        }

        private void cancelAnimations() {
            if (cursorAnimator != null) {
                ValueAnimator old = cursorAnimator;
                cursorAnimator = null;
                old.cancel();
            }
            if (rippleAnimator != null) {
                ValueAnimator old = rippleAnimator;
                rippleAnimator = null;
                old.cancel();
            }
            if (trailAnimator != null) {
                ValueAnimator old = trailAnimator;
                trailAnimator = null;
                old.cancel();
            }
            if (fadeAnimator != null) {
                ValueAnimator old = fadeAnimator;
                fadeAnimator = null;
                old.cancel();
            }
            rippleActive = false;
            swipeActive = false;
            trailAlpha = 0f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            drawSwipeTrail(canvas);
            if (rippleActive) {
                drawRipple(canvas);
            }
            drawCursor(canvas);
        }

        private void drawCursor(Canvas canvas) {
            float pulse = 0.88f + 0.12f * (float) Math.sin(SystemClock.uptimeMillis() * 0.006f);

            // Soft cool glow behind the glass arrow.
            haloPaint.setShader(new RadialGradient(cursorX, cursorY, dp(24f) * pulse,
                    new int[]{0x5538BDF8, 0x2267E8F9, 0x00000000},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(cursorX, cursorY, dp(24f) * pulse, haloPaint);
            haloPaint.setShader(null);

            canvas.save();
            canvas.translate(cursorX - dp(1.2f), cursorY - dp(0.8f));

            // Dark metallic liquid-glass body (#111622 core).
            bodyPaint.setShader(new LinearGradient(dp(-1f), dp(0f), dp(17f), dp(22f),
                    new int[]{0xFF2A3852, 0xFF111622, 0xFF070A12},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawPath(cursorPath, bodyPaint);
            bodyPaint.setShader(null);

            // Bevel base + iridescent blue/amber rim bevel.
            canvas.drawPath(cursorPath, bevelBasePaint);
            rimPaint.setShader(new SweepGradient(dp(8.5f), dp(10.5f),
                    new int[]{0xFF38BDF8, 0xFF67E8F9, 0xFFFB923C, 0xFFFFD8A8,
                            0xFF2563EB, 0xFF38BDF8},
                    new float[]{0f, 0.22f, 0.46f, 0.62f, 0.84f, 1f}));
            canvas.drawPath(cursorPath, rimPaint);
            rimPaint.setShader(null);

            // Clip the crisp top specular highlight and glossy blob inside body.
            canvas.save();
            canvas.clipPath(cursorPath);
            canvas.drawPath(specPath, specPaint);
            glossPaint.setShader(new LinearGradient(dp(3f), dp(3f), dp(9f), dp(10f),
                    new int[]{0x99FFFFFF, 0x33BAE6FD, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(dp(3.0f), dp(2.8f), dp(8.6f), dp(6.3f), glossPaint);
            glossPaint.setShader(null);
            // Small crisp highlight glint near the upper inner curve.
            specPaint.setColor(0xE6E0F2FE);
            canvas.drawCircle(dp(5.5f), dp(5.2f), dp(0.85f), specPaint);
            canvas.restore();

            // Tiny 4-point star glint near tail with soft blue/amber bloom.
            glintGlowPaint.setShader(new RadialGradient(dp(14.4f), dp(19.8f), dp(8.5f),
                    new int[]{0xAA67E8F9, 0x55FB923C, 0x00000000},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(dp(14.4f), dp(19.8f), dp(8.5f), glintGlowPaint);
            glintGlowPaint.setShader(null);
            glintPaint.setColor(0xFFE0F2FE);
            canvas.drawPath(glintPath, glintPaint);
            canvas.drawCircle(dp(14.4f), dp(19.8f), dp(1.15f), glintCorePaint);

            canvas.restore();
        }

        private void drawRipple(Canvas canvas) {
            float p = Math.max(0f, Math.min(1f, rippleProgress));
            float baseR = dp(6f) + dp(40f) * p;
            int alpha = (int) (235f * (1f - p));
            if (alpha <= 0) {
                return;
            }
            rippleFill.setColor(0x3383E8FF);
            rippleFill.setAlpha((int) (48f * (1f - p)));
            canvas.drawCircle(rippleX, rippleY, baseR * 0.66f, rippleFill);

            ripplePaint.setColor(0xFF67E8F9);
            ripplePaint.setAlpha(alpha);
            ripplePaint.setStrokeWidth(dp(4.2f) * (1f - p) + dp(1.1f));
            canvas.drawCircle(rippleX, rippleY, baseR, ripplePaint);

            ripplePaint.setColor(0xFFBDF4FF);
            ripplePaint.setAlpha((int) (alpha * 0.7f));
            ripplePaint.setStrokeWidth(Math.max(dp(0.7f), dp(1.8f) * (1f - p)));
            canvas.drawCircle(rippleX, rippleY, baseR * 0.72f, ripplePaint);
        }

        private void drawSwipeTrail(Canvas canvas) {
            if (!swipeActive && trailAlpha <= 0.01f) {
                return;
            }
            float alpha = Math.max(0f, Math.min(1f, trailAlpha));
            float progress = Math.max(0f, Math.min(1f, swipeProgress));
            float tailStart = Math.max(0f, progress - 0.35f);

            float x1 = swipeX1 + (swipeX2 - swipeX1) * tailStart;
            float y1 = swipeY1 + (swipeY2 - swipeY1) * tailStart;
            trailPaint.setColor(0xFF38BDF8);
            trailPaint.setAlpha((int) (120f * alpha));
            trailPaint.setStrokeWidth(dp(5f));
            canvas.drawLine(x1, y1, cursorX, cursorY, trailPaint);
            trailPaint.setColor(0xFFE0F2FE);
            trailPaint.setAlpha((int) (210f * alpha));
            trailPaint.setStrokeWidth(dp(1.8f));
            canvas.drawLine(x1, y1, cursorX, cursorY, trailPaint);

            for (int i = 1; i <= 8; i++) {
                float t = progress - i * 0.022f;
                if (t < 0f) {
                    break;
                }
                float bx = swipeX1 + (swipeX2 - swipeX1) * t;
                float by = swipeY1 + (swipeY2 - swipeY1) * t;
                float beadAlpha = alpha * (1f - i / 9f);
                haloPaint.setShader(null);
                haloPaint.setColor(0xFF67E8F9);
                haloPaint.setAlpha((int) (145f * beadAlpha));
                canvas.drawCircle(bx, by, dp(5.2f - i * 0.45f), haloPaint);
            }
        }
    }
}
