package soloassist;

import necesse.engine.Settings;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.localization.message.GameMessage;
import necesse.engine.network.client.Client;
import necesse.engine.state.MainGame;
import necesse.engine.util.GameUtils;
import necesse.gfx.GameColor;
import necesse.gfx.forms.MainGameFormManager;
import soloassist.auto.Autonomous;
import soloassist.auto.Combat;
import soloassist.auto.FightBosses;
import soloassist.auto.FightCore;
import soloassist.auto.FightTargets;
import soloassist.auto.FightThreats;
import soloassist.auto.InputFake;
import soloassist.ui.Finder;
import soloassist.ui.Menu;
import soloassist.ui.Panels;

/**
 * Single entry point for every ByteBuddy advice. Advice bodies are inlined into game classes, so they may only
 * call public static methods of public classes: each patch is one line that lands here, and nothing thrown by a
 * module is allowed to escape back into the game.
 */
public final class Hooks {
    // report slots: 0 frame, 1 tick, 2 radar, 3 automation (dispatcher), 4 colony, 5 esp, 6 hud/info panel, 7 dps,
    // 8 aim, 9 menu, 10 panels, 11 potions, 12 inventory, 13 fishing, 14 gather, 15 combat, 16 autonomous,
    // 17 input fake, 18 keys, 19 status indicator, 20 evade, 21 defense, 22 markers, 23 torch, 24 finder, 25 farm,
    // 26 fight threats, 27 fight bosses, 28 fight targets, 29 fight core, 30 fight escape, 31 fight esp,
    // 32 move intent
    private static final long[] lastError = new long[64];
    private static boolean wasInWorld; // client thread

    private Hooks() {}

    /** Every frame, client thread. */
    public static void frame(MainGame game, TickManager tm) {
        try {
            Ctx c = Ctx.current();
            if (c != null) {
                if (!wasInWorld) {
                    wasInWorld = true;
                    announceMigration(c);
                }
                if (Panic.on) { try { Keys.poll(c); } catch (Throwable t) { report(18, "keys", t); } return; }
                try { Menu.frame(c); } catch (Throwable t) { report(9, "menu", t); }
                try { Keys.poll(c); } catch (Throwable t) { report(18, "keys", t); }
                try { Panels.frame(c); } catch (Throwable t) { report(10, "panels", t); }
            } else if (wasInWorld) {
                wasInWorld = false;
                leaveWorld();
            }
        } catch (Throwable t) { report(0, "frame", t); }
    }

    /**
     * Every per-world reset, in one place: leaving a world, the panic switch and unloading all go through here, so a
     * module added later is cleaned up on every path. Each step is isolated so one failure cannot skip the rest.
     */
    static void leaveWorld() { leaveWorld(false); }

    /** @param panic true from the panic switch: the world is still there, so the finder's results and the death-marker tracking are kept. */
    static void leaveWorld(boolean panic) {
        safe(17, "input fake", InputFake::releaseAll);
        safe(18, "keys", Keys::resetAim);
        safe(2, "radar minimapa", MapRadar::remove);
        safe(3, "automation", Automation::onLeftWorld);
        safe(4, "colony", Colony::onLeftWorld);
        safe(8, "aim", AimAssist::onLeftWorld);
        safe(9, "menu", Menu::onLeftWorld);
        safe(10, "panels", Panels::onLeftWorld);
        safe(26, "ameacas", FightThreats::onLeftWorld);
        safe(27, "chefes", FightBosses::onLeftWorld);
        safe(28, "alvos", FightTargets::onLeftWorld);
        safe(31, "esp de combate", FightEsp::onLeftWorld);
        safe(32, "destino do movimento", soloassist.auto.MoveIntent::onLeftWorld);
        if (!panic) safe(22, "marcadores", Markers::onLeftWorld); // keeps the last alive spot for the death marker
        if (!panic) safe(24, "localizador", Finder::onLeftWorld);
    }

    /** Runs a step, reporting (never rethrowing) anything it throws. */
    static void safe(int slot, String module, Runnable r) {
        try { r.run(); } catch (Throwable t) { report(slot, module, t); }
    }

    private static void announceMigration(Ctx c) {
        if (!Config.keysMigrated) return;
        Config.keysMigrated = false;
        chat(c, "Atalhos novos (sem teclado numerico): menu " + Keys.BINDS[Keys.MENU].keyName()
                + ", ESP " + Keys.BINDS[Keys.ESP].keyName() + ", radar " + Keys.BINDS[Keys.RADAR].keyName()
                + ", painel " + Keys.BINDS[Keys.PANEL].keyName() + ", automacao " + Keys.BINDS[Keys.AUTOMATION].keyName()
                + ". Tudo pode ser trocado no menu.");
    }

    /** Every game tick (20 Hz), client thread. */
    public static void clientTick(Client client) {
        Ctx c;
        try {
            c = Ctx.current();
            if (c == null || c.client != client) return;
        } catch (Throwable t) { report(1, "tick", t); return; }
        if (Panic.on) return;
        try { if (Config.radar) Radar.tick(c); } catch (Throwable t) { report(2, "radar", t); }
        try { MapRadar.tick(c); } catch (Throwable t) { report(2, "radar minimapa", t); }
        try { AimAssist.tick(c); } catch (Throwable t) { report(8, "aim", t); }
        // combat snapshot first: Evade, escape, potions and the combat ESP read it this tick
        try { FightThreats.tick(c); } catch (Throwable t) { report(26, "ameacas", t); }
        try { FightBosses.tick(c); } catch (Throwable t) { report(27, "chefes", t); }
        try { FightTargets.tick(c); } catch (Throwable t) { report(28, "alvos", t); }
        // called even with the master switch off or while paused / dead, so running automations can stop
        try { Automation.tick(c); } catch (Throwable t) { report(3, "automation", t); safe(3, "automation stop", () -> Automation.stopAll(c, "erro interno")); }
        try { Colony.tick(c); } catch (Throwable t) { report(4, "colony", t); }
        try { Markers.tick(c); } catch (Throwable t) { report(22, "marcadores", t); }
        try { Dps.tickFight(c); } catch (Throwable t) { report(7, "luta", t); }
    }

