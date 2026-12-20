package com.freefall.mobile;

import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Stardive v1.2.0 human gesture engine.
 *
 * Plain-Java WindMouse physics (gravity 9, wind 3, max step 15, damped
 * distance 12) rendered as multi-point Android Paths and dispatched through
 * GestureDescription.StrokeDescription. Three user-switchable modes:
 *
 *   STRAIGHT     - direct path, ~90ms tap
 *   HUMAN_CURVE  - default; WindMouse + cubic Bezier smoothing, ease-in/out,
 *                  randomized 55-115ms tap duration and subtle +/-4dp
 *                  Gaussian jitter clamped strictly inside the target safe box
 *   ORBIT_ARC    - circular/curved loop drags via Path.arcTo multi-segment
 *                  arcs for curved swipes, radial and joystick motion
 */
public final class HumanGestureEngine {
    public static final String MODE_STRAIGHT = "straight";
    public static final String MODE_HUMAN_CURVE = "human_curve";
    public static final String MODE_ORBIT_ARC = "orbit_arc";
    public static final String DEFAULT_MODE = MODE_HUMAN_CURVE;

    public static final float GRAVITY = 9f;
    public static final float WIND = 3f;
    public static final float MAX_STEP = 15f;
    public static final float DAMPED_DISTANCE = 12f;

    public static final float JITTER_SIGMA_DP = 4f;
    public static final long STRAIGHT_TAP_MS = 90L;
    public static final long HUMAN_TAP_MIN_MS = 55L;
    public static final long HUMAN_TAP_MAX_MS = 115L;

    private static final float SQRT3 = (float) Math.sqrt(3.0);
    private static final float SQRT5 = (float) Math.sqrt(5.0);
    private static final int MAX_PATH_POINTS = 1200;

    private HumanGestureEngine() {
    }

    public static final class GesturePlan {
        public final Path path;
        public final long durationMs;
        public final float x;
        public final float y;
        public final String mode;

        GesturePlan(Path path, long durationMs, float x, float y, String mode) {
            this.path = path;
            this.durationMs = durationMs;
            this.x = x;
            this.y = y;
            this.mode = mode;
        }
    }

