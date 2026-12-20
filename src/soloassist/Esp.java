package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.PathIterator;
import java.util.IdentityHashMap;
import necesse.engine.registries.ObjectRegistry;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.friendly.human.HumanMob;
import necesse.entity.levelEvent.LevelEvent;
import necesse.entity.levelEvent.mobAbilityLevelEvent.HitboxEffectEvent;
import necesse.entity.pickup.ItemPickupEntity;
import necesse.entity.pickup.PickupEntity;
import necesse.entity.projectile.Projectile;
import necesse.gfx.Renderer;
import necesse.gfx.camera.GameCamera;
import necesse.inventory.InventoryItem;
import necesse.inventory.item.Item;
import necesse.level.gameObject.FallenAltarObject;
import necesse.level.gameObject.GameObject;
import necesse.level.gameObject.GlyphTrapObject;
import necesse.level.gameObject.RandomBreakObject;
import necesse.level.gameObject.SettlementFlagObject;
import necesse.level.gameObject.SpikeTrapObject;
import necesse.level.gameObject.TeleportationStoneObject;
import necesse.level.gameObject.TemplePedestalObject;
import necesse.level.gameObject.WallTrapObject;
import necesse.level.maps.Level;
import necesse.level.maps.regionSystem.Region;
import necesse.level.maps.regionSystem.RegionManager;

/**
 * World-space overlay for hostile mobs, in three detail levels (Config.espDetail): slim health bars only, corner
 * brackets, or full boxes. Optional tracers, item drop markers and incoming hostile projectiles. Information only.
 * Client thread only (static scratch buffers are not thread-safe).
 */
public final class Esp {
    private static final int MAX_TRACERS = 25;
    private static final int MAX_PICKUP_LABELS = 30;
    private static final int MAX_PROJECTILES = 40;
    private static final int MAX_SHOWN = 256;
    private static final int MAX_LABELS = 30;
    /** Non-hostile mobs drawn per frame (herds inside a settlement can be large). */
    private static final int MAX_OTHERS = 60;
    /** Level pixels around the cursor in which a drop shows its name outside the full detail level. */
    private static final int PICKUP_HOVER = 40;
    /** cos of the half-angle of the cone in which a projectile counts as "coming at me" (~30 degrees). */
    private static final float INCOMING_COS = 0.86f;
    /** Non-hostile mobs this close (5 tiles) are named without needing the cursor. */
    private static final float NEAR_OTHER_SQ = 160f * 160f;

    private static final int CAT_HOSTILE = 0, CAT_BOSS = 1, CAT_PASSIVE = 2, CAT_FRIENDLY = 3, CAT_PLAYER = 4,
            CAT_SUMMON = 5, CAT_COUNT = 6;

    private static final Color HOSTILE = new Color(235, 60, 60);
    private static final Color HOSTILE_SOFT = new Color(235, 60, 60, 170);
    private static final Color BOSS = new Color(230, 70, 230);
    private static final Color SOFT_TEXT = new Color(235, 225, 225, 220);
    private static final Color TRACER = new Color(235, 60, 60, 90);
    private static final Color TRACER_BOSS = new Color(230, 70, 230, 150);
    private static final Color PICKUP = new Color(250, 220, 60);
    private static final Color PICKUP_SOFT = new Color(250, 220, 60, 150);
    private static final Color PROJECTILE = new Color(255, 150, 30);
    private static final Color AREA = new Color(255, 80, 40, 210);
    private static final int MAX_AREAS = 12;
    private static final int MAX_ARROWS = 8;
    private static final int ARROW_MARGIN = 28;
    private static final Color BAR_BACK = new Color(0, 0, 0, 160);
    private static final Color HP_HIGH = new Color(90, 210, 90);
    private static final Color HP_MID = new Color(235, 200, 60);
    private static final Color HP_LOW = new Color(235, 60, 60);

