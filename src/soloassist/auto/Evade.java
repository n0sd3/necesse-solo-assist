package soloassist.auto;

import necesse.entity.mobs.PlayerMob;
import necesse.level.gameObject.GameObject;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Keys;
import soloassist.util.ThreatMath;

/**
 * Auto-evade: steps out of the way of what FightThreats predicts will hit the player: sideways from hostile
 * projectiles, out of hostile hit areas and boss telegraphs (Config.dodgeAreas) and sideways from mobs charging in
 * (Config.dodgeMelee). Uses its own movement layer in InputFake, so it also works during autonomous modes. Real
 * movement keys always win; never with strict server authority. Client thread only.
 */
public final class Evade {
    private static long threatSince;
    private static int threatDelay;
    private static boolean active;

    private Evade() {}

    public static void onLeftWorld() { threatSince = 0; threatDelay = 0; active = false; }

    /** True while a dodge step is being applied this tick. */
    public static boolean active() { return active; }

    public static void tick(Ctx c) {
        active = false;
        if (!Config.autoEvade || Act.inMenu(c) || Keys.userMoving() || Act.paralyzed(c.me) || c.client.hasStrictServerAuthority()) {
            threatSince = 0; // a threat seen before the pause must not fire instantly when it ends
            return;
        }
        PlayerMob me = c.me;
        FightThreats.Threat best = null;
        for (int i = 0, n = FightThreats.count(); i < n; i++) {
            FightThreats.Threat t = FightThreats.get(i);
            if (t == null || !t.onCourse) continue;
            if ((t.kind == FightThreats.AREA || t.kind == FightThreats.TELEGRAPH) && !Config.dodgeAreas) continue;
            if (t.kind == FightThreats.MELEE && !Config.dodgeMelee) continue;
            if (best == null || t.tHit < best.tHit) best = t;
        }
        if (best == null) { threatSince = 0; return; }
        long now = System.currentTimeMillis();
        if (threatSince == 0) { threatSince = now; threatDelay = Reaction.dodgeMs(); }
        if (now - threatSince < threatDelay) return; // humanized: the eyes need a moment before the legs move
        float nx, ny;
        if (best.kind == FightThreats.AREA || best.kind == FightThreats.TELEGRAPH) {
            nx = ThreatMath.exitX(best.x, best.y, me.x, me.y); // straight away from the centre = nearest way out
            ny = ThreatMath.exitY(best.x, best.y, me.x, me.y);
        } else {
            float len = (float) Math.sqrt(best.vx * best.vx + best.vy * best.vy);
            if (len < 1e-3f) return;
            nx = -best.vy / len;
            ny = best.vx / len; // perpendicular to the flight / charge
            float t = Math.max(0f, ThreatMath.closestTime(best.x, best.y, best.vx, best.vy, me.x, me.y));
            float cx = me.x - (best.x + best.vx * t), cy = me.y - (best.y + best.vy * t);
            if (nx * cx + ny * cy < 0f) { nx = -nx; ny = -ny; } // towards the side we are already on
        }
        int dx = ThreatMath.quant(nx), dy = ThreatMath.quant(ny);
        if (dx == 0 && dy == 0) return;
        if (blocked(c.level, me, dx, dy)) {
            if (best.kind == FightThreats.AREA || best.kind == FightThreats.TELEGRAPH) {
                // try the two sideways diagonals before giving up (walking back into the zone helps nobody)
                int ax = dx - dy, ay = dy + dx, bx = dx + dy, by = dy - dx;
                ax = Integer.signum(ax); ay = Integer.signum(ay); bx = Integer.signum(bx); by = Integer.signum(by);
                if (!blocked(c.level, me, ax, ay)) { dx = ax; dy = ay; }
                else if (!blocked(c.level, me, bx, by)) { dx = bx; dy = by; }
                else return;
            } else {
                dx = -dx; dy = -dy;
                if (blocked(c.level, me, dx, dy)) return;
            }
        }
        InputFake.evade(dx, dy);
        MoveIntent.dir("Auto esquiva", me, dx, dy, 56f, best.kind == FightThreats.PROJECTILE ? "saindo da linha do projetil"
                : best.kind == FightThreats.MELEE ? "saindo do caminho da investida"
                : best.label != null ? "saindo da area: " + best.label : "saindo da area de dano");
        active = true;
    }

    /** True when one step (32 px) in this direction runs into a solid tile or object. */
    static boolean blocked(Level level, PlayerMob me, int dx, int dy) {
        int tx = (int) Math.floor((me.x + dx * 32f) / 32f), ty = (int) Math.floor((me.y + dy * 32f) / 32f);
        if (level.isSolidTile(tx, ty)) return true;
        GameObject o = level.getObject(tx, ty);
        return o != null && o.isSolid(level, tx, ty);
    }
}
