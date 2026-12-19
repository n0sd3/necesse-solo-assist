package soloassist.auto;

import necesse.engine.network.Packet;
import necesse.engine.util.ObjectValue;
import necesse.entity.mobs.ActiveTrinketBuff;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.buffs.ActiveBuff;
import necesse.entity.mobs.buffs.BuffAbility;
import necesse.inventory.InventoryItem;
import necesse.inventory.item.toolItem.summonToolItem.SummonToolItem;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;
import soloassist.Keys;

/**
 * Defensive automations, called by Automation.tick at 20 Hz with the gates already checked:
 * emergency abilities (set bonus / trinket, the same calls the SET_ABILITY and TRINKET_ABILITY keys end in) and
 * re-summoning minions. Only instant abilities (BuffAbility) are used; abilities that stay active until released
 * (ActiveBuffAbility) and mount abilities are never touched.
 */
public final class Defense {
    private static final int EMERGENCY_COOLDOWN = 100;     // ticks between attempts
    private static final int RESUMMON_SCAN = 20;
    private static final int RESUMMON_COOLDOWN = 80;
    private static final int SWAP_BACK_TIMEOUT = 40;
    private static final int FAR_PAST = -100000;

    private static int ticks;
    private static int lastEmergency = FAR_PAST, lastResummon = FAR_PAST;
    private static boolean explained;
    // re-summon: the slot the player had selected before the item was borrowed
    private static int returnSlot = -1, returnDeadline;
    private static int borrowedSlot = -1;

    private Defense() {}

    public static void tick(Ctx c) {
        ticks++;
        PlayerMob me = c.me;
        if (returnSlot != -1) { swapBack(me); return; }
        if (Act.paralyzed(me)) return;
        if (Config.defEmergency) {
            try { emergency(c, me); } catch (Throwable t) { Hooks.report(21, "defesa emergencia", t); }
        }
        if (Config.defResummon) {
            try { resummon(c, me); } catch (Throwable t) { Hooks.report(21, "defesa invocacao", t); }
        }
    }

    public static void onLeftWorld() {
        returnSlot = -1;
        lastEmergency = lastResummon = FAR_PAST;
    }

    // ------------------------------------------------------------------ emergency

    private static void emergency(Ctx c, PlayerMob me) {
        if (ticks - lastEmergency < EMERGENCY_COOLDOWN) return;
        int hp = me.getHealth();
        if (hp <= 0 || me.getHealthPercent() >= Config.defEmergencyHealth) return;
        // low health from hunger / a fall is not an emergency: something must be fighting us
        if (!me.isInCombat() && Act.nearestHostile(me, 480, false) == null) return;
        lastEmergency = ticks;
        String used = null;
        if (Config.defUseSet && runSet(c, me)) used = "conjunto";
        if (Config.defUseTrinket && runTrinket(c, me)) used = used == null ? "acessorio" : used + " + acessorio";
        if (used != null) {
            if (!explained) {
                explained = true;
                Hooks.chat(c, "Emergencia: habilidade (" + used + ") usada. O jogo nao diz se ela e defensiva; desligue no menu se nao for.");
            } else {
                Hooks.chat(c, "Emergencia: habilidade (" + used + ") usada.");
            }
        }
    }

    private static boolean runSet(Ctx c, PlayerMob me) {
        ObjectValue<ActiveBuff, ?> sb = me.equipmentBuffManager.getSetBonusBuff();
        if (sb == null || !(sb.value instanceof BuffAbility)) return false;
        return run(c, me, (BuffAbility) sb.value, sb.object);
    }

    private static boolean runTrinket(Ctx c, PlayerMob me) {
        boolean any = false;
        for (ActiveTrinketBuff t : me.equipmentBuffManager.getTrinketBuffs()) {
            if (t == null || t.buffs == null) continue;
            for (int i = 0; i < t.buffs.length; i++) {
                if (!(t.buffs[i] instanceof BuffAbility) || t.activeBuffs == null || i >= t.activeBuffs.length) continue;
                ActiveBuff ab = t.activeBuffs[i];
                if (ab == null) continue;
                if (run(c, me, (BuffAbility) t.buffs[i], ab)) any = true;
            }
        }
        return any;
    }

    private static boolean run(Ctx c, PlayerMob me, BuffAbility ability, ActiveBuff ab) {
        if (ab == null) return false;
        Packet content = ability.getAbilityContent(me, ab, c.camera);
        if (!ability.canRunAbility(me, ab, content)) return false;
        ability.runAndSendAbility(c.client, me, ab, content);
        return true;
    }

    // ------------------------------------------------------------------ re-summon

    private static void resummon(Ctx c, PlayerMob me) {
        if (ticks % RESUMMON_SCAN != 0 || ticks - lastResummon < RESUMMON_COOLDOWN) return;
        // never while fighting, typing, in a menu, moving the mouse buttons, or under an autonomous mode
        if (me.isInCombat() || Act.inMenu(c) || Act.userInput() || Autonomous.isActive()) return;
        if (!Act.readyToAttack(me) || me.hotbarLocked) return;
        if (Act.nearestHostile(me, 640, false) != null) return;

        int slot = -1;
        for (int i = 0; i < 10 && slot == -1; i++) {
            InventoryItem ii = me.getInv().main.getItem(i);
            if (ii == null || !(ii.item instanceof SummonToolItem)) continue;
            SummonToolItem st = (SummonToolItem) ii.item;
            if (st.singleUse || st.mobStringID == null) continue;
            if (countSummons(me, st.mobStringID) < st.getMaxSummons(ii, me)) slot = i;
        }
        if (slot == -1) return;
        lastResummon = ticks;
        int back = me.getSelectedSlot();
        if (!Act.selectHotbar(me, slot)) return;
        // a short distance in front, where the summon can appear
        boolean ok = Act.attackAt(me, Math.round(me.x), Math.round(me.y) + 64);
        if (back != slot) {
            returnSlot = back;
            borrowedSlot = slot;
            returnDeadline = ticks + SWAP_BACK_TIMEOUT;
        }
        if (ok) Hooks.chat(c, "Ajudante invocado de novo.");
    }

    /** Puts the borrowed hotbar selection back once the summon swing is over. */
    private static void swapBack(PlayerMob me) {
        if (Act.readyToAttack(me) || ticks >= returnDeadline) {
            int s = returnSlot;
            returnSlot = -1;
            // only undo our own swap: a slot the player picked meanwhile stays
            if (me.getSelectedSlot() == borrowedSlot && !Keys.userClicking()) Act.selectHotbar(me, s);
        }
    }

    private static int countSummons(PlayerMob me, String mobStringID) {
        int n = 0;
        for (Mob m : me.getLevel().entityManager.mobs) {
            if (m == null || m.removed() || !m.isSummoned || m.getFollowingMob() != me) continue;
            if (mobStringID.equals(m.getStringID())) n++;
        }
        return n;
    }
}
