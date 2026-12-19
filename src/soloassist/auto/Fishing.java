package soloassist.auto;

import java.awt.Point;
import necesse.engine.network.packet.PacketFishingStatus;
import necesse.entity.levelEvent.LevelEvent;
import necesse.entity.levelEvent.fishingEvent.FishingEvent;
import necesse.entity.mobs.PlayerMob;
import necesse.inventory.Inventory;
import necesse.inventory.InventoryItem;
import necesse.inventory.item.Item;
import necesse.inventory.item.placeableItem.fishingRodItem.FishingRodItem;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Keys;

/**
 * Fishing: reels the player's own line when a fish bites and (Config.autoRecast) casts again.
 * Client thread only, called by Automation.tick at 20 Hz with the gates already checked.
 *
 * Outside the autonomous fishing mode a recast only CONTINUES a session the player started: the first cast is
 * always the player's own click, and walking away ends the session.
 */
public final class Fishing {
    private static final int MIN_CAST_GAP = 30;      // ticks between two casts (the event arrives from the server late)
    private static final int SESSION_TICKS = 200;    // a recast must follow the previous line within 10 s
    private static final int MAX_LOST_CASTS = 3;     // casts that never produced a line before giving up
    private static final int WATER_CACHE_TICKS = 40;
    private static final int MIN_CAST_DIST = 48;

    private static int ticks;
    private static int reelEventID = -1, reelAtTick;

    // cast loop
    private static Level sessionLevel;
    private static boolean session;                  // the player has a line out / just had one
    private static int lastEventTick = -100000;
    private static int lastCastTick = -100000;
    private static int holdOffUntil;
    private static int pauseTicks;                   // "human" gap between the catch and the next cast
    private static boolean castPending;              // we cast and no line has been seen yet
    private static int lostCasts;
    private static boolean hasSpot;                  // where the last line went: the next cast goes there too
    private static int spotX, spotY;

    // findWater cache
    private static Level waterLevel;
    private static int waterFromX, waterFromY, waterLine, waterTick = -100000;
    private static boolean waterFound;
    private static int waterX, waterY;

    private Fishing() {}

    public static void tick(Ctx c) {
        ticks++;
        if (Config.autoReel || Autonomous.mode() == Config.MODE_FISH) tickReel(c); else reelEventID = -1;
        if (Config.autoRecast && !Autonomous.isActive()) recast(c);
    }

    /**
     * One step of the cast loop with the rod in hand: casts when no line is out, the swing is done and the last
     * cast is old enough. Also driven by Autonomous in MODE_FISH. @return true when a cast was started.
     */
    public static boolean recast(Ctx c) {
        PlayerMob me = c.me;
        Level level = c.level;
        boolean auto = Autonomous.mode() == Config.MODE_FISH;
        if (level != sessionLevel) {
            resetLoop();
            sessionLevel = level;
        }
        forgetLostCasts();
        FishingRodItem rod = heldRod(me);
        if (rod == null) {
            session = false;
            hasSpot = false;
            return false;
        }
        FishingEvent fe = myEvent(level);
        if (fe != null) {
            Point t = fe.getTarget();
            spotX = t.x;
            spotY = t.y;
            hasSpot = true;
            session = true;
            lastEventTick = ticks;
            castPending = false;
            lostCasts = 0;
            pauseTicks = 10 + (ticks % 13);
            return false;
        }
        if (!auto) {
            // The player takes over by walking or clicking: never cast on top of that.
            if (Keys.userMoving()) {
                session = false;
                hasSpot = false;
                return false;
            }
            if (Keys.userClicking()) {
                holdOffUntil = ticks + MIN_CAST_GAP;
                return false;
            }
            if (!session || ticks - lastEventTick > SESSION_TICKS) {
                session = false;
                return false;
            }
        }
        if (Act.inMenu(c) || Act.paralyzed(me)) return false;
        if (ticks < holdOffUntil || ticks - lastCastTick < MIN_CAST_GAP || ticks - lastEventTick < pauseTicks) return false;
        if (!Act.readyToAttack(me) || !me.isFishingSwingDone()) return false;
        if (castPending) {
            castPending = false;
            if (++lostCasts >= MAX_LOST_CASTS) {
                session = false;
                return false;
            }
        }
        if (lostCasts >= MAX_LOST_CASTS) return false;
        if (Config.fishNeedBait && !hasBait(me)) return false;
        if (inventoryFull(me)) return false;

        int x, y;
        if (hasSpot && spotUsable(me, level, rod)) {
            x = spotX;
            y = spotY;
        } else {
            hasSpot = false;
            if (!findWater(me, level, rod)) return false;
            x = waterX;
            y = waterY;
        }
        if (!Act.attackAt(me, x, y)) {
            holdOffUntil = ticks + 10;
            return false;
        }
        lastCastTick = ticks;
        castPending = true;
        return true;
    }

    /** The player's own live fishing event, or null. */
    public static FishingEvent myEvent(Level level) {
        for (LevelEvent le : level.entityManager.events) {
            if (le instanceof FishingEvent && ((FishingEvent) le).isMine() && !le.isOver()) return (FishingEvent) le;
        }
        return null;
    }

