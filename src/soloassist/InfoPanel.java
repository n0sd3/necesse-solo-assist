package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import necesse.engine.Settings;
import necesse.engine.registries.BuffRegistry;
import necesse.engine.util.GameUtils;
import necesse.engine.world.WorldEntity;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.buffs.ActiveBuff;
import necesse.entity.mobs.buffs.staticBuffs.Buff;
import necesse.gfx.gameTexture.GameTexture;
import necesse.level.maps.biomes.Biome;
import soloassist.auto.Autonomous;
import soloassist.ui.Panels;

/**
 * Compact information panel on the shared Panels frame (draggable, scalable). Content is rebuilt at ~10 Hz and
 * the cached rows are drawn every frame, so the per-frame cost is a handful of text draws. Client thread only.
 */
public final class InfoPanel {
    private static final int FONT = 12;
    private static final int ROW = 16;
    private static final int ICON = 14;
    private static final int BAR_ROW = 9;
    private static final int BAR_H = 5;
    private static final int SEP_ROW = 7;
    private static final int GAP = 6;
    private static final int MIN_W = 170;
    private static final long REBUILD_NANOS = 100000000L;
    private static final long TARGET_MEMORY_MS = 5000;

    // Colour roles, resolved against the Box palette at draw time (the palette follows the panel style).
    private static final int TEXT = 0, DIM = 1, GOOD = 2, WARN = 3, BAD = 4, ACCENT = 5;

    private static final int K_TEXT = 0, K_BAR = 1, K_SEGS = 2, K_SEP = 3;

    /** One row. Widths are measured in rebuild() with the scaled font. */
    private static final class Line {
        int kind = K_TEXT;
        String text;
        int role;
        String right;       // right-aligned part of a text row
        int rightRole;
        int rightW;
        float bar;
        String[] segs;
        int[] segRoles;
        int[] segWidths;
        ActiveBuff buff;    // icon in front of the text
        GameTexture icon;   // or a plain style texture
    }

    private static final ArrayList<Line> lines = new ArrayList<Line>();
    private static final Comparator<ActiveBuff> BUFF_ORDER = new Comparator<ActiveBuff>() {
        @Override
        public int compare(ActiveBuff a, ActiveBuff b) {
            boolean da = isDebuff(a.buff), db = isDebuff(b.buff);
            if (da != db) return da ? -1 : 1;
            boolean ta = a.shouldDrawDuration(), tb = b.shouldDrawDuration();
            if (ta != tb) return ta ? -1 : 1;
            return Integer.compare(a.getDurationLeft(), b.getDurationLeft());
        }
    };

    private static long lastBuild;
    private static int builtScale = -1;
    private static int contentW, contentH;
    private static HashSet<Buff> knownDebuffs;
    private static Color sepFrom, sepColor;

    private InfoPanel() {}

