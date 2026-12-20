package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import java.util.IdentityHashMap;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.gfx.camera.GameCamera;
import soloassist.auto.FightBosses;
import soloassist.auto.FightTargets;
import soloassist.auto.FightThreats;

/**
 * Combat visuals (scene space): projectile trajectories and impact marks, danger zones and boss telegraphs, combat
 * data next to enemies (HP, distance, armor, resilience, threat), boss phase tag. Reads auto.FightThreats /
 * auto.FightBosses / auto.FightTargets. Static scratch buffers, fixed caps, no per-frame allocation.
 * API CONTRACT (fixed).
 */
public final class FightEsp {
    private static final int MAX_THREATS = 64;
    private static final int MAX_CESP = 20;
    private static final int MAX_SCAN = 256;
    private static final int FONT = 11, LINE = 12;
    private static final long REFRESH_NANOS = 100000000L;
    private static final float MAX_EXTRAP = 0.06f; // s, a bit over one 20 Hz tick

    private static final Color ON_COURSE = new Color(255, 50, 40, 220);
    private static final Color OFF_COURSE = new Color(255, 150, 30, 110);
    private static final Color IMPACT = new Color(255, 230, 60, 230);
    private static final Color ZONE_EDGE = new Color(255, 70, 40, 200);
    private static final Color TEXT = new Color(235, 230, 230, 230);
    private static final Color T_LOW = new Color(120, 220, 120);
    private static final Color T_MID = new Color(240, 200, 60);
    private static final Color T_HIGH = new Color(255, 70, 60);
    private static final Color PHASE = new Color(230, 90, 230);
    private static final int PULSE_LEVELS = 8;
    private static final Color[] PULSE = new Color[PULSE_LEVELS];
    static {
        for (int i = 0; i < PULSE_LEVELS; i++) PULSE[i] = new Color(255, 60, 30, 20 + i * 12);
    }
    /** "0.0s".."5.0s" */
    private static final String[] TENTHS = new String[51];
    static {
        for (int i = 0; i < TENTHS.length; i++) TENTHS[i] = (i / 10) + "." + (i % 10) + "s";
    }

    private static final IdentityHashMap<Color, Color> fades = new IdentityHashMap<Color, Color>();
    private static int fadeFor = 100;

    // snapshot change detection, for smooth projectile extrapolation between ticks
    private static int snapCount = -1;
    private static float snapSum;
    private static long snapNanos;

    // combat ESP: nearest-N selection, refreshed at 10 Hz; text rebuilt only then
    private static final Mob[] scanMob = new Mob[MAX_SCAN];
    private static final float[] scanD = new float[MAX_SCAN];
    private static final Mob[] shown = new Mob[MAX_CESP];
    private static final String[][] lines = new String[MAX_CESP][4];
    private static final Color[][] lineCol = new Color[MAX_CESP][4];
    private static final int[] lineN = new int[MAX_CESP];
    private static int shownN;
    private static long lastRefresh;
    private static final StringBuilder sb = new StringBuilder(48);

    private FightEsp() {}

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

    private static String secs(float t) {
        int i = Math.round(t * 10f);
        if (i < 0) i = 0;
        if (i >= TENTHS.length) i = TENTHS.length - 1;
        return TENTHS[i];
    }

    /** Hooks.drawWorld, independent of Config.esp. */
    public static void drawWorld(Ctx c) {
        PlayerMob me = c.me;
        GameCamera cam = c.camera;
        if (me == null || cam == null || c.level == null) return;
        Rectangle view = cam.getBounds();
        boolean proj = Config.espProjectiles && Config.projTrajectory;
        if (proj || Config.dangerTelegraphs) {
            try {
                drawThreats(cam, view, proj, Config.projImpact);
            } catch (Throwable t) {
                Hooks.report(31, "esp de ameacas", t);
            }
        }
        if (Config.combatEsp) {
            try {
                drawCombat(c, me, cam, view);
            } catch (Throwable t) {
                Hooks.report(31, "esp de combate", t);
            }
        }
    }

