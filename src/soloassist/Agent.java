package soloassist;

import java.lang.instrument.Instrumentation;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.matcher.ElementMatchers;

/**
 * Entry point when the jar is attached to the running game JVM (see injector/Inject.java). Nothing is registered
 * with the game's mod loader: the hooks are woven straight into the loaded game classes, the same way the mod
 * loader would do it, using the ByteBuddy copy the game ships with.
 */
public final class Agent {
    private static final Class<?>[] PATCHES = {
            soloassist.patches.FramePatch.class,
            soloassist.patches.ClientTickPatch.class,
            soloassist.patches.DrawWorldPatch.class,
            soloassist.patches.DrawHudPatch.class,
            soloassist.patches.MenuDrawHudPatch.class,
            soloassist.patches.MobIsHitPatch.class,
            soloassist.patches.AimAttackPatch.class,
            soloassist.patches.AimHandlerPosPatch.class,
            soloassist.patches.AimHandlerAnglePatch.class,
            soloassist.patches.ControlDownPatch.class,
            soloassist.patches.ToolPosPatch.class,
            soloassist.patches.ServerThreadRunPatch.class,
    };

    private Agent() {}

    public static void agentmain(String args, Instrumentation inst) {
        // A second attach only sends a command (load / unload / reload) to the bridge: hooks are woven once.
        if (System.getProperty("soloassist.injected") != null) {
            Bridge.command(args == null || args.isEmpty() ? "load" : args);
            return;
        }
        System.setProperty("soloassist.injected", "1");
        try {
            String core = new java.io.File(new java.io.File(Agent.class.getProtectionDomain().getCodeSource()
                    .getLocation().toURI()).getParentFile(), "SoloAssistCore.jar").getAbsolutePath();
            Bridge.init(core);
            int ok = 0;
            for (Class<?> patch : PATCHES) {
                try {
                    if (!targetExists(patch)) continue;
                    apply(inst, patch);
                    ok++;
                } catch (Throwable t) {
                    System.err.println("[SoloAssist] patch " + patch.getSimpleName() + " failed: " + t);
                    t.printStackTrace();
                }
            }
            System.out.println("[SoloAssist] injected, " + ok + "/" + PATCHES.length + " hooks");
            // the core starts on the game thread at the next frame (see Bridge.command)
            if (!"unloaded".equals(args)) Bridge.command("load");
        } catch (Throwable t) {
            System.err.println("[SoloAssist] injection failed: " + t);
            t.printStackTrace();
        }
    }

    /**
     * A ByteBuddy matcher that matches nothing installs nothing and throws nothing, so a game update that renames or
     * changes a hooked method would otherwise be reported as a working hook. Check the exact declared method the
     * matcher looks for first, and report a missing one by name.
     */
    private static boolean targetExists(Class<?> patch) {
        ModMethodPatch info = patch.getAnnotation(ModMethodPatch.class);
        if (info == null) {
            System.err.println("[SoloAssist] patch " + patch.getSimpleName() + " has no @ModMethodPatch");
            return false;
        }
        try {
            info.target().getDeclaredMethod(info.name(), info.arguments());
            return true;
        } catch (NoSuchMethodException e) {
            System.err.println("[SoloAssist] hook " + patch.getSimpleName() + " inactive: "
                    + info.target().getName() + "." + info.name() + " not found (game version changed?)");
            return false;
        }
    }

    private static void apply(Instrumentation inst, final Class<?> patch) {
        final ModMethodPatch info = patch.getAnnotation(ModMethodPatch.class);
        final Class<?> target = info.target();
        new AgentBuilder.Default()
                .disableClassFormatChanges()
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
                .with(AgentBuilder.Listener.StreamWriting.toSystemError().withErrorsOnly())
                .type(ElementMatchers.is(target))
                .transform((builder, type, loader, module) -> builder.visit(Advice.to(patch).on(
                        ElementMatchers.isMethod()
                                .and(ElementMatchers.named(info.name()))
                                .and(ElementMatchers.takesArguments(info.arguments())))))
                .installOn(inst);
    }
}
