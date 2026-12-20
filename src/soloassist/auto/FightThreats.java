package soloassist.auto;

import java.awt.Rectangle;
import java.awt.Shape;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import necesse.entity.levelEvent.LevelEvent;
import necesse.entity.levelEvent.mobAbilityLevelEvent.HitboxEffectEvent;
import necesse.entity.mobs.GameDamage;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.projectile.Projectile;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;
import soloassist.util.ThreatMath;

/**
 * Snapshot (rebuilt at 20 Hz from Hooks.clientTick, independent of the automation switch so the ESP can use it) of
 * everything that can hurt the player soon: hostile projectiles, active hostile hitbox areas, mobs charging at the
 * player and boss telegraphs added by FightBosses. Read by Dodge, FightCore (escape), Potions (predictive heal) and FightEsp.
 * Fixed-size pooled storage: no allocation per tick. Client thread only.
 * API CONTRACT (fixed, other modules compile against it).
 */
public final class FightThreats {
    public static final int PROJECTILE = 0, AREA = 1, MELEE = 2, TELEGRAPH = 3;

    public static final class Threat {
        public int kind;
        /** current centre, level px */
        public float x, y;
        /** velocity, level px per second (0 for static areas) */
        public float vx, vy;
        /** hit radius (projectile half width + player margin, area/telegraph radius) */
        public float radius;
        /** seconds until closest approach / until the zone fires; negative = not on course to hit the player */
        public float tHit;
        /** predicted closest distance between the threat centre and the player centre at tHit */
        public float missDist;
        /** projectile path end (remaining range); for others = x,y */
        public float endX, endY;
        /** estimated damage, 0 if unknown */
        public int damage;
        /** AREA: the hitbox shape (level px) or null */
        public Shape shape;
        /** source mob, may be null (traps, removed owner) */
        public Mob source;
        /** short pt-BR label for ESP / HUD, may be null */
        public String label;
        /** true when predicted to hit the player within Config.dodgeLookMs */
        public boolean onCourse;
    }

    public static final int MAX = 64;
    private static final float MELEE_RANGE = 6 * 32f, CLOSE_RANGE = 3 * 32f;
    private static final float MIN_CHARGE_SPEED = 40f; // px/s closing speed that counts as "coming at me"
    private static final float AREA_MARGIN = 6f;

    private static final Threat[] POOL = new Threat[MAX];
    static { for (int i = 0; i < MAX; i++) POOL[i] = new Threat(); }
    private static int n;
    private static int danger, closeHostiles;
    private static float meX, meY, meHalf = 16f;
    private static final Rectangle SCRATCH = new Rectangle();

    /** Per class: the GameDamage field ("damage" for events, "collisionDamage" for mobs); NO_FIELD caches misses. */
    private static final HashMap<Class<?>, Field> EVENT_DMG = new HashMap<>(), MOB_DMG = new HashMap<>();
    private static final Field NO_FIELD;
    static {
        Field f = null;
        try { f = FightThreats.class.getDeclaredField("n"); } catch (Throwable ignored) {}
        NO_FIELD = f;
    }

    private FightThreats() {}

    public static void tick(Ctx c) {
        for (int i = 0; i < n; i++) { POOL[i].source = null; POOL[i].shape = null; POOL[i].label = null; }
        n = 0;
        danger = 0;
        closeHostiles = 0;
        if (c == null || c.me == null || c.level == null) return;
        PlayerMob me = c.me;
        meX = me.x;
        meY = me.y;
        try {
            Rectangle hb = me.getHitBox();
            meHalf = hb == null ? 16f : Math.max(hb.width, hb.height) / 2f;
        } catch (Throwable t) { meHalf = 16f; }
        float look = Math.max(0.05f, Config.dodgeLookMs / 1000f);
        try { scanProjectiles(c, me, look); } catch (Throwable t) { Hooks.report(26, "ameacas projeteis", t); }
        try { scanAreas(c, me); } catch (Throwable t) { Hooks.report(26, "ameacas areas", t); }
        try { scanMelee(c, me, look); } catch (Throwable t) { Hooks.report(26, "ameacas corpo a corpo", t); }
        int onCourse = 0;
        for (int i = 0; i < n; i++) if (POOL[i].onCourse) onCourse++;
        danger = ThreatMath.danger(incomingDamage(1f), me.getHealth(), me.getMaxHealth(), onCourse, closeHostiles);
    }