    public static String normalizeMode(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT)
                .replace('-', '_').replace(' ', '_');
        if (value.equals(MODE_STRAIGHT) || value.equals("line") || value.equals("direct")
                || value.equals("seedha")) {
            return MODE_STRAIGHT;
        }
        if (value.equals(MODE_ORBIT_ARC) || value.equals("orbit") || value.equals("arc")
                || value.equals("orbit_mode") || value.equals("arc_mode")
                || value.equals("curved") || value.equals("joystick")) {
            return MODE_ORBIT_ARC;
        }
        if (value.equals(MODE_HUMAN_CURVE) || value.equals("human") || value.equals("curve")
                || value.equals("natural") || value.equals("human_gesture")
                || value.equals("windmouse")) {
            return MODE_HUMAN_CURVE;
        }
        return DEFAULT_MODE;
    }

    /** Smooth ease-in/out curve used for human-like gesture pacing. */
    public static float easeInOut(float t) {
        float clamped = Math.max(0f, Math.min(1f, t));
        return clamped * clamped * (3f - 2f * clamped);
    }

    /**
     * WindMouse path generator in plain Java. Mirrors the classic physics:
     * gravity pulls toward the destination, wind adds bounded random drift,
     * and velocity is clipped by maxStep with damping inside dampedDistance.
     */
    public static List<float[]> windMousePoints(float startX, float startY,
                                                float destX, float destY,
                                                Random rng) {
        Random random = rng == null ? new Random() : rng;
        List<float[]> points = new ArrayList<>();
        points.add(new float[]{startX, startY});

        float x = startX;
        float y = startY;
        float vx = 0f;
        float vy = 0f;
        float wx = 0f;
        float wy = 0f;
        float maxStep = MAX_STEP;
        int guard = 0;
        while (guard++ < MAX_PATH_POINTS) {
            float dist = (float) Math.hypot(destX - x, destY - y);
            if (dist < 1f) {
                break;
            }
            float windCurrent = Math.min(WIND, dist);
            if (dist >= DAMPED_DISTANCE) {
                wx = wx / SQRT3 + (2f * random.nextFloat() - 1f) * windCurrent / SQRT5;
                wy = wy / SQRT3 + (2f * random.nextFloat() - 1f) * windCurrent / SQRT5;
            } else {
                wx /= SQRT3;
                wy /= SQRT3;
                if (maxStep < 3f) {
                    maxStep = random.nextFloat() * 3f + 3f;
                } else {
                    maxStep /= SQRT5;
                }
            }
            vx += wx + GRAVITY * (destX - x) / dist;
            vy += wy + GRAVITY * (destY - y) / dist;
            float velocity = (float) Math.hypot(vx, vy);
            if (velocity > maxStep) {
                float clip = maxStep / 2f + random.nextFloat() * maxStep / 2f;
                vx = (vx / velocity) * clip;
                vy = (vy / velocity) * clip;
            }
            float prevX = x;
            float prevY = y;
            x += vx;
            y += vy;
            int moveX = Math.round(x);
            int moveY = Math.round(y);
            if (Math.round(prevX) != moveX || Math.round(prevY) != moveY) {
                points.add(new float[]{moveX, moveY});
            }
        }
        float lastX = points.get(points.size() - 1)[0];
        float lastY = points.get(points.size() - 1)[1];
        if (Math.hypot(lastX - destX, lastY - destY) > 0.5f) {
            points.add(new float[]{destX, destY});
        }
        return points;
    }

    /** Straight multi-point path for STRAIGHT mode. */
    public static Path buildStraightPath(float x1, float y1, float x2, float y2) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        return path;
    }

    /**
     * HUMAN_CURVE path: WindMouse waypoints smoothed through cubic Bezier
     * segments (cubicTo) with ease-in/out control-point distribution.
     */
    public static Path buildHumanCurvePath(float startX, float startY,
                                           float destX, float destY, Random rng) {
        List<float[]> pts = windMousePoints(startX, startY, destX, destY, rng);
        if (pts.size() < 2) {
            pts.add(new float[]{startX, startY});
            pts.add(new float[]{destX, destY});
        }
        Path path = new Path();
        float[] first = pts.get(0);
        path.moveTo(first[0], first[1]);
        int n = pts.size();
        for (int i = 0; i < n - 1; i++) {
            float[] p0 = i == 0 ? pts.get(i) : pts.get(i - 1);
            float[] p1 = pts.get(i);
            float[] p2 = pts.get(i + 1);
            float[] p3 = i + 2 < n ? pts.get(i + 2) : p2;
            float ease = easeInOut((i + 1f) / (float) n);
            float c1x = p1[0] + (p2[0] - p0[0]) / 6f * ease;
            float c1y = p1[1] + (p2[1] - p0[1]) / 6f * ease;
            float c2x = p2[0] - (p3[0] - p1[0]) / 6f * ease;
            float c2y = p2[1] - (p3[1] - p1[1]) / 6f * ease;
            path.cubicTo(c1x, c1y, c2x, c2y, p2[0], p2[1]);
        }
        return path;
    }

    /**
     * ORBIT_ARC path: circular/curved drag built from multi-segment
     * Path.arcTo calls around a center offset perpendicular to the drag line.
     */
    public static Path buildOrbitArcPath(float startX, float startY,
                                         float endX, float endY, Random rng) {
        Random random = rng == null ? new Random() : rng;
        float dx = endX - startX;
        float dy = endY - startY;
        float dist = (float) Math.hypot(dx, dy);
        Path path = new Path();
        if (dist < 2f) {
            // Radial / joystick / loop gesture: draw a compact multi-segment
            // circular loop around the starting point.
            float radius = 36f;
            RectF oval = new RectF(startX - radius, startY - radius,
                    startX + radius, startY + radius);
            float startAngle = random.nextFloat() * 360f;
            float sweep = 300f + random.nextFloat() * 60f;
            int segments = 4;
            float segmentSweep = sweep / segments;
            path.moveTo(startX + radius, startY);
            for (int i = 0; i < segments; i++) {
                path.arcTo(oval, startAngle + i * segmentSweep, segmentSweep, i > 0);
            }
            return path;
        }
        float midX = (startX + endX) / 2f;
        float midY = (startY + endY) / 2f;
        float nx = -dy / dist;
        float ny = dx / dist;
        float side = random.nextBoolean() ? 1f : -1f;
        float offset = Math.min(dist * 0.28f, Math.max(24f, dist * 0.22f));
        float cx = midX + nx * offset * side;
        float cy = midY + ny * offset * side;
        float radius = (float) Math.hypot(startX - cx, startY - cy);
        if (radius < 4f) {
            radius = 4f;
        }
        RectF oval = new RectF(cx - radius, cy - radius, cx + radius, cy + radius);
        float startDeg = (float) Math.toDegrees(Math.atan2(startY - cy, startX - cx));
        float endDeg = (float) Math.toDegrees(Math.atan2(endY - cy, endX - cx));
        float delta = endDeg - startDeg;
        while (delta > 180f) {
            delta -= 360f;
        }
        while (delta < -180f) {
            delta += 360f;
        }
        // Make the arc visibly curved for short drags as well.
        float sweep = delta;
        if (Math.abs(sweep) < 55f) {
            sweep = side * (120f + random.nextFloat() * 70f);
        }
        int segments = 3;
        float segSweep = sweep / segments;
        path.moveTo(startX, startY);
        for (int i = 0; i < segments; i++) {
            path.arcTo(oval, startDeg + i * segSweep, segSweep, i > 0);
        }
        return path;
    }

    /**
     * Subtle +/-4dp Gaussian jitter around (x, y), strictly clamped inside the
     * target safe bounding box so the tap can never leak outside the target.
     */
    public static float[] jitterPointInSafeBox(float x, float y, RectF safeBox,
                                               float density, Random rng) {
        Random random = rng == null ? new Random() : rng;
        float sigma = JITTER_SIGMA_DP * (density <= 0f ? 1f : density);
        float jx = x + (float) random.nextGaussian() * sigma;
        float jy = y + (float) random.nextGaussian() * sigma;
        if (safeBox != null && safeBox.width() >= 0f && safeBox.height() >= 0f) {
            float left = safeBox.left;
            float right = safeBox.right;
            float top = safeBox.top;
            float bottom = safeBox.bottom;
            if (right < left) {
                float tmp = left;
                left = right;
                right = tmp;
            }
            if (bottom < top) {
                float tmp = top;
                top = bottom;
                bottom = tmp;
            }
            if (right - left > 0.02f) {
                jx = Math.max(left + 0.01f, Math.min(right - 0.01f, jx));
            } else {
                jx = left;
            }
            if (bottom - top > 0.02f) {
                jy = Math.max(top + 0.01f, Math.min(bottom - 0.01f, jy));
            } else {
                jy = top;
            }
        }
        return new float[]{jx, jy};
    }

    public static long tapDurationMs(String mode, Random rng) {
        String normalized = normalizeMode(mode);
        if (MODE_STRAIGHT.equals(normalized)) {
            return STRAIGHT_TAP_MS;
        }
        Random random = rng == null ? new Random() : rng;
        return HUMAN_TAP_MIN_MS + random.nextInt((int) (HUMAN_TAP_MAX_MS - HUMAN_TAP_MIN_MS + 1));
    }

    public static GesturePlan planTap(String mode, float x, float y, RectF safeBox,
                                      float density, Random rng) {
        String normalized = normalizeMode(mode);
        Random random = rng == null ? new Random() : rng;
        float tx = x;
        float ty = y;
        if (!MODE_STRAIGHT.equals(normalized)) {
            float[] jittered = jitterPointInSafeBox(x, y, safeBox, density, random);
            tx = jittered[0];
            ty = jittered[1];
        }
        Path path;
        if (MODE_STRAIGHT.equals(normalized)) {
            path = new Path();
            path.moveTo(tx, ty);
            path.lineTo(tx + 0.5f, ty);
        } else if (MODE_ORBIT_ARC.equals(normalized)) {
            path = new Path();
            path.moveTo(tx, ty);
            path.cubicTo(tx + 1.2f, ty - 1.0f, tx - 1.0f, ty + 1.2f, tx, ty);
        } else {
            // Human curve tap: tiny eased cubic micro-path at the jittered
            // point, keeping the touch strictly inside the safe box.
            path = new Path();
            path.moveTo(tx, ty);
            path.cubicTo(tx + 0.8f, ty + 0.4f, tx - 0.5f, ty + 0.8f, tx, ty);
        }
        long duration = tapDurationMs(normalized, random);
        return new GesturePlan(path, duration, tx, ty, normalized);
    }

    public static GesturePlan planSwipe(String mode, float x1, float y1,
                                        float x2, float y2, long durationMs,
                                        Random rng) {
        String normalized = normalizeMode(mode);
        Random random = rng == null ? new Random() : rng;
        Path path;
        if (MODE_STRAIGHT.equals(normalized)) {
            path = buildStraightPath(x1, y1, x2, y2);
        } else if (MODE_ORBIT_ARC.equals(normalized)) {
            path = buildOrbitArcPath(x1, y1, x2, y2, random);
        } else {
            path = buildHumanCurvePath(x1, y1, x2, y2, random);
        }
        long duration = Math.max(50L, durationMs);
        return new GesturePlan(path, duration, x2, y2, normalized);
    }

    public static GestureDescription.StrokeDescription buildStroke(Path path, long durationMs) {
        return new GestureDescription.StrokeDescription(path, 0L,
                Math.max(1L, durationMs));
    }

    public static GestureDescription buildGesture(Path path, long durationMs) {
        return new GestureDescription.Builder()
                .addStroke(buildStroke(path, durationMs))
                .build();
    }

    public static GestureDescription buildTapGesture(String mode, float x, float y,
                                                     RectF safeBox, float density,
                                                     Random rng) {
        GesturePlan plan = planTap(mode, x, y, safeBox, density, rng);
        return buildGesture(plan.path, plan.durationMs);
    }

    public static GestureDescription buildSwipeGesture(String mode, float x1, float y1,
                                                       float x2, float y2,
                                                       long durationMs, Random rng) {
        GesturePlan plan = planSwipe(mode, x1, y1, x2, y2, durationMs, rng);
        return buildGesture(plan.path, plan.durationMs);
    }
}
