package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import java.util.ArrayList;
import necesse.engine.util.GameUtils;
import necesse.engine.world.WorldEntity;
import necesse.entity.mobs.Mob;
import necesse.gfx.forms.Form;
import necesse.gfx.forms.MainGameFormManager;
import necesse.gfx.forms.presets.MapForm;
import necesse.level.maps.biomes.Biome;
import soloassist.auto.Autonomous;
import soloassist.ui.Panels;

/**
 * Information drawn on top of the game's own HUD instead of in one big panel:
 *  - "Vida 100%" / "Fome 82%" right next to the game's health and food bars,
 *  - position and biome under the minimap,
 *  - a line above the hotbar (day and time, DPS, damage taken, target),
 *  - one small draggable panel that lists only the features that are switched on.
 * Text is rebuilt at ~10 Hz and the cached strings are drawn every frame. Client thread only.
 */
public final class InfoPanel {
    private static final int FONT = 12;
    private static final int ROW = 16;
    private static final int VITAL_FONT = 14;
    private static final long REBUILD_NANOS = 100000000L;
    private static final long BOX_NANOS = 500000000L;
    private static final long TARGET_MEMORY_MS = 5000, FIGHT_MEMORY_MS = 10000;

    private static final Color TEXT = new Color(240, 240, 240), DIM = new Color(190, 190, 190);
    private static final Color GOOD = new Color(110, 220, 110), WARN = new Color(240, 200, 70), BAD = new Color(240, 90, 80);

    private static long lastBuild, lastBox;
    private static Rectangle statusBox;
    private static String health, food, coords, hotbar;
    private static Color healthColor = TEXT, foodColor = TEXT, hotbarColor = TEXT;
    private static final ArrayList<String> active = new ArrayList<String>();
    private static int activeW;

    private InfoPanel() {}

    public static void drawHud(Ctx c) {
        long now = System.nanoTime();
        if (now - lastBuild >= REBUILD_NANOS) {
            lastBuild = now;
            rebuild(c);
        }
        MainGameFormManager fm = c.game.formManager;
        if (fm == null) return;
        int hudW = c.window.getHudWidth(), hudH = c.window.getHudHeight();

        if (Config.infoVitals) try { drawVitals(c, now, hudW); } catch (Throwable t) { Hooks.report(6, "info/vitais", t); }
        if (Config.infoCoords && coords != null) try { drawCoords(fm, hudH); } catch (Throwable t) { Hooks.report(6, "info/coords", t); }
        if (hotbar != null) try { drawHotbar(fm); } catch (Throwable t) { Hooks.report(6, "info/barra", t); }
        if (Config.infoKeys) try { drawActive(c); } catch (Throwable t) { Hooks.report(6, "info/ativos", t); }
    }

    // ------------------------------------------------------------------ next to the game's bars

    private static void drawVitals(Ctx c, long now, int hudW) {
        if (health == null) return;
        if (statusBox == null || now - lastBox >= BOX_NANOS) {
            lastBox = now;
            Rectangle r = c.game.getStatusDrawBox(c.me).getBoundingBox();
            statusBox = r == null ? null : new Rectangle(r);
        }
        Rectangle box = statusBox;
        if (box == null || box.width <= 0) return;
        int wMax = Math.max(Draw.textWidth(health, VITAL_FONT), food == null ? 0 : Draw.textWidth(food, VITAL_FONT));
        int x = box.x + box.width + 8;
        if (x + wMax > hudW - 4) x = Math.max(2, box.x - wMax - 8); // no room on the right: put it on the left
        Draw.text(health, x, box.y, VITAL_FONT, healthColor);
        if (food != null) Draw.text(food, x, box.y + box.height - VITAL_FONT - 2, VITAL_FONT, foodColor);
    }

    // ------------------------------------------------------------------ minimap and hotbar

    private static void drawCoords(MainGameFormManager fm, int hudH) {
        MapForm mm = fm.minimap;
        if (mm == null || mm.isHidden()) return;
        Rectangle r = mm.getBoundingBox();
        int y = r.y + r.height + 3;
        if (y + FONT > hudH) return;
        int w = Draw.textWidth(coords, FONT);
        Draw.text(coords, r.x + r.width - w, y, FONT, TEXT);
    }

