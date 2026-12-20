package com.freefall.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Set-of-Mark number overlay: a fully pass-through (NOT_FOCUSABLE |
 * NOT_TOUCHABLE) full-screen overlay that draws small dark-glass numbered
 * badges over visible clickable accessibility nodes. Used by voice commands
 * like "show numbers" / "number dikhao" and "tap 5" / "5 dabao".
 */
public final class NumberOverlay {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static NumberOverlay instance;

    private final Context appContext;
    private final WindowManager windowManager;
    private View overlayView;
    private boolean attached;
    private List<Mark> marks = new ArrayList<>();

    private static final class Mark {
        final int number;
        final String label;
        final float cx;
        final float cy;

        Mark(int number, String label, float cx, float cy) {
            this.number = number;
            this.label = label;
            this.cx = cx;
            this.cy = cy;
        }
    }

    private NumberOverlay(Context context) {
        appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
    }

    private static NumberOverlay get(Context context) {
        if (instance == null) {
            instance = new NumberOverlay(context);
        }
        return instance;
    }

    /** Shows numbered badges for the supplied marks JSON array. */
    public static void show(Context context, JSONArray markArray) {
        if (context == null) {
            return;
        }
        final JSONArray copy = markArray == null ? new JSONArray() : markArray;
        MAIN.post(() -> get(context).showInternal(copy));
    }

    public static void show(JSONArray markArray) {
        ScreenAgentService svc = ScreenAgentService.getInstance();
        if (svc != null) {
            show(svc, markArray);
        }
    }

    public static void hide(Context context) {
        MAIN.post(() -> {
            if (instance != null) {
                instance.hideInternal();
            }
        });
    }

    public static void hide() {
        MAIN.post(() -> {
            if (instance != null) {
                instance.hideInternal();
            }
        });
    }

    public static void hideNow() {
        MAIN.post(() -> {
            if (instance != null) {
                instance.hideInternal();
            }
        });
    }

    private void showInternal(JSONArray markArray) {
        List<Mark> parsed = new ArrayList<>();
        for (int i = 0; markArray != null && i < markArray.length(); i++) {
            JSONObject o = markArray.optJSONObject(i);
            if (o == null) {
                continue;
            }
            int n = o.optInt("number", i + 1);
            parsed.add(new Mark(n, o.optString("label", ""),
                    (float) o.optDouble("cx", 0), (float) o.optDouble("cy", 0)));
        }
        marks = parsed;
        if (marks.isEmpty()) {
            hideInternal();
            return;
        }
        if (!ensureView()) {
            return;
        }
        overlayView.invalidate();
    }

    private void hideInternal() {
        marks = new ArrayList<>();
        if (overlayView != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Exception ignored) {
            }
            overlayView = null;
        }
        attached = false;
    }

    private boolean ensureView() {
        if (windowManager == null) {
            return false;
        }
        if (attached && overlayView != null) {
            return true;
        }
        View created = new NumberView(appContext, this);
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
            overlayView = created;
            attached = true;
            return true;
        } catch (Exception ignored) {
            overlayView = null;
            attached = false;
            return false;
        }
    }

    private static final class NumberView extends View {
        private final NumberOverlay owner;
        private final float density;
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF badgeRect = new RectF();

        NumberView(Context context, NumberOverlay owner) {
            super(context);
            this.owner = owner;
            density = getResources().getDisplayMetrics().density;
            setBackgroundColor(Color.TRANSPARENT);
            setClickable(false);
            setFocusable(false);

            shadowPaint.setStyle(Paint.Style.FILL);
            shadowPaint.setColor(0x88000000);
            fillPaint.setStyle(Paint.Style.FILL);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1.2f));
            innerRimPaint.setStyle(Paint.Style.STROKE);
            innerRimPaint.setStrokeWidth(dp(0.7f));
            innerRimPaint.setColor(0x55FFFFFF);
            textPaint.setColor(0xFFF0F9FF);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 11f);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            glintPaint.setStyle(Paint.Style.FILL);
            glintPaint.setColor(0x66FFFFFF);
        }

        private float dp(float v) {
            return v * density;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            for (Mark mark : owner.marks) {
                float cx = clamp(mark.cx, dp(14f), Math.max(dp(14f), w - dp(14f)));
                float cy = clamp(mark.cy, dp(14f), Math.max(dp(14f), h - dp(14f)));
                float radius = dp(10.5f);
                String label = mark.number > 99 ? "99+" : String.valueOf(mark.number);
                float textW = textPaint.measureText(label);
                if (textW > radius * 1.55f) {
                    radius = Math.min(dp(15f), textW * 0.68f + dp(4f));
                }
                float left = cx - radius;
                float top = cy - radius;
                float right = cx + radius;
                float bottom = cy + radius;
                badgeRect.set(left, top, right, bottom);

                // Soft drop shadow.
                canvas.drawRoundRect(new RectF(left + dp(1f), top + dp(2f),
                        right + dp(1f), bottom + dp(2.2f)), radius, radius, shadowPaint);

                // Dark glass body with a subtle metallic diagonal sheen.
                fillPaint.setShader(new LinearGradient(left, top, right, bottom,
                        new int[]{0xF0152236, 0xEE0B1220, 0xE6070A12},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(badgeRect, radius, radius, fillPaint);
                fillPaint.setShader(null);

                // Iridescent blue/amber bevel rim.
                rimPaint.setShader(new LinearGradient(left, top, right, bottom,
                        new int[]{0xFF38BDF8, 0xFF67E8F9, 0xFFFB923C, 0xFF2563EB},
                        new float[]{0f, 0.4f, 0.72f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(badgeRect, radius, radius, rimPaint);
                rimPaint.setShader(null);
                RectF inner = new RectF(left + dp(1.4f), top + dp(1.4f),
                        right - dp(1.4f), bottom - dp(1.4f));
                canvas.drawRoundRect(inner, radius - dp(1.2f), radius - dp(1.2f),
                        innerRimPaint);

                // Tiny top glass highlight.
                canvas.drawRoundRect(new RectF(left + radius * 0.5f, top + dp(1.8f),
                        right - radius * 0.5f, top + dp(4.2f)), dp(1.4f), dp(1.4f),
                        glintPaint);

                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(label, cx, baseline, textPaint);

                // Optional tiny dot so unlabeled clickable elements still feel marked.
                if (mark.label != null && mark.label.trim().isEmpty()) {
                    Paint dot = glintPaint;
                    dot.setColor(0xAA67E8F9);
                    canvas.drawCircle(cx, bottom + dp(2f), dp(1.1f), dot);
                    dot.setColor(0x66FFFFFF);
                }
            }
        }

        private static float clamp(float v, float min, float max) {
            if (v < min) {
                return min;
            }
            return Math.min(v, max);
        }
    }
}