    /** After the scene is drawn; scene coordinates (use ctx.camera.getDrawX/Y). */
    public static void drawWorld(MainGame game, TickManager tm) {
        Ctx c;
        try {
            if (Settings.hideUI || Panic.on) return;
            c = Ctx.current();
            if (c == null) return;
        } catch (Throwable t) { report(5, "world", t); return; }
        try { if (Config.esp) Esp.drawWorld(c); } catch (Throwable t) { report(5, "esp", t); }
        // independent of the ESP toggle; AimAssist gates itself on Config.aimAssist + the hold key
        try { AimAssist.drawWorld(c); } catch (Throwable t) { report(8, "aim overlay", t); }
        try { if (Config.automation && Config.aimAutoAttack) Combat.frame(c); } catch (Throwable t) { report(15, "combate", t); safe(17, "input fake", () -> InputFake.release(InputFake.COMBAT)); }
        try { if (Config.automation) FightCore.frame(c); } catch (Throwable t) { report(29, "combate avancado", t); safe(17, "input fake", () -> InputFake.release(InputFake.COMBAT)); }
        try { soloassist.auto.MoveIntent.drawWorld(c); } catch (Throwable t) { report(32, "destino do movimento", t); }
        try { FightEsp.drawWorld(c); } catch (Throwable t) { report(31, "esp de combate", t); }
        try { Autonomous.frame(c); } catch (Throwable t) { report(16, "autonomo", t); safe(16, "autonomo stop", () -> Autonomous.stop(c, "erro interno")); }
        try { Autonomous.drawWorld(c); } catch (Throwable t) { report(19, "marca da protecao", t); }
        try { Finder.drawWorld(c); } catch (Throwable t) { report(24, "localizador", t); }
    }

    /** After the HUD and forms are drawn; HUD coordinates. */
    public static void drawHud(MainGame game, TickManager tm) {
        Ctx c;
        try {
            if (Panic.on) return;
            c = Ctx.current();
            if (c == null) return;
            if (Config.watermark) watermark(c);
            if (Settings.hideUI) return;
            // this hook runs after every form is drawn; never paint over the full-screen map
            MainGameFormManager fm = game.formManager;
            if (fm != null && fm.fullMap != null && !fm.fullMap.isHidden()) return;
        } catch (Throwable t) { report(6, "hud", t); return; }
        try { if (Config.radar && !Config.radarOnMinimap) Radar.drawHud(c); } catch (Throwable t) { report(2, "radar", t); }
        try { if (Config.panel) InfoPanel.drawHud(c); } catch (Throwable t) { report(6, "panel", t); }
        try { if (Config.bossPanel) CombatPanel.drawHud(c); } catch (Throwable t) { report(6, "painel de luta", t); }
        try { if (Config.colony) Colony.drawHud(c); } catch (Throwable t) { report(4, "colony", t); }
        try { if (Config.statusPanel) Autonomous.drawHud(c); } catch (Throwable t) { report(19, "indicador", t); }
        try { Panels.drawEdit(c); } catch (Throwable t) { report(10, "editar paineis", t); }
    }

    /** Main menu HUD (no world, no Ctx): same watermark so it is clear the game started with the hack loaded. */
    public static void drawMenuHud(necesse.engine.state.MainMenu menu, TickManager tm) {
        if (Panic.on || !Config.watermark) return;
        try {
            necesse.engine.window.GameWindow w = necesse.engine.window.WindowManager.getWindow();
            if (w != null) watermark(w.getHudHeight());
        } catch (Throwable t) { report(6, "marca dagua", t); }
    }

    private static void watermark(Ctx c) { watermark(c.window.getHudHeight()); }

    private static final java.awt.Color WM_SHADOW = new java.awt.Color(0, 0, 0, 140), WM_TEXT = new java.awt.Color(255, 255, 255, 150);

    private static void watermark(int hudHeight) {
        try {
            String s = "Solo Assist";
            int x = 8, y = hudHeight - 20;
            Draw.text(s, x + 1, y + 1, 12, WM_SHADOW);
            Draw.text(s, x, y, 12, WM_TEXT);
        } catch (Throwable t) { report(6, "marca dagua", t); }
    }

    public static void chat(Ctx c, String msg) {
        if (c != null) c.client.chat.addMessage(GameColor.YELLOW.getColorCode() + "[Solo Assist] " + msg);
    }

    /** Logs at most one line per module every 10 s so a broken module cannot flood the log. */
    public static void report(int slot, String module, Throwable t) {
        if (slot < 0 || slot >= lastError.length) slot = lastError.length - 1;
        long now = System.currentTimeMillis();
        synchronized (lastError) {
            if (now - lastError[slot] < 10000) return;
            lastError[slot] = now;
        }
        System.err.println("[SoloAssist] " + module + " failed: " + t);
        t.printStackTrace();
    }
}
