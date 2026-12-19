package soloassist.patches;

import java.awt.Point;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.attackHandler.PlaceItemAttackHandler;
import necesse.gfx.camera.GameCamera;
import net.bytebuddy.asm.Advice;

/** Aim of a held tool (pickaxe, axe, shovel) while auto/InputFake pins a target. */
@ModMethodPatch(target = PlaceItemAttackHandler.class, name = "getNextClientLevelPos", arguments = {PlayerMob.class, GameCamera.class})
public class ToolPosPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.Argument(0) PlayerMob player, @Advice.Return(readOnly = false) Point ret) {
        ret = soloassist.Bridge.toolPos(player, ret);
    }
}
