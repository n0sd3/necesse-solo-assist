package soloassist.auto;

import java.awt.Point;
import necesse.engine.Settings;
import necesse.engine.util.GameMath;
import necesse.entity.mobs.PlayerMob;
import necesse.inventory.Inventory;
import necesse.inventory.InventoryItem;
import necesse.inventory.item.toolItem.TileDamageOption;
import necesse.inventory.item.toolItem.ToolDamageItem;
import necesse.level.gameObject.GameObject;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Keys;

/**
 * Mining / chopping. Hold mode: while the gather key is held with a pickaxe, axe or shovel selected, keeps
 * hitting the tile under the cursor (pinned with Config.gatherPin) through InputFake (owner GATHER).
 * Also the tile helpers the autonomous gather / roam modes use.
 * Client thread only. Reference: actions.md (c), (e).
 *
 * Every hit is the game's own tool handler: we only hold its attack button and tell it where the cursor "is".
 * Hold mode hits whatever the game would hit there (smart mining included, exactly like a held mouse button);
 * the autonomous helpers are strict: a named ore / tree, a tool of the right type and tier, in reach, and never
 * a tile smart mining would swap for another one.
 */
public final class Gather {
    private static final long HOLD_NANOS = 300000000L;
    private static final long SCAN_NANOS = 500000000L;
    private static final int MAX_SCAN_RADIUS = 48;
    private static final byte K_OTHER = 1, K_ORE = 2, K_TREE = 3;

    // hold mode
    private static boolean pinned;
    private static Level pinLevel;
    private static int pinX, pinY, pinObject, pinTile;
    private static long lastHold;

    // object id -> K_*, filled lazily (0 = not looked at yet)
    private static byte[] kinds = new byte[512];

    // findTarget cache: the scan is only repeated twice a second or when the question changes
    private static Level scanLevel;
    private static long scanTime;
    private static int scanKey1, scanKey2, scanKey3;
    private static boolean scanFound;
    private static int scanX, scanY, scanObject;

    private Gather() {}

    /** Called by Automation.tick at 20 Hz (gates checked, no menu open, no autonomous mode running). */
    public static void tick(Ctx c) {
        PlayerMob me = c.me;
        if (!Config.gatherHold || !Keys.gatherHeld()) {
            stopHold();
            return;
        }
        InventoryItem held = Act.heldItem(me);
        // With a weapon in hand the same key is the aim key: not ours.
        if (held == null || !(held.item instanceof ToolDamageItem)) {
            stopHold();
            return;
        }
        // A real mouse button always wins (and a forced aim would also drag block placing along).
        if (Keys.userClicking()) {
            stopHold();
            return;
        }
        Level level = c.level;
        if (pinned && (!Config.gatherPin || level != pinLevel || level.getObjectID(pinX, pinY) != pinObject
                || level.getTileID(pinX, pinY) != pinTile)) {
            pinned = false;
        }
        if (!pinned) {
            if (c.game.formManager.isMouseOver() || !pickUnderCursor(c, held)) {
                InputFake.release(InputFake.GATHER);
                return;
            }
        }
        if (!hitTile(c, InputFake.GATHER, pinX, pinY)) {
            stopHold();
            return;
        }
        lastHold = System.nanoTime();
    }

    /** True while the hold mode is hitting something this tick (HUD / status line). */
    public static boolean isHolding() {
        return lastHold != 0L && System.nanoTime() - lastHold < HOLD_NANOS;
    }

    /** The selected hotbar item is a tool that can damage the object at this tile and reach it from here. */
    public static boolean canHit(PlayerMob me, InventoryItem held, int tileX, int tileY) {
        Level level = me.getLevel();
        if (level == null || !level.isTileWithinBounds(tileX, tileY)) return false;
        if (level.getObjectID(tileX, tileY) == 0) return false;
        return fits(me, held, level, level.getObject(tileX, tileY), tileX, tileY, true, true);
    }

