package soloassist;

import java.awt.Color;
import java.util.ArrayList;
import necesse.engine.util.GameUtils;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import soloassist.auto.FightBosses;
import soloassist.ui.Panels;

/**
 * Draggable panel for fights: while a boss is alive on the level it shows the boss health, your DPS on it and the
 * estimated time to kill; without one it shows the summary of the last fight for a while. Client thread only.
 */
public final class CombatPanel {
    private static final int FONT = 12, ROW = 16, BAR_H = 6, MIN_W = 190;
    private static final long SUMMARY_MILLIS = 30000L;
    private static final long REBUILD_NANOS = 100000000L;

    private static final class Row {
        String left, right;
        int role; // 0 text, 1 dim, 2 good, 3 warn, 4 bad, 5 accent
        boolean bar;
        float frac;
    }

    private static final ArrayList<Row> rows = new ArrayList<Row>();
    private static long lastBuild;
    private static int width;

    private CombatPanel() {}

    public static void drawHud(Ctx c) {
        long now = System.nanoTime();
        if (now - lastBuild >= REBUILD_NANOS) {
            lastBuild = now;
            rebuild(c);
        }
        if (rows.isEmpty()) return;
        int id = Panels.BOSS;
        int font = Panels.s(id, FONT), row = Panels.s(id, ROW), pad = Panels.s(id, Panels.PAD), barH = Panels.s(id, BAR_H);
        int w = Math.max(Panels.s(id, MIN_W), width * font / FONT) + pad * 2;
        int h = pad * 2;
        for (int i = 0; i < rows.size(); i++) h += rows.get(i).bar ? barH + Panels.s(id, 4) : row;
        int hudW = c.window.getHudWidth(), hudH = c.window.getHudHeight();
        Panels.Box b = Panels.begin(c, id, w, h, hudW - w - 8, hudH / 2 - h / 2);
        if (b == null) return;
        int y = b.y + b.pad, left = b.x + b.pad, inner = b.w - b.pad * 2;
        int dy = Math.max(0, (row - font) / 2 - 1);
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.bar) {
                Draw.bar(left, y + 1, inner, barH, r.frac, r.frac > 0.5f ? b.good : (r.frac > 0.25f ? b.warn : b.bad));
                y += barH + b.s(4);
                continue;
            }
            Color col = r.role == 1 ? b.dim : r.role == 2 ? b.good : r.role == 3 ? b.warn : r.role == 4 ? b.bad : r.role == 5 ? b.accent : b.text;
            if (r.left != null) b.text(r.left, left, y + dy, font, col);
            if (r.right != null) b.text(r.right, left + inner - Draw.textWidth(r.right, font), y + dy, font, b.text);
            y += row;
        }
    }

    private static void rebuild(Ctx c) {
        rows.clear();
        width = 0;
        if (!Config.bossPanel) return;
        try {
            Mob boss = nearestBoss(c);
            if (boss != null) bossRows(c, boss);
            else summaryRows();
        } catch (Throwable t) {
            rows.clear();
            Hooks.report(6, "painel de chefe", t);
        }
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            int w = (r.left == null ? 0 : Draw.textWidth(r.left, FONT)) + (r.right == null ? 0 : Draw.textWidth(r.right, FONT) + 12);
            if (w > width) width = w;
        }
    }

    private static Mob nearestBoss(Ctx c) {
        PlayerMob me = c.me;
        Mob best = null;
        float bestSq = Float.MAX_VALUE;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m.removed() || !m.isHostile || !m.isBoss()) continue;
            float dx = m.x - me.x, dy = m.y - me.y, sq = dx * dx + dy * dy;
            if (sq < bestSq) { bestSq = sq; best = m; }
        }
        return best;
    }

    private static void bossRows(Ctx c, Mob boss) {
        int hp = Math.max(0, boss.getHealth()), max = Math.max(1, boss.getMaxHealth());
        add(boss.getDisplayName(), GameUtils.formatNumber((long) hp) + " / " + GameUtils.formatNumber((long) max), 4);
        Row bar = new Row();
        bar.bar = true;
        bar.frac = Math.min(1f, hp / (float) max);
        rows.add(bar);
        int dps = Dps.bossDps(c.client);
        add("Seu DPS nele", GameUtils.formatNumber((long) dps), 0);
        String eta = dps > 0 && hp > 0 ? duration(hp / (long) dps) : "-";
        add("Tempo ate a morte", "~" + eta, 0);
        int taken = Dps.taken(c.client);
        if (taken > 0) add("Recebido", GameUtils.formatNumber((long) taken) + "/s", 3);
        if (Config.bossAssist && Config.bossHud && FightBosses.boss() == boss) {
            String phase = FightBosses.phaseName();
            if (phase != null) add("Fase", phase, 5);
            String hint = FightBosses.attackHint();
            add("Proximo ataque", hint != null ? hint : "-", hint != null ? 3 : 1);
        }
    }

    private static void summaryRows() {
        Dps.Summary s = Dps.lastFight();
        if (s == null || System.currentTimeMillis() - s.endedAtMillis > SUMMARY_MILLIS) return;
        add("Ultima luta", duration(s.seconds), 5);
        add("Causou", GameUtils.formatNumber((long) s.dealt) + " (" + s.dps + "/s)", 0);
        add("Recebeu", GameUtils.formatNumber((long) s.taken), s.taken > 0 ? 3 : 1);
        add("Maior golpe", GameUtils.formatNumber((long) s.biggest), 0);
        if (s.potions > 0) add("Pocoes de vida", String.valueOf(s.potions), 0);
        for (int i = 0; i < s.srcNames.length; i++) {
            int pct = s.dealt > 0 ? Math.round(100f * s.srcDamage[i] / s.dealt) : 0;
            add("  " + s.srcNames[i], pct + "%", 1);
        }
    }

    private static String duration(long sec) {
        if (sec < 60) return sec + "s";
        return (sec / 60) + "m" + (sec % 60 < 10 ? "0" : "") + (sec % 60) + "s";
    }

    private static void add(String left, String right, int role) {
        Row r = new Row();
        r.left = left;
        r.right = right;
        r.role = role;
        rows.add(r);
    }
}
