package soloassist;

import java.awt.Rectangle;
import java.awt.geom.Line2D;
import java.awt.geom.Point2D;
import java.util.HashMap;
import java.util.Iterator;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.projectile.Projectile;
import necesse.level.maps.CollisionFilter;
import necesse.level.maps.Level;

/**
 * Where to aim a projectile so it meets a moving mob. The game's own predictor is a single step: it times the flight
 * to where the target is NOW and moves the target by that much, so a target walking away or towards you is always
 * missed by the difference. This one repeats the step until the flight time matches the predicted point, smooths the
 * velocity over a few frames, backs off while the target is turning, never leads through a wall and caps the lead by
 * how far away the target is. Client thread only.
 */
public final class Lead {
    private static final int ITERATIONS = 4;
    private static final float TURN_COS = 0.25f;          // direction change sharper than this counts as turning
    private static final long TURN_MILLIS = 350L;
    private static final long STALE_NANOS = 600000000L;
    private static final float SMOOTH_SECONDS = 0.12f;
    private static final float MIN_SPEED = 0.01f;

    private static final class Track {
        float dx, dy;
        long at, turnUntil;
    }

    private static final HashMap<Integer, Track> tracks = new HashMap<Integer, Track>();
    private static final CollisionFilter WALLS = new CollisionFilter().mobCollision();

    private Lead() {}

    /** Aim point (level px) for a projectile of the given speed (the same unit the game's predictor takes). */
    public static Point2D.Float predict(PlayerMob me, Mob m, float speed) {
        Rectangle hb = m.getHitBox();
        float cx = hb.x + hb.width / 2f, cy = hb.y + hb.height / 2f;
        if (speed <= 0f || me == null) return new Point2D.Float(cx, cy);
        long now = System.nanoTime();
        Track t = track(m, now);
        float vx = t.dx, vy = t.dy;
        if (vx * vx + vy * vy < MIN_SPEED * MIN_SPEED) return new Point2D.Float(cx, cy);

        // fixed point of: displacement = velocity * flightTime(distance to the displaced point). The game's function
        // returns target + velocity * time(target), so the displacement is the difference to what went in.
        float px = cx, py = cy, lx = 0f, ly = 0f;
        for (int i = 0; i < ITERATIONS; i++) {
            Point2D.Float q = Projectile.getPredictedTargetPos(px, py, vx, vy, me.x, me.y, speed, 0f);
            lx = q.x - px;
            ly = q.y - py;
            px = cx + lx;
            py = cy + ly;
            if (Float.isNaN(px) || Float.isNaN(py)) return new Point2D.Float(cx, cy);
        }
        if (now < t.turnUntil * 1000000L) { lx *= 0.5f; ly *= 0.5f; } // turning: the straight line is a worse guess

        float dist = (float) Math.hypot(cx - me.x, cy - me.y);
        float cap = Math.max(96f, Math.min(360f, dist * 0.6f));
        float len = (float) Math.sqrt(lx * lx + ly * ly);
        if (len > cap) { lx *= cap / len; ly *= cap / len; len = cap; }

        // the target cannot walk through walls: shorten the lead until the segment is free
        Level level = m.getLevel();
        if (level != null && len > 8f) {
            for (int i = 0; i < 4; i++) {
                if (!level.collides(new Line2D.Float(cx, cy, cx + lx, cy + ly), WALLS)) break;
                lx *= 0.5f;
                ly *= 0.5f;
            }
        }
        return new Point2D.Float(cx + lx, cy + ly);
    }

    /** Smoothed copy of the mob's own velocity (same units the game's predictor expects). */
    private static Track track(Mob m, long now) {
        Integer id = Integer.valueOf(m.getUniqueID());
        Track t = tracks.get(id);
        if (t == null || now - t.at > STALE_NANOS) {
            if (tracks.size() > 64) prune(now);
            if (t == null) { t = new Track(); tracks.put(id, t); }
            t.dx = m.dx;
            t.dy = m.dy;
            t.at = now;
            t.turnUntil = 0;
            return t;
        }
        float dt = (now - t.at) / 1.0e9f;
        if (dt < 0.004f) return t; // several calls in one frame: sample once
        float a = 1f - (float) Math.exp(-dt / SMOOTH_SECONDS);
        float s1 = (float) Math.sqrt(t.dx * t.dx + t.dy * t.dy), s2 = (float) Math.sqrt(m.dx * m.dx + m.dy * m.dy);
        if (s1 > MIN_SPEED * 4 && s2 > MIN_SPEED * 4) {
            float cos = (t.dx * m.dx + t.dy * m.dy) / (s1 * s2);
            if (cos < TURN_COS) {
                t.turnUntil = now / 1000000L + TURN_MILLIS;
                a = 1f; // follow the new heading at once
            }
        }
        t.dx += (m.dx - t.dx) * a;
        t.dy += (m.dy - t.dy) * a;
        t.at = now;
        return t;
    }

    private static void prune(long now) {
        for (Iterator<Track> it = tracks.values().iterator(); it.hasNext();) {
            if (now - it.next().at > STALE_NANOS) it.remove();
        }
        if (tracks.size() > 64) tracks.clear();
    }

    public static void reset() { tracks.clear(); }
}