    private static void drawHotbar(MainGameFormManager fm) {
        Form tb = fm.toolbar;
        if (tb == null || tb.isHidden()) return;
        Rectangle r = tb.getBoundingBox();
        int w = Draw.textWidth(hotbar, FONT);
        Draw.text(hotbar, r.x + (r.width - w) / 2, r.y - FONT - 6, FONT, hotbarColor);
    }

    // ------------------------------------------------------------------ list of active features

    private static void drawActive(Ctx c) {
        if (active.isEmpty()) return;
        int id = Panels.INFO;
        int font = Panels.s(id, FONT), row = Panels.s(id, ROW), pad = Panels.s(id, Panels.PAD);
        int w = activeW * font / FONT + pad * 2;
        int h = row * (active.size() + 1) + pad * 2;
        int hudH = c.window.getHudHeight();
        int defY = Math.max(30, Math.round(hudH * 0.35f));
        Panels.Box b = Panels.begin(c, id, w, h, 8, defY);
        if (b == null) return;
        int y = b.y + b.pad;
        int dy = Math.max(0, (row - font) / 2 - 1);
        b.text("Ativo", b.x + b.pad, y + dy, font, b.accent);
        y += row;
        for (int i = 0; i < active.size(); i++) {
            b.text(active.get(i), b.x + b.pad, y + dy, font, b.good);
            y += row;
        }
    }

    // ------------------------------------------------------------------ content

    private static void rebuild(Ctx c) {
        health = food = coords = hotbar = null;
        try { vitals(c); } catch (Throwable t) { Hooks.report(6, "info/vitais", t); }
        try { coordsText(c); } catch (Throwable t) { Hooks.report(6, "info/coords", t); }
        try { hotbarText(c); } catch (Throwable t) { Hooks.report(6, "info/barra", t); }
        try { activeList(); } catch (Throwable t) { Hooks.report(6, "info/ativos", t); }
    }

    private static void vitals(Ctx c) {
        int max = Math.max(1, c.me.getMaxHealth());
        int pct = Math.round(100f * Math.max(0, c.me.getHealth()) / max);
        health = "Vida " + pct + "%";
        healthColor = pct <= 25 ? BAD : (pct <= 50 ? WARN : TEXT);
        if (c.level.getWorldSettings() != null && c.level.getWorldSettings().playerHunger()) {
            float hunger = Math.max(0f, Math.min(1f, c.me.hungerLevel));
            int hp = Math.round(hunger * 100f);
            food = "Fome " + hp + "%";
            foodColor = hunger <= 0.1f ? BAD : (hunger <= 0.25f ? WARN : TEXT); // 0.1 is the game's own HUNGRY threshold
        }
    }

    private static void coordsText(Ctx c) {
        int tx = c.me.getTileX(), ty = c.me.getTileY();
        String biome = null;
        Biome b = c.level.getBiome(tx, ty);
        if (b != null) biome = b.getDisplayName();
        coords = "X " + tx + "  Y " + ty + (biome == null || biome.isEmpty() ? "" : "  " + biome);
    }

    private static void hotbarText(Ctx c) {
        StringBuilder sb = new StringBuilder();
        WorldEntity we = c.client.worldEntity;
        long worldNow = we == null ? 0L : we.getTime();
        boolean night = false;
        if (Config.infoWorld && we != null) {
            night = we.isNight();
            sb.append("Dia ").append(we.getDay()).append(' ').append(we.getDayTimeReadable()).append(night ? " noite" : "");
        }
        boolean fresh = soloassist.util.Num.within(worldNow, Dps.lastHitTime, FIGHT_MEMORY_MS) || soloassist.util.Num.within(worldNow, Dps.lastTakenTime, FIGHT_MEMORY_MS);
        hotbarColor = TEXT;
        if (Config.infoDps) {
            int dps = Dps.current(c.client);
            if (dps > 0 || fresh) append(sb, "DPS " + GameUtils.formatNumber((long) dps));
        }
        if (Config.infoDamageTaken) {
            int taken = Dps.taken(c.client);
            String last = Dps.lastAttacker;
            boolean recent = last != null && worldNow - Dps.lastTakenTime >= 0 && worldNow - Dps.lastTakenTime <= 8000L;
            if (taken > 0 || recent) {
                append(sb, "Recebido " + GameUtils.formatNumber((long) taken) + (recent ? " (" + last + " -" + Dps.lastTakenDamage + ")" : ""));
                if (recent) hotbarColor = WARN;
            }
        }
        if (Config.infoTarget) {
            String t = targetText(c, worldNow);
            if (t != null) append(sb, t);
        }
        hotbar = sb.length() == 0 ? null : sb.toString();
    }

