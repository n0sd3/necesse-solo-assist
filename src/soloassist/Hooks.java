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
    // 17 input fake, 18 keys, 19 status indicator, 20 evade, 21 defense, 22 markers, 23 torch, 24 finder, 25 farm
    private static final long[] lastError = new long[32];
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
                try { MapRadar.remove(); } catch (Throwable t) { report(2, "radar minimapa", t); }
                try { Automation.onLeftWorld(); } catch (Throwable t) { report(3, "automation", t); }
                try { Colony.onLeftWorld(); } catch (Throwable t) { report(4, "colony", t); }
                try { AimAssist.onLeftWorld(); } catch (Throwable t) { report(8, "aim", t); }
                try { Menu.onLeftWorld(); } catch (Throwable t) { report(9, "menu", t); }
                try { Panels.onLeftWorld(); } catch (Throwable t) { report(10, "panels", t); }
                try { Markers.onLeftWorld(); } catch (Throwable t) { report(22, "marcadores", t); }
                try { Finder.onLeftWorld(); } catch (Throwable t) { report(24, "localizador", t); }
            }
        } catch (Throwable t) { report(0, "frame", t); }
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
        // called even with the master switch off or while paused / dead, so running automations can stop
        try { Automation.tick(c); } catch (Throwable t) { report(3, "automation", t); Automation.stopAll(c, "erro interno"); }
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
        try { if (Config.automation && Config.aimAutoAttack) Combat.frame(c); } catch (Throwable t) { report(15, "combate", t); InputFake.release(InputFake.COMBAT); }
        try { Autonomous.frame(c); } catch (Throwable t) { report(16, "autonomo", t); Autonomous.stop(c, "erro interno"); }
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
