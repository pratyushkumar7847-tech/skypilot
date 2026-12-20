package com.freefall.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Lightweight click-through live-ink overlay.
 *
 * A full-screen pass-through window (FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE |
 * FLAG_LAYOUT_IN_SCREEN) that draws glowing translucent circles, arrows and
 * boxes over any app. Used by the Gemini Live tools draw_circle, draw_arrow,
 * draw_box and clear_ink. Every mark automatically fades out after 6 seconds.
 */
public final class InkOverlay {
    private static final long MARK_TTL_MS = 6000L;
    private static final long FADE_MS = 900L;
    private static final long TICK_MS = 60L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static InkOverlay instance;

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Mark> marks = new ArrayList<>();
    private InkView view;
    private boolean attached;
    private boolean ticking;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            if (marks.isEmpty()) {
                removeView();
                return;
            }
            long now = SystemClock.uptimeMillis();
            Iterator<Mark> it = marks.iterator();
            while (it.hasNext()) {
                Mark m = it.next();
                if (now - m.createdAt >= MARK_TTL_MS) {
                    it.remove();
                }
            }
            if (marks.isEmpty()) {
                removeView();
                return;
            }
            if (view != null) {
                view.invalidate();
            }
            ticking = true;
            handler.postDelayed(this, TICK_MS);
        }
    };

    private static final class Mark {
        static final int CIRCLE = 1;
        static final int ARROW = 2;
        static final int BOX = 3;
        final int type;
        final float x1;
        final float y1;
        final float x2;
        final float y2;
        final float radius;
        final long createdAt = SystemClock.uptimeMillis();

        Mark(int type, float x1, float y1, float x2, float y2, float radius) {
            this.type = type;
            this.x1 = x1;
            this.y1 = y1;
            this.x2 = x2;
            this.y2 = y2;
            this.radius = radius;
        }
    }

    private InkOverlay(Context context) {
        appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
    }

    private static InkOverlay get(Context context) {
        if (instance == null) {
            instance = new InkOverlay(context);
        }
        return instance;
    }

    // --------------------------------------------------------------- public API

    public static void drawCircle(Context context, float x, float y, float radius) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).addMark(new Mark(Mark.CIRCLE,
                x, y, x, y, Math.max(4f, radius))));
    }

    public static void drawCircle(float x, float y, float radius) {
        ScreenAgentService service = ScreenAgentService.getInstance();
        if (service != null) {
            drawCircle(service, x, y, radius);
        }
    }

    public static void drawArrow(Context context, float x1, float y1, float x2, float y2) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).addMark(new Mark(Mark.ARROW,
                x1, y1, x2, y2, 0f)));
    }

    public static void drawArrow(float x1, float y1, float x2, float y2) {
        ScreenAgentService service = ScreenAgentService.getInstance();
        if (service != null) {
            drawArrow(service, x1, y1, x2, y2);
        }
    }

    public static void drawBox(Context context, float x1, float y1, float x2, float y2) {
        if (context == null) {
            return;
        }
        MAIN.post(() -> get(context).addMark(new Mark(Mark.BOX,
                Math.min(x1, x2), Math.min(y1, y2),
                Math.max(x1, x2), Math.max(y1, y2), 0f)));
    }

    public static void drawBox(float x1, float y1, float x2, float y2) {
        ScreenAgentService service = ScreenAgentService.getInstance();
        if (service != null) {
            drawBox(service, x1, y1, x2, y2);
        }
    }

    public static void clear(Context context) {
        MAIN.post(() -> {
            if (instance != null) {
                instance.clearInternal();
            }
        });
    }

    public static void clear() {
        MAIN.post(() -> {
            if (instance != null) {
                instance.clearInternal();
            }
        });
    }

    /** Clears all live ink marks and removes the overlay window. */
    public static void hideNow() {
        clear();
    }

    /** Keeps marks inside the new display bounds after a rotation/config change. */
    public static void onDisplayChanged() {
        MAIN.post(() -> {
            if (instance != null) {
                instance.clampAllToDisplay();
            }
        });
    }

    // ------------------------------------------------------------- main thread

    private void addMark(Mark mark) {
        if (!ensureView()) {
            return;
        }
        marks.add(mark);
        if (marks.size() > 60) {
            marks.remove(0);
        }
        if (view != null) {
            view.invalidate();
        }
        if (!ticking) {
            ticking = true;
            handler.postDelayed(tickRunnable, TICK_MS);
        }
    }

    private void clearInternal() {
        marks.clear();
        handler.removeCallbacks(tickRunnable);
        ticking = false;
        removeView();
    }

    private void clampAllToDisplay() {
        if (view != null) {
            view.clampMarks(marks);
            view.invalidate();
        }
        if (marks.isEmpty()) {
            removeView();
        }
    }

    private boolean ensureView() {
        if (windowManager == null) {
            return false;
        }
        if (attached && view != null) {
            return true;
        }
        InkView created = new InkView(appContext);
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

    private void removeView() {
        if (view != null) {
            try {
                windowManager.removeView(view);
            } catch (Exception ignored) {
            }
            view = null;
        }
        attached = false;
    }

    // ---------------------------------------------------------------- overlay

    private static final class InkView extends View {
        private final float density;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrowHead = new Path();
        private final RectF boxRect = new RectF();

        InkView(Context context) {
            super(context);
            density = getResources().getDisplayMetrics().density;
            setBackgroundColor(Color.TRANSPARENT);
            setWillNotDraw(false);
            setClickable(false);
            setFocusable(false);
            fillPaint.setStyle(Paint.Style.FILL);
            glowPaint.setStyle(Paint.Style.STROKE);
            glowPaint.setStrokeCap(Paint.Cap.ROUND);
            glowPaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            corePaint.setStyle(Paint.Style.STROKE);
            corePaint.setStrokeCap(Paint.Cap.ROUND);
            corePaint.setStrokeJoin(Paint.Join.ROUND);
        }

        private float dp(float v) {
            return v * density;
        }

        private float clampX(float x) {
            float w = getWidth() > 0 ? getWidth()
                    : getResources().getDisplayMetrics().widthPixels;
            return Math.max(0f, Math.min(w, x));
        }

        private float clampY(float y) {
            float h = getHeight() > 0 ? getHeight()
                    : getResources().getDisplayMetrics().heightPixels;
            return Math.max(0f, Math.min(h, y));
        }

        void clampMarks(List<Mark> marks) {
            Iterator<Mark> it = marks.iterator();
            while (it.hasNext()) {
                Mark m = it.next();
                if (m.x1 < 0 || m.y1 < 0 || m.x2 < 0 || m.y2 < 0
                        || m.x1 > getWidth() || m.y1 > getHeight()
                        || m.x2 > getWidth() || m.y2 > getHeight()) {
                    // Marks are immutable; drop any that fell outside the new
                    // orientation instead of drawing partially off-screen.
                    it.remove();
                }
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            long now = SystemClock.uptimeMillis();
            // The owner list is only mutated on the main thread; draw from the
            // same thread via the shared instance list.
            InkOverlay owner = instance;
            if (owner == null) {
                return;
            }
            for (Mark m : owner.snapshotMarks()) {
                long age = now - m.createdAt;
                if (age >= MARK_TTL_MS) {
                    continue;
                }
                float remain = MARK_TTL_MS - age;
                float alpha = remain >= FADE_MS ? 1f : Math.max(0f, remain / FADE_MS);
                if (alpha <= 0.01f) {
                    continue;
                }
                switch (m.type) {
                    case Mark.CIRCLE:
                        drawCircleMark(canvas, m, alpha);
                        break;
                    case Mark.ARROW:
                        drawArrowMark(canvas, m, alpha);
                        break;
                    case Mark.BOX:
                        drawBoxMark(canvas, m, alpha);
                        break;
                    default:
                        break;
                }
            }
        }

        private void drawCircleMark(Canvas canvas, Mark m, float alpha) {
            int a = (int) (185f * alpha);
            // Glowing translucent fill.
            fillPaint.setColor(0x5538BDF8);
            fillPaint.setAlpha((int) (fillPaint.getAlpha() * alpha));
            canvas.drawCircle(m.x1, m.y1, m.radius, fillPaint);
            // Outer glow.
            glowPaint.setColor(0xFF38BDF8);
            glowPaint.setAlpha((int) (95f * alpha));
            glowPaint.setStrokeWidth(dp(7f));
            canvas.drawCircle(m.x1, m.y1, m.radius, glowPaint);
            // Crisp rim.
            strokePaint.setColor(0xFF67E8F9);
            strokePaint.setAlpha(a);
            strokePaint.setStrokeWidth(dp(2.2f));
            canvas.drawCircle(m.x1, m.y1, m.radius, strokePaint);
            // Inner highlight.
            corePaint.setColor(0xCCE0F2FE);
            corePaint.setAlpha((int) (150f * alpha));
            corePaint.setStrokeWidth(dp(1.2f));
            canvas.drawCircle(m.x1, m.y1, Math.max(dp(2f), m.radius * 0.52f), corePaint);
        }

        private void drawArrowMark(Canvas canvas, Mark m, float alpha) {
            float dx = m.x2 - m.x1;
            float dy = m.y2 - m.y1;
            float len = (float) Math.hypot(dx, dy);
            if (len < dp(2f)) {
                return;
            }
            glowPaint.setColor(0xFF38BDF8);
            glowPaint.setAlpha((int) (90f * alpha));
            glowPaint.setStrokeWidth(dp(8f));
            canvas.drawLine(m.x1, m.y1, m.x2, m.y2, glowPaint);

            strokePaint.setColor(0xFF67E8F9);
            strokePaint.setAlpha((int) (220f * alpha));
            strokePaint.setStrokeWidth(dp(3f));
            canvas.drawLine(m.x1, m.y1, m.x2, m.y2, strokePaint);

            float ux = dx / len;
            float uy = dy / len;
            float headLen = Math.min(dp(22f), Math.max(dp(12f), len * 0.22f));
            float px = -uy;
            float py = ux;
            float baseX = m.x2 - ux * headLen;
            float baseY = m.y2 - uy * headLen;
            float wing = headLen * 0.52f;
            arrowHead.reset();
            arrowHead.moveTo(m.x2, m.y2);
            arrowHead.lineTo(baseX + px * wing, baseY + py * wing);
            arrowHead.lineTo(baseX - px * wing, baseY - py * wing);
            arrowHead.close();
            fillPaint.setColor(0xFF67E8F9);
            fillPaint.setAlpha((int) (230f * alpha));
            canvas.drawPath(arrowHead, fillPaint);
        }

        private void drawBoxMark(Canvas canvas, Mark m, float alpha) {
            float left = Math.min(m.x1, m.x2);
            float top = Math.min(m.y1, m.y2);
            float right = Math.max(m.x1, m.x2);
            float bottom = Math.max(m.y1, m.y2);
            float radius = dp(8f);
            boxRect.set(left, top, right, bottom);

            fillPaint.setColor(0x4438BDF8);
            fillPaint.setAlpha((int) (fillPaint.getAlpha() * alpha));
            canvas.drawRoundRect(boxRect, radius, radius, fillPaint);

            glowPaint.setColor(0xFF38BDF8);
            glowPaint.setAlpha((int) (85f * alpha));
            glowPaint.setStrokeWidth(dp(8f));
            canvas.drawRoundRect(boxRect, radius, radius, glowPaint);

            strokePaint.setColor(0xFF67E8F9);
            strokePaint.setAlpha((int) (220f * alpha));
            strokePaint.setStrokeWidth(dp(2.6f));
            canvas.drawRoundRect(boxRect, radius, radius, strokePaint);

            corePaint.setColor(0xCCE0F2FE);
            corePaint.setAlpha((int) (140f * alpha));
            corePaint.setStrokeWidth(dp(1.1f));
            canvas.drawRoundRect(boxRect, radius, radius, corePaint);
        }
    }

    private List<Mark> snapshotMarks() {
        // Called only from the UI thread inside InkView.onDraw.
        return new ArrayList<>(marks);
    }
}