    /** Why the loop cannot go on (pt-BR, shown by the autonomous indicator), or null when fishing is possible. */
    public static String blocker(Ctx c) {
        PlayerMob me = c.me;
        FishingRodItem rod = heldRod(me);
        if (rod == null) return "sem vara na mao";
        // A line that is already out may finish even if it took the last bait or the last free slot.
        if (myEvent(c.level) != null) return null;
        if (Config.fishNeedBait && !hasBait(me)) return "sem isca";
        if (!(hasSpot && c.level == sessionLevel && spotUsable(me, c.level, rod)) && !findWater(me, c.level, rod)) {
            return "sem agua ao alcance";
        }
        if (inventoryFull(me)) return "inventario cheio";
        forgetLostCasts();
        if (lostCasts >= MAX_LOST_CASTS) return "a linha nao saiu";
        return null;
    }

    public static void onLeftWorld() {
        reelEventID = -1;
        resetLoop();
        sessionLevel = null;
        waterLevel = null;
    }

    private static void resetLoop() {
        session = false;
        hasSpot = false;
        castPending = false;
        lostCasts = 0;
        lastEventTick = -100000;
        lastCastTick = -100000;
        holdOffUntil = 0;
        pauseTicks = 0;
    }

    /** Failed casts only count against the attempt they belong to. */
    private static void forgetLostCasts() {
        if (lostCasts > 0 && ticks - lastCastTick > SESSION_TICKS) lostCasts = 0;
    }

    private static FishingRodItem heldRod(PlayerMob me) {
        InventoryItem held = Act.heldItem(me);
        return held != null && held.item instanceof FishingRodItem ? (FishingRodItem) held.item : null;
    }

    /** Same count the rod itself takes its bait from. */
    private static boolean hasBait(PlayerMob me) {
        return me.getInv().main.getAmount(me.getLevel(), me, Item.Type.BAIT, "fishingbait") > 0;
    }

    /** Conservative: no empty slot at all (a catch could still stack onto an existing pile). */
    private static boolean inventoryFull(PlayerMob me) {
        Inventory main = me.getInv().main;
        for (int i = 0, n = main.getSize(); i < n; i++) {
            if (main.getItem(i) == null) return false;
        }
        return true;
    }

    private static boolean spotUsable(PlayerMob me, Level level, FishingRodItem rod) {
        if (!level.isLiquidTile(spotX >> 5, spotY >> 5)) return false;
        float d = me.getDistance(spotX, spotY);
        return d >= MIN_CAST_DIST && d <= rod.lineLength;
    }

    /**
     * Picks the water tile to cast at within the line length: most liquid neighbours first (so the spread hooks
     * land in water too), then nearest. Result in waterX/waterY (level pixels), cached while standing still.
     */
    private static boolean findWater(PlayerMob me, Level level, FishingRodItem rod) {
        int mtx = me.getTileX(), mty = me.getTileY();
        if (level == waterLevel && mtx == waterFromX && mty == waterFromY && rod.lineLength == waterLine
                && ticks - waterTick >= 0 && ticks - waterTick < WATER_CACHE_TICKS) {
            return waterFound;
        }
        waterLevel = level;
        waterFromX = mtx;
        waterFromY = mty;
        waterLine = rod.lineLength;
        waterTick = ticks;
        waterFound = false;

        int r = Math.min(rod.lineLength / 32, 24);
        int bestScore = -1;
        float bestD = Float.MAX_VALUE;
        for (int ty = mty - r; ty <= mty + r; ty++) {
            for (int tx = mtx - r; tx <= mtx + r; tx++) {
                if (!level.isLiquidTile(tx, ty)) continue;
                int px = tx * 32 + 16, py = ty * 32 + 16;
                float d = me.getDistance(px, py);
                if (d < MIN_CAST_DIST || d > rod.lineLength) continue;
                int score = 0;
                for (int oy = -1; oy <= 1; oy++) {
                    for (int ox = -1; ox <= 1; ox++) {
                        if ((ox != 0 || oy != 0) && level.isLiquidTile(tx + ox, ty + oy)) score++;
                    }
                }
                if (score > bestScore || (score == bestScore && d < bestD)) {
                    bestScore = score;
                    bestD = d;
                    waterX = px;
                    waterY = py;
                    waterFound = true;
                }
            }
        }
        return waterFound;
    }

    private static void tickReel(Ctx c) {
        if (reelEventID != -1) {
            if (ticks < reelAtTick) return;
            LevelEvent le = c.level.entityManager.events.get(reelEventID, false);
            reelEventID = -1;
            if (le instanceof FishingEvent && isBiting((FishingEvent) le)) {
                FishingEvent fe = (FishingEvent) le;
                // Same two calls as the mouse click in WaitFishingPhase.tickMovement.
                c.client.network.sendPacket(PacketFishingStatus.getReelPacket(fe));
                fe.reel();
            }
            return;
        }
        for (LevelEvent le : c.level.entityManager.events) {
            if (le instanceof FishingEvent && isBiting((FishingEvent) le)) {
                reelEventID = le.getUniqueID();
                reelAtTick = ticks + 3 + (ticks & 3); // 3..6 ticks of "reaction time"
                return;
            }
        }
    }

    private static boolean isBiting(FishingEvent fe) {
        return fe.isMine() && !fe.isReeled && !fe.isOver() && fe.getTicksToNextCatch() < 0;
    }
}
