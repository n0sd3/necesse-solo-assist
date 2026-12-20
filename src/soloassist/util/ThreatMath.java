package soloassist.util;

/** Game-free geometry for the threat model (closest approach, contact time, danger score). */
public final class ThreatMath {
    private ThreatMath() {}

    /**
     * Time (s) of closest approach of a point moving from (px,py) with velocity (vx,vy) to the fixed target (tx,ty).
     * Negative when it is moving away; 0 when it does not move.
     */
    public static float closestTime(float px, float py, float vx, float vy, float tx, float ty) {
        float v2 = vx * vx + vy * vy;
        if (v2 < 1e-6f) return 0f;
        return ((tx - px) * vx + (ty - py) * vy) / v2;
    }

    /** Distance between the target and the moving point at time t. */
    public static float distAt(float px, float py, float vx, float vy, float tx, float ty, float t) {
        float cx = tx - (px + vx * t), cy = ty - (py + vy * t);
        return (float) Math.sqrt(cx * cx + cy * cy);
    }

    /**
     * Seconds until a mob at distance {@code dist} closing at {@code closing} px/s touches (centre gap
     * {@code contact}); 0 if already touching, negative if not closing.
     */
    public static float contactTime(float dist, float contact, float closing) {
        if (dist <= contact) return 0f;
        if (closing <= 1e-3f) return -1f;
        return (dist - contact) / closing;
    }

    /** Shortest exit direction of a circle: unit vector from the centre to the point (any unit vector if at the centre). */
    public static float exitX(float cx, float cy, float px, float py) {
        float dx = px - cx, dy = py - cy;
        float l = (float) Math.sqrt(dx * dx + dy * dy);
        return l < 1e-3f ? 1f : dx / l;
    }

    public static float exitY(float cx, float cy, float px, float py) {
        float dx = px - cx, dy = py - cy;
        float l = (float) Math.sqrt(dx * dx + dy * dy);
        return l < 1e-3f ? 0f : dy / l;
    }

    /** Quantise a direction component to -1/0/1 (8 directions, ~22.5 deg dead zone). */
    public static int quant(float c) { return c > 0.38f ? 1 : (c < -0.38f ? -1 : 0); }

    /**
     * 0..100 danger: incoming damage vs current health (dominant), on-course threat count, close hostiles and how
     * low health already is.
     */
    public static int danger(int incoming, int health, int maxHealth, int onCourse, int closeHostiles) {
        if (maxHealth <= 0) return 0;
        float hp = Math.max(1, health);
        float dmg = Math.min(1f, incoming / hp);            // 1 = this would kill
        float frac = Math.max(0f, Math.min(1f, health / (float) maxHealth));
        float s = dmg * 60f + Math.min(onCourse, 5) * 4f + Math.min(closeHostiles, 5) * 3f + (1f - frac) * 25f;
        if (incoming > 0 && incoming >= health) s = Math.max(s, 90f);
        return (int) Math.max(0f, Math.min(100f, s));
    }
}