    /**
     * Nearest tile around the player (within {@code radiusTiles}) holding an ore (ores) or a tree (trees) that
     * some tool on the hotbar can damage; with {@code inReachOnly} only tiles hittable without moving.
     * Without Config.autoSwapTool (or with a locked hotbar) only the selected tool counts.
     * @return tile coordinates, or null.
     */
    public static Point findTarget(Ctx c, int radiusTiles, boolean ores, boolean trees, boolean inReachOnly) {
        return findTargetAround(c, c.me.getTileX(), c.me.getTileY(), radiusTiles, ores, trees, inReachOnly);
    }

    /**
     * Same as findTarget, but the search square is centred on another tile (a leash anchor); the result is still
     * the candidate nearest to the PLAYER.
     */
    public static Point findTargetAround(Ctx c, int centreTileX, int centreTileY, int radiusTiles, boolean ores,
            boolean trees, boolean inReachOnly) {
        if (!ores && !trees) return null;
        PlayerMob me = c.me;
        Level level = c.level;
        boolean swap = canSwap(me);
        int ptx = me.getTileX(), pty = me.getTileY();
        int r = Math.max(0, Math.min(radiusTiles, MAX_SCAN_RADIUS));

        int key1 = centreTileX * 31 + centreTileY * 17 + r * 7919;
        int key2 = ptx * 31 + pty * 131071 + me.getSelectedSlot() * 524287;
        int key3 = (ores ? 1 : 0) | (trees ? 2 : 0) | (inReachOnly ? 4 : 0) | (swap ? 8 : 0) | (Settings.smartMining ? 16 : 0);
        long now = System.nanoTime();
        if (level == scanLevel && key1 == scanKey1 && key2 == scanKey2 && key3 == scanKey3 && now - scanTime < SCAN_NANOS
                && (!scanFound || level.getObjectID(scanX, scanY) == scanObject)) {
            return scanFound ? new Point(scanX, scanY) : null;
        }
        scanLevel = level;
        scanKey1 = key1;
        scanKey2 = key2;
        scanKey3 = key3;
        scanTime = now;
        scanFound = false;

        Inventory main = me.getInv().main;
        int selected = me.getSelectedSlot();
        int reachPx = 0;
        boolean anyTool = false;
        for (int s = 0; s <= 9; s++) {
            if (!swap && s != selected) continue;
            InventoryItem ii = main.getItem(s);
            if (ii == null || !(ii.item instanceof ToolDamageItem)) continue;
            anyTool = true;
            reachPx = Math.max(reachPx, ((ToolDamageItem) ii.item).getMiningRange(ii, me));
        }
        if (!anyTool) return null;

        int x0 = centreTileX - r, x1 = centreTileX + r, y0 = centreTileY - r, y1 = centreTileY + r;
        if (inReachOnly) {
            int rt = reachPx / 32 + 1;
            x0 = Math.max(x0, ptx - rt);
            x1 = Math.min(x1, ptx + rt);
            y0 = Math.max(y0, pty - rt);
            y1 = Math.min(y1, pty + rt);
        }
        float bestSq = Float.MAX_VALUE;
        for (int ty = y0; ty <= y1; ty++) {
            for (int tx = x0; tx <= x1; tx++) {
                int id = level.getObjectID(tx, ty);
                if (id == 0) continue;
                byte k = id < kinds.length ? kinds[id] : 0;
                GameObject obj = null;
                if (k == 0) {
                    obj = level.getObject(tx, ty);
                    k = classify(id, obj);
                }
                if (k == K_OTHER || (k == K_ORE && !ores) || (k == K_TREE && !trees)) continue;
                float dx = tx * 32 + 16 - me.x, dy = ty * 32 + 16 - me.y;
                float sq = dx * dx + dy * dy;
                if (sq >= bestSq) continue;
                if (obj == null) obj = level.getObject(tx, ty);
                boolean ok = false;
                for (int s = 0; s <= 9 && !ok; s++) {
                    if (!swap && s != selected) continue;
                    ok = fits(me, main.getItem(s), level, obj, tx, ty, inReachOnly, inReachOnly);
                }
                if (!ok) continue;
                bestSq = sq;
                scanFound = true;
                scanX = tx;
                scanY = ty;
                scanObject = id;
            }
        }
        return scanFound ? new Point(scanX, scanY) : null;
    }

