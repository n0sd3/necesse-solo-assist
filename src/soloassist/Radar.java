package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import necesse.engine.registries.ObjectRegistry;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.friendly.human.HumanMob;
import necesse.gfx.forms.MainGameFormManager;
import necesse.gfx.forms.presets.MapForm;
import necesse.level.gameObject.GameObject;
import necesse.level.gameObject.container.InventoryObject;
import necesse.level.maps.Level;
import necesse.level.maps.regionSystem.Region;
import necesse.level.maps.regionSystem.RegionManager;
import soloassist.ui.Panels;

/** Own radar panel on the shared Panels frame: ores, containers and mobs around the player. Client thread only. */
public final class Radar {
    static final byte KIND_ORE = 1;
    static final byte KIND_CHEST = 2;

    private static final int MAX_HITS = 4096;
    /** Ore quads per frame; denser scans are thinned (veins are contiguous, so the picture barely changes). */
    private static final int MAX_ORE_DRAWS = 1200;
    private static final int SCAN_INTERVAL_TICKS = 20;
    private static final int RESCAN_MOVE_TILES = 4;
    /** Scanned beyond the visible range so the panel stays complete while walking between scans. */
    private static final int SCAN_MARGIN_TILES = RESCAN_MOVE_TILES + 1;
    private static final int MARGIN = 10;
    private static final int GAP = 6;
    private static final int TITLE_SIZE = 12;
    private static final int TITLE_ROW = 16;
    private static final int LEGEND_SIZE = 11;
    private static final int LEGEND_ROW = 14;

    static final Color ORE_DEFAULT = new Color(255, 170, 40);
    static final Color CHEST = new Color(0, 230, 255);
    static final Color HOSTILE = new Color(255, 50, 50);
    static final Color BOSS = new Color(255, 0, 255);
    static final Color SETTLER = new Color(60, 220, 60);
    static final Color PLAYER_OTHER = Color.WHITE;
    static final Color SELF = new Color(255, 255, 120);
    static final Color BLIP_EDGE = new Color(0, 0, 0, 200);

    private static final String[] DIRS = {"L", "SE", "S", "SO", "O", "NO", "N", "NE"};

    // object ID tables, rebuilt when the registry size changes
    static byte[] kindById = new byte[0];
    static Color[] oreColorById = new Color[0];

    // last scan (tile coordinates)
    static final int[] hitX = new int[MAX_HITS];
    static final int[] hitY = new int[MAX_HITS];
    static final int[] hitId = new int[MAX_HITS];
    static int hitCount;
    private static int scanLevelKey;
    private static int scanTileX, scanTileY, scanRange;
    private static int ticksSinceScan = SCAN_INTERVAL_TICKS;

    // summary line
    private static int oreCount = -1, chestCount = -1, nearDir = -1, nearDist = -1;
    private static boolean sumOres, sumChests;
    private static String oreText = "", chestText = "";
    private static int oreTextW = -1, chestTextW = -1, legendFont = -1;
    private static String rangeText = "";
    private static int rangeFor = -1, rangeTextW, titleW, titleFont = -1;
    private static Color axisFrom, axisColor;

    private Radar() {}

    public static void tick(Ctx c) {
        int count = ObjectRegistry.getObjectsCount();
        if (kindById.length != count) buildTables(count);

        int tx = c.me.getTileX(), ty = c.me.getTileY();
        int range = Config.radarRangeTiles;
        int levelKey = System.identityHashCode(c.level);
        ticksSinceScan++;
        if (levelKey != scanLevelKey || range != scanRange || ticksSinceScan >= SCAN_INTERVAL_TICKS
                || Math.abs(tx - scanTileX) > RESCAN_MOVE_TILES || Math.abs(ty - scanTileY) > RESCAN_MOVE_TILES) {
            scan(c.level, tx, ty, range + SCAN_MARGIN_TILES);
            scanLevelKey = levelKey;
            scanTileX = tx;
            scanTileY = ty;
            scanRange = range;
            ticksSinceScan = 0;
        }
        updateSummary(tx, ty, range);
    }

