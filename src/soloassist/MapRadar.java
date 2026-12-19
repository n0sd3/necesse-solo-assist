package soloassist;

import java.awt.Color;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.network.client.Client;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.friendly.human.HumanMob;
import necesse.gfx.camera.GameCamera;
import necesse.gfx.drawables.SortedDrawable;
import necesse.gfx.forms.presets.MapForm;
import necesse.gfx.forms.MainGameFormManager;
import necesse.level.maps.Level;
import necesse.level.maps.hudManager.HudDrawElement;
import necesse.level.maps.hudManager.HudDrawOnMap;

/**
 * Radar drawn straight onto the game's own minimap: ores, chests, hostile mobs, bosses, settlers and other players
 * from the same data the panel radar uses (Radar scans). Two HUD map elements are registered on the level: one at the
 * player (draws everything relative to its own HUD position) and a probe 3 tiles east that measures the map's real
 * pixels-per-level-pixel, so no assumption about the map's zoom unit is needed. Client thread.
 */
public final class MapRadar {
    private static final int PROBE_DX = 96;
    private static Main main;
    private static Probe probe;
    private static Level level;
    private static float pxPerLevelPx;   // measured by the probe
    private static int mainDrawX;

    private MapRadar() {}

    /** Hooks.clientTick: keeps the elements registered on the current level while the mode is on. */
    public static void tick(Ctx c) {
        if (!(Config.radar && Config.radarOnMinimap)) { remove(); return; }
        if (main != null && probe != null && level == c.level && !main.isRemoved() && !probe.isRemoved()) return;
        remove();
        level = c.level;
        main = level.hudManager.addElement(new Main());
        probe = level.hudManager.addElement(new Probe());
    }

    /** Off / panic / unload / world exit. */
    public static void remove() {
        if (main != null) main.remove();
        if (probe != null) probe.remove();
        main = null;
        probe = null;
        level = null;
        pxPerLevelPx = 0f;
    }

    private static Point playerPos() {
        Ctx c = Ctx.current();
        return c == null ? new Point(0, 0) : new Point(Math.round(c.me.x), Math.round(c.me.y));
    }

    private static final class Main extends HudDrawElement implements HudDrawOnMap {
        @Override public void addDrawables(List<SortedDrawable> list, GameCamera camera, PlayerMob perspective) {}
        @Override public Rectangle getMapLevelDrawBounds() { return new Rectangle(-8, -8, 16, 16); }
        @Override public Point getMapLevelPos() { return playerPos(); }

        @Override
        public void drawOnMap(TickManager tm, Client client, int dx, int dy, double tileScale, Rectangle bounds,
                              boolean isMinimap, int a, int b) {
            mainDrawX = dx;
            if (!isMinimap) return;
            try {
                draw(client, dx, dy);
            } catch (Throwable t) { Hooks.report(2, "radar no minimapa", t); }
        }
    }

    private static final class Probe extends HudDrawElement implements HudDrawOnMap {
        @Override public void addDrawables(List<SortedDrawable> list, GameCamera camera, PlayerMob perspective) {}
        @Override public Rectangle getMapLevelDrawBounds() { return new Rectangle(-8, -8, 16, 16); }
        @Override public Point getMapLevelPos() { Point p = playerPos(); return new Point(p.x + PROBE_DX, p.y); }

        @Override
        public void drawOnMap(TickManager tm, Client client, int dx, int dy, double tileScale, Rectangle bounds,
                              boolean isMinimap, int a, int b) {
            if (isMinimap) pxPerLevelPx = (dx - mainDrawX) / (float) PROBE_DX;
        }
    }

    private static void draw(Client client, int cx, int cy) {
        Ctx c = Ctx.current();
        float k = pxPerLevelPx;
        if (c == null || k <= 0f || k > 4f) return;
        // clip to the map box of the vanilla minimap (the header buttons stay on top anyway)
        Rectangle clip = null;
        MainGameFormManager fm = c.game.formManager;
        MapForm mini = fm == null ? null : fm.minimap;
        if (mini != null && !mini.isHidden()) {
            clip = mini.map != null ? mini.map.getBoundingBox() : mini.getBoundingBox();
        }
        if (clip == null || clip.width <= 0) return;
        float meX = c.me.x, meY = c.me.y;
        float tile = 32f * k;                      // HUD px per tile
        int cell = Math.max(2, (int) Math.ceil(tile));
        int chest = cell + 2;
        int range = Config.radarRangeTiles;

        if (Config.radarOres || Config.radarChests) {
            int n = Radar.hitCount;
            int stride = 1 + n / 1200;
            byte[] kinds = Radar.kindById;
            Color[] colors = Radar.oreColorById;
            for (int i = 0; i < n; i++) {
                int hid = Radar.hitId[i];
                if (hid >= kinds.length) continue;
                byte kind = kinds[hid];
                if (kind == Radar.KIND_ORE) {
                    if (!Config.radarOres || (stride > 1 && i % stride != 0)) continue;
                } else if (kind == Radar.KIND_CHEST) {
                    if (!Config.radarChests) continue;
                } else continue;
                int x = cx + Math.round((Radar.hitX[i] * 32 + 16 - meX) * k);
                int y = cy + Math.round((Radar.hitY[i] * 32 + 16 - meY) * k);
                if (kind == Radar.KIND_CHEST) {
                    if (!inside(clip, x, y, chest)) continue;
                    Draw.fill(x - chest / 2 - 1, y - chest / 2 - 1, chest + 2, chest + 2, Radar.BLIP_EDGE);
                    Draw.fill(x - chest / 2, y - chest / 2, chest, chest, Radar.CHEST);
                } else {
                    if (!inside(clip, x, y, cell)) continue;
                    Draw.fill(x - cell / 2, y - cell / 2, cell, cell, colors[hid]);
                }
            }
        }
        if (Config.radarMobs) {
            Level lv = c.level;
            int small = Math.max(2, (int) Math.ceil(tile * 0.6f)), big = small + 2;
            float rangePx = range * 32f;
            for (Mob m : lv.entityManager.mobs) {
                if (m == null || m.removed() || !m.isVisible()) continue;
                Color col;
                int r;
                if (m.isBoss()) { col = Radar.BOSS; r = big; }
                else if (m.isHostile) { col = Radar.HOSTILE; r = small; }
                else if (m.isHuman && m instanceof HumanMob && ((HumanMob) m).isSettler()) { col = Radar.SETTLER; r = small; }
                else continue;
                if (Math.abs(m.x - meX) > rangePx || Math.abs(m.y - meY) > rangePx) continue;
                int x = cx + Math.round((m.x - meX) * k), y = cy + Math.round((m.y - meY) * k);
                if (!inside(clip, x, y, r * 2)) continue;
                Draw.circle(x, y, r, col, true);
            }
            int slots = client.getSlots();
            for (int i = 0; i < slots; i++) {
                PlayerMob p = client.getPlayer(i);
                if (p == null || p == c.me || p.removed() || p.getLevel() != lv) continue;
                int x = cx + Math.round((p.x - meX) * k), y = cy + Math.round((p.y - meY) * k);
                if (inside(clip, x, y, 6)) Draw.circle(x, y, 3, Radar.PLAYER_OTHER, true);
            }
        }
    }

    private static boolean inside(Rectangle r, int x, int y, int size) {
        int h = size / 2 + 1;
        return x - h >= r.x && y - h >= r.y && x + h <= r.x + r.width && y + h <= r.y + r.height;
    }
}