    /**
     * One step of hitting a tile for {@code owner} (InputFake.GATHER or InputFake.AUTONOMOUS): selects the right
     * tool when Config.autoSwapTool, pins the aim and holds the attack button.
     * @return false when the tile cannot be hit (gone, out of reach, no tool).
     */
    public static boolean hitTile(Ctx c, int owner, int tileX, int tileY) {
        PlayerMob me = c.me;
        Level level = c.level;
        if (!level.isTileWithinBounds(tileX, tileY)) return false;
        boolean strict = owner != InputFake.GATHER;
        InventoryItem held = Act.heldItem(me);
        int cx = tileX * 32 + 16, cy = tileY * 32 + 16;

        boolean ok = strict ? canHit(me, held, tileX, tileY) : gameWouldHit(me, held, level, tileX, tileY);
        if (!ok) {
            if (!canSwap(me)) return false;
            int slot = toolSlot(me, level, tileX, tileY, strict);
            if (slot < 0 || slot == me.getSelectedSlot()) return false;
            // Let go of the button first: the slot cannot change while the tool handler is alive.
            if (!InputFake.aim(owner, cx, cy) || !InputFake.mouse1(owner, false)) return false;
            Act.selectHotbar(me, slot);
            return true;
        }
        if (!InputFake.aim(owner, cx, cy) || !InputFake.mouse1(owner, true)) return false;
        // First hit of a hold; afterwards the game's own handler keeps swinging while the button is "down".
        if (Act.readyToAttack(me)) Act.attackAt(me, cx, cy);
        return true;
    }

    public static void onLeftWorld() {
        pinned = false;
        pinLevel = null;
        scanLevel = null;
        scanFound = false;
        lastHold = 0L;
    }

    // ------------------------------------------------------------------ hold mode

    private static void stopHold() {
        pinned = false;
        InputFake.release(InputFake.GATHER);
    }

    /** Resolves what a click at the cursor would hit and pins it. */
    private static boolean pickUnderCursor(Ctx c, InventoryItem held) {
        PlayerMob me = c.me;
        Level level = c.level;
        ToolDamageItem tool = (ToolDamageItem) held.item;
        int mx = c.camera.getMouseLevelPosX(), my = c.camera.getMouseLevelPosY();
        int tx = 0, ty = 0;
        boolean found = false;
        if (Settings.smartMining) {
            Point smart = tool.getFirstSmartHitTile(level, me, held, mx, my);
            if (smart != null) {
                tx = smart.x;
                ty = smart.y;
                found = true;
            }
        }
        if (!found) {
            // Also resolves tall objects (tree tops) to their own tile.
            TileDamageOption opt = tool.getTileDamageOption(level, mx, my, me, null, held, false);
            if (opt != null) {
                tx = opt.tileX;
                ty = opt.tileY;
                found = tool.isTileInRange(level, tx, ty, me, null, held);
            }
        }
        if (!found && canSwap(me)) {
            // Wrong tool for the pointed object (pickaxe on a tree): another one from the hotbar may do.
            tx = GameMath.getTileCoordinate(mx);
            ty = GameMath.getTileCoordinate(my);
            found = level.isTileWithinBounds(tx, ty) && toolSlot(me, level, tx, ty, false) >= 0;
        }
        if (!found || !level.isTileWithinBounds(tx, ty)) return false;
        pinned = true;
        pinLevel = level;
        pinX = tx;
        pinY = ty;
        pinObject = level.getObjectID(tx, ty);
        pinTile = level.getTileID(tx, ty);
        return true;
    }

