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

    /** Damage dealt to bosses only (guarded by TRACKER). */
    public static final DPSTracker BOSS = new DPSTracker();

    // ---- fight bookkeeping, all guarded by TRACKER. A fight starts with the first hit dealt or taken and ends after
    // FIGHT_GAP_MS of world time without one.
    private static final long FIGHT_GAP_MS = 6000L;
    private static boolean fightActive, fatiguePrev;
    private static long fightStart, fightLast;
    private static int fightDealt, fightTaken, fightBiggest, fightPotions;
    private static String fightBiggestSrc;
    private static final HashMap<String, Integer> fightBy = new HashMap<String, Integer>();
    /** Last finished fight (read by InfoPanel through lastFight()). */
    public static final class Summary {
        public long seconds;
        public int dealt, taken, biggest, potions, dps;
        public String biggestSrc;
        public String[] srcNames = new String[0];
        public int[] srcDamage = new int[0];
        public long endedAtMillis;
    }
    private static volatile Summary last;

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
            if (c == null || !c.isSingleplayer()) return;
            PlayerMob me = c.getPlayer();
            if (me == null) return;
            if (mob == me) { onPlayerHit(mob, e, attacker); return; }
            if (attacker.getFirstPlayerOwner() != me) return;
            long now = mob.getWorldEntity().getTime();
            synchronized (TRACKER) {
                checkOwner(c);
                TRACKER.tick(now); // prune on insert: current() is not called while the panel is hidden
                TRACKER.addHit(now, e.damage);
                if (mob.isBoss()) { BOSS.tick(now); BOSS.addHit(now, e.damage); }
                fightTouch(now);
                fightDealt += e.damage;
                String src = sourceName(me, attacker);
                if (e.damage > fightBiggest) { fightBiggest = e.damage; fightBiggestSrc = src; }
                Integer old = fightBy.get(src);
                if (fightBy.size() < 16 || old != null) fightBy.put(src, (old == null ? 0 : old) + e.damage);
            }
            lastHitMobUniqueID = mob.getUniqueID();
            lastHitTime = now;
        } catch (Throwable t) { Hooks.report(7, "dps", t); }
    }

    /** Holds TRACKER. */
    private static void fightTouch(long now) {
        if (!fightActive) {
            fightActive = true;
            fightStart = now;
            fightDealt = fightTaken = fightBiggest = fightPotions = 0;
            fightBiggestSrc = null;
            fatiguePrev = true; // a potion already running is not counted
            fightBy.clear();
        }
        fightLast = now;
    }

    /** Where damage dealt by the player comes from: held weapon, minions, or effects with no owner (poison, fire). */
    private static String sourceName(PlayerMob me, Attacker a) {
        try {
            if (a instanceof Mob && ((Mob) a).isSummoned) return "Invocacoes";
            if (a instanceof PlayerMob || a instanceof necesse.entity.projectile.Projectile) {
                necesse.inventory.InventoryItem it = me.getInv().main.getItem(me.getSelectedSlot());
                if (it != null && it.item != null) {
                    String n = it.getItemDisplayName();
                    if (n != null && !n.isEmpty()) return n;
                }
                return "Arma";
            }
        } catch (Throwable t) { /* fall through */ }
        return "Efeitos";
    }

    /** 20 Hz, client thread: ends a fight after a quiet spell and counts health potions drunk during it. */
    public static void tickFight(Ctx c) {
        if (c.client.worldEntity == null) return;
        long now = c.client.worldEntity.getTime();
        boolean fat = c.me.buffManager.hasBuff(necesse.engine.registries.BuffRegistry.Debuffs.HEALTH_POT_FATIGUE);
        Summary done = null;
        synchronized (TRACKER) {
            checkOwner(c.client);
            if (!fightActive) { fatiguePrev = fat; return; }
            if (fat && !fatiguePrev) fightPotions++;
            fatiguePrev = fat;
            if (now - fightLast < FIGHT_GAP_MS && now >= fightLast) return;
            fightActive = false;
            long dur = Math.max(1L, (fightLast - fightStart) / 1000L);
            if (fightDealt + fightTaken <= 0 || dur < 3L) return;
            Summary s = new Summary();
            s.seconds = dur;
            s.dealt = fightDealt;
            s.taken = fightTaken;
            s.biggest = fightBiggest;
            s.biggestSrc = fightBiggestSrc;
            s.potions = fightPotions;
            s.dps = (int) (fightDealt / dur);
            java.util.ArrayList<java.util.Map.Entry<String, Integer>> es = new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(fightBy.entrySet());
            java.util.Collections.sort(es, new java.util.Comparator<java.util.Map.Entry<String, Integer>>() {
                public int compare(java.util.Map.Entry<String, Integer> a, java.util.Map.Entry<String, Integer> b) { return b.getValue().compareTo(a.getValue()); }
            });
            int n = Math.min(3, es.size());
            s.srcNames = new String[n];
            s.srcDamage = new int[n];
            for (int i = 0; i < n; i++) { s.srcNames[i] = es.get(i).getKey(); s.srcDamage[i] = es.get(i).getValue().intValue(); }
            s.endedAtMillis = System.currentTimeMillis();
            last = s;
            done = s;
        }
        if (done != null && Config.fightSummary) {
            Hooks.chat(c, "Luta: " + done.seconds + "s | causou " + done.dealt + " (" + done.dps + "/s) | recebeu " + done.taken
                    + " | maior golpe " + done.biggest + " | pocoes " + done.potions);
        }
    }

    public static Summary lastFight() { return last; }

    /** Damage per second the player is dealing to bosses right now. */
    public static int bossDps(Client c) {
        if (c == null || c.worldEntity == null) return 0;
        long now = c.worldEntity.getTime();
        synchronized (TRACKER) {
            BOSS.tick(now);
            return BOSS.getDPS(now);
        }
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
        // never inside the TAKEN block: checkOwner() takes TRACKER first and then TAKEN
        synchronized (TRACKER) { fightTouch(now); fightTaken += e.damage; }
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
        BOSS.tick(Long.MAX_VALUE);
        BOSS.getDPS(Long.MAX_VALUE);
        fightActive = false;
        last = null;
        fightBy.clear();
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
