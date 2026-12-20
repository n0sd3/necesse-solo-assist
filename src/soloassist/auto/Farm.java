package soloassist.auto;

import java.awt.Point;
import java.util.HashSet;
import necesse.entity.mobs.PlayerMob;
import necesse.inventory.InventoryItem;
import necesse.inventory.PlayerInventory;
import necesse.inventory.PlayerInventorySlot;
import necesse.level.gameObject.GameObject;
import necesse.level.gameObject.SeedObject;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;

/**
 * Behaviour of the autonomous mode MODE_FARM (the envelope, stop conditions and input ownership are Autonomous's):
 * harvest every crop at its last stage inside the leash by hitting it with a tool (SeedObject.toolType is ALL, so the
 * same hit path as mining), then plant the seed of the same crop again with Item.canAttack + PlayerMob.tryAttack,
 * which is what a click with the seed does. The leash is the one of the other walking modes (Config.autoLeashTiles).
 * Client thread, 20 Hz.
 */
public final class Farm {
    private static final int A = InputFake.AUTONOMOUS;
    private static final int SCAN_TICKS = 5;
    private static final int IDLE_STOP_TICKS = 100;   // ~5 s with nothing ripe
    private static final int HIT_MAX_TICKS = 600;     // walking + hitting one crop
    private static final int REACH_FAIL_TICKS = 80;   // close enough but the tool still does not reach it
    private static final int PLANT_MAX_TICKS = 60;
    private static final float NEAR_PX = 80f;         // start hitting / planting from this distance (2.5 tiles)

    private static Point hit, plant;
    private static String hitSeed, plantSeed;
    private static int hitTicks, failTicks, plantTicks, idleTicks, nextScan;
    private static final HashSet<Long> bad = new HashSet<Long>();

    private Farm() {}

    public static void reset() {
        hit = null;
        plant = null;
        hitSeed = plantSeed = null;
        hitTicks = failTicks = plantTicks = idleTicks = nextScan = 0;
        bad.clear();
    }

    /** @return pt-BR reason the mode cannot start, or null. */
    public static String cannotStart(Ctx c) {
        if (c.client.hasStrictServerAuthority()) return "o servidor controla o movimento (autoridade estrita)";
        return Autonomous.hasTool(c) ? null : "leve uma ferramenta na barra (picareta, machado...) para colher";
    }

    /** One tick. @return null to keep going, or a pt-BR reason to stop. */
    public static String step(Ctx c, int tick) {
        PlayerMob me = c.me;
        if (c.client.hasStrictServerAuthority()) return "o servidor controla o movimento";
        float leash = Config.autoLeashTiles * 32f;
        float sx = me.x - Autonomous.startX(), sy = me.y - Autonomous.startY();
        if (sx * sx + sy * sy > (leash + 96f) * (leash + 96f)) return "saiu do limite de distancia";

        if (plant != null) return stepPlant(c);
        if (hit != null) return stepHit(c);

        if (tick < nextScan) return null;
        nextScan = tick + SCAN_TICKS;
        Point p = scan(c);
        if (p == null) {
            InputFake.move(A, 0, 0);
            Autonomous.setStatus("nada maduro");
            idleTicks += SCAN_TICKS;
            return idleTicks >= IDLE_STOP_TICKS ? "nada para colher por perto" : null;
        }
        idleTicks = 0;
        hit = p;
        hitTicks = failTicks = 0;
        GameObject o = c.level.getObject(p.x, p.y);
        hitSeed = o instanceof SeedObject ? ((SeedObject) o).seedStringID : null;
        return null;
    }

    private static String stepHit(Ctx c) {
        PlayerMob me = c.me;
        Level level = c.level;
        Point p = hit;
        if (!ripe(level, p.x, p.y)) { // harvested (or gone): queue the replant
            Autonomous.dropAttackInput();
            hit = null;
            if (Config.farmReplant && hitSeed != null && level.getObjectID(p.x, p.y) == 0 && seedSlot(me, hitSeed) >= 0) {
                plant = p;
                plantSeed = hitSeed;
                plantTicks = 0;
            }
            return null;
        }
        if (++hitTicks > HIT_MAX_TICKS) return giveUp(p);
        float cx = p.x * 32 + 16, cy = p.y * 32 + 16;
        float dx = cx - me.x, dy = cy - me.y;
        if (dx * dx + dy * dy > NEAR_PX * NEAR_PX) {
            Autonomous.dropAttackInput();
            Autonomous.setStatus("indo ate a plantacao");
            if (!Autonomous.walkTo(c, cx, cy, Autonomous.NEAR_TILE)) return giveUp(p);
            return null;
        }
        if (Gather.hitTile(c, A, p.x, p.y)) {
            failTicks = 0;
            InputFake.move(A, 0, 0);
            Autonomous.setStatus("colhendo " + level.getObject(p.x, p.y).getDisplayName());
            return null;
        }
        // near but the tool does not reach (or no tool fits): step closer for a while, then give up on this one
        if (++failTicks > REACH_FAIL_TICKS) return giveUp(p);
        InputFake.moveTowards(A, me, cx, cy, 6f);
        return null;
    }