    /** A click with the held tool at the centre of this tile hits something in reach (object or, shovel, ground). */
    private static boolean gameWouldHit(PlayerMob me, InventoryItem held, Level level, int tx, int ty) {
        if (held == null || !(held.item instanceof ToolDamageItem)) return false;
        ToolDamageItem tool = (ToolDamageItem) held.item;
        if (!tool.isTileInRange(level, tx, ty, me, null, held)) return false;
        return tool.getTileDamageOption(level, tx * 32 + 16, ty * 32 + 16, me, null, held, false) != null;
    }

    // ------------------------------------------------------------------ shared checks

    private static boolean canSwap(PlayerMob me) {
        return Config.autoSwapTool && !me.hotbarLocked;
    }

    /**
     * {@code ii} is a tool that really damages {@code obj} at this tile: tool type, tier, protected zone; with
     * {@code inReach} also the mining range, with {@code exact} also "smart mining would not pick another tile".
     */
    private static boolean fits(PlayerMob me, InventoryItem ii, Level level, GameObject obj, int tx, int ty,
            boolean inReach, boolean exact) {
        if (ii == null || obj == null || !(ii.item instanceof ToolDamageItem)) return false;
        ToolDamageItem tool = (ToolDamageItem) ii.item;
        if (!tool.getToolType(ii).canDealDamageTo(obj.toolType)) return false;
        float tier = tool.getToolTier(ii, me);
        if (tier != -1f && obj.toolTier > tier) return false;
        if (!obj.canPlaceOnProtectedLevels && level.isProtected(tx, ty)) return false;
        if (!tool.canDamageTile(level, 0, tx, ty, me, ii)) return false;
        if (inReach && !tool.isTileInRange(level, tx, ty, me, null, ii)) return false;
        if (exact && Settings.smartMining) {
            Point smart = tool.getFirstSmartHitTile(level, me, ii, tx * 32 + 16, ty * 32 + 16);
            if (smart != null && (smart.x != tx || smart.y != ty)) return false;
        }
        return true;
    }

    /** Hotbar slot of the best (highest tier) tool that can hit the object at this tile from here, or -1. */
    private static int toolSlot(PlayerMob me, Level level, int tx, int ty, boolean exact) {
        if (level.getObjectID(tx, ty) == 0) return -1;
        GameObject obj = level.getObject(tx, ty);
        Inventory main = me.getInv().main;
        int best = -1;
        float bestTier = 0f;
        for (int s = 0; s <= 9; s++) {
            InventoryItem ii = main.getItem(s);
            if (!fits(me, ii, level, obj, tx, ty, true, exact)) continue;
            float tier = ((ToolDamageItem) ii.item).getToolTier(ii, me);
            if (tier == -1f) tier = Float.MAX_VALUE;
            if (best == -1 || tier > bestTier) {
                best = s;
                bestTier = tier;
            }
        }
        return best;
    }

    /** Wild trees only: fruit trees and stump furniture carry isTree too but are things the player planted or built. */
    public static boolean isTree(GameObject obj) {
        return obj instanceof necesse.level.gameObject.TreeObject;
    }

    /** True when the tile belongs to a settlement (or when that cannot be told): autonomous modes never harvest there. */
    public static boolean inSettlement(Level level, int tx, int ty) {
        try {
            necesse.engine.network.client.Client cl = level.getClient();
            if (cl == null) return true;
            return necesse.engine.world.worldData.SettlementsWorldData.getSettlementsData(cl)
                    .getNetworkDataAtTile(level.getIdentifier(), tx, ty) != null;
        } catch (Throwable t) {
            return true;
        }
    }

    private static byte classify(int id, GameObject obj) {
        byte k = obj == null ? K_OTHER : (obj.isOre ? K_ORE : (isTree(obj) ? K_TREE : K_OTHER));
        if (id >= kinds.length) {
            if (id > 65535) return k;
            byte[] grown = new byte[Math.max(id + 1, kinds.length * 2)];
            System.arraycopy(kinds, 0, grown, 0, kinds.length);
            kinds = grown;
        }
        kinds[id] = k;
        return k;
    }
}
