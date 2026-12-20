package soloassist.auto;

import java.awt.Color;
import java.util.List;
import necesse.entity.mobs.ai.path.FinalPathPoint;
import necesse.entity.mobs.PlayerMob;
import necesse.gfx.camera.GameCamera;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Draw;

/**
 * Where the faked movement is going and why, for the world overlay (Config.showMoveIntent). Modules that drive the
 * movement keys report their goal and a pt-BR reason every tick; walkTo reports the route it is following. The
 * overlay shows the arrow of the keys actually held, the route, the goal and the reason, plus the auto combat radius.
 * Fixed storage, no allocation per tick or frame. Client thread only.
 */
public final class MoveIntent {
    private MoveIntent() {}

    private static final long FRESH_NANOS = 250000000L;
    private static final int MAX_PATH = 24;

    private static String who, why;
    private static float goalX, goalY;
    private static boolean hasGoal;
    private static long at;

    // route (tile centres) reported by walkTo, with the index of the waypoint being walked to
    private static final float[] PX = new float[MAX_PATH], PY = new float[MAX_PATH];
    private static int pathN, pathIdx;
    private static long pathAt;

    // auto combat radius, drawn faintly while auto combat is on
    private static boolean leashOn;
    private static float leashX, leashY, leashR;

    private static final Color ARROW = new Color(120, 220, 255, 230), ROUTE = new Color(120, 220, 255, 140),
            GOAL = new Color(120, 220, 255, 200), EVADE = new Color(255, 170, 60, 230), LEASH = new Color(255, 255, 255, 55),
            TEXT = new Color(200, 240, 255, 240), SHADOW = new Color(0, 0, 0, 160);

    /** A module moving the player towards (x, y). */
    public static void set(String module, float x, float y, String reason) {
        who = module;
        why = reason;
        goalX = x;
        goalY = y;
        hasGoal = true;
        at = System.nanoTime();
    }

    /** A module moving the player in a direction without a fixed point (dodge, escape, kite steps). */
    public static void dir(String module, PlayerMob me, int dx, int dy, float lengthPx, String reason) {
        float len = dx != 0 && dy != 0 ? lengthPx * 0.7071f : lengthPx;
        set(module, me.x + dx * len, me.y + dy * len, reason);
    }

    /** Standing still on purpose (keeps the reason on screen without a goal). */
    public static void hold(String module, String reason) {
        who = module;
        why = reason;
        hasGoal = false;
        at = System.nanoTime();
    }

    static void route(List<FinalPathPoint> path, int idx) {
        if (path == null) { pathN = 0; return; }
        int n = Math.min(MAX_PATH, path.size());
        for (int i = 0; i < n; i++) {
            FinalPathPoint p = path.get(i);
            PX[i] = p.x * 32 + 16;
            PY[i] = p.y * 32 + 16;
        }
        pathN = n;
        pathIdx = Math.min(idx, n);
        pathAt = System.nanoTime();
    }

    static void straight() { pathN = 0; }

    public static void leash(boolean on, float x, float y, float r) {
        leashOn = on;
        leashX = x;
        leashY = y;
        leashR = r;
    }

    public static void onLeftWorld() {
        who = null;
        why = null;
        hasGoal = false;
        pathN = 0;
        leashOn = false;
    }

    private static final Color RANGE = new Color(255, 210, 90, 90), RANGE_TEXT = new Color(255, 220, 120, 200);
    private static String rangeLabel;
    private static int rangeLabelTiles = -1;