    private static final Color[] CAT_COLOR = {HOSTILE, BOSS, new Color(200, 180, 110), new Color(70, 220, 90),
            new Color(245, 245, 255), new Color(110, 160, 255)};
    private static final Color[] CAT_SOFT = {HOSTILE_SOFT, BOSS, CAT_COLOR[2], CAT_COLOR[3], CAT_COLOR[4], CAT_COLOR[5]};
    /** Indexed by Item.Rarity ordinal: normal, common, uncommon, rare, epic, legendary, quest, unique. */
    private static final Color[] RARITY_COLOR = {new Color(230, 230, 230), new Color(230, 230, 230),
            new Color(90, 220, 90), new Color(80, 150, 255), new Color(190, 90, 255), new Color(255, 150, 30),
            new Color(255, 230, 80), new Color(80, 235, 235)};

    // nearest-N tracer targets, kept sorted by squared distance (insertion sort, tiny N)
    private static final float[] tracerDist = new float[MAX_TRACERS];
    private static final int[] tracerX = new int[MAX_TRACERS];
    private static final int[] tracerY = new int[MAX_TRACERS];
    private static int tracerCount;

    // on-screen mobs of this frame; drawn after the loop, once the nearest-N label cutoff is known
    private static final Mob[] shown = new Mob[MAX_SHOWN];
    private static final float[] shownDist = new float[MAX_SHOWN];
    private static final byte[] shownCat = new byte[MAX_SHOWN];
    private static int shownCount;
    private static final float[] labelDist = new float[MAX_LABELS];
    private static int labelCount;
    private static final boolean[] catOn = new boolean[CAT_COUNT];
    private static int arrowsDrawn;

    // display names by mob registry id; translating every frame for every mob is wasteful
    private static String[] mobNames = new String[256];

    // boss label ("name hp/max") rebuilt only when the numbers change
    private static int bossLabelId = Integer.MIN_VALUE, bossLabelHp, bossLabelMax;
    private static String bossLabel;
    private static final StringBuilder sb = new StringBuilder(48);

    private static final Rectangle scratch = new Rectangle();

    // opacity variants of the constant colours above (identity keys: only shared constants go through fade)
    private static final IdentityHashMap<Color, Color> fades = new IdentityHashMap<Color, Color>();
    private static int fadeFor = 100;

    private Esp() {}

