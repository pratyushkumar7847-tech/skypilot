package com.freefall.mobile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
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
 * that shows a glowing white/cyan virtual cursor, expanding tap ripple rings,
 * swipe motion trails and a tiny dark-glass status pill for every action the
 * ScreenAgentService executes. All animation uses plain ValueAnimator and
 * Canvas drawing; no third-party dependencies.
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

    /** Smoothly glides the virtual mouse pointer to (x, y) and fires a ripple. */
    public static void showTap(final Context context, final float x, final float y,
                               final String label) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).handleTap(x, y, label));
    }

    /** Convenience overload using the active ScreenAgentService context. */
    public static void showTap(final float x, final float y, final String label) {
        ScreenAgentService service = ScreenAgentService.getInstance();
        if (service != null) {
            showTap(service, x, y, label);
        }
    }

    /** Glides the virtual mouse pointer along a swipe path with a glow trail. */
    public static void showSwipe(final Context context, final float x1, final float y1,
                                 final float x2, final float y2, final String label) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).handleSwipe(x1, y1, x2, y2, label));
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

    // ------------------------------------------------------------- main thread

    private void handleTap(float x, float y, String label) {
        if (!ensureView()) {
            return;
        }
        handler.removeCallbacks(hideRunnable);
        view.setAlpha(1f);
        view.showTap(x, y, label);
        scheduleHide(AUTO_HIDE_MS);
    }

    private void handleSwipe(float x1, float y1, float x2, float y2, String label) {
        if (!ensureView()) {
            return;
        }
        handler.removeCallbacks(hideRunnable);
        view.setAlpha(1f);
        view.showSwipe(x1, y1, x2, y2, label);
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
            if (view == fading) {
                try {
                    windowManager.removeView(fading);
                } catch (Exception ignored) {
                }
                view = null;
            } else {
                try {
                    windowManager.removeView(fading);
                } catch (Exception ignored) {
                }
            }
        });
    }

    // ---------------------------------------------------------------- overlay

    private static final class PointerView extends View {
        private final int screenW;
        private final int screenH;
        private final float density;

        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cursorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cursorOutline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cursorHighlight = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rippleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path cursorPath = new Path();
        private final RectF pillRect = new RectF();
        private final RectF pillShadowRect = new RectF();

        private float cursorX;
        private float cursorY;
        private String label = "";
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

            cursorFill.setStyle(Paint.Style.FILL);
            cursorFill.setColor(0xFFFFFFFF);
            cursorOutline.setStyle(Paint.Style.STROKE);
            cursorOutline.setColor(0xE60B1220);
            cursorOutline.setStrokeWidth(dp(1.9f));
            cursorOutline.setStrokeJoin(Paint.Join.ROUND);
            cursorOutline.setStrokeCap(Paint.Cap.ROUND);
            cursorHighlight.setStyle(Paint.Style.FILL);
            cursorHighlight.setColor(0xCCBAE6FD);
            haloPaint.setStyle(Paint.Style.FILL);

            ripplePaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStrokeCap(Paint.Cap.ROUND);
            rippleFill.setStyle(Paint.Style.FILL);

            trailPaint.setStyle(Paint.Style.STROKE);
            trailPaint.setStrokeCap(Paint.Cap.ROUND);
            trailPaint.setStrokeJoin(Paint.Join.ROUND);

            pillBgPaint.setStyle(Paint.Style.FILL);
            pillBgPaint.setColor(0xE60B1220);
            pillStrokePaint.setStyle(Paint.Style.STROKE);
            pillStrokePaint.setColor(0x8838BDF8);
            pillStrokePaint.setStrokeWidth(dp(1f));
            pillShadowPaint.setStyle(Paint.Style.FILL);
            pillShadowPaint.setColor(0x66000000);
            pillTextPaint.setColor(0xFFE0F2FE);
            pillTextPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 11f);
            pillTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
            pillTextPaint.setTextAlign(Paint.Align.LEFT);
            pillTextPaint.setStyle(Paint.Style.FILL);

            buildCursorPath();
        }

        private float dp(float v) {
            return v * density;
        }

        private void buildCursorPath() {
            cursorPath.reset();
            cursorPath.moveTo(0f, 0f);
            cursorPath.lineTo(0f, dp(18.5f));
            cursorPath.lineTo(dp(4.6f), dp(14.2f));
            cursorPath.lineTo(dp(7.8f), dp(21.8f));
            cursorPath.lineTo(dp(10.6f), dp(20.5f));
            cursorPath.lineTo(dp(7.4f), dp(13.0f));
            cursorPath.lineTo(dp(14.0f), dp(12.8f));
            cursorPath.close();
        }

        void showTap(float x, float y, String nextLabel) {
            cancelAnimations();
            setAlpha(1f);
            label = nextLabel == null || nextLabel.trim().isEmpty()
                    ? "Tap: Live" : nextLabel.trim();

            final float fromX = cursorX;
            final float fromY = cursorY;
            cursorAnimator = ValueAnimator.ofFloat(0f, 1f);
            cursorAnimator.setDuration(GLIDE_MS);
            cursorAnimator.setInterpolator(new DecelerateInterpolator());
            cursorAnimator.addUpdateListener(animation -> {
                float t = (Float) animation.getAnimatedValue();
                cursorX = fromX + (x - fromX) * t;
                cursorY = fromY + (y - fromY) * t;
                invalidate();
            });
            cursorAnimator.start();

            startRipple(x, y);
            invalidate();
        }

        void showSwipe(float x1, float y1, float x2, float y2, String nextLabel) {
            cancelAnimations();
            setAlpha(1f);
            label = nextLabel == null || nextLabel.trim().isEmpty()
                    ? "Swipe" : nextLabel.trim();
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
                cursorX = swipeX1 + (swipeX2 - swipeX1) * t;
                cursorY = swipeY1 + (swipeY2 - swipeY1) * t;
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

        private void startRipple(float x, float y) {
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

            // Swipe motion trail behind the cursor.
            drawSwipeTrail(canvas);

            // Expanding glowing cyan/white tap ripple at the gesture target.
            if (rippleActive) {
                drawRipple(canvas);
            }

            // Dark-glass status pill near the cursor.
            drawLabelPill(canvas);

            // Glowing virtual mouse pointer.
            drawCursor(canvas);
        }

        private void drawCursor(Canvas canvas) {
            float pulse = 0.85f + 0.15f * (float) Math.sin(SystemClock.uptimeMillis() * 0.006f);
            haloPaint.setColor(0x4438BDF8);
            canvas.drawCircle(cursorX, cursorY, dp(18f) * pulse, haloPaint);
            haloPaint.setColor(0x6667E8F9);
            canvas.drawCircle(cursorX, cursorY, dp(10f) * pulse, haloPaint);
            haloPaint.setColor(0x99BAE6FD);
            canvas.drawCircle(cursorX, cursorY, dp(4.8f), haloPaint);

            canvas.save();
            canvas.translate(cursorX, cursorY);
            canvas.drawPath(cursorPath, cursorFill);
            canvas.drawPath(cursorPath, cursorOutline);
            // Tiny icy glint near the pointer tip.
            canvas.drawCircle(dp(2.3f), dp(2.1f), dp(1.1f), cursorHighlight);
            canvas.restore();
        }

        private void drawRipple(Canvas canvas) {
            float p = Math.max(0f, Math.min(1f, rippleProgress));
            float baseR = dp(7f) + dp(38f) * p;
            int alpha = (int) (235f * (1f - p));
            if (alpha <= 0) {
                return;
            }
            rippleFill.setColor(0x3383E8FF);
            rippleFill.setAlpha((int) (55f * (1f - p)));
            canvas.drawCircle(rippleX, rippleY, baseR * 0.62f, rippleFill);

            ripplePaint.setColor(0xFF67E8F9);
            ripplePaint.setAlpha(alpha);
            ripplePaint.setStrokeWidth(dp(4.5f) * (1f - p) + dp(1.1f));
            canvas.drawCircle(rippleX, rippleY, baseR, ripplePaint);

            ripplePaint.setColor(0xFFFFFFFF);
            ripplePaint.setAlpha((int) (alpha * 0.85f));
            ripplePaint.setStrokeWidth(Math.max(dp(0.8f), dp(2.2f) * (1f - p)));
            canvas.drawCircle(rippleX, rippleY, baseR * 0.62f, ripplePaint);
        }

        private void drawSwipeTrail(Canvas canvas) {
            if (!swipeActive && trailAlpha <= 0.01f) {
                return;
            }
            float alpha = Math.max(0f, Math.min(1f, trailAlpha));
            float progress = Math.max(0f, Math.min(1f, swipeProgress));
            float tailStart = Math.max(0f, progress - 0.35f);

            // Glowing tapered tail line from tailStart -> current progress.
            float x1 = swipeX1 + (swipeX2 - swipeX1) * tailStart;
            float y1 = swipeY1 + (swipeY2 - swipeY1) * tailStart;
            float x2 = cursorX;
            float y2 = cursorY;
            trailPaint.setColor(0xFF38BDF8);
            trailPaint.setAlpha((int) (120f * alpha));
            trailPaint.setStrokeWidth(dp(5f));
            canvas.drawLine(x1, y1, x2, y2, trailPaint);
            trailPaint.setColor(0xFFE0F2FE);
            trailPaint.setAlpha((int) (210f * alpha));
            trailPaint.setStrokeWidth(dp(1.8f));
            canvas.drawLine(x1, y1, x2, y2, trailPaint);

            // Fading glow beads trailing the cursor.
            for (int i = 1; i <= 8; i++) {
                float t = progress - i * 0.022f;
                if (t < 0f) {
                    break;
                }
                float bx = swipeX1 + (swipeX2 - swipeX1) * t;
                float by = swipeY1 + (swipeY2 - swipeY1) * t;
                float beadAlpha = alpha * (1f - i / 9f);
                haloPaint.setColor(0xFF67E8F9);
                haloPaint.setAlpha((int) (145f * beadAlpha));
                canvas.drawCircle(bx, by, dp(5.2f - i * 0.45f), haloPaint);
            }
        }

        private void drawLabelPill(Canvas canvas) {
            String text = label == null ? "" : label.trim();
            if (text.isEmpty()) {
                return;
            }
            float padH = dp(10f);
            float padV = dp(6f);
            float textW = pillTextPaint.measureText(text);
            Paint.FontMetrics fm = pillTextPaint.getFontMetrics();
            float textH = fm.descent - fm.ascent;
            float pillW = textW + padH * 2f + dp(10f);
            float pillH = textH + padV * 2f;

            float left = cursorX + dp(16f);
            float top = cursorY + dp(18f);
            if (left + pillW > screenW - dp(6f)) {
                left = cursorX - pillW - dp(14f);
            }
            if (top + pillH > screenH - dp(6f)) {
                top = cursorY - pillH - dp(14f);
            }
            left = Math.max(dp(6f), Math.min(left, Math.max(dp(6f), screenW - pillW - dp(6f))));
            top = Math.max(dp(6f), Math.min(top, Math.max(dp(6f), screenH - pillH - dp(6f))));
            pillRect.set(left, top, left + pillW, top + pillH);

            float radius = pillH * 0.5f;
            pillShadowRect.set(pillRect.left + dp(1.5f), pillRect.top + dp(2.5f),
                    pillRect.right + dp(1.5f), pillRect.bottom + dp(2.5f));
            canvas.drawRoundRect(pillShadowRect, radius, radius, pillShadowPaint);
            canvas.drawRoundRect(pillRect, radius, radius, pillBgPaint);
            canvas.drawRoundRect(pillRect, radius, radius, pillStrokePaint);

            // Small cyan live dot.
            float dotX = left + padH * 0.62f;
            float dotY = top + pillH * 0.5f;
            haloPaint.setColor(0xFF67E8F9);
            haloPaint.setAlpha(235);
            canvas.drawCircle(dotX, dotY, dp(2.2f), haloPaint);

            float baseline = top + padV - fm.ascent;
            canvas.drawText(text, left + padH + dp(8f), baseline, pillTextPaint);
        }
    }
}
