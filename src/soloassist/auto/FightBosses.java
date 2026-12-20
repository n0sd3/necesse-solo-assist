package soloassist.auto;

import java.awt.Point;
import java.lang.reflect.Field;
import necesse.entity.mobs.GameDamage;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.WormMobBody;
import necesse.entity.mobs.hostile.bosses.ChieftainMob;
import necesse.entity.mobs.hostile.bosses.CryoQueenMob;
import necesse.entity.mobs.hostile.bosses.EvilsProtectorMob;
import necesse.entity.mobs.hostile.bosses.FallenWizardMob;
import necesse.entity.mobs.hostile.bosses.MoonlightDancerMob;
import necesse.entity.mobs.hostile.bosses.MotherSlimeMob;
import necesse.entity.mobs.hostile.bosses.PestWardenHead;
import necesse.entity.mobs.hostile.bosses.QueenSpiderMob;
import necesse.entity.mobs.hostile.bosses.SpiderEmpressMob;
import necesse.entity.mobs.hostile.bosses.SunlightChampionMob;
import necesse.entity.mobs.hostile.bosses.TheCursedCroneMob;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;

/**
 * Boss assist: the nearest boss, its phase (HP bands + per-boss state read by cached reflection) and its current or
 * imminent attack, turned into telegraph zones for FightThreats. Client thread, 20 Hz, gated by Config.bossAssist.
 * API CONTRACT (fixed, other modules compile against it).
 *
 * Clocks (verified in bytecode): QueenSpider launch and MotherSlime jump compare with getLocalTime(); EvilsProtector,
 * Chieftain, SunlightChampion and TheCursedCrone with getTime() (both Entity defaults over WorldEntity).
 */
public final class FightBosses {
    private static final long ANNOUNCE_GAP_MS = 2500;
    private static final float SUPERNOVA_RADIUS = 650f; // SunlightChampionMob$SupernovaStage: SupernovaExplosionEvent(x, y, 650, ...)
    private static final float LAND_RADIUS = 96f;

    private static Mob boss;
    private static int phase, lastPhase, hpPct;
    private static String tag;          // constant strings only
    private static String attack;       // constant strings only
    private static float attackSecs = -1f;
    private static String lastAttack;
    private static Mob lastBoss;
    private static long lastAnnounce;

    // cached reflective fields (protected / private); null = not looked up yet, MISSING = looked up and absent
    private static final Field MISSING;
    static {
        Field f = null;
        try { f = FightBosses.class.getDeclaredField("phase"); } catch (Throwable ignored) {}
        MISSING = f;
    }
    private static Field slimeJumpStart, slimeJumpAnim, slimeTargetX, slimeTargetY;
    private static Field evilsAttack2, evilsLanding, evilsLandingTime, evilsFlying, evilsFlyingUp;
    private static Field chiefAxe, chiefJumpEnd, chiefJumpStart, chiefJumpAnim, chiefCharging, chiefChargeStart,
            chiefChargeDur, chiefChargeX, chiefChargeY;
    private static Field pestHardened, croneState;

    private static long queenLaunchAt = Long.MIN_VALUE;
    private static float queenX, queenY;

    private FightBosses() {}

    /** Called right after FightThreats.tick. */
    public static void tick(Ctx c) {
        if (!Config.bossAssist || c == null || c.me == null || c.level == null) { clearState(); return; }
        PlayerMob me = c.me;
        boss = findBoss(c, me);
        tag = null;
        attack = null;
        attackSecs = -1f;
        if (boss == null) { phase = 0; lastPhase = 0; lastAttack = null; lastBoss = null; return; }
        if (boss != lastBoss) { lastBoss = boss; lastPhase = 0; lastAttack = null; }
        int max = Math.max(1, boss.getMaxHealth());
        hpPct = (int) Math.max(0, Math.min(100, Math.round(boss.getHealth() * 100f / max)));
        phase = hpPct > 66 ? 1 : (hpPct > 33 ? 2 : 3);
        try { perBoss(c, me, boss); } catch (Throwable t) { Hooks.report(27, "chefes estado", t); }
        if (Config.bossAnnounce) announce(c);
    }