    private static void scanProjectiles(Ctx c, PlayerMob me, float look) {
        float range = Math.max(400f, Config.espRange);
        float rangeSq = range * range;
        for (Projectile p : c.level.entityManager.projectiles) {
            if (n >= MAX) return;
            if (p == null || p.removed() || !p.canHitMobs) continue;
            Mob owner = p.getOwner();
            if (owner != null && (owner == me || !owner.isHostile || owner.getFollowingMob() == me)) continue;
            if (p.isSameTeam(me)) continue;
            float rx = meX - p.x, ry = meY - p.y;
            if (rx * rx + ry * ry > rangeSq) continue;
            float vx = p.dx * p.speed * 4f, vy = p.dy * p.speed * 4f; // speed = px per 250 ms (Entity.getPositionAfterMillis)
            float v2 = vx * vx + vy * vy;
            if (v2 < 1f) continue;
            float t = ThreatMath.closestTime(p.x, p.y, vx, vy, meX, meY);
            if (t <= 0f) continue; // flying away
            float v = (float) Math.sqrt(v2);
            float rem = Math.max(0f, p.distance - p.traveledDistance);
            float radius = p.getWidth() / 2f + meHalf;
            Threat th = POOL[n++];
            th.kind = PROJECTILE;
            th.x = p.x; th.y = p.y; th.vx = vx; th.vy = vy;
            th.radius = radius;
            th.endX = p.x + vx / v * rem;
            th.endY = p.y + vy / v * rem;
            boolean reaches = v * t <= rem + radius;
            th.missDist = ThreatMath.distAt(p.x, p.y, vx, vy, meX, meY, t);
            th.tHit = reaches && th.missDist <= radius ? t : -1f;
            th.onCourse = th.tHit >= 0f && th.tHit <= look;
            th.damage = projectileDamage(p);
            th.shape = null;
            th.source = owner;
            th.label = owner == null ? "armadilha" : null;
        }
    }

    private static int projectileDamage(Projectile p) {
        try {
            GameDamage d = p.getDamage();
            return d == null ? 0 : Math.max(0, (int) d.damage);
        } catch (Throwable t) { return 0; }
    }

    private static void scanAreas(Ctx c, PlayerMob me) {
        Rectangle hb = me.getHitBox();
        SCRATCH.setBounds(hb.x - (int) AREA_MARGIN, hb.y - (int) AREA_MARGIN, hb.width + 2 * (int) AREA_MARGIN, hb.height + 2 * (int) AREA_MARGIN);
        for (LevelEvent ev : c.level.entityManager.events) {
            if (n >= MAX) return;
            if (!(ev instanceof HitboxEffectEvent) || ev.isOver()) continue;
            HitboxEffectEvent h = (HitboxEffectEvent) ev;
            Mob owner = h.owner;
            if (owner == null || owner == me || !owner.isHostile || owner.getFollowingMob() == me) continue;
            Shape shape = h.getHitBox();
            if (shape == null) continue;
            Rectangle b = shape.getBounds();
            if (b.width <= 0 && b.height <= 0) continue;
            float cx = b.x + b.width / 2f, cy = b.y + b.height / 2f;
            float dx = meX - cx, dy = meY - cy;
            float half = (float) Math.sqrt((double) b.width * b.width + (double) b.height * b.height) / 2f;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            if (dist > half + MELEE_RANGE * 2) continue;
            boolean inside = shape.intersects(SCRATCH);
            Threat th = POOL[n++];
            th.kind = AREA;
            th.x = cx; th.y = cy; th.vx = 0; th.vy = 0;
            th.radius = half;
            th.endX = cx; th.endY = cy;
            th.missDist = dist;
            th.tHit = inside ? 0f : -1f;
            th.onCourse = inside;
            th.damage = reflectDamage(EVENT_DMG, h, "damage");
            th.shape = shape;
            th.source = owner;
            th.label = null;
        }
    }

