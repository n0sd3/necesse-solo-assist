package soloassist.patches;

import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.attackHandler.MouseAngleAttackHandler;
import necesse.gfx.camera.GameCamera;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = MouseAngleAttackHandler.class, name = "getNextClientAngle", arguments = {PlayerMob.class, GameCamera.class})
public class AimHandlerAnglePatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This MouseAngleAttackHandler handler,
                              @Advice.Argument(0) PlayerMob player,
                              @Advice.Argument(1) GameCamera camera,
                              @Advice.Return(readOnly = false) int ret) {
        ret = soloassist.Bridge.handlerAngle(handler, player, camera, ret);
    }
}
