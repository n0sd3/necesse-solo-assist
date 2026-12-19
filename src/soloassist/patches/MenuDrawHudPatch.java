package soloassist.patches;

import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.engine.state.MainMenu;
import net.bytebuddy.asm.Advice;

/** Main menu HUD: only used for the "loaded" watermark. */
@ModMethodPatch(target = MainMenu.class, name = "drawHud", arguments = {TickManager.class})
public class MenuDrawHudPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This MainMenu menu, @Advice.Argument(0) TickManager tm) {
        soloassist.Bridge.drawMenuHud(menu, tm);
    }
}
