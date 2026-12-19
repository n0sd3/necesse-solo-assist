package soloassist.patches;

import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.PlayerMob;
import necesse.inventory.PlayerInventorySlot;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = PlayerMob.class, name = "runClientAttack", arguments = {PlayerInventorySlot.class, int.class, int.class})
public class AimAttackPatch {
    @Advice.OnMethodEnter
    public static void onEnter(@Advice.This PlayerMob player,
                               @Advice.Argument(0) PlayerInventorySlot slot,
                               @Advice.Argument(value = 1, readOnly = false) int x,
                               @Advice.Argument(value = 2, readOnly = false) int y) {
        // branch-free on purpose: the delegate returns the original coordinates when it does nothing
        long p = soloassist.Bridge.attackPoint(player, slot, x, y);
        x = (int) (p >> 32);
        y = (int) p;
    }
}