    private static void scanMelee(Ctx c, PlayerMob me, float look) {
        Mob mount = me.getMount();
        float maxSq = MELEE_RANGE * MELEE_RANGE, closeSq = CLOSE_RANGE * CLOSE_RANGE;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m == me || m == mount || !m.isHostile || m.isCritter || m.removed()) continue;
            if (m.getFollowingMob() == me) continue;
            float rx = meX - m.x, ry = meY - m.y;
            float d2 = rx * rx + ry * ry;
            if (d2 > maxSq) continue;
            if (d2 <= closeSq) closeHostiles++;
            if (n >= MAX) continue;
            float vx = m.dx * 4f, vy = m.dy * 4f; // Mob.moveX: x += dx * delta / 250 -> dx is px per 250 ms
            float dist = (float) Math.sqrt(d2);
            if (dist < 1f) continue;
            float closing = (vx * rx + vy * ry) / dist;
            float sp = (float) Math.sqrt(vx * vx + vy * vy);
            if (closing < MIN_CHARGE_SPEED || closing < 0.7f * sp) continue;
            float contact = meHalf;
            try {
                Rectangle mh = m.getHitBox();
                if (mh != null) contact += Math.max(mh.width, mh.height) / 2f;
            } catch (Throwable ignored) { contact += 16f; }
            float t = ThreatMath.contactTime(dist, contact, closing);
            Threat th = POOL[n++];
            th.kind = MELEE;
            th.x = m.x; th.y = m.y; th.vx = vx; th.vy = vy;
            th.radius = contact;
            th.endX = m.x; th.endY = m.y;
            th.tHit = t;
            th.missDist = t >= 0f ? ThreatMath.distAt(m.x, m.y, vx, vy, meX, meY, ThreatMath.closestTime(m.x, m.y, vx, vy, meX, meY)) : dist;
            if (th.missDist > contact) th.tHit = -1f;
            th.onCourse = th.tHit >= 0f && th.tHit <= look;
            th.damage = reflectDamage(MOB_DMG, m, "collisionDamage");
            th.shape = null;
            th.source = m;
            th.label = null;
        }
    }

    /** Reads a GameDamage field (static or instance, declared anywhere up the hierarchy) by cached reflection. */
    private static int reflectDamage(HashMap<Class<?>, Field> cache, Object o, String name) {
        Class<?> k = o.getClass();
        Field f = cache.get(k);
        if (f == null) {
            f = NO_FIELD;
            for (Class<?> s = k; s != null && s != Object.class && f == NO_FIELD; s = s.getSuperclass()) {
                try {
                    Field g = s.getDeclaredField(name);
                    if (GameDamage.class.isAssignableFrom(g.getType())) { g.setAccessible(true); f = g; }
                } catch (Throwable ignored) {}
            }
            cache.put(k, f);
        }
        if (f == NO_FIELD || f == null) return 0;
        try {
            Object v = f.get(Modifier.isStatic(f.getModifiers()) ? null : o);
            return v instanceof GameDamage ? Math.max(0, (int) ((GameDamage) v).damage) : 0;
        } catch (Throwable t) { return 0; }
    }

    public static int count() { return n; }

    public static Threat get(int i) { return i >= 0 && i < n ? POOL[i] : null; }

    /** On-course threat with the smallest tHit, or null. */
    public static Threat mostUrgent() {
        Threat best = null;
        for (int i = 0; i < n; i++) {
            Threat t = POOL[i];
            if (t.onCourse && (best == null || t.tHit < best.tHit)) best = t;
        }
        return best;
    }

    /** 0..100 aggregate danger (incoming damage vs current health, number of on-course threats, hostiles close by). */
    public static int danger() { return danger; }

    /** Damage predicted to land within the next `seconds` (sum of on-course threats' damage). */
    public static int incomingDamage(float seconds) {
        int sum = 0;
        for (int i = 0; i < n; i++) {
            Threat t = POOL[i];
            if (t.tHit >= 0f && t.tHit <= seconds && (t.onCourse || t.missDist <= t.radius || t.kind == AREA)) sum += t.damage;
        }
        return sum;
    }

    /** Used by FightBosses during its tick (after FightThreats.tick) to add a predicted attack zone. */
    public static void addTelegraph(float x, float y, float radius, float secondsUntil, int damage, Mob source, String label) {
        if (n >= MAX) return;
        Threat th = POOL[n++];
        float dx = meX - x, dy = meY - y;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        float t = Math.max(0f, secondsUntil);
        th.kind = TELEGRAPH;
        th.x = x; th.y = y; th.vx = 0; th.vy = 0;
        th.radius = radius;
        th.endX = x; th.endY = y;
        th.missDist = dist;
        boolean inside = dist <= radius + meHalf;
        th.tHit = inside ? t : -1f;
        th.onCourse = inside && t <= Math.max(0.05f, Config.dodgeLookMs / 1000f) + 0.3f; // a zone needs time to walk out of
        th.damage = Math.max(0, damage);
        th.shape = null;
        th.source = source;
        th.label = label;
        if (th.onCourse && danger < 100) {
            PlayerMob me = null;
            Ctx c = Ctx.current();
            if (c != null) me = c.me;
            if (me != null) {
                int on = 0;
                for (int i = 0; i < n; i++) if (POOL[i].onCourse) on++;
                danger = Math.max(danger, ThreatMath.danger(incomingDamage(1f), me.getHealth(), me.getMaxHealth(), on, closeHostiles));
            }
        }
    }

    /** Player half size used for the hit radii (px). */
    public static float playerHalf() { return meHalf; }

    public static void onLeftWorld() {
        for (int i = 0; i < MAX; i++) { POOL[i].source = null; POOL[i].shape = null; POOL[i].label = null; POOL[i].onCourse = false; }
        n = 0;
        danger = 0;
        closeHostiles = 0;
        EVENT_DMG.clear();
        MOB_DMG.clear();
    }
}