    public static void drawHud(Ctx c) {
        long now = System.nanoTime();
        int scale = Config.infoScale;
        if (scale != builtScale || now - lastBuild >= REBUILD_NANOS) {
            lastBuild = now;
            builtScale = scale;
            rebuild(c);
        }
        if (lines.isEmpty()) return;

        int pad = Math.max(2, Math.round(Panels.PAD * Panels.scale(Panels.INFO)));
        int w = contentW + pad * 2, h = contentH + pad * 2;
        // The vanilla sidebar (quest/settlement trackers) hangs from (10,30) at the top-left and the toolbar sits
        // at the bottom, so the default spot is 35% of the height, clear of the bottom strip.
        int hudH = c.window.getHudHeight();
        int defY = Math.round(hudH * 0.35f);
        if (defY + h > hudH - 110) defY = Math.max(30, hudH - 110 - h);

        Panels.Box b = Panels.begin(c, Panels.INFO, w, h, 8, defY);
        if (b == null) return;

        int font = b.s(FONT), row = b.s(ROW), icon = b.s(ICON), gap = b.s(GAP);
        int left = b.x + b.pad, innerW = b.w - b.pad * 2;
        int textDy = Math.max(0, (row - font) / 2 - 1);
        int y = b.y + b.pad;
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (l.kind == K_SEP) {
                int sh = b.s(SEP_ROW);
                Draw.fill(left, y + sh / 2, innerW, 1, separator(b.dim));
                y += sh;
            } else if (l.kind == K_BAR) {
                int bh = b.s(BAR_H);
                Draw.bar(left, y + 1, innerW, bh, l.bar, color(b, l.role));
                y += b.s(BAR_ROW);
            } else if (l.kind == K_SEGS) {
                int sx = left;
                for (int s = 0; s < l.segs.length; s++) {
                    b.text(l.segs[s], sx, y + textDy, font, color(b, l.segRoles[s]));
                    sx += l.segWidths[s] + gap;
                }
                y += row;
            } else {
                int tx = left;
                if (l.buff != null || l.icon != null) {
                    drawIcon(l, tx, y + (row - icon) / 2, icon);
                    tx += icon + b.s(4);
                }
                if (l.text != null) b.text(l.text, tx, y + textDy, font, color(b, l.role));
                if (l.right != null) b.text(l.right, left + innerW - l.rightW, y + textDy, font, color(b, l.rightRole));
                y += row;
            }
        }
    }

    private static void drawIcon(Line l, int x, int y, int size) {
        try {
            GameTexture t = l.icon;
            if (t == null && l.buff != null && l.buff.buff != null) t = l.buff.buff.getDrawIcon(l.buff);
            if (t != null) t.initDraw().size(size, size).draw(x, y);
        } catch (Throwable t) { Hooks.report(6, "panel/icone", t); }
    }

    private static Color color(Panels.Box b, int role) {
        switch (role) {
            case DIM: return b.dim;
            case GOOD: return b.good;
            case WARN: return b.warn;
            case BAD: return b.bad;
            case ACCENT: return b.accent;
            default: return b.text;
        }
    }

    /** Faint version of the palette's dim colour, cached so the draw path does not allocate. */
    private static Color separator(Color dim) {
        if (sepFrom != dim || sepColor == null) {
            sepFrom = dim;
            sepColor = new Color(dim.getRed(), dim.getGreen(), dim.getBlue(), 90);
        }
        return sepColor;
    }

    private static void rebuild(Ctx c) {
        lines.clear();
        String clock = null;
        boolean night = false;
        if (Config.infoWorld) {
            try {
                WorldEntity we = c.client.worldEntity;
                if (we != null) {
                    night = we.isNight();
                    clock = "Dia " + we.getDay() + "  " + we.getDayTimeReadable() + (night ? "  noite" : "");
                }
                worldLines(c);
            } catch (Throwable t) { Hooks.report(6, "panel/mundo", t); }
        }
        if (Config.infoHunger) try { hungerLine(c); } catch (Throwable t) { Hooks.report(6, "panel/fome", t); }
        if (Config.infoDps) try { dpsLine(c); } catch (Throwable t) { Hooks.report(6, "panel/dps", t); }
        if (Config.infoDamageTaken) try { takenLine(c); } catch (Throwable t) { Hooks.report(6, "panel/recebido", t); }
        if (Config.infoTarget) try { section(); targetLines(c); } catch (Throwable t) { Hooks.report(6, "panel/alvo", t); }
        if (Config.infoBuffs && Config.infoMaxBuffs > 0) try { buffLines(c); } catch (Throwable t) { Hooks.report(6, "panel/buffs", t); }
        if (Config.infoKeys) try { section(); statusLines(); } catch (Throwable t) { Hooks.report(6, "panel/status", t); }

        while (!lines.isEmpty() && lines.get(lines.size() - 1).kind == K_SEP) lines.remove(lines.size() - 1);
        if (lines.isEmpty()) return; // every section is off: no panel at all

        Line title = new Line();
        title.text = "Solo Assist";
        title.role = ACCENT;
        title.right = clock;
        title.rightRole = night ? DIM : TEXT;
        lines.add(0, title);

        int id = Panels.INFO;
        int font = Panels.s(id, FONT), row = Panels.s(id, ROW), gap = Panels.s(id, GAP);
        int iconW = Panels.s(id, ICON) + Panels.s(id, 4);
        int w = Panels.s(id, MIN_W), h = 0;
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            int lw = 0;
            if (l.kind == K_SEP) {
                h += Panels.s(id, SEP_ROW);
            } else if (l.kind == K_BAR) {
                h += Panels.s(id, BAR_ROW);
            } else if (l.kind == K_SEGS) {
                l.segWidths = new int[l.segs.length];
                for (int s = 0; s < l.segs.length; s++) {
                    l.segWidths[s] = Draw.textWidth(l.segs[s], font);
                    lw += l.segWidths[s] + (s == 0 ? 0 : gap);
                }
                h += row;
            } else {
                if (l.buff != null || l.icon != null) lw += iconW;
                if (l.text != null) lw += Draw.textWidth(l.text, font);
                if (l.right != null) {
                    l.rightW = Draw.textWidth(l.right, font);
                    lw += l.rightW + gap * 2;
                }
                h += row;
            }
            if (lw > w) w = lw;
        }
        contentW = w;
        contentH = h;
    }

    /** Thin divider before the next section (dropped when nothing precedes or follows it). */
    private static void section() {
        if (lines.isEmpty() || lines.get(lines.size() - 1).kind == K_SEP) return;
        Line l = new Line();
        l.kind = K_SEP;
        lines.add(l);
    }

    private static void worldLines(Ctx c) {
        int tx = c.me.getTileX(), ty = c.me.getTileY();
        String biome = null;
        Biome b = c.level.getBiome(tx, ty);
        if (b != null) biome = b.getDisplayName();
        add("X " + tx + "  Y " + ty, TEXT, biome == null || biome.isEmpty() ? null : biome, DIM);
    }

    private static void dpsLine(Ctx c) {
        int dps = Dps.current(c.client);
        add("DPS " + GameUtils.formatNumber((long) dps), dps > 0 ? WARN : DIM,
                "pico " + GameUtils.formatNumber((long) Dps.peak()), DIM);
    }

    private static void takenLine(Ctx c) {
        int taken = Dps.taken(c.client);
        String last = Dps.lastAttacker;
        long since = c.client.worldEntity != null ? c.client.worldEntity.getTime() - Dps.lastTakenTime : Long.MAX_VALUE;
        String right = last != null && since >= 0 && since <= 8000L ? last + " -" + Dps.lastTakenDamage : null;
        if (right == null) {
            String top = Dps.topAttacker();
            if (top != null) right = "mais dano: " + top;
        }
        add("Recebido " + GameUtils.formatNumber((long) taken), taken > 0 ? WARN : DIM, right, DIM);
    }

    private static void targetLines(Ctx c) {
        Mob target = hoveredMob(c);
        boolean hovered = target != null;
        if (target == null && c.client.worldEntity != null) {
            long since = c.client.worldEntity.getTime() - Dps.lastHitTime;
            int id = Dps.lastHitMobUniqueID;
            if (id != -1 && since >= 0 && since <= TARGET_MEMORY_MS) {
                Mob m = GameUtils.getLevelMob(id, c.level);
                if (m != null && !m.removed()) target = m;
            }
        }
        if (target == null) { // same two rows as with a target, so the sections below do not jump
            add("Alvo: -", DIM);
            addBar(0f, DIM);
            return;
        }
        int hp = Math.max(0, target.getHealth()), max = Math.max(1, target.getMaxHealth());
        float frac = Math.min(1f, hp / (float) max);
        add(target.getDisplayName() + (target.isBoss() ? " [chefe]" : "") + (hovered ? "" : " *"),
                target.isHostile ? BAD : TEXT,
                GameUtils.formatNumber((long) hp) + " / " + GameUtils.formatNumber((long) max), TEXT);
        addBar(frac, frac > 0.5f ? GOOD : (frac > 0.25f ? WARN : BAD));
    }

    private static Mob hoveredMob(Ctx c) {
        // The cursor is over a menu/inventory, not the world.
        if (c.client.hasFocusForm()) return null;
        int mx = c.camera.getMouseLevelPosX(), my = c.camera.getMouseLevelPosY();
        Mob best = null;
        float bestDist = Float.MAX_VALUE;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m == c.me || m.removed() || !m.isVisible()) continue;
            // cheap reject before asking for the select box
            float dx = m.x - mx, dy = m.y - my;
            if (dx > 200 || dx < -200 || dy > 200 || dy < -200) continue;
            Rectangle r = m.getSelectBox();
            if (r == null || !r.contains(mx, my)) continue;
            float d = dx * dx + dy * dy;
            if (d < bestDist) { bestDist = d; best = m; }
        }
        return best;
    }

    private static void buffLines(Ctx c) {
        ArrayList<ActiveBuff> all = c.me.buffManager.getArrayBuffs();
        if (all == null || all.isEmpty()) return;
        ArrayList<ActiveBuff> shown = new ArrayList<ActiveBuff>(all.size());
        for (int i = 0; i < all.size(); i++) {
            ActiveBuff ab = all.get(i);
            if (ab != null && ab.buff != null && !ab.isRemoved() && ab.isVisible()) shown.add(ab);
        }
        if (shown.isEmpty()) return;
        section();
        Collections.sort(shown, BUFF_ORDER);
        int max = Config.infoMaxBuffs;
        int n = shown.size() > max ? Math.max(1, max - 1) : shown.size();
        for (int i = 0; i < n; i++) {
            ActiveBuff ab = shown.get(i);
            boolean debuff = isDebuff(ab.buff);
            String name = ab.buff.getDisplayName();
            int stacks = ab.getStacks();
            if (stacks > 1) name = name + " x" + stacks;
            String d = ab.shouldDrawDuration() ? ab.getDurationText() : null;
            Line l = add(name, debuff ? BAD : GOOD, d == null || d.isEmpty() ? null : d, DIM);
            l.buff = ab;
        }
        if (n < shown.size()) add("+" + (shown.size() - n) + " efeitos", DIM);
    }

    /**
     * The game has no "is debuff" flag on Buff; use the BuffRegistry.Debuffs constants plus the class naming
     * convention (SimpleDebuff, BleedDebuff, ...).
     */
    private static boolean isDebuff(Buff b) {
        HashSet<Buff> set = knownDebuffs;
        if (set == null) {
            set = new HashSet<Buff>();
            try {
                Field[] fs = BuffRegistry.Debuffs.class.getFields();
                for (int i = 0; i < fs.length; i++) {
                    if (!Modifier.isStatic(fs[i].getModifiers()) || !Buff.class.isAssignableFrom(fs[i].getType())) continue;
                    Object v = fs[i].get(null);
                    if (v != null) set.add((Buff) v);
                }
            } catch (Throwable t) { Hooks.report(6, "panel/debuffs", t); }
            knownDebuffs = set;
        }
        if (set.contains(b)) return true;
        for (Class<?> k = b.getClass(); k != null && k != Buff.class; k = k.getSuperclass()) {
            if (k.getSimpleName().contains("Debuff")) return true;
        }
        return false;
    }

    private static void hungerLine(Ctx c) {
        if (c.level.getWorldSettings() == null || !c.level.getWorldSettings().playerHunger()) return;
        float hunger = c.me.hungerLevel;
        int pct = Math.round(Math.max(0f, Math.min(1f, hunger)) * 100f);
        // 0.1 is the game's own HUNGRY threshold
        int role = hunger <= 0.1f ? BAD : (hunger <= 0.25f ? WARN : TEXT);
        Line l = add("Fome " + pct + "%", role, hunger <= 0f ? "FAMINTO" : (hunger <= 0.1f ? "com fome" : null), role);
        l.icon = Settings.UI == null ? null : Settings.UI.food_fill;
    }

    private static void statusLines() {
        Line a = new Line();
        a.kind = K_SEGS;
        a.segs = new String[] { feature("Menu", Keys.MENU), feature("ESP", Keys.ESP), feature("Radar", Keys.RADAR),
                feature("Aim", Keys.AIM_TOGGLE) };
        a.segRoles = new int[] { ACCENT, onOff(Config.esp), onOff(Config.radar), onOff(Config.aimAssist) };
        lines.add(a);
        Line b = new Line();
        b.kind = K_SEGS;
        b.segs = new String[] { feature("Auto", Keys.AUTOMATION), feature("Colonia", Keys.COLONY),
                feature("Autonomo", Keys.AUTONOMOUS) };
        b.segRoles = new int[] { onOff(Config.automation), onOff(Config.colony), onOff(Autonomous.isActive()) };
        lines.add(b);
    }

    private static String feature(String name, int bind) {
        String k = Keys.BINDS[bind].keyName();
        return k == null || k.isEmpty() || k.equals("-") ? name : name + " [" + k + "]";
    }

    private static int onOff(boolean on) { return on ? GOOD : DIM; }

    private static Line add(String text, int role) { return add(text, role, null, TEXT); }

    private static Line add(String text, int role, String right, int rightRole) {
        Line l = new Line();
        l.text = text;
        l.role = role;
        l.right = right;
        l.rightRole = rightRole;
        lines.add(l);
        return l;
    }

    private static void addBar(float frac, int role) {
        Line l = new Line();
        l.kind = K_BAR;
        l.bar = frac;
        l.role = role;
        lines.add(l);
    }
}
