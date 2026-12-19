package soloassist;

import necesse.engine.input.InputID;
import soloassist.ui.Menu;
import soloassist.ui.Panels;

/** Lifecycle of the core (loaded / dropped by Bridge). Client thread. */
public final class Core {
    private Core() {}

    public static int loadKey() { return InputID.KEY_DELETE; }

    public static void start() {
        Config.load();
        Panic.on = false;
        Ctx c = Ctx.current();
        if (c != null) Hooks.chat(c, "Solo Assist carregado. Ctrl+Shift+Delete descarrega.");
    }

    /** Stops everything, saves, and removes every form so the class loader can go. */
    public static void stop() {
        Ctx c = Ctx.current();
        Panic.teardown(c);
        try { Menu.dispose(); } catch (Throwable t) { Hooks.report(9, "descarregar", t); }
        try { Panels.dispose(); } catch (Throwable t) { Hooks.report(10, "descarregar", t); }
        try { Colony.dispose(); } catch (Throwable t) { Hooks.report(4, "descarregar", t); }
        try { Config.save(); } catch (Throwable t) { Hooks.report(0, "descarregar", t); }
        if (c != null) Hooks.chat(c, "Solo Assist descarregado. Ctrl+Shift+Delete carrega de novo.");
    }
}
