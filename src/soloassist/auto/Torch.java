package soloassist.auto;

import necesse.entity.mobs.PlayerMob;
import necesse.inventory.PlayerInventory;
import necesse.inventory.InventoryItem;
import necesse.inventory.PlayerInventorySlot;
import necesse.inventory.item.TorchItem;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;

/**
 * Places a torch when the light at the player's tile is low, through the same call the PLACE_TORCH hotkey ends in
 * (PlayerMob.tickControls: TorchItem.canPlaceTorch, then tryAttack with the torch slot). The only difference is the
 * target: the hotkey uses the cursor, this picks the nearest tile around the player the game accepts.
 * Client thread, 20 Hz, under Automation (master switch, alive, canAct).
 */
public final class Torch {
    private static final int CHECK_TICKS = 20;        // light is looked at once per second
    private static final long MIN_GAP_MS = 4000;      // never two torches within 4 s
    private static final int RETRY_TICKS = 60;        // nothing placeable around: look again in 3 s
    private static final float LIGHT_MAX = 150f;      // LightManager.maxLight: the scale getStaticLightLevelFloat uses

    private static int tick;
    private static Level lastLevel;
    private static float lastX, lastY;
    private static boolean haveLast;
    private static long lastAt;
    private static int nextCheck;

    private Torch() {}

    public static void tick(Ctx c) {
        if (!Config.autoTorch) return;
        tick++;
        if (tick < nextCheck) return;
        nextCheck = tick + CHECK_TICKS;
        PlayerMob me = c.me;
        Level level = c.level;
        if (level != lastLevel) { lastLevel = level; haveLast = false; }
        if (Config.torchCaveOnly && !level.isCave) return;
        // a faked aim (gather, auto-attack, autonomous modes) would redirect the torch click onto its own target
        if (Act.inMenu(c) || Act.paralyzed(me) || Act.userInput() || !Act.readyToAttack(me)
                || InputFake.owner() != InputFake.NONE) return;
        if (System.currentTimeMillis() - lastAt < MIN_GAP_MS) return;
        if (haveLast) {
            float dx = me.x - lastX, dy = me.y - lastY;
            float min = Config.torchSpacing * 32f;
            if (dx * dx + dy * dy < min * min) return;
        }
        float light = level.getStaticLightLevelFloat(me.getTileX(), me.getTileY());
        if (light >= Config.torchLight / 100f * LIGHT_MAX) return;

        PlayerInventory main = me.getInv().main;
        int slot = -1;
        for (int i = 0; i < main.getSize() && slot < 0; i++) {
            InventoryItem ii = main.getItem(i);
            if (ii != null && ii.getAmount() > 0 && ii.item instanceof TorchItem) slot = i;
        }
        if (slot < 0) { nextCheck = tick + RETRY_TICKS; return; }
        InventoryItem torch = main.getItem(slot);
        TorchItem ti = (TorchItem) torch.item;
        int range = ti.getTorchPlaceRange(level, torch, me);
        if (range <= 0) return;

        // nearest accepted tile within two tiles of the player (the hotkey would take the cursor tile)
        int bestX = 0, bestY = 0;
        float bestSq = Float.MAX_VALUE;
        int ptx = me.getTileX(), pty = me.getTileY();
        for (int ox = -2; ox <= 2; ox++) {
            for (int oy = -2; oy <= 2; oy++) {
                int cx = (ptx + ox) * 32 + 16, cy = (pty + oy) * 32 + 16;
                float dx = cx - me.x, dy = cy - me.y;
                float sq = dx * dx + dy * dy;
                if (sq >= bestSq || sq > (float) range * range) continue;
                if (!ti.canPlaceTorch(level, cx, cy, torch, me)) continue;
                bestSq = sq;
                bestX = cx;
                bestY = cy;
            }
        }
        if (bestSq == Float.MAX_VALUE) { nextCheck = tick + RETRY_TICKS; return; }
        if (me.tryAttack(new PlayerInventorySlot(main.getInventoryID(), slot), bestX, bestY)) {
            lastAt = System.currentTimeMillis();
            lastX = me.x;
            lastY = me.y;
            haveLast = true;
        }
    }

    public static void onLeftWorld() {
        lastLevel = null;
        haveLast = false;
        nextCheck = 0;
        tick = 0;
    }
}
