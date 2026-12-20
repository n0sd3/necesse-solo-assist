package soloassist;

import soloassist.auto.Act;
import soloassist.auto.Autonomous;
import soloassist.auto.Combat;
import soloassist.auto.Defense;
import soloassist.auto.Evade;
import soloassist.auto.FightCore;
import soloassist.auto.Fishing;
import soloassist.auto.Gather;
import soloassist.auto.InputFake;
import soloassist.auto.InventoryAuto;
import soloassist.auto.Potions;
import soloassist.auto.Torch;

/**
 * Dispatcher for everything under the master switch Config.automation. Every action goes through the same
 * packets / calls real input ends in, so the server keeps full authority; nothing edits health, damage or items.
 * Client thread only (called from Hooks.clientTick at 20 Hz, also while the switch is off so things can stop).
 */
public final class Automation {
    private Automation() {}

    public static void tick(Ctx c) {
        if (!Config.automation) { idle(c, "automacao desligada"); return; }
        if (c.client.isDead) { idle(c, "voce morreu"); return; }
        if (!Act.canAct(c)) { idle(c, null); return; }

        try { Evade.tick(c); } catch (Throwable t) { Hooks.report(20, "evade", t); }
        // escape overrides the dodge step and must act before Autonomous stops itself on low health
        try { FightCore.escapeTick(c); } catch (Throwable t) { Hooks.report(30, "fuga", t); }
        try { Fishing.tick(c); } catch (Throwable t) { Hooks.report(13, "pesca", t); }
        try { Potions.tick(c); } catch (Throwable t) { Hooks.report(11, "pocoes", t); }
        try { Defense.tick(c); } catch (Throwable t) { Hooks.report(21, "defesa", t); }
        try { Torch.tick(c); } catch (Throwable t) { Hooks.report(23, "tochas", t); }
        try { InventoryAuto.tick(c); } catch (Throwable t) { Hooks.report(12, "inventario", t); }
        try {
            Autonomous.tick(c);
        } catch (Throwable t) {
            Hooks.report(16, "autonomo", t);
            Autonomous.stop(c, "erro interno");
        }
        if (Autonomous.isActive()) {
            try { FightCore.yieldInput(); InputFake.release(InputFake.COMBAT); } catch (Throwable t) { Hooks.report(29, "combate avancado", t); }
            return;
        }
        // Key-held helpers never run under a menu or together with an autonomous mode.
        if (Act.inMenu(c) || Act.paralyzed(c.me)) {
            InputFake.release(InputFake.GATHER);
            InputFake.release(InputFake.COMBAT);
            return;
        }
        try { Gather.tick(c); } catch (Throwable t) { Hooks.report(14, "coleta", t); InputFake.release(InputFake.GATHER); }
        try { Combat.tick(c); } catch (Throwable t) { Hooks.report(15, "combate", t); InputFake.release(InputFake.COMBAT); }
        // the hold-key auto attack (Combat) is the user's explicit request and wins; FightCore yields to it
        try { if (!Combat.engaged()) FightCore.tick(c); else FightCore.yieldInput(); } catch (Throwable t) { Hooks.report(29, "combate avancado", t); InputFake.release(InputFake.COMBAT); }
    }

    /** Nothing may act: autonomous modes stop for good (with a reason) or just let go of the input (pause). */
    private static void idle(Ctx c, String stopReason) {
        if (Autonomous.isActive() && stopReason != null) Autonomous.stop(c, stopReason);
        InputFake.releaseAll();
    }

    /** Stops every running automation and releases all faked input. Safe to call from any client-thread hook. */
    public static void stopAll(Ctx c, String reason) {
        try {
            if (Autonomous.isActive()) Autonomous.stop(c, reason);
        } catch (Throwable t) { Hooks.report(3, "automacao", t); }
        InputFake.releaseAll();
    }

    /** Client thread, whenever Ctx.current() stops being available (world exit, loading). */
    public static void onLeftWorld() {
        InputFake.releaseAll();
        try { Autonomous.onLeftWorld(); } catch (Throwable t) { Hooks.report(16, "autonomo", t); }
        try { Fishing.onLeftWorld(); } catch (Throwable t) { Hooks.report(13, "pesca", t); }
        try { InventoryAuto.onLeftWorld(); } catch (Throwable t) { Hooks.report(12, "inventario", t); }
        try { Gather.onLeftWorld(); } catch (Throwable t) { Hooks.report(14, "coleta", t); }
        try { Defense.onLeftWorld(); } catch (Throwable t) { Hooks.report(21, "defesa", t); }
        try { Torch.onLeftWorld(); } catch (Throwable t) { Hooks.report(23, "tochas", t); }
        try { Combat.onLeftWorld(); } catch (Throwable t) { Hooks.report(15, "combate", t); }
        try { FightCore.onLeftWorld(); } catch (Throwable t) { Hooks.report(29, "combate avancado", t); }
        try { Evade.onLeftWorld(); } catch (Throwable t) { Hooks.report(20, "esquiva", t); }
    }
}
