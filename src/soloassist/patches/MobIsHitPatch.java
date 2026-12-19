package soloassist.patches;

import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.Attacker;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.MobWasHitEvent;
import net.bytebuddy.asm.Advice;

/** Runs on the client thread AND on "Server Thread"; Dps.onMobHit filters to client-level mobs. */
@ModMethodPatch(target = Mob.class, name = "isHit", arguments = {MobWasHitEvent.class, Attacker.class})
public class MobIsHitPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This Mob mob, @Advice.Argument(0) MobWasHitEvent event, @Advice.Argument(1) Attacker attacker) {
        soloassist.Bridge.onMobHit(mob, event, attacker);
    }
}
