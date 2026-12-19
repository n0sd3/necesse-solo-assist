package soloassist;

import soloassist.ui.Menu;
import soloassist.ui.Panels;

/**
 * Panic switch: while {@link #on} is true every feature is dormant (no overlays, no menu, no automation, no aim
 * assist, no faked input, no stats). The agent stays loaded; only the panic hotkey still works. Not persisted:
 * a game restart starts normal again. Client thread (Keys.poll) flips it; other threads only read.
 */
public final class Panic {
    public static volatile boolean on;

    private Panic() {}

    public static void toggle(Ctx c) {
        if (on) {
            on = false;
            Hooks.chat(c, "Panico desfeito: funcoes reativadas.");
            return;
        }
        on = true;
        teardown(c);
    }

    /** Stops modes, releases faked input, hides menu and panels (also used when unloading). */
    public static void teardown(Ctx c) {
        try { MapRadar.remove(); } catch (Throwable t) { Hooks.report(2, "panico", t); }
        try { Automation.stopAll(c, null); } catch (Throwable t) { Hooks.report(3, "panico", t); }
        try { Automation.onLeftWorld(); } catch (Throwable t) { Hooks.report(3, "panico", t); }
        try { Colony.onLeftWorld(); } catch (Throwable t) { Hooks.report(4, "panico", t); }
        try { AimAssist.onLeftWorld(); } catch (Throwable t) { Hooks.report(8, "panico", t); }
        try { Menu.onLeftWorld(); } catch (Throwable t) { Hooks.report(9, "panico", t); }
        try { Panels.onLeftWorld(); } catch (Throwable t) { Hooks.report(10, "panico", t); }
    }
}