    private static String stepPlant(Ctx c) {
        PlayerMob me = c.me;
        Level level = c.level;
        Point p = plant;
        if (level.getObjectID(p.x, p.y) != 0) { plant = null; return null; } // planted
        if (++plantTicks > PLANT_MAX_TICKS) { bad.add(key(p.x, p.y)); plant = null; return null; }
        int slot = seedSlot(me, plantSeed);
        if (slot < 0) { plant = null; return null; }
        float cx = p.x * 32 + 16, cy = p.y * 32 + 16;
        float dx = cx - me.x, dy = cy - me.y;
        if (dx * dx + dy * dy > NEAR_PX * NEAR_PX) {
            Autonomous.setStatus("indo plantar");
            if (!Autonomous.walkTo(c, cx, cy, Autonomous.NEAR_TILE)) { bad.add(key(p.x, p.y)); plant = null; }
            return null;
        }
        InputFake.move(A, 0, 0);
        Autonomous.dropAttackInput(); // the tool handler of the harvest must be over before a place attempt
        if (!Act.readyToAttack(me)) return null;
        PlayerInventory main = me.getInv().main;
        InventoryItem seed = main.getItem(slot);
        if (seed.item.canAttack(level, (int) cx, (int) cy, me, seed) != null) { // not farmland / blocked: leave it
            bad.add(key(p.x, p.y));
            plant = null;
            return null;
        }
        Autonomous.setStatus("plantando");
        me.tryAttack(new PlayerInventorySlot(main.getInventoryID(), slot), (int) cx, (int) cy);
        return null;
    }

    private static String giveUp(Point p) {
        bad.add(key(p.x, p.y));
        hit = null;
        Autonomous.dropAttackInput();
        InputFake.move(A, 0, 0);
        return null;
    }

    /** Nearest ripe crop inside the leash that was not given up on. */
    private static Point scan(Ctx c) {
        Level level = c.level;
        int r = Config.autoLeashTiles;
        float sx = Autonomous.startX(), sy = Autonomous.startY();
        int cx = (int) Math.floor(sx / 32f), cy = (int) Math.floor(sy / 32f);
        float leash = r * 32f;
        float px = c.me.x, py = c.me.y;
        int bx = 0, by = 0;
        float best = Float.MAX_VALUE;
        for (int x = cx - r; x <= cx + r; x++) {
            for (int y = cy - r; y <= cy + r; y++) {
                if (!level.isTileWithinBounds(x, y) || !ripe(level, x, y) || bad.contains(key(x, y))) continue;
                float ox = x * 32 + 16 - sx, oy = y * 32 + 16 - sy;
                if (ox * ox + oy * oy > leash * leash) continue;
                float dx = x * 32 + 16 - px, dy = y * 32 + 16 - py, sq = dx * dx + dy * dy;
                if (sq < best) { best = sq; bx = x; by = y; }
            }
        }
        return best == Float.MAX_VALUE ? null : new Point(bx, by);
    }

    private static boolean ripe(Level level, int x, int y) {
        if (level.getObjectID(x, y) == 0) return false;
        GameObject o = level.getObject(x, y);
        return o instanceof SeedObject && ((SeedObject) o).isLastStage();
    }

    /** Slot of the seed item with this string id (the SeedObject's seedStringID), or -1. */
    private static int seedSlot(PlayerMob me, String seedStringID) {
        PlayerInventory main = me.getInv().main;
        for (int i = 0; i < main.getSize(); i++) {
            InventoryItem ii = main.getItem(i);
            if (ii != null && ii.getAmount() > 0 && seedStringID.equals(ii.item.getStringID())) return i;
        }
        return -1;
    }

    private static long key(int x, int y) {
        return ((long) x << 32) | (y & 0xffffffffL);
    }
}
