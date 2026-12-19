package soloassist.auto;

import necesse.engine.network.packet.PacketContainerAction;
import necesse.entity.objectEntity.interfaces.OEInventory;
import necesse.inventory.container.Container;
import necesse.inventory.container.ContainerAction;
import necesse.inventory.container.object.OEInventoryContainer;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;

/**
 * Inventory chores: quick-stack to nearby chests, sort the backpack, loot-all / quick-stack when a chest opens.
 * Everything is the packet or container button the vanilla keys end in; the server moves the items.
 * Client thread only. Reference: actions.md (b).
 */
public final class InventoryAuto {
    private static final int OPEN_DELAY = 8;            // ticks between a chest opening and the automatic action
    private static final int CLOSE_DELAY = 6;           // ticks between a chest closing and the automatic sort
    private static final long TICK_GAP_MS = 500;        // tick() was not running (master off, pause): resync, do not act
    private static final long MANUAL_COOLDOWN_MS = 400;
    private static final long AUTO_CHAT_COOLDOWN_MS = 15000;
    private static final int QUICK_STACK_RANGE = 192;   // same constant as Container.quickStackPlayerInventory

    private static int ticks;
    private static long lastTickMs;
    private static Container lastOpen;                  // identity of the container seen on the previous tick
    private static boolean lastWasChest;
    private static Container pendingChest;
    private static int pendingChestAt;
    private static int pendingSortAt = -1;
    private static long lastStackMs, lastSortMs, lastLootMs, lastAutoChatMs;

    private InventoryAuto() {}

    /**
     * Called by Automation.tick at 20 Hz (gates checked, NOT skipped while a container is open).
     * Detects the "container just opened / closed" edges for Config.autoLootChest, autoStackChest, autoSortOnClose.
     */
    public static void tick(Ctx c) {
        ticks++;
        long now = System.currentTimeMillis();
        boolean resumed = now - lastTickMs > TICK_GAP_MS;
        lastTickMs = now;
        Container open = c.client.hasOpenContainer() ? c.client.getContainer() : null;
        if (resumed) {
            // A chest that was already open when the automation came back is not "just opened".
            lastOpen = open;
            lastWasChest = isPlainChest(open);
            pendingChest = null;
            pendingSortAt = -1;
            return;
        }
        if (open != lastOpen) {
            if (lastWasChest && Config.autoSortOnClose) pendingSortAt = ticks + CLOSE_DELAY;
            lastOpen = open;
            lastWasChest = isPlainChest(open);
            pendingChest = null;
            if (lastWasChest && (Config.autoStackChest || Config.autoLootChest)) {
                pendingChest = open;
                pendingChestAt = ticks + OPEN_DELAY;
            }
        }
        if (pendingChest != null && ticks >= pendingChestAt) {
            Container chest = pendingChest;
            pendingChest = null;
            if (chest == open) onChestOpened(c, (OEInventoryContainer) chest, now);
        }
        if (pendingSortAt >= 0 && ticks >= pendingSortAt) {
            // Sorting under an open chest would reshuffle the slots the player is looking at: wait for it to close.
            if (open == null) {
                pendingSortAt = -1;
                if (Config.autoSortOnClose && c.me.getDraggingItem() == null) sortInventory(c, false);
            } else if (!lastWasChest) {
                pendingSortAt = -1;
            }
        }
    }

    private static void onChestOpened(Ctx c, OEInventoryContainer chest, long now) {
        if (c.me.getDraggingItem() != null) return;
        // Chests inside a settlement are the player's own storage: stash there, never empty them.
        boolean home = inSettlement(chest);
        String msg = null;
        if (Config.autoLootChest && !home) {
            chest.lootButton.runAndSend();
            msg = "Bau saqueado automaticamente.";
        } else if (Config.autoStackChest && home && chest.oeInventory != null && chest.oeInventory.canQuickStackInventory()) {
            chest.quickStackButton.runAndSend();
            msg = "Itens repetidos guardados no bau automaticamente.";
        }
        if (msg != null && now - lastAutoChatMs >= AUTO_CHAT_COOLDOWN_MS) {
            lastAutoChatMs = now;
            Hooks.chat(c, msg);
        }
    }

    /** Storage chests only: fueled / processing / shipping containers subclass OEInventoryContainer and are left alone. */
    private static boolean isPlainChest(Container open) {
        return open != null && open.getClass() == OEInventoryContainer.class;
    }

    private static boolean inSettlement(OEInventoryContainer chest) {
        try {
            return chest.hasSettlement();
        } catch (Throwable t) {
            Hooks.report(12, "inventario", t);
            return true;
        }
    }

    /**
     * Quick-stacks the backpack into chests within reach (same packet as the vanilla key). Hotkey / menu button:
     * works with the automation master switch off. @param announce chat feedback. @return true when sent.
     */
    public static boolean quickStackNearby(Ctx c, boolean announce) {
        if (!Act.canAct(c)) return false;
        long now = System.currentTimeMillis();
        if (now - lastStackMs < MANUAL_COOLDOWN_MS) return false;
        lastStackMs = now;
        int chests = nearbyChests(c);
        if (chests == 0) {
            if (announce) Hooks.chat(c, "Nenhum bau ao alcance para guardar itens (6 blocos).");
            return false;
        }
        c.client.network.sendPacket(new PacketContainerAction(Container.QUICK_STACK_SLOT, ContainerAction.LEFT_CLICK, 1));
        if (announce) {
            Hooks.chat(c, chests > 0 ? "Itens repetidos guardados nos baus proximos (" + chests + " ao alcance)."
                    : "Itens repetidos guardados nos baus proximos.");
        }
        return true;
    }

    /** Chests the server-side quick-stack would reach, or -1 when the client cannot tell. */
    private static int nearbyChests(Ctx c) {
        try {
            Container own = c.client.getContainer();
            if (own == null) return -1;
            return own.getNearbyInventories(c.level, c.me.getX(), c.me.getY(), QUICK_STACK_RANGE,
                    OEInventory::canQuickStackInventory).size();
        } catch (Throwable t) {
            Hooks.report(12, "inventario", t);
            return -1;
        }
    }

    /** Sorts the player's own backpack (never the open chest). Hotkey / menu button. @return true when sent. */
    public static boolean sortInventory(Ctx c, boolean announce) {
        if (!Act.canAct(c)) return false;
        long now = System.currentTimeMillis();
        if (now - lastSortMs < MANUAL_COOLDOWN_MS) return false;
        lastSortMs = now;
        c.client.network.sendPacket(new PacketContainerAction(Container.SORT_INVENTORY_SLOT, ContainerAction.LEFT_CLICK, 1));
        if (announce) Hooks.chat(c, "Mochila organizada.");
        return true;
    }

    /** "Loot all" on the chest that is open now. @return true when a chest was open and the action ran. */
    public static boolean lootOpenChest(Ctx c) {
        if (!Act.canAct(c) || !c.client.hasOpenContainer()) return false;
        Container open = c.client.getContainer();
        if (!(open instanceof OEInventoryContainer)) return false;
        long now = System.currentTimeMillis();
        if (now - lastLootMs < MANUAL_COOLDOWN_MS) return false;
        lastLootMs = now;
        ((OEInventoryContainer) open).lootButton.runAndSend();
        return true;
    }

    public static void onLeftWorld() {
        lastOpen = null;
        lastWasChest = false;
        pendingChest = null;
        pendingSortAt = -1;
        lastTickMs = 0;
    }
}