    private static void append(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append("  |  ");
        sb.append(s);
    }

    private static String targetText(Ctx c, long worldNow) {
        Mob target = hoveredMob(c);
        boolean hovered = target != null;
        if (target == null) {
            long since = worldNow - Dps.lastHitTime;
            int id = Dps.lastHitMobUniqueID;
            if (id != -1 && since >= 0 && since <= TARGET_MEMORY_MS) {
                Mob m = GameUtils.getLevelMob(id, c.level);
                if (m != null && !m.removed()) target = m;
            }
        }
        if (target == null) return null;
        int hp = Math.max(0, target.getHealth()), max = Math.max(1, target.getMaxHealth());
        return target.getDisplayName() + (target.isBoss() ? " [chefe]" : "") + (hovered ? "" : " *") + " "
                + GameUtils.formatNumber((long) hp) + "/" + GameUtils.formatNumber((long) max);
    }

    private static Mob hoveredMob(Ctx c) {
        // The cursor is over a menu/inventory, not the world.
        if (c.client.hasFocusForm()) return null;
        int mx = c.camera.getMouseLevelPosX(), my = c.camera.getMouseLevelPosY();
        Mob best = null;
        float bestDist = Float.MAX_VALUE;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m == c.me || m.removed() || !m.isVisible()) continue;
            float dx = m.x - mx, dy = m.y - my;
            if (dx > 200 || dx < -200 || dy > 200 || dy < -200) continue; // cheap reject before the select box
            Rectangle r = m.getSelectBox();
            if (r == null || !r.contains(mx, my)) continue;
            float d = dx * dx + dy * dy;
            if (d < bestDist) { bestDist = d; best = m; }
        }
        return best;
    }

    /** Only what is switched on, each with its hotkey. */
    private static void activeList() {
        active.clear();
        if (Config.esp) active.add(feature("ESP", Keys.ESP, null));
        if (Config.radar) active.add(feature("Radar", Keys.RADAR, null));
        if (Config.aimAssist) {
            String mode = Config.aimMode == Config.AIM_MODE_TOGGLE ? "apertar" : "segurar";
            active.add(feature("Mira", Keys.AIM_TOGGLE, (Keys.aimHeld() ? "mirando" : mode) + (Config.aimSilent ? "" : ", suave")));
        }
        if (Config.automation) {
            active.add(feature("Automacao", Keys.AUTOMATION, null));
            if (Config.autoPotion || Config.autoEat || Config.autoMana) active.add("  pocoes e comida");
            if (Config.autoEvade) active.add("  esquiva");
            if (Config.defEmergency) active.add("  emergencia");
            if (Config.defResummon) active.add("  reinvocar");
            if (Config.aimAutoAttack) active.add("  ataque automatico");
            FightStatus.activeEntries(active);
        }
        if (Config.combatEsp) active.add(feature("ESP de combate", Keys.COMBAT_ESP, null));
        if (Config.bossAssist) active.add(feature("Chefes", Keys.BOSS_ASSIST, null));
        if (Config.colony) active.add(feature("Colonia", Keys.COLONY, null));
        if (Autonomous.isActive()) active.add(feature("Modo", Keys.AUTONOMOUS, Autonomous.modeName(Config.autoMode)));
        int w = 0;
        for (int i = 0; i < active.size(); i++) w = Math.max(w, Draw.textWidth(active.get(i), FONT));
        activeW = Math.max(w, Draw.textWidth("Ativo", FONT));
    }

    private static String feature(String name, int bind, String note) {
        String k = Keys.BINDS[bind].keyName();
        String s = k == null || k.isEmpty() || k.equals("-") ? name : name + " [" + k + "]";
        return note == null ? s : s + " - " + note;
    }
}
