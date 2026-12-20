package soloassist.util;

/**
 * Pure combat math (no game classes): angular FOV, frame-rate independent smoothing, target score packing,
 * the threat estimate and closest approach. Covered by test/soloassist/util/FightMathTest.java.
 */
public final class FightMath {
    private FightMath() {}

    /** Score packing: primary * TIER + tie break, tie break clamped to [0, TIER). */
    public static final double TIER = 1e8;

    /** Absolute difference of two angles in degrees, in [0, 180]. */
    public static double angleDiffDeg(double a, double b) {
        double d = (a - b) % 360.0;
        if (d < 0) d += 360.0;
        return d > 180.0 ? 360.0 - d : d;
    }

    /**
     * True when target (tx, ty) lies within halfDeg of the direction origin -> (dirX, dirY), all relative to the
     * same origin (ox, oy). A target on the origin counts as inside; a zero direction accepts everything.
     */
    public static boolean inCone(double ox, double oy, double dirX, double dirY, double tx, double ty, double halfDeg) {
        double ax = dirX - ox, ay = dirY - oy, bx = tx - ox, by = ty - oy;
        double la = ax * ax + ay * ay, lb = bx * bx + by * by;
        if (la < 1e-9 || lb < 1e-9) return true;
        if (halfDeg >= 180.0) return true;
        if (halfDeg <= 0.0) return false;
        double cos = (ax * bx + ay * by) / Math.sqrt(la * lb);
        return cos >= Math.cos(Math.toRadians(halfDeg));
    }

    /**
     * Fraction of the remaining gap closed after dt seconds. smooth 0..95 is the percent of the gap still left after
     * one 60 Hz frame (0 = snap, 95 = very slow); the result does not depend on frame rate.
     */
    public static double smoothAlpha(int smooth, double dt) {
        if (smooth <= 0) return 1.0;
        if (!(dt > 0)) return 0.0;
        double keep = Math.min(95, smooth) / 100.0;
        return 1.0 - Math.pow(keep, dt * 60.0);
    }

    /** One smoothing step from cur toward target. */
    public static double smoothStep(double cur, double target, int smooth, double dt) {
        return cur + (target - cur) * smoothAlpha(smooth, dt);
    }

    /** Lower wins: primary rank, then tie break (e.g. cursor distance squared). */
    public static double score(double primary, double tie) {
        if (Double.isNaN(tie) || tie < 0) tie = 0;
        if (tie >= TIER) tie = TIER - 1;
        return primary * TIER + tie;
    }

    /** Health rank: fraction first (per mille), absolute health second. Lower = weaker. */
    public static double healthRank(int health, int maxHealth) {
        double frac = maxHealth > 0 ? Math.max(0, Math.min(1, health / (double) maxHealth)) : 1.0;
        return Math.round(frac * 1000.0) * 1e6 + Math.max(0, Math.min(999999, health));
    }

    /**
     * Threat 0..1. dmgFrac = one hit as a fraction of my max health; dist = edge distance px; nearPx = distance at
     * which proximity is 1 fading to 0 at farPx; approach = closing speed / mob speed (-1..1, positive = coming at me);
     * recentHit = it was the last mob to damage me.
     */
    public static float threat(double dmgFrac, double dist, double nearPx, double farPx, double approach, boolean recentHit) {
        double pot = clamp01(dmgFrac * 4.0);           // a quarter of my health per hit is as bad as it gets
        double prox;
        if (dist <= nearPx) prox = 1.0;
        else if (dist >= farPx || farPx <= nearPx) prox = 0.0;
        else prox = 1.0 - (dist - nearPx) / (farPx - nearPx);
        double app = clamp01(approach);
        double t = 0.40 * pot + 0.30 * prox + 0.15 * app * (0.5 + 0.5 * prox) + (recentHit ? 0.15 : 0.0);
        return (float) clamp01(t);
    }

    /** Time of closest approach to the origin of a point at (rx, ry) moving with (vx, vy); 0 when receding or static. */
    public static double closestTime(double rx, double ry, double vx, double vy) {
        double vv = vx * vx + vy * vy;
        if (vv < 1e-12) return 0;
        double t = -(rx * vx + ry * vy) / vv;
        return t > 0 ? t : 0;
    }

    /** Squared distance to the origin at time t of the same moving point. */
    public static double distSqAt(double rx, double ry, double vx, double vy, double t) {
        double x = rx + vx * t, y = ry + vy * t;
        return x * x + y * y;
    }

    /** Closing speed toward the origin (positive = approaching) of a point at r with velocity v. */
    public static double closingSpeed(double rx, double ry, double vx, double vy) {
        double l = Math.sqrt(rx * rx + ry * ry);
        if (l < 1e-9) return 0;
        return -(rx * vx + ry * vy) / l;
    }

    public static double clamp01(double v) {
        if (Double.isNaN(v)) return 0;
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    /** True when the segment (x1,y1)-(x2,y2) touches the axis-aligned rectangle (Liang-Barsky clipping, no allocation). */
    public static boolean segmentHitsRect(float x1, float y1, float x2, float y2, float rx, float ry, float rw, float rh) {
        float t0 = 0f, t1 = 1f, dx = x2 - x1, dy = y2 - y1;
        for (int i = 0; i < 4; i++) {
            float p, q;
            switch (i) {
                case 0: p = -dx; q = x1 - rx; break;
                case 1: p = dx; q = rx + rw - x1; break;
                case 2: p = -dy; q = y1 - ry; break;
                default: p = dy; q = ry + rh - y1; break;
            }
            if (p == 0f) { if (q < 0f) return false; continue; }
            float r = q / p;
            if (p < 0f) { if (r > t1) return false; if (r > t0) t0 = r; }
            else { if (r < t0) return false; if (r < t1) t1 = r; }
        }
        return true;
    }
}
