package soloassist;

import necesse.engine.input.Control;
import necesse.engine.input.Input;
import necesse.engine.input.InputID;
import necesse.engine.window.GameWindow;
import necesse.engine.window.WindowManager;
import necesse.gfx.forms.components.FormTypingComponent;

/**
 * Hotkeys read straight from the keyboard state; codes live in Config (key* fields). BINDS is the single list
 * of every bindable action: the menu builds its "Atalhos" page from it and rebinds through rebind().
 * Client thread only, except held() which is a plain read.
 */
public final class Keys {
    /** TOGGLE flips something on the press edge, ACTION fires once on the press edge, HOLD is polled with held(). */
    public static final int TOGGLE = 0, ACTION = 1, HOLD = 2;

    public static final class Bind {
        public final int index;
        /** Name of the int field in Config holding the key code. */
        public final String field;
        /** Player-facing name (pt-BR, no accents). */
        public final String label;
        public final int kind;
        boolean was; // previous-frame state, for edge detection

        Bind(int index, String field, String label, int kind) {
            this.index = index; this.field = field; this.label = label; this.kind = kind;
        }

        public int key() { return Config.getInt(field); }

        /** Short key name for display, "-" when unbound. */
        public String keyName() {
            String n = Keys.name(key());
            return n == null ? "-" : n;
        }
    }

    public static final int MENU = 0, ESP = 1, RADAR = 2, PANEL = 3, AUTOMATION = 4, COLONY = 5, AIM_TOGGLE = 6,
            AUTONOMOUS = 7, BEST_WEAPON = 8, QUICK_STACK = 9, SORT_INV = 10, AIM_HOLD = 11, GATHER_HOLD = 12, PANIC = 13,
            TARGET_LOCK = 14, TARGET_CYCLE = 15, MARKER = 16;

    public static final Bind[] BINDS = {
            new Bind(MENU, "keyMenu", "Abrir menu", ACTION),
            new Bind(ESP, "keyEsp", "ESP", TOGGLE),
            new Bind(RADAR, "keyRadar", "Radar", TOGGLE),
            new Bind(PANEL, "keyPanel", "Painel", TOGGLE),
            new Bind(AUTOMATION, "keyAutomation", "Automacao (geral)", TOGGLE),
            new Bind(COLONY, "keyColony", "Alertas da colonia", TOGGLE),
            new Bind(AIM_TOGGLE, "keyAimToggle", "Aim assist", TOGGLE),
            new Bind(AUTONOMOUS, "keyAutonomous", "Modo autonomo (iniciar/parar)", ACTION),
            new Bind(BEST_WEAPON, "keyBestWeapon", "Trocar para a melhor arma", ACTION),
            new Bind(QUICK_STACK, "keyQuickStack", "Guardar nos baus proximos", ACTION),
            new Bind(SORT_INV, "keySortInv", "Organizar inventario", ACTION),
            new Bind(AIM_HOLD, "keyAimHold", "Mirar (segurar / ligar-desligar)", HOLD),
            new Bind(GATHER_HOLD, "keyGatherHold", "Coletar (segurar)", HOLD),
            new Bind(PANIC, "keyPanic", "PANICO (desativa tudo)", ACTION),
            new Bind(TARGET_LOCK, "keyTargetLock", "Travar alvo (mirar)", ACTION),
            new Bind(TARGET_CYCLE, "keyTargetCycle", "Trocar de alvo travado", ACTION),
            new Bind(MARKER, "keyMarker", "Criar marcador no mapa", ACTION),
    };

    /** True while the menu waits for a key press for a rebind: every hotkey is ignored. Set by ui/Menu. */
    public static volatile boolean capturing;
    private static boolean primed;
    // aim mode "toggle": a press of the aim key (with a weapon in hand) latches aiming on or off
    private static boolean aimLatched, aimKeyWas;

    private Keys() {}

    /** Called once per frame on the client thread. */
    public static void poll(Ctx c) {
        Input in = input();
        if (in == null) return;
        boolean blocked = capturing || FormTypingComponent.isCurrentlyTyping();
        boolean changed = false;
        if (!primed) { // keys still held from loading the hack (Ctrl+Shift+Delete) must not fire
            primed = true;
            for (int i = 0; i < BINDS.length; i++) { int k = BINDS[i].key(); BINDS[i].was = k != -1 && in.isKeyDown(k); }
            return;
        }
        try { pollAimLatch(c, in, blocked); } catch (Throwable t) { Hooks.report(18, "mira", t); }
        for (int i = 0; i < BINDS.length; i++) {
            Bind b = BINDS[i];
            if (b.kind == HOLD) continue;
            // The previous state is tracked even while blocked, so a key held when the chat closes does not fire.
            int key = b.key();
            boolean down = key != -1 && in.isKeyDown(key);
            boolean fired = down && !b.was && !blocked;
            b.was = down;
            if (!fired) continue;
            try {
                changed |= fire(c, b.index);
            } catch (Throwable t) { Hooks.report(18, "atalho " + b.label, t); }
        }
        if (changed) Config.save();
    }

    private static void pollAimLatch(Ctx c, Input in, boolean blocked) {
        int key = BINDS[AIM_HOLD].key();
        boolean down = key != -1 && in.isKeyDown(key);
        boolean pressed = down && !aimKeyWas;
        aimKeyWas = down;
        if (Config.aimMode != Config.AIM_MODE_TOGGLE || Panic.on) { aimLatched = false; return; }
        // the key is shared with the gather key: it only latches the aim while a weapon is in hand
        if (pressed && !blocked && Config.aimAssist && soloassist.auto.Combat.holdingWeapon(c)) {
            aimLatched = !aimLatched;
            say(c, "Mira", aimLatched);
        }
    }