    /** Colour scaled by the user's ESP opacity. Only pass long-lived shared Color instances. */
    private static Color fade(Color c) {
        int op = Config.espOpacity;
        if (op >= 100) return c;
        if (op != fadeFor) {
            fades.clear();
            fadeFor = op;
        }
        Color f = fades.get(c);
        if (f == null) {
            f = new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.max(1, c.getAlpha() * op / 100));
            fades.put(c, f);
        }
        return f;
    }

    private static int category(Mob m, PlayerMob me) {
        if (m.isPlayer) return CAT_PLAYER;
        if (m.getFollowingMob() == me || m.getRider() == me) return CAT_SUMMON;
        // settlers that turned hostile are still the player's own people
        if (m.isHuman && m instanceof HumanMob && ((HumanMob) m).isSettler()) return CAT_FRIENDLY;
        if (m.isHostile && !m.isCritter) return m.isBoss() ? CAT_BOSS : CAT_HOSTILE;
        return m.isHuman ? CAT_FRIENDLY : CAT_PASSIVE;
    }

    public static void drawWorld(Ctx c) {
        PlayerMob me = c.me;
        GameCamera cam = c.camera;
        if (me == null || cam == null || c.level == null) return;

        int range = Config.espRange;
        float rangeSq = (float) range * range;
        Rectangle view = cam.getBounds();
        int meSx = cam.getDrawX(me.x), meSy = cam.getDrawY(me.y);
        boolean tracers = Config.espTracers;
        boolean bossTracer = tracers || Config.espBossTracer;
        boolean bossAlways = Config.espBossAlways;
        boolean bossArrow = Config.espBossArrow, playerArrow = Config.espPlayerArrow;
        int detail = Config.espDetail;
        int labels = Math.max(0, Math.min(MAX_LABELS, Config.espLabels));
        Mob myMount = me.getMount();
        tracerCount = 0;
        shownCount = 0;
        labelCount = 0;
        arrowsDrawn = 0;
        int others = 0;
        catOn[CAT_HOSTILE] = Config.espHostiles;
        catOn[CAT_BOSS] = Config.espBosses;
        catOn[CAT_PASSIVE] = Config.espPassive;
        catOn[CAT_FRIENDLY] = Config.espFriendly;
        catOn[CAT_PLAYER] = Config.espPlayers;
        catOn[CAT_SUMMON] = Config.espSummons;

        try {
            for (Mob m : c.level.entityManager.mobs) {
                if (m == null || m == me || m == myMount) continue;
                if (m.removed() || !m.isVisible()) continue;
                int cat = category(m, me);
                if (!catOn[cat]) continue;
                boolean boss = cat == CAT_BOSS;
                float ddx = m.x - me.x, ddy = m.y - me.y;
                float dSq = ddx * ddx + ddy * ddy;
                if (dSq > rangeSq && !(boss && bossAlways)) continue;

                int sx = 0, sy = 0;
                boolean hostile = cat <= CAT_BOSS;
                if (hostile && (boss ? bossTracer : tracers)) {
                    sx = cam.getDrawX(m.x);
                    sy = cam.getDrawY(m.y);
                    if (boss) Renderer.drawLine(meSx, meSy, sx, sy, 2f, fade(TRACER_BOSS));
                    else addTracer(dSq, sx, sy);
                }

                Rectangle box = m.getSelectBox();
                if (box == null || !view.intersects(box)) {
                    if (((boss && bossArrow) || (cat == CAT_PLAYER && playerArrow)) && arrowsDrawn < MAX_ARROWS) {
                        arrowsDrawn++;
                        drawEdgeArrow(cam, meSx, meSy, cam.getDrawX(m.x), cam.getDrawY(m.y), fade(CAT_COLOR[cat]));
                    }
                    continue;
                }
                if (shownCount == MAX_SHOWN) continue;
                if (!hostile && ++others > MAX_OTHERS) continue;
                shown[shownCount] = m;
                shownCat[shownCount] = (byte) cat;
                shownDist[shownCount++] = dSq;
                if (cat == CAT_HOSTILE && labels > 0) addLabel(dSq, labels);
            }

            Color tc = fade(TRACER);
            for (int i = 0; i < tracerCount; i++) {
                Renderer.drawLine(meSx, meSy, tracerX[i], tracerY[i], 1f, tc);
            }

            // mobs at most this far get a name; with fewer than N on screen all of them do
            float labelCut = labels <= 0 ? -1f : (labelCount < labels ? Float.MAX_VALUE : labelDist[labelCount - 1]);
            int mx = cam.getMouseLevelPosX(), my = cam.getMouseLevelPosY();
            for (int i = 0; i < shownCount; i++) {
                drawMob(shown[i], shownCat[i], cam, detail, shownDist[i], labelCut, mx, my);
            }
        } catch (Throwable t) {
            Hooks.report(5, "esp mobs", t); // keep the other passes alive
        } finally {
            for (int i = 0; i < shownCount; i++) shown[i] = null;
            shownCount = 0;
        }

        if (Config.espPickups) {
            try { drawPickups(c, view, rangeSq * 0.25f, detail); } catch (Throwable t) { Hooks.report(5, "esp itens", t); }
        }
        if (Config.espProjectiles) {
            try { drawProjectiles(c, view, rangeSq, detail); } catch (Throwable t) { Hooks.report(5, "esp projeteis", t); }
        }
        if (Config.espGroundAreas) {
            try { drawAreas(c, view); } catch (Throwable t) { Hooks.report(5, "esp areas", t); }
        }
        if (Config.espOres || Config.espLadders || Config.espTraps || Config.espSpecial || Config.espCrates) {
            try { drawObjects(c, view); } catch (Throwable t) { Hooks.report(5, "esp objetos", t); }
        }
    }

    // ------------------------------------------------------------------ world objects (ores, ladders, traps...)

    private static final byte K_ORE = 1, K_LADDER = 2, K_TRAP = 3, K_SPECIAL = 4, K_CRATE = 5;
    private static final int MAX_OBJ_HITS = 2000;
    private static final int MAX_OBJ_DRAWS = 400;
    private static final int MAX_OBJ_LABELS = 20;
    private static final int OBJ_HOVER = 40;
    private static final int OBJ_NAME_TILES = 10;
    private static final long OBJ_SCAN_NANOS = 500_000_000L;
    private static final int OBJ_MARGIN = 3;
    private static final Color ORE_DEFAULT = new Color(255, 170, 40);
    private static final Color[] OBJ_COLOR = {null, null, new Color(60, 220, 255), new Color(255, 90, 60),
            new Color(255, 215, 80), new Color(190, 150, 100)};
    private static final int[] OBJ_RADIUS = {0, 4, 7, 5, 7, 5};

    private static byte[] objKind = new byte[0];
    private static Color[] objColor = new Color[0];
    private static String[] objNames = new String[0];
    private static final int[] hitX = new int[MAX_OBJ_HITS];
    private static final int[] hitY = new int[MAX_OBJ_HITS];
    private static final int[] hitId = new int[MAX_OBJ_HITS];
    private static int hitCount;
    private static int objLevelKey, objTileX, objTileY, objScanRadius, objScanMask;
    private static long objScanAt;

    private static void buildObjectTables(int count) {
        byte[] kinds = new byte[count];
        Color[] colors = new Color[count];
        for (GameObject o : ObjectRegistry.getObjects()) {
            if (o == null) continue;
            int id = o.getID();
            if (id <= 0 || id >= count) continue;
            if (o.isMultiTile() && !o.isMultiTileMaster()) continue;
            if (o.isOre) {
                kinds[id] = K_ORE;
                Color mc = o.mapColor;
                colors[id] = mc == null ? ORE_DEFAULT : new Color(mc.getRed(), mc.getGreen(), mc.getBlue());
                continue;
            }
            String cn = o.getClass().getSimpleName(); // the ladder classes are package-private
            if (cn.equals("LadderDownObject") || cn.equals("LadderUpObject")) kinds[id] = K_LADDER;
            else if (o instanceof GlyphTrapObject || o instanceof SpikeTrapObject || o instanceof WallTrapObject) kinds[id] = K_TRAP;
            else if (o instanceof TeleportationStoneObject || o instanceof SettlementFlagObject
                    || o instanceof TemplePedestalObject || o instanceof FallenAltarObject) kinds[id] = K_SPECIAL;
            else if (o instanceof RandomBreakObject) kinds[id] = K_CRATE;
        }
        objKind = kinds;
        objColor = colors;
        objNames = new String[count];
        hitCount = 0;
        objScanAt = 0;
    }

    private static void scanObjects(Level level, int cx, int cy, int radius, int mask) {
        byte[] kinds = objKind;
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
                int lx0 = Math.max(0, x0 - r.tileXOffset), lx1 = Math.min(r.tileWidth - 1, x1 - r.tileXOffset);
                int ly0 = Math.max(0, y0 - r.tileYOffset), ly1 = Math.min(r.tileHeight - 1, y1 - r.tileYOffset);
                for (int x = lx0; x <= lx1; x++) {
                    for (int y = ly0; y <= ly1; y++) {
                        int id = r.objectLayer.getObjectIDByRegion(0, x, y);
                        if (id <= 0 || id >= kinds.length) continue;
                        int k = kinds[id];
                        if (k == 0 || (mask & (1 << k)) == 0) continue;
                        hitX[n] = r.tileXOffset + x;
                        hitY[n] = r.tileYOffset + y;
                        hitId[n] = id;
                        if (++n >= MAX_OBJ_HITS) break scan;
                    }
                }
            }
        }
        hitCount = n;
    }

    private static String objName(int id) {
        String s = objNames[id];
        if (s == null) {
            GameObject o = ObjectRegistry.getObject(id);
            s = o == null ? "?" : o.getDisplayName();
            if (s == null) s = "?";
            objNames[id] = s;
        }
        return s;
    }

    /** Markers for the selected object kinds around the player; the tile scan is cached and runs at most twice a second. */
    private static void drawObjects(Ctx c, Rectangle view) {
        int count = ObjectRegistry.getObjectsCount();
        if (objKind.length != count) buildObjectTables(count);
        int mask = 0;
        if (Config.espOres) mask |= 1 << K_ORE;
        if (Config.espLadders) mask |= 1 << K_LADDER;
        if (Config.espTraps) mask |= 1 << K_TRAP;
        if (Config.espSpecial) mask |= 1 << K_SPECIAL;
        if (Config.espCrates) mask |= 1 << K_CRATE;

        GameCamera cam = c.camera;
        int tiles = Config.espObjTiles;
        int tx = c.me.getTileX(), ty = c.me.getTileY();
        int levelKey = System.identityHashCode(c.level);
        long now = System.nanoTime();
        if (levelKey != objLevelKey || mask != objScanMask || tiles != objScanRadius
                || now - objScanAt > OBJ_SCAN_NANOS
                || Math.abs(tx - objTileX) > OBJ_MARGIN || Math.abs(ty - objTileY) > OBJ_MARGIN) {
            scanObjects(c.level, tx, ty, tiles + OBJ_MARGIN + 1, mask);
            objLevelKey = levelKey;
            objScanMask = mask;
            objScanRadius = tiles;
            objTileX = tx;
            objTileY = ty;
            objScanAt = now;
        }

        boolean names = Config.espObjNames;
        int mx = cam.getMouseLevelPosX(), my = cam.getMouseLevelPosY();
        int size = Config.espFontSize;
        int drawn = 0, labelled = 0;
        byte[] kinds = objKind;
        for (int i = 0; i < hitCount && drawn < MAX_OBJ_DRAWS; i++) {
            int dx = hitX[i] - tx, dy = hitY[i] - ty;
            if (dx < -tiles || dx > tiles || dy < -tiles || dy > tiles) continue;
            int id = hitId[i];
            int kind = kinds[id];
            if ((mask & (1 << kind)) == 0) continue;
            int lx = hitX[i] * 32 + 16, ly = hitY[i] * 32 + 16;
            if (!view.contains(lx, ly)) continue;
            drawn++;
            int sx = cam.getDrawX(lx), sy = cam.getDrawY(ly);
            Color col = fade(kind == K_ORE ? objColor[id] : OBJ_COLOR[kind]);
            int r = OBJ_RADIUS[kind];
            Renderer.drawCircle(sx, sy, r, 10, col, false);
            if (kind != K_ORE) Renderer.drawCircle(sx, sy, 2, 8, col, true);

            if (labelled >= MAX_OBJ_LABELS) continue;
            boolean hover = Math.abs(lx - mx) <= OBJ_HOVER && Math.abs(ly - my) <= OBJ_HOVER;
            if (!hover && !(names && Math.abs(dx) <= OBJ_NAME_TILES && Math.abs(dy) <= OBJ_NAME_TILES)) continue;
            labelled++;
            sb.setLength(0);
            sb.append(objName(id)).append(' ').append((int) Math.round(Math.sqrt((double) dx * dx + (double) dy * dy))).append("bl");
            String text = sb.toString();
            Draw.text(text, sx - Draw.textWidth(text, size) / 2, sy + r + 3, size, col);
        }
    }

    /**
     * Outline of the ground attack areas hostile mobs are casting (shock waves, quakes, any HitboxEffectEvent). The
     * game already computes the shape it will hit with, so this works for every boss that uses such an event.
     */
    private static void drawAreas(Ctx c, Rectangle view) {
        PlayerMob me = c.me;
        GameCamera cam = c.camera;
        int drawn = 0;
        float[] pt = new float[6];
        for (LevelEvent ev : c.level.entityManager.events) {
            if (!(ev instanceof HitboxEffectEvent) || ev.isOver()) continue;
            HitboxEffectEvent h = (HitboxEffectEvent) ev;
            Mob owner = h.owner;
            if (owner == null || owner == me || !owner.isHostile || owner.getFollowingMob() == me) continue;
            Shape shape = h.getHitBox();
            if (shape == null || !view.intersects(shape.getBounds())) continue;
            PathIterator it = shape.getPathIterator(null, 3.0);
            float sx = 0, sy = 0, px = 0, py = 0;
            int segs = 0;
            while (!it.isDone() && segs < 160) {
                int type = it.currentSegment(pt);
                int x = cam.getDrawX(pt[0]), y = cam.getDrawY(pt[1]);
                if (type == PathIterator.SEG_MOVETO) {
                    sx = px = x;
                    sy = py = y;
                } else if (type == PathIterator.SEG_LINETO) {
                    Renderer.drawLine((int) px, (int) py, x, y, 2f, AREA);
                    px = x;
                    py = y;
                    segs++;
                } else if (type == PathIterator.SEG_CLOSE) {
                    Renderer.drawLine((int) px, (int) py, (int) sx, (int) sy, 2f, AREA);
                    px = sx;
                    py = sy;
                    segs++;
                }
                it.next();
            }
            if (++drawn >= MAX_AREAS) break;
        }
    }

    /** Arrow on the screen border pointing at something off screen (incoming projectile, boss, player). */
    private static void drawEdgeArrow(GameCamera cam, float meSx, float meSy, int px, int py, Color col) {
        float dx = px - meSx, dy = py - meSy;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1f) return;
        dx /= len;
        dy /= len;
        float halfW = cam.getWidth() / 2f - ARROW_MARGIN, halfH = cam.getHeight() / 2f - ARROW_MARGIN;
        float cx = cam.getWidth() / 2f, cy = cam.getHeight() / 2f;
        float tx = Math.abs(dx) < 1e-4f ? Float.MAX_VALUE : halfW / Math.abs(dx);
        float ty = Math.abs(dy) < 1e-4f ? Float.MAX_VALUE : halfH / Math.abs(dy);
        float t = Math.min(tx, ty);
        float ax = cx + dx * t, ay = cy + dy * t;
        float nx = -dy, ny = dx;
        int tipX = Math.round(ax + dx * 8), tipY = Math.round(ay + dy * 8);
        int lx = Math.round(ax - dx * 8 + nx * 8), ly = Math.round(ay - dy * 8 + ny * 8);
        int rx = Math.round(ax - dx * 8 - nx * 8), ry = Math.round(ay - dy * 8 - ny * 8);
        Renderer.drawLine(tipX, tipY, lx, ly, 3f, col);
        Renderer.drawLine(tipX, tipY, rx, ry, 3f, col);
        Renderer.drawLine(lx, ly, rx, ry, 2f, col);
    }

    private static void addTracer(float dSq, int sx, int sy) {
        int i = tracerCount;
        if (i == MAX_TRACERS) {
            if (dSq >= tracerDist[i - 1]) return;
            i--;
        } else {
            tracerCount++;
        }
        while (i > 0 && tracerDist[i - 1] > dSq) {
            tracerDist[i] = tracerDist[i - 1];
            tracerX[i] = tracerX[i - 1];
            tracerY[i] = tracerY[i - 1];
            i--;
        }
        tracerDist[i] = dSq;
        tracerX[i] = sx;
        tracerY[i] = sy;
    }

    /** Keeps the {@code max} smallest squared distances, sorted ascending. */
    private static void addLabel(float dSq, int max) {
        int i = labelCount;
        if (i >= max) {
            if (dSq >= labelDist[i - 1]) return;
            i--;
        } else {
            labelCount++;
        }
        while (i > 0 && labelDist[i - 1] > dSq) {
            labelDist[i] = labelDist[i - 1];
            i--;
        }
        labelDist[i] = dSq;
    }

    private static void drawMob(Mob m, int cat, GameCamera cam, int detail, float dSq, float labelCut, int mx, int my) {
        Rectangle box = m.getSelectBox();
        if (box == null) return;
        boolean boss = cat == CAT_BOSS;
        boolean hostile = cat <= CAT_BOSS;
        boolean full = detail >= Config.ESP_FULL;
        boolean hovered = box.contains(mx, my);
        int max = m.getMaxHealth();
        int hp = m.getHealth();

        boolean label = full || boss || hovered
                || (hostile ? dSq <= labelCut : (cat == CAT_PLAYER || dSq <= NEAR_OTHER_SQ));
        boolean bar = label || detail >= Config.ESP_NORMAL || hp < max;
        int x = cam.getDrawX(box.x), y = cam.getDrawY(box.y);
        Color col = fade(CAT_COLOR[cat]);
        if (!bar) {
            // quiet categories still get a tiny dot so "show passive animals" is visible at the lowest detail
            if (!hostile) Draw.circle(x + box.width / 2, y - 4, 2, col, true);
            return;
        }

        if (full) {
            float op = Config.espOpacity / 100f;
            scratch.setBounds(x, y, box.width, box.height);
            Color base = CAT_COLOR[cat];
            Renderer.drawRectangleLines(scratch, base.getRed() / 255f, base.getGreen() / 255f, base.getBlue() / 255f, op);
        } else if (detail == Config.ESP_NORMAL) {
            int len = Math.max(4, Math.min(12, Math.min(box.width, box.height) / 4));
            Draw.brackets(x, y, box.width, box.height, len, boss ? 2 : 1, fade(CAT_SOFT[cat]));
        }

        float frac = max > 0 ? Math.max(0f, Math.min(1f, hp / (float) max)) : 0f;
        int barW = full ? Math.max(28, Math.min(boss ? 160 : 72, box.width))
                : Math.max(20, Math.min(boss ? 120 : 44, box.width));
        int barH = boss ? 5 : 3;
        int barX = x + (box.width - barW) / 2;
        int barY = y - barH - 3;
        Draw.fill(barX - 1, barY - 1, barW + 2, barH + 2, fade(BAR_BACK));
        Draw.fill(barX, barY, Math.round(barW * frac), barH, fade(frac > 0.6f ? HP_HIGH : (frac > 0.3f ? HP_MID : HP_LOW)));
        if (!label) return;

        Color tcol = hostile ? fade(boss ? BOSS : (full ? HOSTILE : SOFT_TEXT)) : col;
        int size = Config.espFontSize + (boss ? 4 : 0);
        String text = labelText(m, cat, hp, max, dSq);
        int tw = Draw.textWidth(text, size);
        Draw.text(text, x + (box.width - tw) / 2, barY - size - 2, size, tcol);
    }

    /** Bosses always show hp numbers; the rest only when asked (building a string per mob per frame is not free). */
    private static String labelText(Mob m, int cat, int hp, int max, float dSq) {
        boolean dist = Config.espShowDist;
        if (cat == CAT_BOSS && !dist) return bossLabel(m, hp, max);
        String name = cat == CAT_PLAYER ? playerName(m) : mobName(m);
        boolean numbers = cat == CAT_BOSS || Config.espShowHp;
        if (!numbers && !dist) return name;
        sb.setLength(0);
        sb.append(name);
        if (numbers) sb.append(' ').append(hp).append('/').append(max);
        if (dist) sb.append(' ').append((int) Math.round(Math.sqrt(dSq) / 32.0)).append("bl");
        return sb.toString();
    }

    private static String playerName(Mob m) {
        String n = m instanceof PlayerMob ? ((PlayerMob) m).playerName : null;
        return n == null || n.isEmpty() ? "Jogador" : n;
    }

    private static String bossLabel(Mob m, int hp, int max) {
        int id = m.getUniqueID();
        if (bossLabel == null || id != bossLabelId || hp != bossLabelHp || max != bossLabelMax) {
            bossLabelId = id;
            bossLabelHp = hp;
            bossLabelMax = max;
            bossLabel = mobName(m) + " " + hp + "/" + max;
        }
        return bossLabel;
    }

    private static String mobName(Mob m) {
        int id = m.getID();
        // humans (settlers, traders...) have a per-instance name: the per-type cache would show the first one seen
        if (id < 0 || m instanceof necesse.entity.mobs.friendly.human.HumanMob) {
            String n = m.getDisplayName();
            return n == null ? "?" : n;
        }
        if (id >= mobNames.length) {
            String[] grown = new String[Math.max(id + 64, mobNames.length * 2)];
            System.arraycopy(mobNames, 0, grown, 0, mobNames.length);
            mobNames = grown;
        }
        String s = mobNames[id];
        if (s == null) {
            s = m.getDisplayName();
            if (s == null) s = "?";
            mobNames[id] = s;
        }
        return s;
    }

    private static void drawPickups(Ctx c, Rectangle view, float maxDistSq, int detail) {
        PlayerMob me = c.me;
        GameCamera cam = c.camera;
        boolean full = detail >= Config.ESP_FULL;
        int mx = cam.getMouseLevelPosX(), my = cam.getMouseLevelPosY();
        int labels = 0;
        int minRarity = Config.espMinRarity, size = Config.espFontSize;
        boolean byRarity = Config.espRarityColors;
        for (PickupEntity pe : c.level.entityManager.pickups) {
            if (!(pe instanceof ItemPickupEntity) || pe.removed()) continue;
            float ddx = pe.x - me.x, ddy = pe.y - me.y;
            if (ddx * ddx + ddy * ddy > maxDistSq) continue;
            if (!view.contains((int) pe.x, (int) pe.y)) continue;
            InventoryItem it = ((ItemPickupEntity) pe).item;
            if (it == null || it.item == null) continue;
            int rar = 0;
            if (minRarity > 0 || byRarity) {
                Item.Rarity r = it.item.getRarity(it);
                rar = r == null ? 0 : Math.min(r.ordinal(), RARITY_COLOR.length - 1);
                if (rar < minRarity) continue;
            }
            Color base = byRarity ? RARITY_COLOR[rar] : PICKUP;
            Color soft = byRarity ? base : PICKUP_SOFT;

            int sx = cam.getDrawX(pe.x), sy = cam.getDrawY(pe.y);
            Renderer.drawCircle(sx, sy, full ? 4 : 3, 8, fade(full ? base : soft), false);
            // below the full level a drop is named only while the cursor is next to it
            if (!full && (Math.abs(pe.x - mx) > PICKUP_HOVER || Math.abs(pe.y - my) > PICKUP_HOVER)) continue;
            if (labels >= MAX_PICKUP_LABELS) continue;
            labels++;
            String name = it.getItemDisplayName();
            if (name == null) continue;
            int amount = it.getAmount();
            if (amount > 1) name = name + " x" + amount;
            int tw = Draw.textWidth(name, size);
            Draw.text(name, sx - tw / 2, sy + 6, size, fade(base));
        }
    }

    private static void drawProjectiles(Ctx c, Rectangle view, float maxDistSq, int detail) {
        PlayerMob me = c.me;
        GameCamera cam = c.camera;
        int drawn = 0, arrows = 0;
        float meSx = cam.getDrawX(me.x), meSy = cam.getDrawY(me.y);
        for (Projectile p : c.level.entityManager.projectiles) {
            if (p == null || p.removed() || !p.canHitMobs) continue;
            float tx = me.x - p.x, ty = me.y - p.y;
            float dSq = tx * tx + ty * ty;
            if (dSq > maxDistSq || dSq < 1f) continue;
            float vSq = p.dx * p.dx + p.dy * p.dy;
            if (vSq < 1.0e-6f) continue;
            float dot = p.dx * tx + p.dy * ty;
            if (dot <= 0f || dot * dot < INCOMING_COS * INCOMING_COS * vSq * dSq) continue;
            boolean onScreen = view.contains((int) p.x, (int) p.y);
            if (!onScreen && (!Config.espEdgeArrows || arrows >= MAX_ARROWS)) continue;

            // owner-less projectiles are traps: treat as dangerous
            Mob owner = p.getOwner();
            if (owner != null) {
                if (owner == me || !owner.isHostile || owner.getFollowingMob() == me) continue;
            }
            if (p.isSameTeam(me)) continue;

            if (!onScreen) {
                arrows++;
                drawEdgeArrow(cam, meSx, meSy, cam.getDrawX(p.x), cam.getDrawY(p.y), fade(PROJECTILE));
                continue;
            }
            Renderer.drawCircle(cam.getDrawX(p.x), cam.getDrawY(p.y), detail >= Config.ESP_FULL ? 7 : 5, 12, fade(PROJECTILE), false);
            if (++drawn >= MAX_PROJECTILES) break;
        }
    }
}
