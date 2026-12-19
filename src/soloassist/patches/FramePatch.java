package soloassist.patches;

import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.engine.state.MainGame;
import necesse.engine.window.GameWindow;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = MainGame.class, name = "frameTick", arguments = {TickManager.class, GameWindow.class})
public class FramePatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This MainGame game, @Advice.Argument(0) TickManager tm) {
        soloassist.Bridge.frame(game, tm);
    }
}
