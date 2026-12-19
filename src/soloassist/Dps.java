package soloassist;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import necesse.engine.network.client.Client;
import necesse.engine.util.DPSTracker;
import necesse.entity.mobs.Attacker;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.MobWasHitEvent;
import necesse.entity.mobs.PlayerMob;
import necesse.level.maps.Level;

/**
 * Damage meter fed by the Mob.isHit patch. Mob.isHit also runs on "Server Thread" for the singleplayer server's
 * mobs, so only client-level mobs are counted and all state is guarded by the TRACKER monitor or volatile.
 */
public final class Dps {
    /** Vanilla accumulator: 5 s window, cleared after 2 s without a hit. Not thread-safe; lock on it. */
    public static final DPSTracker TRACKER = new DPSTracker();
    public static volatile int lastHitMobUniqueID = -1;
    /** World time (WorldEntity.getTime) of the last counted hit. */
    public static volatile long lastHitTime = Long.MIN_VALUE;

    /** Same accumulator for damage taken by the local player (guarded by itself). */
    public static final DPSTracker TAKEN = new DPSTracker();
    public static volatile String lastAttacker = null;
    public static volatile int lastTakenDamage;
    public static volatile long lastTakenTime = Long.MIN_VALUE;
    // etapa 1: mob that last hit the local player (aim assist priority); written before the time, read time first
    private static volatile int lastDamagerUniqueID = -1;
    private static volatile long lastDamagerMillis;
    private static final HashMap<String, Integer> takenBy = new HashMap<String, Integer>(); // guarded by TAKEN
    private static int takenTotal;                                                         // guarded by TAKEN

    private static int peak;            // guarded by TRACKER
    // guarded by TRACKER; everything resets when another world is loaded. Weak so a closed world is not pinned.
    private static WeakReference<Client> owner;

    private Dps() {}

    /** Called from the Mob.isHit exit advice; any thread. */
    public static void onMobHit(Mob mob, MobWasHitEvent e, Attacker attacker) {
        try {
            if (Panic.on || mob == null || e == null || attacker == null || e.wasPrevented || e.damage <= 0) return;
            Level level = mob.getLevel();
            if (level == null || !level.isClient()) return;
            Client c = level.getClient();
            if (c == null) return;
            PlayerMob me = c.getPlayer();
            if (me == null) return;
            if (mob == me) { onPlayerHit(mob, e, attacker); return; }
            if (attacker.getFirstPlayerOwner() != me) return;
            long now = mob.getWorldEntity().getTime();
            synchronized (TRACKER) {
                checkOwner(c);
                TRACKER.tick(now); // prune on insert: current() is not called while the panel is hidden
                TRACKER.addHit(now, e.damage);
            }
            lastHitMobUniqueID = mob.getUniqueID();
            lastHitTime = now;
        } catch (Throwable t) { Hooks.report(7, "dps", t); }
    }

    /** The local player was hit (client-side event of the singleplayer server's damage). */
    private static void onPlayerHit(Mob me, MobWasHitEvent e, Attacker attacker) {
        long now = me.getWorldEntity().getTime();
        String name = "?";
        try {
            Mob owner = attacker.getFirstAttackOwner();
            necesse.engine.localization.message.GameMessage gm = owner != null ? owner.getAttackerName() : attacker.getAttackerName();
            if (gm != null) name = gm.translate();
        } catch (Throwable t) { /* unnamed source */ }
        synchronized (TAKEN) {
            TAKEN.tick(now);
            TAKEN.addHit(now, e.damage);
            takenTotal += e.damage;
            Integer old = takenBy.get(name);
            if (takenBy.size() < 64 || old != null) takenBy.put(name, (old == null ? 0 : old) + e.damage);
        }
        lastAttacker = name;
        lastTakenDamage = e.damage;
        lastTakenTime = now;
        Mob src = attacker.getFirstAttackOwner();
        lastDamagerUniqueID = src != null ? src.getUniqueID() : -1;
        lastDamagerMillis = System.currentTimeMillis();
    }

    /** Unique ID of the mob that hit the local player within maxAgeMillis, or -1. Any thread. */
    public static int lastDamagerIfFresh(long maxAgeMillis) {
        long at = lastDamagerMillis;
        int id = lastDamagerUniqueID;
        return id != -1 && System.currentTimeMillis() - at <= maxAgeMillis ? id : -1;
    }

    /** Damage per second the player is taking right now. */
    public static int taken(Client c) {
        if (c == null || c.worldEntity == null) return 0;
        long now = c.worldEntity.getTime();
        synchronized (TAKEN) {
            TAKEN.tick(now);
            return TAKEN.getDPS(now);
        }
    }

    public static int takenTotal() {
        synchronized (TAKEN) { return takenTotal; }
    }

    /** Source that dealt the most damage to the player since the world was entered (or the last reset), or null. */
    public static String topAttacker() {
        synchronized (TAKEN) {
            String best = null;
            int bestV = 0;
            for (java.util.Map.Entry<String, Integer> en : takenBy.entrySet()) {
                if (en.getValue().intValue() > bestV) { bestV = en.getValue().intValue(); best = en.getKey(); }
            }
            return best;
        }
    }

    public static void resetTaken() {
        synchronized (TAKEN) { takenBy.clear(); takenTotal = 0; }
    }

    /** Current DPS of the local player; also maintains the peak. */
    public static int current(Client c) {
        if (c == null || c.worldEntity == null) return 0;
        long now = c.worldEntity.getTime();
        synchronized (TRACKER) {
            checkOwner(c);
            TRACKER.tick(now);
            int dps = TRACKER.getDPS(now);
            if (dps > peak) peak = dps;
            return dps;
        }
    }

    /** Hit times are per-world clocks, so hits of another world can neither expire nor be compared. Holds TRACKER. */
    private static void checkOwner(Client c) {
        if (owner != null && owner.get() == c) return;
        owner = new WeakReference<Client>(c);
        peak = 0;
        TRACKER.tick(Long.MAX_VALUE);   // "last hit older than the reset time" -> clears the hit list
        TRACKER.getDPS(Long.MAX_VALUE); // recomputes the cached value (0)
        lastHitMobUniqueID = -1;
        lastHitTime = Long.MIN_VALUE;
        synchronized (TAKEN) {
            TAKEN.tick(Long.MAX_VALUE);
            TAKEN.getDPS(Long.MAX_VALUE);
            takenBy.clear();
            takenTotal = 0;
        }
        lastAttacker = null;
        lastTakenTime = Long.MIN_VALUE;
    }

    public static int peak() {
        synchronized (TRACKER) { return peak; }
    }

    public static void resetPeak() {
        synchronized (TRACKER) { peak = 0; }
    }
}
