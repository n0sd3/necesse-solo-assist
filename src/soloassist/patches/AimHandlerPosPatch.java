package soloassist.patches;

import java.awt.Point;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.attackHandler.MousePositionAttackHandler;
import necesse.gfx.camera.GameCamera;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = MousePositionAttackHandler.class, name = "getNextClientLevelPos", arguments = {PlayerMob.class, GameCamera.class})
public class AimHandlerPosPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This MousePositionAttackHandler handler,
                              @Advice.Argument(0) PlayerMob player,
                              @Advice.Return(readOnly = false) Point ret) {
        ret = soloassist.Bridge.handlerPos(handler, player, ret);
    }
}
