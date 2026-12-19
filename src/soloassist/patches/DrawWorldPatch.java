package soloassist.patches;

import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.engine.state.MainGame;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = MainGame.class, name = "drawSceneOverlay", arguments = {TickManager.class})
public class DrawWorldPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This MainGame game, @Advice.Argument(0) TickManager tm) {
        soloassist.Bridge.drawWorld(game, tm);
    }
}