    private static void drawThreats(GameCamera cam, Rectangle view, boolean proj, boolean impact) {
        int n = Math.min(MAX_THREATS, FightThreats.count());
        float sum = 0f;
        for (int i = 0; i < n; i++) {
            FightThreats.Threat t = FightThreats.get(i);
            if (t != null) sum += t.x + t.y * 0.5f;
        }
        long now = System.nanoTime();
        if (n != snapCount || sum != snapSum) {
            snapCount = n;
            snapSum = sum;
            snapNanos = now;
        }
        float dt = Math.min(MAX_EXTRAP, (now - snapNanos) / 1e9f);
        int margin = 64;
        for (int i = 0; i < n; i++) {
            FightThreats.Threat t = FightThreats.get(i);
            if (t == null) continue;
            if (t.kind == FightThreats.PROJECTILE) {
                if (!proj) continue;
                float x = t.x + t.vx * dt, y = t.y + t.vy * dt;
                boolean inView = view.contains((int) x, (int) y) || view.contains((int) t.endX, (int) t.endY);
                if (!inView) continue;
                int sx = cam.getDrawX(x), sy = cam.getDrawY(y);
                Draw.line(sx, sy, cam.getDrawX(t.endX), cam.getDrawY(t.endY), t.onCourse ? 2f : 1f,
                        fade(t.onCourse ? ON_COURSE : OFF_COURSE));
                if (impact && t.onCourse && t.tHit >= 0f) {
                    float rt = Math.max(0f, t.tHit - dt);
                    int ix = cam.getDrawX(t.x + t.vx * t.tHit), iy = cam.getDrawY(t.y + t.vy * t.tHit);
                    Color ic = fade(IMPACT);
                    Draw.line(ix - 4, iy - 4, ix + 4, iy + 4, 2f, ic);
                    Draw.line(ix - 4, iy + 4, ix + 4, iy - 4, 2f, ic);
                    Draw.text(secs(rt), ix + 6, iy - 6, FONT, ic);
                }
            } else if (t.kind == FightThreats.TELEGRAPH || t.kind == FightThreats.MELEE) {
                if (!Config.dangerTelegraphs) continue;
                // same test radius as FightThreats.addTelegraph: the zone plus the player's half size
                int r = Math.max(4, (int) (t.radius + (t.kind == FightThreats.TELEGRAPH ? FightThreats.playerHalf() : 0f)));
                if (t.x + r < view.x - margin || t.x - r > view.x + view.width + margin
                        || t.y + r < view.y - margin || t.y - r > view.y + view.height + margin) continue;
                int sx = cam.getDrawX(t.x), sy = cam.getDrawY(t.y);
                float th = t.tHit < 0f ? 2f : t.tHit;
                // pulse frequency 1.5 Hz far away -> 8 Hz at the moment of impact
                float freq = 1.5f + 6.5f * (1f - Math.min(1f, th / 2f));
                double ph = (now % 10000000000L) / 1e9 * freq;
                float wave = (float) (0.5 + 0.5 * Math.sin(ph * Math.PI * 2));
                int lvl = Math.min(PULSE_LEVELS - 1, (int) (wave * PULSE_LEVELS));
                Draw.circle(sx, sy, r, fade(PULSE[lvl]), true);
                Draw.circle(sx, sy, r, fade(ZONE_EDGE), false);
                Color tc = fade(TEXT);
                if (t.label != null) Draw.text(t.label, sx - Draw.textWidth(t.label, FONT) / 2, sy - 6, FONT, tc);
                if (t.tHit >= 0f) {
                    String s = secs(Math.max(0f, t.tHit - dt));
                    Draw.text(s, sx - Draw.textWidth(s, FONT) / 2, sy + 6, FONT, tc);
                }
            }
        }
    }

    private static void drawCombat(Ctx c, PlayerMob me, GameCamera cam, Rectangle view) {
        long now = System.nanoTime();
        if (now - lastRefresh >= REFRESH_NANOS) {
            lastRefresh = now;
            refresh(c, me);
        }
        for (int i = 0; i < shownN; i++) {
            Mob m = shown[i];
            if (m == null || m.removed()) continue;
            if (!view.contains((int) m.x, (int) m.y)) continue;
            int x = cam.getDrawX(m.x) + 18, y = cam.getDrawY(m.y) - 20;
            for (int k = 0; k < lineN[i]; k++) {
                String s = lines[i][k];
                if (s != null) Draw.text(s, x, y + k * LINE, FONT, fade(lineCol[i][k]));
            }
        }
    }

