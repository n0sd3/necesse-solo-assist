package soloassist.patches;

import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.engine.server.ServerTickThread;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = ServerTickThread.class, name = "run", arguments = {})
public class ServerThreadRunPatch {
    @Advice.OnMethodEnter
    public static void onEnter(@Advice.This ServerTickThread thread) {
        soloassist.Bridge.onServerThreadRun(thread);
    }
}