    /** Drops a latched aim (world exit, panic). */
    public static void resetAim() { aimLatched = false; }

    /** @return true when a persisted setting changed. */
    private static boolean fire(Ctx c, int index) {
        if (index == PANIC) { Panic.toggle(c); return false; }
        if (Panic.on) return false;
        switch (index) {
            case MENU: soloassist.ui.Menu.toggle(c); return false;
            case ESP: Config.esp = !Config.esp; say(c, "ESP", Config.esp); return true;
            case RADAR: Config.radar = !Config.radar; say(c, "Radar", Config.radar); return true;
            case PANEL: Config.panel = !Config.panel; say(c, "Painel", Config.panel); return true;
            case AUTOMATION:
                Config.automation = !Config.automation;
                say(c, "Automacao", Config.automation);
                if (!Config.automation) Automation.stopAll(c, "automacao desligada");
                return true;
            case COLONY: Config.colony = !Config.colony; say(c, "Alertas da colonia", Config.colony); return true;
            case AIM_TOGGLE: Config.aimAssist = !Config.aimAssist; say(c, "Aim assist", Config.aimAssist); return true;
            case AUTONOMOUS: soloassist.auto.Autonomous.toggle(c); return false;
            case BEST_WEAPON: soloassist.auto.Combat.selectBestWeapon(c, true); return false;
            case QUICK_STACK: soloassist.auto.InventoryAuto.quickStackNearby(c, true); return false;
            case SORT_INV: soloassist.auto.InventoryAuto.sortInventory(c, true); return false;
            case TARGET_LOCK: AimAssist.toggleLock(c); return false;
            case TARGET_CYCLE: AimAssist.cycleLock(c); return false;
            case MARKER: Markers.dropHere(c); return false;
            default: return false;
        }
    }

    /** Raw state of a key or mouse button code (-100 left, -99 right); false for -1. Ignores chat typing. */
    public static boolean held(int key) {
        if (key == -1) return false;
        Input in = input();
        return in != null && in.isKeyDown(key);
    }

    /** Hold-type bind: false while typing in chat or capturing a rebind. */
    public static boolean held(Bind b) {
        return !capturing && !FormTypingComponent.isCurrentlyTyping() && held(b.key());
    }

    /** Aim is on: the aim key is held (hold mode) or aiming was latched on with a press (toggle mode). */
    public static boolean aimHeld() {
        if (Config.aimMode == Config.AIM_MODE_TOGGLE) return aimLatched && !capturing && !FormTypingComponent.isCurrentlyTyping();
        return held(BINDS[AIM_HOLD]);
    }

    public static boolean gatherHeld() { return held(BINDS[GATHER_HOLD]); }

    /** The player is physically pressing a movement key (never true for input faked by auto/InputFake). */
    public static boolean userMoving() {
        return realDown(Control.MOVE_UP) || realDown(Control.MOVE_DOWN) || realDown(Control.MOVE_LEFT)
                || realDown(Control.MOVE_RIGHT) || realDown(Control.MOVE_TO_MOUSE);
    }

    /** The player is physically holding the attack or interact button. */
    public static boolean userClicking() {
        return realDown(Control.MOUSE1) || realDown(Control.MOUSE2);
    }

    /** The player is physically holding the left mouse button. */
    public static boolean userLeftClick() {
        return realDown(Control.MOUSE1);
    }

    private static boolean realDown(Control c) {
        return c != null && held(c.getKey());
    }

    /**
     * Assigns a key to a bind (-1 clears it) and saves. Another TOGGLE/ACTION bind using the same key loses it,
     * so one press never triggers two things; HOLD binds may share a key with each other.
     */
    public static void rebind(Bind b, int key) {
        if (b == null) return;
        if (key == InputID.KEY_ESCAPE) key = -1;
        if (key != -1) {
            for (int i = 0; i < BINDS.length; i++) {
                Bind o = BINDS[i];
                if (o == b || o.key() != key) continue;
                if (o.kind == HOLD && b.kind == HOLD) continue;
                Config.setInt(o.field, -1);
            }
        }
        Config.setInt(b.field, key);
        b.was = true; // the key is usually still down right after a capture
        Config.save();
    }

    /** Name of the vanilla control already using this key (the game would react too), or null. */
    public static String vanillaConflict(int key) {
        if (key == -1) return null;
        try {
            for (Control c : Control.getControls()) {
                // inventory modifiers only act inside the inventory, where our hold keys are gated off
                if (c == Control.INV_LOCK || c == Control.INV_QUICK_MOVE || c == Control.INV_QUICK_TRASH
                        || c == Control.INV_QUICK_DROP || c == Control.CRAFT_10) continue;
                if (c != null && c.getKey() == key) return c.text == null ? c.id : c.text.translate();
            }
            if (key == InputID.KEY_F7 || key == InputID.KEY_F10 || key == InputID.KEY_F11) return "tecla fixa do jogo";
        } catch (Throwable t) { /* cosmetic only */ }
        return null;
    }

    /** Short display name of a key code, or null. */
    public static String name(int key) {
        try {
            return key == -1 ? null : Input.getName(key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Input input() {
        GameWindow w = WindowManager.getWindow();
        return w == null ? null : w.getInput();
    }

    private static void say(Ctx c, String what, boolean on) {
        Hooks.chat(c, what + (on ? ": ligado" : ": desligado"));
    }
}