    /** Auto combat range ring, centred on the player as drawn this frame (not last tick's position). */
    private static void drawRange(GameCamera cam, PlayerMob me) {
        if (!leashOn || !Config.automation || !Config.fightAuto || !Config.showAutoRange || soloassist.auto.Autonomous.isActive()) return;
        int r = (int) leashR;
        int cx = cam.getDrawX(me.x), cy = cam.getDrawY(me.y);
        necesse.gfx.Renderer.drawCircle(cx, cy, r, Math.max(32, Math.min(128, r / 5)), RANGE, false);
        if (rangeLabelTiles != Config.autoCombatTiles) {
            rangeLabelTiles = Config.autoCombatTiles;
            rangeLabel = "auto combate: " + rangeLabelTiles + " blocos";
        }
        Draw.text(rangeLabel, cx - Draw.textWidth(rangeLabel, 12) / 2, cy - r - 16, 12, RANGE_TEXT);
    }

    /** Hooks.drawWorld (scene coordinates). */
    public static void drawWorld(Ctx c) {
        GameCamera cam = c.camera;
        PlayerMob me = c.me;
        drawRange(cam, me);
        if (!Config.showMoveIntent) return;
        long now = System.nanoTime();
        int mx = InputFake.currentMoveX(), my = InputFake.currentMoveY();
        boolean evade = InputFake.evadeLive();
        int sx = cam.getDrawX(me.x), sy = cam.getDrawY(me.y);

        boolean fresh = now - at < FRESH_NANOS;
        if (!fresh && mx == 0 && my == 0) return;

        if (fresh && hasGoal) {
            // route first (only when it belongs to this goal: reported in the same window)
            if (pathN > 0 && now - pathAt < FRESH_NANOS && !evade) {
                int px = sx, py = sy;
                for (int i = pathIdx; i < pathN; i++) {
                    int qx = cam.getDrawX(PX[i]), qy = cam.getDrawY(PY[i]);
                    Draw.line(px, py, qx, qy, 2f, ROUTE);
                    Draw.circle(qx, qy, 3, ROUTE, true);
                    px = qx;
                    py = qy;
                }
                Draw.line(px, py, cam.getDrawX(goalX), cam.getDrawY(goalY), 1.5f, ROUTE);
            } else {
                Draw.line(sx, sy, cam.getDrawX(goalX), cam.getDrawY(goalY), 1.5f, evade ? EVADE : ROUTE);
            }
            int gx = cam.getDrawX(goalX), gy = cam.getDrawY(goalY);
            Draw.circle(gx, gy, 7, evade ? EVADE : GOAL, false);
            Draw.line(gx - 4, gy, gx + 4, gy, 1.5f, evade ? EVADE : GOAL);
            Draw.line(gx, gy - 4, gx, gy + 4, 1.5f, evade ? EVADE : GOAL);
        }
        if (mx != 0 || my != 0) {
            // arrow of the keys actually held
            float len = 34f, ux = mx, uy = my;
            if (mx != 0 && my != 0) { ux *= 0.7071f; uy *= 0.7071f; }
            int ex = sx + (int) (ux * len), ey = sy + (int) (uy * len);
            Color col = evade ? EVADE : ARROW;
            Draw.line(sx, sy, ex, ey, 3f, col);
            float bx = -ux, by = -uy; // arrow head: two short strokes back from the tip, +-35 degrees
            Draw.line(ex, ey, ex + (int) ((bx * 0.82f - by * 0.57f) * 10), ey + (int) ((by * 0.82f + bx * 0.57f) * 10), 3f, col);
            Draw.line(ex, ey, ex + (int) ((bx * 0.82f + by * 0.57f) * 10), ey + (int) ((by * 0.82f - bx * 0.57f) * 10), 3f, col);
        }
        if (fresh && why != null) {
            String s = who == null ? why : who;
            int tx = sx - Draw.textWidth(s, 12) / 2, ty = sy + 26;
            Draw.text(s, tx + 1, ty + 1, 12, SHADOW);
            Draw.text(s, tx, ty, 12, evade ? EVADE : TEXT);
            int w2 = Draw.textWidth(why, 12);
            Draw.text(why, sx - w2 / 2 + 1, ty + 15, 12, SHADOW);
            Draw.text(why, sx - w2 / 2, ty + 14, 12, TEXT);
        }
    }
}
