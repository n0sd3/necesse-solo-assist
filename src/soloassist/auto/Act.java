package soloassist.auto;

import java.awt.Rectangle;
import necesse.engine.GlobalData;
import necesse.engine.network.client.Client;
import necesse.engine.network.packet.PacketPlayerAction;
import necesse.engine.util.GameRandom;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.ai.behaviourTree.leaves.ChaserAINode;
import necesse.entity.mobs.buffs.BuffModifiers;
import necesse.gfx.forms.components.FormTypingComponent;
import necesse.inventory.InventoryItem;
import necesse.inventory.PlayerInventorySlot;
import necesse.inventory.item.Item;
import soloassist.Ctx;
import soloassist.Keys;

/**
 * Shared building blocks for every automation: the gates the game itself applies before reading input, and the
 * same calls real input ends in. Client thread only (Client.tick exit hook).
 */
public final class Act {
    private Act() {}

    // ------------------------------------------------------------------ gates

    /** The game would read input for this player right now (running, alive, level drawn). */
    public static boolean canAct(Ctx c) {
        if (c == null || c.me == null || c.level == null) return false;
        Client cl = c.client;
        if (GlobalData.getCurrentState() != c.game || !c.game.isRunning()) return false;
        if (cl.isPaused() || cl.isDead || cl.hasDisconnected() || !cl.loading.isDone()) return false;
        PlayerMob me = c.me;
        if (me.removed() || me.getLevel() == null || me.getLevel() != c.level) return false;
        return me.getLevel() == cl.levelManager.getDrawnLevel();
    }

    /** Some UI has the player's attention: container, focus form, inventory, map, chat, dragged item, our menu. */
    public static boolean inMenu(Ctx c) {
        return c.client.hasOpenContainer() || c.client.hasFocusForm() || c.me.isInventoryExtended() || c.game.showMap()
                || FormTypingComponent.isCurrentlyTyping() || c.me.getDraggingItem() != null
                || soloassist.ui.Menu.isOpen();
    }

    /** Same guard the vanilla quick-use hotkeys apply. */
    public static boolean paralyzed(PlayerMob me) {
        return me.buffManager.getModifier(BuffModifiers.PARALYZED).booleanValue();
    }

    /** The player is physically pressing a movement key or a mouse button (faked input does not count). */
    public static boolean userInput() {
        return Keys.userMoving() || Keys.userClicking();
    }

    // ------------------------------------------------------------------ actions

    /** Exactly what PlayerMob.tickControls does for the quick-use hotkeys (potions, food, buff potions). */
    public static void quickAction(Ctx c, PacketPlayerAction.PlayerAction action) {
        int seed = Item.getRandomAttackSeed(GameRandom.globalRandom);
        c.client.network.sendPacket(new PacketPlayerAction(action, seed));
        c.me.runPlayerAction(action, seed);
    }

    public static boolean readyToAttack(PlayerMob me) {
        return !me.isAttacking && !me.onCooldown && me.getAttackHandler() == null;
    }

    /** One click with the selected hotbar item at a level position. @return true when an attack really started. */
    public static boolean attackAt(PlayerMob me, int levelX, int levelY) {
        PlayerInventorySlot slot = new PlayerInventorySlot(me.getInv().main, me.getSelectedSlot());
        return me.tryAttack(slot, levelX, levelY);
    }

    public static void stopAttack(PlayerMob me) {
        me.constantAttack = false;
        if (me.getAttackHandler() != null) me.getAttackHandler().clientEndAttack();
    }

    /** Item in the selected hotbar slot (never the item dragged on the cursor), or null. */
    public static InventoryItem heldItem(PlayerMob me) {
        return me.getInv().main.getItem(me.getSelectedSlot());
    }

    /** Selects a hotbar slot the way the number keys do. @return true when the slot is (now) selected. */
    public static boolean selectHotbar(PlayerMob me, int slot) {
        if (slot < 0 || slot > 9) return false;
        if (me.getSelectedSlot() == slot) return true;
        if (me.hotbarLocked || me.isAttacking || me.getAttackHandler() != null) return false;
        me.setSelectedSlot(slot);
        return true;
    }

    // ------------------------------------------------------------------ queries

    /**
     * Nearest hostile mob (select box centre) within {@code range} level pixels of the player that the player may
     * target; with {@code needLos} only mobs in line of sight. Null when none.
     */
    public static Mob nearestHostile(PlayerMob me, int range, boolean needLos) {
        return nearestHostile(me, me.x, me.y, range, needLos);
    }

    /** Same, measured from a level position (e.g. another player being protected) instead of from {@code me}. */
    public static Mob nearestHostile(PlayerMob me, float cx, float cy, int range, boolean needLos) {
        Mob best = null;
        long bestSq = (long) range * range;
        Mob mount = me.getMount();
        for (Mob m : me.getLevel().entityManager.mobs) {
            if (m == null || m == me || m == mount || !m.isHostile || m.removed() || !m.isVisible()) continue;
            Rectangle r = m.getSelectBox();
            long dx = (long) (r.x + r.width / 2 - cx), dy = (long) (r.y + r.height / 2 - cy);
            long sq = dx * dx + dy * dy;
            if (sq > bestSq) continue;
            if (!m.canBeTargeted(me, me.getNetworkClient())) continue;
            if (needLos && !Combat.clearShot(me, m)) continue;
            best = m;
            bestSq = sq;
        }
        return best;
    }

    /** A boss that is alive on the player's level, or null. */
    public static Mob bossNearby(PlayerMob me) {
        for (Mob m : me.getLevel().entityManager.mobs) {
            if (m != null && !m.removed() && m.isHostile && m.isBoss()) return m;
        }
        return null;
    }
}