    private static void buildTables(int count) {
        byte[] kinds = new byte[count];
        Color[] colors = new Color[count];
        for (GameObject o : ObjectRegistry.getObjects()) {
            if (o == null) continue;
            int id = o.getID();
            if (id <= 0 || id >= count) continue;
            if (o.isOre) {
                kinds[id] = KIND_ORE;
                Color mc = o.mapColor;
                colors[id] = mc == null ? ORE_DEFAULT : new Color(mc.getRed(), mc.getGreen(), mc.getBlue());
            } else if (o instanceof InventoryObject && (!o.isMultiTile() || o.isMultiTileMaster())) {
                kinds[id] = KIND_CHEST;
            }
        }
        oreColorById = colors;
        kindById = kinds;
        hitCount = 0;
        ticksSinceScan = SCAN_INTERVAL_TICKS;
    }

    private static void scan(Level level, int cx, int cy, int radius) {
        byte[] kinds = kindById;
        RegionManager rm = level.regionManager;
        int x0 = cx - radius, x1 = cx + radius, y0 = cy - radius, y1 = cy + radius;
        int rx0 = rm.getRegionCoordByTile(x0), rx1 = rm.getRegionCoordByTile(x1);
        int ry0 = rm.getRegionCoordByTile(y0), ry1 = rm.getRegionCoordByTile(y1);
        int n = 0;
        scan:
        for (int rx = rx0; rx <= rx1; rx++) {
            for (int ry = ry0; ry <= ry1; ry++) {
                Region r = rm.getRegion(rx, ry, false); // false = never load
                if (r == null || r.isDisposed() || !r.isLoadingComplete()) continue;
                // clip the region to the scan square
                int lx0 = Math.max(0, x0 - r.tileXOffset), lx1 = Math.min(r.tileWidth - 1, x1 - r.tileXOffset);
                int ly0 = Math.max(0, y0 - r.tileYOffset), ly1 = Math.min(r.tileHeight - 1, y1 - r.tileYOffset);
                for (int x = lx0; x <= lx1; x++) {
                    for (int y = ly0; y <= ly1; y++) {
                        int id = r.objectLayer.getObjectIDByRegion(0, x, y);
                        if (id <= 0 || id >= kinds.length || kinds[id] == 0) continue;
                        hitX[n] = r.tileXOffset + x;
                        hitY[n] = r.tileYOffset + y;
                        hitId[n] = id;
                        if (++n >= MAX_HITS) break scan;
                    }
                }
            }
        }
        hitCount = n;
    }

    private static void updateSummary(int tx, int ty, int range) {
        boolean showOres = Config.radarOres, showChests = Config.radarChests;
        byte[] kinds = kindById;
        int ores = 0, chests = 0, bestDx = 0, bestDy = 0;
        long best = Long.MAX_VALUE;
        for (int i = 0; i < hitCount; i++) {
            int dx = hitX[i] - tx, dy = hitY[i] - ty;
            if (dx < -range || dx > range || dy < -range || dy > range) continue;
            int id = hitId[i];
            byte kind = id < kinds.length ? kinds[id] : 0;
            if (kind == KIND_ORE) {
                ores++;
                long d = (long) dx * dx + (long) dy * dy;
                if (d < best) { best = d; bestDx = dx; bestDy = dy; }
            } else if (kind == KIND_CHEST) {
                chests++;
            }
        }
        int dir = -1, dist = -1;
        if (ores > 0) {
            dist = (int) Math.round(Math.sqrt((double) best));
            // screen-style axes: +y is south, so the sectors run E, SE, S, SW, W, NW, N, NE
            if (dist > 0) dir = ((int) Math.round(Math.atan2(bestDy, bestDx) / (Math.PI / 4)) + 8) & 7;
        }
        if (ores == oreCount && chests == chestCount && dir == nearDir && dist == nearDist
                && showOres == sumOres && showChests == sumChests) return;
        oreCount = ores; chestCount = chests; nearDir = dir; nearDist = dist;
        sumOres = showOres; sumChests = showChests;

        StringBuilder sb = new StringBuilder(32);
        sb.append("Minerios ").append(ores);
        if (ores > 0) {
            sb.append("  ");
            if (dir >= 0) sb.append(DIRS[dir]).append(' ');
            sb.append(dist).append('t');
        }
        oreText = sb.toString();
        chestText = "Baus " + chests;
        oreTextW = -1;
        chestTextW = -1;
    }

