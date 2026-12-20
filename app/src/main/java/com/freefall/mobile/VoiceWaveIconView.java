package com.freefall.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.View;

/**
 * Stardive voice wave icon: exact 3-path white vector mark from the
 * (340, 200, 270, 255) viewBox. Path 2 (inner wave) and Path 3 (outer wave)
 * pulse smoothly between alpha 0.35 and 1.0, staggered, modulated by mic RMS
 * while listening or speaking.
 */
public class VoiceWaveIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path facePath = new Path();
    private final Path innerWavePath = new Path();
    private final Path outerWavePath = new Path();

    private boolean waveActive = false;
    private float inputLevel = 0f;

    public VoiceWaveIconView(Context context) {
        super(context);
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(14f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);

        // Path 1 (Face)
        facePath.moveTo(447f, 215f);
        facePath.lineTo(490f, 255f);
        facePath.cubicTo(497f, 262f, 499f, 270f, 494f, 277f);
        facePath.lineTo(462f, 298f);
        facePath.cubicTo(457f, 303f, 460f, 310f, 455f, 316f);
        facePath.lineTo(432f, 336f);
        facePath.cubicTo(420f, 345f, 414f, 352f, 424f, 362f);
        facePath.cubicTo(436f, 374f, 442f, 384f, 440f, 396f);
        facePath.cubicTo(438f, 410f, 432f, 420f, 424f, 426f);
        facePath.cubicTo(416f, 432f, 404f, 434f, 394f, 432f);
        facePath.lineTo(355f, 422f);

        // Path 2 (Inner wave)
        innerWavePath.moveTo(520f, 318f);
        innerWavePath.cubicTo(546f, 330f, 552f, 372f, 520f, 402f);

        // Path 3 (Outer wave)
        outerWavePath.moveTo(548f, 283f);
        outerWavePath.cubicTo(600f, 305f, 606f, 400f, 550f, 440f);

        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setInputLevel(float level) {
        float clamped = Math.max(0f, Math.min(1f, level));
        if (Math.abs(clamped - inputLevel) > 0.005f) {
            inputLevel = clamped;
            if (waveActive) {
                postInvalidateOnAnimation();
            }
        }
    }

    public void setWaveActive(boolean active) {
        if (waveActive != active) {
            waveActive = active;
            invalidate();
        }
    }

    private static float pulse(float phase) {
        float s = (float) Math.sin(phase * Math.PI * 2.0);
        return 0.5f + 0.5f * s;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float innerAlpha;
        float outerAlpha;
        if (waveActive) {
            long now = SystemClock.uptimeMillis();
            float cycle = (now % 1150L) / 1150f;
            float amplitude = 0.55f + 0.45f * inputLevel;
            innerAlpha = 0.35f + 0.65f * (pulse(cycle) * amplitude);
            outerAlpha = 0.35f + 0.65f * (pulse((cycle + 0.24f) % 1f) * amplitude);
            innerAlpha = Math.max(0.35f, Math.min(1f, innerAlpha));
            outerAlpha = Math.max(0.35f, Math.min(1f, outerAlpha));
        } else {
            innerAlpha = 0.35f;
            outerAlpha = 0.35f;
        }

        canvas.save();
        canvas.scale(w / 270f, h / 255f);
        canvas.translate(-340f, -200f);

        paint.setAlpha(255);
        canvas.drawPath(facePath, paint);
        paint.setAlpha(Math.round(innerAlpha * 255f));
        canvas.drawPath(innerWavePath, paint);
        paint.setAlpha(Math.round(outerAlpha * 255f));
        canvas.drawPath(outerWavePath, paint);
        canvas.restore();

        if (waveActive) {
            postInvalidateOnAnimation();
        }
    }
}