    private static Mob findBoss(Ctx c, PlayerMob me) {
        float range = Math.max(400f, Config.espRange * 2f);
        float bestSq = range * range;
        Mob best = null;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m.removed() || !m.isHostile || !m.isBoss() || m instanceof WormMobBody) continue;
            float dx = m.x - me.x, dy = m.y - me.y;
            float sq = dx * dx + dy * dy;
            if (sq < bestSq) { bestSq = sq; best = m; }
        }
        return best;
    }

    private static boolean wantZones() { return Config.dangerTelegraphs || Config.dodgeAreas; }

    private static int dmg(GameDamage d) { return d == null ? 0 : (int) d.damage; }

    private static void setAttack(String name, float secs) { attack = name; attackSecs = secs; }

    private static void zone(float x, float y, float r, float secs, int damage, Mob src, String label) {
        if (wantZones()) FightThreats.addTelegraph(x, y, r, secs, damage, src, label);
    }

    private static void perBoss(Ctx c, PlayerMob me, Mob m) {
        if (m instanceof QueenSpiderMob) {
            QueenSpiderMob q = (QueenSpiderMob) m;
            long now = q.getLocalTime();
            if (q.isJumping) {
                setAttack("pulo", 0f);
                zone(q.jumpEndX, q.jumpEndY, LAND_RADIUS, 0.2f, dmg(QueenSpiderMob.landDamage), m, "pouso");
            } else {
                long end = q.launchStartTime + q.launchAnimationTime;
                if (now < end && now >= q.launchStartTime) {
                    // the zone is where the player stood when the wind-up began, not a spot that follows the player
                    // (a following zone would never be left and the dodge would walk one way for the whole launch)
                    if (queenLaunchAt != q.launchStartTime) { queenLaunchAt = q.launchStartTime; queenX = me.x; queenY = me.y; }
                    float s = (end - now) / 1000f;
                    setAttack("pulo", s);
                    zone(queenX, queenY, LAND_RADIUS, s, dmg(QueenSpiderMob.landDamage), m, "pulo");
                }
            }
        } else if (m instanceof MotherSlimeMob) {
            if (slimeJumpStart == null) {
                slimeJumpStart = field(MotherSlimeMob.class, "jumpStartTime");
                slimeJumpAnim = field(MotherSlimeMob.class, "jumpAnimationTime");
                slimeTargetX = field(MotherSlimeMob.class, "jumpTargetX");
                slimeTargetY = field(MotherSlimeMob.class, "jumpTargetY");
            }
            long start = getLong(slimeJumpStart, m, Long.MIN_VALUE);
            int anim = getInt(slimeJumpAnim, m, 0);
            long now = m.getLocalTime();
            if (start != Long.MIN_VALUE && anim > 0 && now >= start && now < start + anim) {
                float s = (start + anim - now) / 1000f;
                setAttack("pulo", s);
                float tx = getFloat(slimeTargetX, m, me.x), ty = getFloat(slimeTargetY, m, me.y);
                float r = Math.max(LAND_RADIUS, m.getHitBox().width / 2f + 32f);
                zone(tx, ty, r, s, dmg(MotherSlimeMob.quakeDamage), m, "pulo");
            }
        } else if (m instanceof EvilsProtectorMob) {
            if (evilsAttack2 == null) {
                evilsAttack2 = field(EvilsProtectorMob.class, "isAttack2");
                evilsLanding = field(EvilsProtectorMob.class, "isLanding");
                evilsLandingTime = field(EvilsProtectorMob.class, "landingTime");
                evilsFlying = field(EvilsProtectorMob.class, "isFlying");
                evilsFlyingUp = field(EvilsProtectorMob.class, "isFlyingUp");
            }
            long now = m.getTime();
            if (getBool(evilsLanding, m)) {
                long el = now - getLong(evilsLandingTime, m, now);
                if (el >= 0 && el < 2000) { // bytecode: flight ends 2000 ms after landingTime
                    float s = (2000 - el) / 1000f;
                    setAttack("pouso", s);
                    zone(m.x, m.y, LAND_RADIUS, s, dmg(EvilsProtectorMob.landDamage), m, "pouso");
                }
            } else if (getBool(evilsFlyingUp, m)) {
                setAttack("subindo", -1f);
            } else if (getBool(evilsFlying, m)) {
                tag = "voando";
            }
            if (getBool(evilsAttack2, m) && attack == null) setAttack("ataque especial", -1f);
        } else if (m instanceof CryoQueenMob) {
            if (((CryoQueenMob) m).attackingAnimation) setAttack("rajada de gelo", -1f);
        } else if (m instanceof FallenWizardMob) {
            if (!((FallenWizardMob) m).isVisible) { tag = "invisivel"; setAttack("teleporte", -1f); }
        } else if (m instanceof SunlightChampionMob) {
            SunlightChampionMob s = (SunlightChampionMob) m;
            long now = s.getTime();
            if (s.superNovaEndTime > now) {
                float secs = (s.superNovaEndTime - now) / 1000f;
                if (secs < 30f) {
                    setAttack("supernova", secs);
                    zone(s.x, s.y, SUPERNOVA_RADIUS, secs, dmg(SunlightChampionMob.supernovaDamage), m, "supernova");
                }
            }
        } else if (m instanceof ChieftainMob) {
            if (chiefAxe == null) {
                chiefAxe = field(ChieftainMob.class, "attackingWithAxe");
                chiefJumpEnd = field(ChieftainMob.class, "jumpEndPos");
                chiefJumpStart = field(ChieftainMob.class, "jumpStartTime");
                chiefJumpAnim = field(ChieftainMob.class, "jumpAnimationTime");
                chiefCharging = field(ChieftainMob.class, "isChargingUp");
                chiefChargeStart = field(ChieftainMob.class, "chargeStartTime");
                chiefChargeDur = field(ChieftainMob.class, "chargeDuration");
                chiefChargeX = field(ChieftainMob.class, "chargeTargetX");
                chiefChargeY = field(ChieftainMob.class, "chargeTargetY");
            }
            long now = m.getTime();
            long js = getLong(chiefJumpStart, m, Long.MIN_VALUE), ja = getLong(chiefJumpAnim, m, 0);
            Object endPos = get(chiefJumpEnd, m);
            if (js != Long.MIN_VALUE && now >= js && now < js + ja && endPos instanceof Point) {
                float s = (js + ja - now) / 1000f;
                setAttack("pulo", s);
                Point p = (Point) endPos;
                zone(p.x, p.y, LAND_RADIUS, s, 0, m, "pulo");
            } else if (getBool(chiefCharging, m)) {
                long cs = getLong(chiefChargeStart, m, now);
                int cd = getInt(chiefChargeDur, m, 0);
                float s = Math.max(0f, (cs + cd - now) / 1000f);
                setAttack("investida", s);
                zone(getInt(chiefChargeX, m, (int) me.x), getInt(chiefChargeY, m, (int) me.y), 64f, s,
                        dmg(ChieftainMob.dashDamage), m, "investida");
            }
            if (getBool(chiefAxe, m)) { tag = "machado"; if (attack == null) setAttack("machado", -1f); }
        } else if (m instanceof PestWardenHead) {
            if (pestHardened == null) pestHardened = field(PestWardenHead.class, "isHardened");
            if (getBool(pestHardened, m)) { tag = "endurecido"; setAttack("endurecido, nao ataque", -1f); }
        } else if (m instanceof SpiderEmpressMob) {
            SpiderEmpressMob e = (SpiderEmpressMob) m;
            if (e.isRaging) tag = "furia";
            if (e.isAcidBreathing) setAttack("baforada acida", -1f);
        } else if (m instanceof MoonlightDancerMob) {
            if (((MoonlightDancerMob) m).isInvincible) { tag = "invencivel"; setAttack("invencivel, espere", -1f); }
        } else if (m instanceof TheCursedCroneMob) {
            TheCursedCroneMob cr = (TheCursedCroneMob) m;
            if (croneState == null) croneState = field(TheCursedCroneMob.class, "animationState");
            Object st = get(croneState, m);
            if (st instanceof Enum) {
                String nm = ((Enum<?>) st).name();
                long left = cr.animationStateStartTime + cr.animationDuration - cr.getTime();
                float s = cr.animationDuration > 0 && left > 0 ? left / 1000f : -1f;
                if ("ON_GROUND_STUNNED".equals(nm)) { tag = "atordoada"; setAttack("atordoada, ataque", s); }
                else if ("SPIRIT_BEAMS".equals(nm)) setAttack("raios espirituais", s);
                else if ("CHANNEL_SPIRIT_GHOULS".equals(nm)) setAttack("invocando", s);
                else if ("CHANNEL_SHIELD".equals(nm)) { tag = "escudo"; setAttack("escudo", s); }
                else if ("SHIELD_EXPLODE".equals(nm)) setAttack("escudo explodindo", s);
            }
        }
    }

    private static void announce(Ctx c) {
        long now = System.currentTimeMillis();
        boolean phaseChanged = lastPhase != 0 && phase != lastPhase;
        boolean newAttack = attack != null && attack != lastAttack;
        if (lastPhase == 0) lastPhase = phase;
        if ((phaseChanged || newAttack) && now - lastAnnounce >= ANNOUNCE_GAP_MS) {
            lastAnnounce = now;
            if (phaseChanged) Hooks.chat(c, boss.getDisplayName() + ": " + phaseName());
            else Hooks.chat(c, boss.getDisplayName() + ": " + attackHint());
        }
        if (phaseChanged) lastPhase = phase;
        lastAttack = attack; // rising edge only: a held attack is not repeated
    }

    // ---- reflection helpers (every read guarded; misses cached as MISSING) ----

    private static Field field(Class<?> k, String name) {
        try {
            Field f = k.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable t) { return MISSING; }
    }

    private static Object get(Field f, Object o) {
        if (f == null || f == MISSING) return null;
        try { return f.get(o); } catch (Throwable t) { return null; }
    }

    private static boolean getBool(Field f, Object o) {
        if (f == null || f == MISSING) return false;
        try { return f.getBoolean(o); } catch (Throwable t) { return false; }
    }

    private static long getLong(Field f, Object o, long def) {
        if (f == null || f == MISSING) return def;
        try { return f.getLong(o); } catch (Throwable t) { return def; }
    }

    private static int getInt(Field f, Object o, int def) {
        if (f == null || f == MISSING) return def;
        try { return f.getInt(o); } catch (Throwable t) { return def; }
    }

    private static float getFloat(Field f, Object o, float def) {
        if (f == null || f == MISSING) return def;
        try { return f.getFloat(o); } catch (Throwable t) { return def; }
    }

    private static void clearState() {
        boss = null; phase = 0; lastPhase = 0; tag = null; attack = null; attackSecs = -1f; lastAttack = null; lastBoss = null;
    }

    /** Nearest tracked boss (null when none / bossAssist off). */
    public static Mob boss() { return boss; }

    /** 1-based phase, 0 when no boss. */
    public static int phase() { return boss == null ? 0 : phase; }

    /** e.g. "Fase 2 (furia)" or null. */
    public static String phaseName() {
        if (boss == null) return null;
        return "Fase " + phase + " (" + hpPct + "%" + (tag == null ? "" : ", " + tag) + ")";
    }

    /** Current / imminent attack in pt-BR, e.g. "pulo em 0.6 s", or null. */
    public static String attackHint() {
        String a = attack;
        if (boss == null || a == null) return null;
        float s = attackSecs;
        return s > 0.05f ? a + " em " + String.format("%.1f", s) + " s" : a;
    }

    public static void onLeftWorld() {
        queenLaunchAt = Long.MIN_VALUE;
        clearState();
        hpPct = 0;
        lastAnnounce = 0;
        slimeJumpStart = slimeJumpAnim = slimeTargetX = slimeTargetY = null;
        evilsAttack2 = evilsLanding = evilsLandingTime = evilsFlying = evilsFlyingUp = null;
        chiefAxe = chiefJumpEnd = chiefJumpStart = chiefJumpAnim = chiefCharging = chiefChargeStart = chiefChargeDur = chiefChargeX = chiefChargeY = null;
        pestHardened = croneState = null;
    }
}