    /** Faint axis colour derived from the palette, cached so the draw path does not allocate. */
    private static Color axis(Color dim) {
        if (axisFrom != dim || axisColor == null) {
            axisFrom = dim;
            axisColor = new Color(dim.getRed(), dim.getGreen(), dim.getBlue(), 70);
        }
        return axisColor;
    }

    public static void drawHud(Ctx c) {
        int id = Panels.RADAR;
        int size = Panels.s(id, Config.radarSize);
        int range = Config.radarRangeTiles;
        if (size <= 0 || range <= 0) return;
        int hudW = c.window.getHudWidth();
        boolean showOres = Config.radarOres, showChests = Config.radarChests, showMobs = Config.radarMobs;
        boolean legend = Config.radarLegend && (showOres || showChests);

        // measure (cached: the strings only change in tick, the fonts only with the panel scale)
        int titleSize = Panels.s(id, TITLE_SIZE), titleRow = Panels.s(id, TITLE_ROW);
        int legendSize = Panels.s(id, LEGEND_SIZE), legendRow = Panels.s(id, LEGEND_ROW);
        int swatch = Math.max(3, legendSize - 4), swatchGap = Panels.s(id, 4), itemGap = Panels.s(id, 10);
        if (rangeFor != range || titleFont != titleSize) {
            rangeFor = range;
            titleFont = titleSize;
            rangeText = range + "t";
            rangeTextW = Draw.textWidth(rangeText, titleSize);
            titleW = Draw.textWidth("Radar", titleSize);
        }
        int legendW = 0;
        boolean twoRows = false;
        if (legend) {
            if (legendFont != legendSize) { legendFont = legendSize; oreTextW = -1; chestTextW = -1; }
            if (oreTextW < 0) oreTextW = Draw.textWidth(oreText, legendSize);
            if (chestTextW < 0) chestTextW = Draw.textWidth(chestText, legendSize);
            int ow = showOres ? swatch + swatchGap + oreTextW : 0;
            int cw = showChests ? swatch + swatchGap + chestTextW : 0;
            // Both entries share a row when they fit under the square; otherwise one row each.
            twoRows = showOres && showChests && ow + itemGap + cw > size;
            legendW = twoRows ? Math.max(ow, cw) : ow + cw + (showOres && showChests ? itemGap : 0);
        }
        int pad = Math.max(2, Math.round(Panels.PAD * Panels.scale(id)));
        int innerW = Math.max(size, Math.max(legendW, titleW + rangeTextW + Panels.s(id, 8)));
        int legendH = legend ? Panels.s(id, 3) + (twoRows ? legendRow * 2 : legendRow) : 0;
        int w = innerW + pad * 2, h = pad * 2 + titleRow + size + legendH;

        // default spot: right-aligned under the vanilla minimap, else the top-right corner
        int defX = hudW - w - MARGIN, defY = MARGIN;
        MainGameFormManager fm = c.game.formManager;
        if (fm != null) {
            MapForm mini = fm.minimap;
            if (mini != null && !mini.isHidden()) {
                Rectangle bb = mini.getBoundingBox();
                if (bb != null && bb.width > 0 && bb.height > 0) {
                    defX = bb.x + bb.width - w;
                    defY = bb.y + bb.height + GAP;
                }
            }
        }

        Panels.Box b = Panels.begin(c, id, w, h, Math.max(0, defX), Math.max(0, defY));
        if (b == null) return;

        int left = b.x + b.pad;
        b.text("Radar", left, b.y + b.pad, titleSize, b.accent);
        b.text(rangeText, left + innerW - rangeTextW, b.y + b.pad, titleSize, b.dim);

        int x = left + (innerW - size) / 2, y = b.y + b.pad + titleRow;
        int cx = x + size / 2, cy = y + size / 2;
        Color axis = axis(b.dim);
        Draw.fill(cx, y, 1, size, axis);
        Draw.fill(x, cy, size, 1, axis);

        float scale = size / (2f * range + 1f); // hud px per tile
        float pxPerLevelPx = scale / 32f;
        float meX = c.me.x, meY = c.me.y;
        int half = size / 2;

        // static objects from the last scan; a blip is skipped unless it lies fully inside the square
        if (showOres || showChests) {
            byte[] kinds = kindById;
            Color[] colors = oreColorById;
            int cell = Math.max(2, (int) Math.ceil(scale));
            int chest = cell + 2;
            int oreLim = half - (cell + 1) / 2 - 1, chestLim = half - (chest + 1) / 2 - 2;
            int n = hitCount;
            int stride = 1 + n / MAX_ORE_DRAWS;
            for (int i = 0; i < n; i++) {
                int hid = hitId[i];
                if (hid >= kinds.length) continue;
                byte kind = kinds[hid];
                if (kind == KIND_ORE) {
                    if (!showOres || (stride > 1 && i % stride != 0)) continue;
                } else if (kind == KIND_CHEST) {
                    if (!showChests) continue;
                } else continue;
                int ox = Math.round((hitX[i] * 32 + 16 - meX) * pxPerLevelPx);
                int oy = Math.round((hitY[i] * 32 + 16 - meY) * pxPerLevelPx);
                if (kind == KIND_CHEST) {
                    if (ox < -chestLim || ox > chestLim || oy < -chestLim || oy > chestLim) continue;
                    // dark rim so a chest stands out inside an ore vein
                    Draw.fill(cx + ox - chest / 2 - 1, cy + oy - chest / 2 - 1, chest + 2, chest + 2, BLIP_EDGE);
                    Draw.fill(cx + ox - chest / 2, cy + oy - chest / 2, chest, chest, CHEST);
                } else {
                    if (ox < -oreLim || ox > oreLim || oy < -oreLim || oy > oreLim) continue;
                    Draw.fill(cx + ox - cell / 2, cy + oy - cell / 2, cell, cell, colors[hid]);
                }
            }
        }

        Level level = c.level;
        if (showMobs) {
            // mobs, live every frame
            int small = Math.max(2, Panels.s(id, 2)), big = Math.max(3, Panels.s(id, 4));
            int mobLim = half - big - 1;
            for (Mob m : level.entityManager.mobs) {
                if (m == null || m.removed()) continue;
                float rx = (m.x - meX) * pxPerLevelPx, ry = (m.y - meY) * pxPerLevelPx;
                if (rx < -mobLim || rx > mobLim || ry < -mobLim || ry > mobLim) continue;
                Color col;
                int radius;
                if (m.isBoss()) { col = BOSS; radius = big; }
                else if (m.isHostile) { col = HOSTILE; radius = small; }
                else if (m.isHuman && m instanceof HumanMob && ((HumanMob) m).isSettler()) { col = SETTLER; radius = small; }
                else continue;
                if (!m.isVisible()) continue;
                Draw.circle(cx + Math.round(rx), cy + Math.round(ry), radius, col, true);
            }

            // other players
            int slots = c.client.getSlots();
            for (int i = 0; i < slots; i++) {
                PlayerMob p = c.client.getPlayer(i);
                if (p == null || p == c.me || p.removed() || p.getLevel() != level) continue;
                float rx = (p.x - meX) * pxPerLevelPx, ry = (p.y - meY) * pxPerLevelPx;
                if (rx < -mobLim || rx > mobLim || ry < -mobLim || ry > mobLim) continue;
                Draw.circle(cx + Math.round(rx), cy + Math.round(ry), Math.max(3, Panels.s(id, 3)), PLAYER_OTHER, true);
            }
        }

        int self = Math.max(3, Panels.s(id, 5)) | 1;
        Draw.fill(cx - self / 2, cy - self / 2, self, self, SELF);
        Draw.rectOutline(x, y, size, size, b.dim);
        b.text("N", cx - legendSize / 3, y + 2, legendSize, b.dim);

        if (legend) {
            int ly = y + size + Panels.s(id, 3);
            int lx = left;
            int sy = (legendRow - swatch) / 2;
            if (showOres) {
                Draw.fill(lx, ly + sy, swatch, swatch, ORE_DEFAULT);
                b.text(oreText, lx + swatch + swatchGap, ly, legendSize, b.text);
                if (twoRows) ly += legendRow; else lx += swatch + swatchGap + oreTextW + itemGap;
            }
            if (showChests) {
                Draw.fill(lx, ly + sy, swatch, swatch, CHEST);
                b.text(chestText, lx + swatch + swatchGap, ly, legendSize, b.text);
            }
        }
    }
}
