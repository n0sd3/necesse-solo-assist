package soloassist.patches;

import necesse.engine.input.Control;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import net.bytebuddy.asm.Advice;

/** Lets auto/InputFake hold movement keys and the attack button. Real input always wins. */
@ModMethodPatch(target = Control.class, name = "isDown", arguments = {})
public class ControlDownPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This Control control, @Advice.Return(readOnly = false) boolean ret) {
        ret = soloassist.Bridge.controlDown(control, ret);
    }
}
