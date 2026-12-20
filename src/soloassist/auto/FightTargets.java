package soloassist.auto;

import java.awt.Rectangle;
import necesse.engine.network.server.ServerClient;
import necesse.entity.mobs.GameDamage;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.projectile.Projectile;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Dps;
import soloassist.Hooks;
import soloassist.util.FightMath;

/**
 * Target scoring shared by the aimbot (AimAssist.search), kill aura and auto combat. Lower score = better target.
 * Pure scoring math lives in soloassist.util.FightMath so it can be unit tested.
 * API CONTRACT (fixed, other modules compile against it).
 */
public final class FightTargets {
    /** Index = Config.aimPriority / Config.auraPriority value. */
    public static final String[] MODE_NAMES = {"Mais perto do cursor", "Mais perto de voce", "Menor vida", "Chefe primeiro",
            "Quem te acertou por ultimo", "Maior ameaca", "Tipo de inimigo"};
    public static final int CURSOR = 0, PLAYER = 1, LOW_HP = 2, BOSS = 3, LAST_ATTACKER = 4, THREAT = 5, TYPE = 6;

    private static final int SLOT = 28;
    private static final long LAST_HIT_MAX_MILLIS = 5000L;
    private static final long RANGED_MAX_MILLIS = 6000L;

    // owners of recent hostile projectiles: uniqueID -> last seen (ms) and the largest projectile damage seen
    private static final int SHOOTERS = 64;
    private static final int[] shooterId = new int[SHOOTERS];
    private static final long[] shooterAt = new long[SHOOTERS];
    private static final float[] shooterDmg = new float[SHOOTERS];
    private static int shooterCount;

    // mob classes whose getCollisionDamage threw on the client: skipped from then on
    private static final int BAD_CAP = 32;
    private static final Class<?>[] badClass = new Class<?>[BAD_CAP];
    private static int badCount;

    private FightTargets() {}

    /** Score for one candidate (lower wins). cx/cy = cursor in level px (used by CURSOR mode and as tie break). */
    public static double score(int mode, PlayerMob me, Mob m, float cx, float cy) {
        Rectangle r = m.getSelectBox();
        double dx = r.x + r.width / 2.0 - cx, dy = r.y + r.height / 2.0 - cy;
        double cur = dx * dx + dy * dy;
        double p;
        switch (mode) {
            case PLAYER: { double px = m.x - me.x, py = m.y - me.y; p = px * px + py * py; break; }
            case LOW_HP: p = FightMath.healthRank(m.getHealth(), m.getMaxHealth()); break;
            case BOSS: p = m.isBoss() ? 0 : 1; break;
            case LAST_ATTACKER: p = m.getUniqueID() == Dps.lastDamagerIfFresh(LAST_HIT_MAX_MILLIS) ? 0 : 1; break;
            case THREAT: p = Math.round((1f - threatOf(me, m)) * 1000f); break;
            case TYPE: p = typeRank(m); break;
            default: return cur;   // CURSOR: plain cursor distance
        }
        return FightMath.score(p, cur);
    }

    private static double typeRank(Mob m) {
        switch (Config.aimTypeFirst) {
            case Config.TYPE_BOSS: return m.isBoss() ? 0 : 1;
            case Config.TYPE_FAST: return -Math.round(Math.max(0f, m.getSpeed()) * 10f);
            case Config.TYPE_STRONG: return -m.getMaxHealth();
            default: return shooterIndex(m.getUniqueID(), System.currentTimeMillis()) >= 0 ? 0 : 1; // TYPE_RANGED
        }
    }

    /** 0..1 threat estimate for a hostile mob against the player (damage potential, distance, aggro, incoming projectiles). */
    public static float threatOf(PlayerMob me, Mob m) {
        if (me == null || m == null) return 0f;
        int myMax = Math.max(1, me.getMaxHealth());
        float dmg = hitDamage(me, m);
        int si = shooterIndex(m.getUniqueID(), System.currentTimeMillis());
        if (si >= 0) dmg = Math.max(dmg, shooterDmg[si]);
        double dmgFrac;
        if (dmg > 0) {
            // armour on my side reduces it; Necesse armour subtracts about half its value from each hit
            dmgFrac = Math.max(1f, dmg - me.getArmor() * 0.5f) / myMax;
        } else {
            // nothing known: a tougher mob usually hits harder (proxy from its health and armour)
            dmgFrac = (m.getMaxHealth() / 20.0 + m.getArmor()) / myMax * 0.5;
            if (m.isBoss()) dmgFrac = Math.max(dmgFrac, 0.15);
        }
        double rx = m.x - me.x, ry = m.y - me.y;
        Rectangle hb = m.getHitBox();
        double dist = Math.max(0, Math.sqrt(rx * rx + ry * ry) - Math.max(hb.width, hb.height) / 2.0);
        double approach = FightMath.closingSpeed(rx, ry, m.dx, m.dy) / Math.max(1f, m.getSpeed());
        boolean hit = m.getUniqueID() == Dps.lastDamagerIfFresh(LAST_HIT_MAX_MILLIS);
        double near = si >= 0 ? 250 : 80, far = si >= 0 ? 900 : 600;   // shooters are dangerous from further away
        return FightMath.threat(dmgFrac, dist, near, far, approach, hit);
    }

