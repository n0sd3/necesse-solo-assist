package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.PathIterator;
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
import necesse.gfx.gameFont.FontManager;
import necesse.gfx.gameFont.FontOptions;
import necesse.inventory.InventoryItem;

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
    /** Level pixels around the cursor in which a drop shows its name outside the full detail level. */
    private static final int PICKUP_HOVER = 40;
    /** cos of the half-angle of the cone in which a projectile counts as "coming at me" (~30 degrees). */
    private static final float INCOMING_COS = 0.86f;

    private static final Color HOSTILE = new Color(235, 60, 60);
    private static final Color HOSTILE_SOFT = new Color(235, 60, 60, 170);
    private static final Color BOSS = new Color(230, 70, 230);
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

    private static final FontOptions FONT_HOSTILE = new FontOptions(12).color(HOSTILE).outline();
    private static final FontOptions FONT_SOFT = new FontOptions(12).color(new Color(235, 225, 225, 220)).outline();
    private static final FontOptions FONT_BOSS = new FontOptions(16).color(BOSS).outline();
    private static final FontOptions FONT_PICKUP = new FontOptions(12).color(PICKUP).outline();

    // nearest-N tracer targets, kept sorted by squared distance (insertion sort, tiny N)
    private static final float[] tracerDist = new float[MAX_TRACERS];
    private static final int[] tracerX = new int[MAX_TRACERS];
    private static final int[] tracerY = new int[MAX_TRACERS];
    private static int tracerCount;

    // on-screen hostiles of this frame; drawn after the loop, once the nearest-N label cutoff is known
    private static final Mob[] shown = new Mob[MAX_SHOWN];
    private static final float[] shownDist = new float[MAX_SHOWN];
    private static int shownCount;
    private static final float[] labelDist = new float[MAX_LABELS];
    private static int labelCount;

    // display names by mob registry id; translating every frame for every mob is wasteful
    private static String[] mobNames = new String[256];

    // boss label ("name hp/max") rebuilt only when the numbers change
    private static int bossLabelId = Integer.MIN_VALUE, bossLabelHp, bossLabelMax;
    private static String bossLabel;

    private static final Rectangle scratch = new Rectangle();

    private Esp() {}

    public static void drawWorld(Ctx c) {
        PlayerMob me = c.me;
        GameCamera cam = c.camera;
        if (me == null || cam == null || c.level == null) return;

        int range = Config.espRange;
        float rangeSq = (float) range * range;
        Rectangle view = cam.getBounds();
        int meSx = cam.getDrawX(me.x), meSy = cam.getDrawY(me.y);
        boolean tracers = Config.espTracers;
        boolean bossAlways = Config.espBossAlways;
        int detail = Config.espDetail;
        int labels = Math.max(0, Math.min(MAX_LABELS, Config.espLabels));
        Mob myMount = me.getMount();
        tracerCount = 0;
        shownCount = 0;
        labelCount = 0;

        try {
            for (Mob m : c.level.entityManager.mobs) {
                if (m == null || m == me || m == myMount || !m.isHostile || m.isPlayer || m.isCritter) continue;
                if (m.removed() || !m.isVisible()) continue;
                boolean boss = m.isBoss();
                float ddx = m.x - me.x, ddy = m.y - me.y;
                float dSq = ddx * ddx + ddy * ddy;
                if (dSq > rangeSq && !(boss && bossAlways)) continue;
                // settlers that turned hostile are still the player's own people
                if (m.isHuman && m instanceof HumanMob && ((HumanMob) m).isSettler()) continue;
                if (m.getFollowingMob() == me || m.getRider() == me) continue;

                if (tracers) {
                    int sx = cam.getDrawX(m.x), sy = cam.getDrawY(m.y);
                    if (boss) Renderer.drawLine(meSx, meSy, sx, sy, 2f, TRACER_BOSS);
                    else addTracer(dSq, sx, sy);
                }

                Rectangle box = m.getSelectBox();
                if (box == null || !view.intersects(box)) continue;
                if (shownCount == MAX_SHOWN) continue;
                shown[shownCount] = m;
                shownDist[shownCount++] = dSq;
                if (!boss && labels > 0) addLabel(dSq, labels);
            }

            for (int i = 0; i < tracerCount; i++) {
                Renderer.drawLine(meSx, meSy, tracerX[i], tracerY[i], 1f, TRACER);
            }

            // mobs at most this far get a name; with fewer than N on screen all of them do
            float labelCut = labels <= 0 ? -1f : (labelCount < labels ? Float.MAX_VALUE : labelDist[labelCount - 1]);
            int mx = cam.getMouseLevelPosX(), my = cam.getMouseLevelPosY();
            for (int i = 0; i < shownCount; i++) {
                drawMob(shown[i], cam, detail, shownDist[i] <= labelCut, mx, my);
            }
        } finally {
            for (int i = 0; i < shownCount; i++) shown[i] = null;
            shownCount = 0;
        }

        if (Config.espPickups) drawPickups(c, view, rangeSq * 0.25f, detail);
        if (Config.espProjectiles) drawProjectiles(c, view, rangeSq, detail);
        if (Config.espGroundAreas) {
            try { drawAreas(c, view); } catch (Throwable t) { Hooks.report(5, "esp areas", t); }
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

    /** Arrow on the screen border pointing at a hostile projectile that is coming at the player from off screen. */
    private static void drawEdgeArrow(GameCamera cam, float meSx, float meSy, int px, int py) {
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
        Renderer.drawLine(tipX, tipY, lx, ly, 3f, PROJECTILE);
        Renderer.drawLine(tipX, tipY, rx, ry, 3f, PROJECTILE);
        Renderer.drawLine(lx, ly, rx, ry, 2f, PROJECTILE);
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

    private static void drawMob(Mob m, GameCamera cam, int detail, boolean near, int mx, int my) {
        Rectangle box = m.getSelectBox();
        if (box == null) return;
        boolean boss = m.isBoss();
        boolean full = detail >= Config.ESP_FULL;
        boolean hovered = box.contains(mx, my);
        int max = m.getMaxHealth();
        int hp = m.getHealth();

        boolean label = full || boss || hovered || near;
        boolean bar = label || detail >= Config.ESP_NORMAL || hp < max;
        if (!bar) return;

        int x = cam.getDrawX(box.x), y = cam.getDrawY(box.y);
        if (full) {
            Color col = boss ? BOSS : HOSTILE;
            scratch.setBounds(x, y, box.width, box.height);
            Renderer.drawRectangleLines(scratch, col.getRed() / 255f, col.getGreen() / 255f, col.getBlue() / 255f, 1f);
        } else if (detail == Config.ESP_NORMAL) {
            int len = Math.max(4, Math.min(12, Math.min(box.width, box.height) / 4));
            Draw.brackets(x, y, box.width, box.height, len, boss ? 2 : 1, boss ? BOSS : HOSTILE_SOFT);
        }

        float frac = max > 0 ? Math.max(0f, Math.min(1f, hp / (float) max)) : 0f;
        int barW = full ? Math.max(28, Math.min(boss ? 160 : 72, box.width))
                : Math.max(20, Math.min(boss ? 120 : 44, box.width));
        int barH = boss ? 5 : 3;
        int barX = x + (box.width - barW) / 2;
        int barY = y - barH - 3;
        Draw.fill(barX - 1, barY - 1, barW + 2, barH + 2, BAR_BACK);
        Draw.fill(barX, barY, Math.round(barW * frac), barH, frac > 0.6f ? HP_HIGH : (frac > 0.3f ? HP_MID : HP_LOW));
        if (!label) return;

        FontOptions font = boss ? FONT_BOSS : (full ? FONT_HOSTILE : FONT_SOFT);
        // only bosses get numbers: building a string per mob per frame is not worth it for trash mobs
        String text = boss ? bossLabel(m, hp, max) : mobName(m);
        int tw = FontManager.bit.getWidthCeil(text, font);
        FontManager.bit.drawString(x + (box.width - tw) / 2, barY - font.getSize() - 2, text, font);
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
        if (id < 0) return m.getDisplayName();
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
        for (PickupEntity pe : c.level.entityManager.pickups) {
            if (!(pe instanceof ItemPickupEntity) || pe.removed()) continue;
            float ddx = pe.x - me.x, ddy = pe.y - me.y;
            if (ddx * ddx + ddy * ddy > maxDistSq) continue;
            if (!view.contains((int) pe.x, (int) pe.y)) continue;
            InventoryItem it = ((ItemPickupEntity) pe).item;
            if (it == null || it.item == null) continue;

            int sx = cam.getDrawX(pe.x), sy = cam.getDrawY(pe.y);
            Renderer.drawCircle(sx, sy, full ? 4 : 3, 8, full ? PICKUP : PICKUP_SOFT, false);
            // below the full level a drop is named only while the cursor is next to it
            if (!full && (Math.abs(pe.x - mx) > PICKUP_HOVER || Math.abs(pe.y - my) > PICKUP_HOVER)) continue;
            if (labels >= MAX_PICKUP_LABELS) continue;
            labels++;
            String name = it.getItemDisplayName();
            if (name == null) continue;
            int amount = it.getAmount();
            if (amount > 1) name = name + " x" + amount;
            int tw = FontManager.bit.getWidthCeil(name, FONT_PICKUP);
            FontManager.bit.drawString(sx - tw / 2, sy + 6, name, FONT_PICKUP);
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
                drawEdgeArrow(cam, meSx, meSy, cam.getDrawX(p.x), cam.getDrawY(p.y));
                continue;
            }
            Renderer.drawCircle(cam.getDrawX(p.x), cam.getDrawY(p.y), detail >= Config.ESP_FULL ? 7 : 5, 12, PROJECTILE, false);
            if (++drawn >= MAX_PROJECTILES) break;
        }
    }
}
