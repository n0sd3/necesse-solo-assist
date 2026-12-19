package soloassist.patches;

import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.engine.network.client.Client;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = Client.class, name = "tick", arguments = {})
public class ClientTickPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This Client client) {
        soloassist.Bridge.clientTick(client);
    }
}
