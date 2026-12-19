package soloassist.auto;

import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.projectile.Projectile;
import necesse.level.gameObject.GameObject;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Keys;

/**
 * Auto-evade: steps sideways out of the path of hostile projectiles that would hit the player. Uses its own
 * movement layer in InputFake, so it also works during autonomous modes. Real movement keys always win.
 * Client thread only.
 */
public final class Evade {
    private static final float MAX_T = 2.8f;   // look-ahead in 250 ms units (~0.7 s)
    private static final float HIT_RADIUS = 30f;

    private static long threatSince;
    private static int threatDelay;

    private Evade() {}

    public static void tick(Ctx c) {
        if (!Config.autoEvade || Act.inMenu(c) || Keys.userMoving() || Act.paralyzed(c.me) || c.client.hasStrictServerAuthority()) return;
        PlayerMob me = c.me;
        float bestT = Float.MAX_VALUE, bnx = 0, bny = 0;
        for (Projectile p : c.level.entityManager.projectiles) {
            if (p == null || p.removed() || !p.canHitMobs) continue;
            Mob o = p.getOwner();
            if (o == null || o == me || !o.isHostile) continue;
            float vx = p.dx * p.speed, vy = p.dy * p.speed;
            float v2 = vx * vx + vy * vy;
            if (v2 < 1f) continue;
            float rx = me.x - p.x, ry = me.y - p.y;
            float t = (rx * vx + ry * vy) / v2;
            if (t <= 0f || t > MAX_T) continue;
            if (p.distance - p.traveledDistance < Math.sqrt(v2) * t - HIT_RADIUS) continue; // dies before arriving
            float cx = rx - vx * t, cy = ry - vy * t; // offset from the flight line at closest approach
            float miss = (float) Math.sqrt(cx * cx + cy * cy);
            if (miss > HIT_RADIUS + p.getWidth() / 2f) continue;
            if (t < bestT) {
                bestT = t;
                float len = (float) Math.sqrt(v2);
                float nx = -vy / len, ny = vx / len;       // perpendicular to the flight
                if (nx * cx + ny * cy < 0f) { nx = -nx; ny = -ny; } // towards the side we are already on
                bnx = nx;
                bny = ny;
            }
        }
        if (bestT == Float.MAX_VALUE) { threatSince = 0; return; }
        long now = System.currentTimeMillis();
        if (threatSince == 0) { threatSince = now; threatDelay = Reaction.dodgeMs(); }
        if (now - threatSince < threatDelay) return; // humanized: the eyes need a moment before the legs move
        int dx = bnx > 0.38f ? 1 : (bnx < -0.38f ? -1 : 0);
        int dy = bny > 0.38f ? 1 : (bny < -0.38f ? -1 : 0);
        if (blocked(c.level, me, dx, dy)) { dx = -dx; dy = -dy; if (blocked(c.level, me, dx, dy)) return; }
        if (dx != 0 || dy != 0) InputFake.evade(dx, dy);
    }

    /** True when one step (32 px) in this direction runs into a solid tile or object. */
    static boolean blocked(Level level, PlayerMob me, int dx, int dy) {
        int tx = (int) Math.floor((me.x + dx * 32f) / 32f), ty = (int) Math.floor((me.y + dy * 32f) / 32f);
        if (level.isSolidTile(tx, ty)) return true;
        GameObject o = level.getObject(tx, ty);
        return o != null && o.isSolid(level, tx, ty);
    }
}