    private static void refresh(Ctx c, PlayerMob me) {
        shownN = 0;
        int want = Math.max(1, Math.min(MAX_CESP, Config.combatEspCount));
        float range = Config.espRange;
        float rangeSq = range * range;
        int n = 0;
        for (Mob m : c.level.entityManager.mobs) {
            if (n >= MAX_SCAN) break;
            if (m == null || m.removed() || !m.isHostile || m.isCritter) continue;
            float dx = m.x - me.x, dy = m.y - me.y, sq = dx * dx + dy * dy;
            if (sq > rangeSq) continue;
            scanMob[n] = m;
            scanD[n] = sq;
            n++;
        }
        // partial selection sort: nearest `want`
        int k = Math.min(want, n);
        for (int i = 0; i < k; i++) {
            int best = i;
            for (int j = i + 1; j < n; j++) if (scanD[j] < scanD[best]) best = j;
            if (best != i) {
                Mob tm = scanMob[i]; scanMob[i] = scanMob[best]; scanMob[best] = tm;
                float td = scanD[i]; scanD[i] = scanD[best]; scanD[best] = td;
            }
        }
        Mob boss = Config.bossAssist ? FightBosses.boss() : null;
        for (int i = 0; i < k; i++) {
            Mob m = scanMob[i];
            shown[i] = m;
            int ln = 0;
            if (Config.cespHp) {
                sb.setLength(0);
                sb.append(Math.max(0, m.getHealth())).append('/').append(m.getMaxHealth());
                float f = m.getHealth() / (float) Math.max(1, m.getMaxHealth());
                lines[i][ln] = sb.toString();
                lineCol[i][ln++] = f > 0.6f ? T_LOW : f > 0.3f ? T_MID : T_HIGH;
            }
            if (Config.cespDist) {
                sb.setLength(0);
                float tiles = (float) Math.sqrt(scanD[i]) / 32f;
                sb.append(Math.round(tiles * 10f) / 10f).append(" blocos");
                lines[i][ln] = sb.toString();
                lineCol[i][ln++] = TEXT;
            }
            if (Config.cespArmor) {
                sb.setLength(0);
                sb.append("Arm ").append(Math.round(m.getArmor()));
                int maxRes = m.getMaxResilience();
                if (maxRes > 0) sb.append("  Res ").append(Math.round(m.getResilience())).append('/').append(maxRes);
                lines[i][ln] = sb.toString();
                lineCol[i][ln++] = TEXT;
            }
            if (Config.cespThreat) {
                float th = FightTargets.threatOf(me, m);
                int pct = Math.round(Math.max(0f, Math.min(1f, th)) * 100f);
                sb.setLength(0);
                sb.append("Ameaca ").append(pct).append('%');
                lines[i][ln] = sb.toString();
                lineCol[i][ln++] = pct >= 60 ? T_HIGH : pct >= 30 ? T_MID : T_LOW;
            }
            if (m == boss && ln < 4) {
                String p = FightBosses.phaseName();
                if (p != null) {
                    lines[i][ln] = p;
                    lineCol[i][ln++] = PHASE;
                }
            }
            lineN[i] = ln;
        }
        for (int i = k; i < n; i++) scanMob[i] = null;
        for (int i = 0; i < k; i++) scanMob[i] = null;
        for (int i = k; i < MAX_CESP; i++) shown[i] = null;
        shownN = k;
    }

    public static void onLeftWorld() {
        for (int i = 0; i < MAX_SCAN; i++) scanMob[i] = null;
        for (int i = 0; i < MAX_CESP; i++) {
            shown[i] = null;
            lineN[i] = 0;
            for (int k = 0; k < 4; k++) { lines[i][k] = null; lineCol[i][k] = null; }
        }
        shownN = 0;
        lastRefresh = 0L;
        snapCount = -1;
        snapSum = 0f;
        snapNanos = 0L;
        fades.clear();
        fadeFor = 100;
    }
}