    /** Contact damage of the mob as the game declares it, 0 if unknown. Classes that throw are remembered. */
    private static float hitDamage(PlayerMob me, Mob m) {
        Class<?> k = m.getClass();
        for (int i = 0; i < badCount; i++) if (badClass[i] == k) return 0f;
        try {
            GameDamage d = m.getCollisionDamage(me, false, (ServerClient) null);
            return d == null ? 0f : Math.max(0f, d.damage);
        } catch (Throwable t) {
            if (badCount < BAD_CAP) badClass[badCount++] = k;
            return 0f;
        }
    }

    /** Best hostile within range px of the player (edge distance), LOS-filtered if needLos, ranked by mode; null if none. */
    public static Mob best(Ctx c, float range, int mode, boolean needLos) {
        if (c == null || c.me == null || c.level == null) return null;
        PlayerMob me = c.me;
        float cx = c.camera != null ? c.camera.getMouseLevelPosX() : me.x;
        float cy = c.camera != null ? c.camera.getMouseLevelPosY() : me.y;
        boolean bossFirst = Config.bossFocus;
        Mob best = null;
        boolean bestBoss = false;
        double bestS = 0;
        try {
            for (Mob m : c.level.entityManager.mobs) {
                if (!valid(me, m, range)) continue;
                if (needLos && !Combat.clearShot(me, m)) continue;
                boolean boss = bossFirst && m.isBoss();
                double s = score(mode, me, m, cx, cy);
                if (best == null || (boss && !bestBoss) || (boss == bestBoss && s < bestS)) {
                    best = m; bestS = s; bestBoss = boss;
                }
            }
        } catch (Throwable t) { Hooks.report(SLOT, "alvos", t); }
        return best;
    }

    /** Number of hostiles within range px of the player. */
    public static int hostilesNear(Ctx c, float range) {
        if (c == null || c.me == null || c.level == null) return 0;
        int n = 0;
        try {
            for (Mob m : c.level.entityManager.mobs) if (valid(c.me, m, range)) n++;
        } catch (Throwable t) { Hooks.report(SLOT, "alvos", t); }
        return n;
    }

    private static boolean valid(PlayerMob me, Mob m, float range) {
        if (m == null || m == me || !m.isHostile || m.removed() || !m.isVisible() || m.getHealth() <= 0) return false;
        double rx = m.x - me.x, ry = m.y - me.y;
        Rectangle hb = m.getHitBox();
        double edge = Math.sqrt(rx * rx + ry * ry) - Math.max(hb.width, hb.height) / 2.0;
        if (edge > range) return false;
        return m.canBeTargeted(me, me.getNetworkClient());
    }

    /** 20 Hz bookkeeping (who fired projectiles recently, used by the TYPE_RANGED ranking). */
    public static void tick(Ctx c) {
        if (c == null || c.level == null || c.me == null) return;
        long now = System.currentTimeMillis();
        // drop stale entries (swap with last)
        for (int i = shooterCount - 1; i >= 0; i--) {
            if (now - shooterAt[i] > RANGED_MAX_MILLIS) {
                int l = --shooterCount;
                shooterId[i] = shooterId[l]; shooterAt[i] = shooterAt[l]; shooterDmg[i] = shooterDmg[l];
            }
        }
        PlayerMob me = c.me;
        for (Projectile p : c.level.entityManager.projectiles) {
            if (p == null || p.removed() || !p.canHitMobs) continue;
            Mob o = p.getOwner();
            if (o == null || o == me || !o.isHostile) continue;
            float dmg = 0f;
            try { GameDamage d = p.getDamage(); if (d != null) dmg = d.damage; } catch (Throwable ignored) {}
            record(o.getUniqueID(), now, dmg);
        }
    }

    private static void record(int id, long now, float dmg) {
        int i = shooterIndex(id, Long.MIN_VALUE);
        if (i < 0) {
            if (shooterCount < SHOOTERS) i = shooterCount++;
            else { // full: replace the oldest
                i = 0;
                for (int k = 1; k < SHOOTERS; k++) if (shooterAt[k] < shooterAt[i]) i = k;
            }
            shooterId[i] = id;
            shooterDmg[i] = 0f;
        }
        shooterAt[i] = now;
        if (dmg > shooterDmg[i]) shooterDmg[i] = dmg;
    }

    /** Index of id in the shooter table if seen within RANGED_MAX_MILLIS of now (now = Long.MIN_VALUE: any age). */
    private static int shooterIndex(int id, long now) {
        for (int i = 0; i < shooterCount; i++) {
            if (shooterId[i] != id) continue;
            return now == Long.MIN_VALUE || now - shooterAt[i] <= RANGED_MAX_MILLIS ? i : -1;
        }
        return -1;
    }

    public static void onLeftWorld() {
        shooterCount = 0;
        for (int i = 0; i < BAD_CAP; i++) badClass[i] = null;
        badCount = 0;
    }
}
