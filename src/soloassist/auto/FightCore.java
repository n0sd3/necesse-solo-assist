package soloassist.auto;

import java.awt.Rectangle;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.ai.behaviourTree.leaves.ChaserAINode;
import necesse.inventory.InventoryItem;
import necesse.level.gameObject.GameObject;
import necesse.level.maps.Level;
import soloassist.AimAssist;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Keys;
import soloassist.util.Dir8;

/**
 * The single combat controller: triggerbot, kill aura, auto combat (chase / switch targets), auto kite and auto
 * escape are policies inside ONE decision per tick, all through the InputFake.COMBAT owner (escape goes through the
 * InputFake.evade override layer). Yields to Autonomous and to the hold-key auto attack (Combat.engaged()).
 * API CONTRACT (fixed, other modules compile against it).
 *
 * Movement precedence: escape (evade layer) > dodge (Evade, same layer, escape refreshes after it) > kite > chase.
 * The attack decision is independent of movement. Client thread only.
 */
public final class FightCore {
    private FightCore() {}

    public static final int F_TRIGGER = 0, F_AURA = 1, F_AUTO = 2, F_KITE = 3, F_ESCAPE = 4;

    private static final int K_NONE = 0, K_TRIGGER = 1, K_AURA = 2, K_AUTO = 3;
    private static final long USER_PAUSE_MS = 1000;      // faked movement waits this long after real movement keys
    private static final long MIN_HOLD_MS = 1000;        // auto combat keeps a target at least this long before switching
    private static final long BLACKLIST_MS = 6000;
    private static final int CHASE_GIVE_UP_TICKS = 200;  // 10 s chasing without ever getting in reach
    private static final long STRAFE_FLIP_MS = 3000;
    private static final long ESCAPE_MIN_MS = 800;
    private static final long ESCAPE_MAX_MS = 15000;
    private static final long ESCAPE_COOLDOWN_MS = 1500;
    private static final int ESCAPE_LOOK_TILES = 4;
    private static final int BL = 16;
    /** Auto combat is centred on the player at all times (no start point to return to, no radius to stay in). */
    private static final boolean FOLLOW_PLAYER = true;

    private static int ticks;
    private static boolean holding;          // FightCore claimed the COMBAT owner on the last tick
    private static long lastUserMoveMs;

    // attack
    private static int attackId = -1;
    private static long attackFromMs;
    private static boolean armed;
    private static int armedKind;
    private static Mob armedMob;
    private static int armedX, armedY;

    // auto combat
    private static boolean anchorSet, prevAuto;
    private static float anchorX, anchorY;
    private static Level anchorLevel;
    private static Mob autoTarget;
    private static long autoSince;
    private static int chaseTicks;
    private static long lastHittableMs, nextDrawMs;
    private static int stuckTicks;
    private static float stuckX, stuckY;
    private static final int[] blId = new int[BL];
    private static final long[] blUntil = new long[BL];

    // kite
    private static int strafeSign = 1;
    private static long strafeFlipAt;

    // escape
    private static boolean escaping;
    private static long escStart, escCooldownUntil;
    private static float escMinHp;
    private static int escDir = -1;

    // state strings (rebuilt only when the prefix or target changes)
    private static final String[] state = new String[5];
    private static final String[] statePrefix = new String[5];
    private static final int[] stateId = new int[5];

    // ------------------------------------------------------------------ escape (before Autonomous)

    /** Automation.tick, right after Evade.tick and before Autonomous (so escape acts before Autonomous stops on low HP). */
    public static void escapeTick(Ctx c) {
        if (!Config.fightEscape) {
            stopEscape(0);
            state[F_ESCAPE] = null;
            return;
        }
        PlayerMob me = c.me;
        if (c.client.hasStrictServerAuthority()) { stopEscape(0); state[F_ESCAPE] = "servidor nao permite"; return; }
        if (Act.inMenu(c) || Act.paralyzed(me)) { stopEscape(0); state[F_ESCAPE] = "pausado"; return; }
        if (Keys.userMoving()) { stopEscape(0); state[F_ESCAPE] = "voce no controle"; return; }

        long now = System.currentTimeMillis();
        int max = Math.max(1, me.getMaxHealth());
        float hp = me.getHealth() / (float) max;
        int danger = FightThreats.danger();
        float runPx = Config.escapeTiles * 32f;
        float scan = runPx * 1.5f;

        // danger-weighted direction away from hostiles and on-course threats, plus the closest one
        float fx = 0f, fy = 0f, nearest = Float.MAX_VALUE;
        int near = 0;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m == me || !m.isHostile || m.removed() || !m.isVisible()) continue;
            float dx = me.x - m.x, dy = me.y - m.y;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            if (d > scan) continue;
            if (d < nearest) nearest = d;
            if (d <= runPx) near++;
            float w = (1f + 3f * FightTargets.threatOf(me, m)) / Math.max(d, 16f);
            if (d > 0.5f) { fx += dx / d * w; fy += dy / d * w; }
        }
        int n = FightThreats.count();
        for (int i = 0; i < n; i++) {
            FightThreats.Threat t = FightThreats.get(i);
            if (t == null || !t.onCourse) continue;
            float dx = me.x - t.x, dy = me.y - t.y;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            if (d < nearest) nearest = d;
            near++;
            float w = (2f + Math.min(4f, t.damage / (float) Math.max(1, me.getHealth()) * 4f)) / Math.max(d, 16f);
            if (d > 0.5f) { fx += dx / d * w; fy += dy / d * w; }
        }

        if (!escaping) {
            boolean trigger = near > 0 && (hp < Config.escapeHealth || danger >= Config.escapeDanger);
            if (!trigger || now < escCooldownUntil) {
                state[F_ESCAPE] = now < escCooldownUntil ? "recuperando" : "pronto";
                return;
            }
            escaping = true;
            escStart = now;
            escMinHp = hp;
            escDir = -1;
        } else {
            if (hp < escMinHp) escMinHp = hp;
            boolean far = nearest >= runPx;
            boolean recovering = hp >= escMinHp + 0.02f || hp >= Config.escapeHealth + 0.1f;
            boolean calm = danger < Config.escapeDanger * 0.6f && recovering && hp >= Config.escapeHealth;
            long ran = now - escStart;
            if ((ran >= ESCAPE_MIN_MS && (far || near == 0 || calm)) || ran >= ESCAPE_MAX_MS) {
                stopEscape(ESCAPE_COOLDOWN_MS);
                state[F_ESCAPE] = far || near == 0 ? "a salvo" : "perigo baixo";
                return;
            }
        }
        if (fx * fx + fy * fy < 1e-9f) { state[F_ESCAPE] = "fugindo (sem direcao)"; return; }
        int dir = bestDir(c.level, me, fx, fy, ESCAPE_LOOK_TILES, -0.2f, escDir, true);
        if (dir < 0) { state[F_ESCAPE] = "encurralado"; return; }
        escDir = dir;
        InputFake.evade(Dir8.DX[dir], Dir8.DY[dir]);
        state[F_ESCAPE] = hp < Config.escapeHealth ? "fugindo (vida baixa)" : "fugindo (perigo alto)";
        MoveIntent.dir("Fuga", me, Dir8.DX[dir], Dir8.DY[dir], ESCAPE_LOOK_TILES * 32f, state[F_ESCAPE]);
    }

    private static void stopEscape(long cooldown) {
        if (escaping && cooldown > 0) escCooldownUntil = System.currentTimeMillis() + cooldown;
        escaping = false;
        escDir = -1;
    }

    // ------------------------------------------------------------------ main decision

    /** Automation.tick, after Gather/Combat, under the same menu / paralysed gate. */
    public static void tick(Ctx c) {
        ticks++;
        armed = false;
        boolean any = Config.fightTrigger || Config.fightAura || Config.fightAuto || Config.fightKite;
        if (!Config.fightAuto) { autoTarget = null; anchorSet = false; anchorLevel = null; }
        prevAutoUpdate(c);
        if (!any || Autonomous.isActive()) {
            idle();
            clearStates(any ? "modo autonomo ativo" : null);
            return;
        }
        PlayerMob me = c.me;
        long now = System.currentTimeMillis();
        if (Keys.userMoving()) lastUserMoveMs = now;
        boolean strict = c.client.hasStrictServerAuthority();
        boolean canMove = !strict && now - lastUserMoveMs > USER_PAUSE_MS;
        boolean userClick = Keys.userClicking();
        boolean weapon = Combat.holdingWeapon(c);
        InventoryItem held = Act.heldItem(me);
        boolean boomerangOut = Combat.inFlight(me, held);

        // ---- auto combat target bookkeeping
        if (Config.fightAuto) updateAutoTarget(c, now);

        // ---- auto combat draws a weapon by itself: with a target, or an enemy about to come into range
        if (Config.fightAuto && !weapon && !userClick && !me.hotbarLocked && now >= nextDrawMs
                && (autoTarget != null || FightTargets.hostilesNear(c, Config.autoCombatTiles * 48f) > 0)) {
            nextDrawMs = now + 500; // one try per half second (a swap is refused mid-swing; the hotbar may hold none)
            int slot = Combat.bestWeaponSlot(c);
            boolean swapped = false;
            if (slot == -1) setState(F_AUTO, "sem arma na barra de atalhos", null);
            // range rule on: the weapon of the right range for this target; off: the highest DPS one
            else if (Config.autoBestWeapon && autoTarget != null) swapped = Combat.autoWeaponContext(c, autoTarget, true, InputFake.COMBAT);
            else swapped = Act.selectHotbar(me, slot);
            if (!Combat.holdingWeapon(c) && slot != -1) swapped = Act.selectHotbar(me, slot); // the range rule found none: strongest one
            if (swapped) {
                weapon = Combat.holdingWeapon(c);
                held = Act.heldItem(me);
                boomerangOut = Combat.inFlight(me, held);
                attackFromMs = Math.max(attackFromMs, now + 50); // the swap reaches the server before the first swing
            }
        }

        // ---- pick ONE attack target: trigger (cursor) > aura > auto combat
        Mob atk = null;
        int kind = K_NONE;
        int cx = c.camera.getMouseLevelPosX(), cy = c.camera.getMouseLevelPosY();

        if (Config.fightTrigger) {
            if (Config.triggerNeedKey && !Keys.aimHeld()) setState(F_TRIGGER, "esperando a tecla", null);
            else if (c.game.formManager.isMouseOver()) setState(F_TRIGGER, "cursor na interface", null);
            else {
                Mob m = underCursor(me, cx, cy);
                if (m == null) setState(F_TRIGGER, "sem alvo", null);
                else if (!Combat.inRawReach(me, m)) setState(F_TRIGGER, "fora do alcance", m);
                else if (Config.avoidNpcFire && Combat.npcInLine(me, m) != null) setState(F_TRIGGER, "NPC na frente de ", m);
                else if (!Combat.inReach(me, m)) setState(F_TRIGGER, "sem linha de tiro", m);
                else { atk = m; kind = K_TRIGGER; setState(F_TRIGGER, "atacando ", m); }
            }
        } else state[F_TRIGGER] = null;

        if (Config.fightAura) {
            if (Config.auraNeedKey && !Keys.aimHeld()) setState(F_AURA, "esperando a tecla", null);
            else {
                float range = Config.auraRange > 0 ? Config.auraRange : Combat.weaponReach(c);
                Mob m = null;
                Mob lock = AimAssist.lockedMob();
                if (lock != null && !lock.removed() && Combat.edgeDistance(me, lock) <= range) m = lock;
                if (m == null && range > 0) m = FightTargets.best(c, range, Config.auraPriority, true);
                // auto combat on: the aura hits what auto combat is fighting when that one can be hit right now
                if (Config.fightAuto && autoTarget != null && hittableNow(me, autoTarget)
                        && Combat.edgeDistance(me, autoTarget) <= range) m = autoTarget;
                if (m == null) setState(F_AURA, "sem alvo", null);
                else if (!Combat.inRawReach(me, m)) setState(F_AURA, "fora do alcance", m);
                else if (Config.avoidNpcFire && Combat.npcInLine(me, m) != null) setState(F_AURA, "NPC na frente de ", m);
                else if (!Combat.inReach(me, m)) setState(F_AURA, "sem linha de tiro", m);
                else {
                    if (atk == null) { atk = m; kind = K_AURA; }
                    setState(F_AURA, atk == m ? "atacando " : "alvo ", m);
                }
            }
        } else state[F_AURA] = null;

        if (Config.fightAuto && autoTarget != null && atk == null) { atk = autoTarget; kind = K_AUTO; }

        // ---- attack (independent of movement)
        boolean acting = false;
        if (atk != null && weapon && !userClick) {
            int id = atk.getUniqueID();
            if (id != attackId) {
                attackId = id;
                attackFromMs = now + Combat.reactionMs(me) + (kind == K_TRIGGER ? Config.triggerDelayMs : 0);
            }
            if (kind == K_AUTO && Config.autoBestWeapon && Combat.autoWeaponContext(c, atk, true, InputFake.COMBAT)) {
                attackFromMs = Math.max(attackFromMs, now + 50); // the swap reaches the server before the first swing
                acting = true;
            } else if (boomerangOut) {
                acting = InputFake.mouse1(InputFake.COMBAT, false);
            } else if (now < attackFromMs) {
                if (kind != K_AUTO || Combat.inReach(me, atk)) acting = InputFake.mouse1(InputFake.COMBAT, false);
            } else {
                boolean ok = kind == K_TRIGGER ? Combat.attackPoint(c, InputFake.COMBAT, cx, cy)
                        : Combat.attack(c, InputFake.COMBAT, atk);
                if (ok) {
                    acting = true;
                    armed = true;
                    armedKind = kind;
                    armedMob = atk;
                    armedX = cx;
                    armedY = cy;
                } else if (holding) InputFake.mouse1(InputFake.COMBAT, false);
            }
        } else {
            if (atk == null) attackId = -1;
            if (holding) { InputFake.mouse1(InputFake.COMBAT, false); InputFake.clearAim(InputFake.COMBAT); }
        }

        // ---- movement: escape (evade layer) > dodge (evade layer) > kite > chase
        boolean moved = false;
        int mdx = 0, mdy = 0;
        boolean pathed = false;
        boolean wantMove = Config.fightKite || Config.fightAuto;
        if (wantMove && (escaping || strict || !canMove)) {
            String why = escaping ? "fuga no controle" : (strict ? "servidor nao permite" : "voce no controle");
            if (Config.fightKite) setState(F_KITE, why, null);
            if (Config.fightAuto) setState(F_AUTO, why, null);
        } else if (wantMove) {
            boolean kiteDone = false;
            kiteRetreating = false;
            if (Config.fightKite) {
                Mob ref = (atk != null && kind != K_TRIGGER) ? atk : autoTarget;
                int band = Math.max(Config.kiteMaxTiles, Config.kiteMinTiles + 1) * 32;
                if (ref == null) ref = Act.nearestHostile(me, band + 96, false);
                if (!Combat.holdingRanged(c)) setState(F_KITE, "arma corpo a corpo", null);
                else if (ref == null) setState(F_KITE, "sem alvo", null);
                else {
                    double edge = Combat.edgeDistance(me, ref);
                    int minPx = Config.kiteMinTiles * 32;
                    float tx = ref.x - me.x, ty = ref.y - me.y;
                    kiteRetreating = edge < minPx;
                    if (edge < minPx) {
                        int d = bestDir(c.level, me, -tx, -ty, 2, 0f, -1, Config.fightAuto);
                        if (d >= 0) {
                            mdx = Dir8.DX[d]; mdy = Dir8.DY[d]; moved = true;
                            setState(F_KITE, "recuando de ", ref);
                            MoveIntent.dir("Kite", me, mdx, mdy, 64f, state[F_KITE]);
                        }
                        else setState(F_KITE, "encurralado", null);
                        kiteDone = true;
                    } else if (edge > band) {
                        if (Config.fightAuto && ref == autoTarget) {
                            setState(F_KITE, "aproximando", null); // the chase below walks there
                        } else {
                            setState(F_KITE, "longe", null);
                            kiteDone = true;
                        }
                    } else {
                        kiteDone = true;
                        if (Config.kiteStrafe) {
                            int d = strafeDir(c.level, me, tx, ty, edge, minPx, band, now);
                            if (d >= 0) {
                                mdx = Dir8.DX[d]; mdy = Dir8.DY[d]; moved = true;
                                setState(F_KITE, "circulando ", ref);
                                MoveIntent.dir("Kite", me, mdx, mdy, 48f, state[F_KITE]);
                            }
                            else setState(F_KITE, "na faixa", null);
                        } else setState(F_KITE, "na faixa", null);
                    }
                }
            } else state[F_KITE] = null;

            if (Config.fightAuto) {
                int r = autoMove(c, me, kiteDone, now);
                if (r == MV_PATH) pathed = true;
                else if (r == MV_KEYS) { mdx = autoDx; mdy = autoDy; moved = true; }
                else if (r == MV_STOP && !moved) { mdx = 0; mdy = 0; moved = true; }
            }
        }
        // effective auto combat range: enemies whose edge is inside this circle around the player are noticed
        MoveIntent.leash(Config.fightAuto && Config.showAutoRange, me.x, me.y, Config.autoCombatTiles * 32f);
        if (!Config.fightKite) state[F_KITE] = null;
        if (!Config.fightAuto) state[F_AUTO] = null;

        // ---- commit: one owner, refreshed every tick while acting, released when idle
        if (pathed) {
            holding = true;
        } else if (moved) {
            holding = InputFake.move(InputFake.COMBAT, mdx, mdy);
        } else if (acting) {
            InputFake.move(InputFake.COMBAT, 0, 0);
            holding = true;
        } else {
            idle();
        }
        if (!holding) armed = false;
    }

    // ------------------------------------------------------------------ frame

    /** Every drawn frame (Hooks.drawWorld), zero-latency swings like Combat.frame. */
    public static void frame(Ctx c) {
        if (!armed || armedMob == null || InputFake.owner() != InputFake.COMBAT) return;
        PlayerMob me = c.me;
        if (!Act.readyToAttack(me) || Combat.engaged() || Autonomous.isActive() || Keys.userClicking()) return;
        if (System.currentTimeMillis() < attackFromMs || Act.inMenu(c) || !Act.canAct(c)) return;
        if (armedMob.removed()) { armed = false; return; }
        if (armedKind == K_TRIGGER) Combat.attackPoint(c, InputFake.COMBAT, armedX, armedY);
        else Combat.attack(c, InputFake.COMBAT, armedMob);
    }

    /** Auto combat leash centre = where the player stands now. */
    public static void anchorHere(Ctx c) {
        if (c == null || c.me == null) return;
        anchorX = c.me.x;
        anchorY = c.me.y;
        anchorLevel = c.level;
        anchorSet = true;
        autoTarget = null;
        chaseTicks = 0;
    }

    /** pt-BR one-line state per feature for the indicators, null when the feature is off. */
    public static String state(int feature) {
        if (feature < 0 || feature >= state.length) return null;
        switch (feature) {
            case F_TRIGGER: if (!Config.fightTrigger) return null; break;
            case F_AURA: if (!Config.fightAura) return null; break;
            case F_AUTO: if (!Config.fightAuto) return null; break;
            case F_KITE: if (!Config.fightKite) return null; break;
            default: if (!Config.fightEscape) return null; break;
        }
        return state[feature];
    }

    /** True while escape is driving movement. */
    public static boolean escaping() { return escaping; }

    public static void onLeftWorld() {
        if (holding) InputFake.release(InputFake.COMBAT);
        ticks = 0;
        holding = false;
        lastUserMoveMs = 0;
        attackId = -1;
        attackFromMs = 0;
        armed = false;
        armedKind = K_NONE;
        armedMob = null;
        anchorSet = false;
        prevAuto = false;
        anchorLevel = null;
        autoTarget = null;
        autoSince = 0;
        chaseTicks = 0;
        lastHittableMs = 0;
        nextDrawMs = 0;
        stuckTicks = 0;
        edgeWait = 0;
        returning = false;
        kiteRetreating = false;
        npcShownId = Integer.MIN_VALUE;
        Combat.clearNpcCache();
        autoDx = 0;
        autoDy = 0;
        MoveIntent.leash(false, 0, 0, 0);
        for (int i = 0; i < BL; i++) { blId[i] = -1; blUntil[i] = 0; }
        strafeSign = 1;
        strafeFlipAt = 0;
        escaping = false;
        escStart = 0;
        escCooldownUntil = 0;
        escMinHp = 0;
        escDir = -1;
        for (int i = 0; i < state.length; i++) { state[i] = null; statePrefix[i] = null; stateId[i] = 0; }
        Autonomous.resetOwnerPath();
    }

    // ------------------------------------------------------------------ internals

    /**
     * Another user of the COMBAT owner (the hold-key auto attack) or an autonomous mode takes over: stop the keys this
     * controller was holding so they do not keep walking under the other owner.
     */
    public static void yieldInput() {
        if (holding) {
            InputFake.move(InputFake.COMBAT, 0, 0);
            InputFake.mouse1(InputFake.COMBAT, false);
            InputFake.clearAim(InputFake.COMBAT);
        }
        holding = false;
        armed = false;
    }

    private static void idle() {
        if (holding) InputFake.release(InputFake.COMBAT);
        holding = false;
        armed = false;
    }

    private static void clearStates(String why) {
        for (int i = 0; i < F_ESCAPE; i++) state[i] = why;
    }

    private static void prevAutoUpdate(Ctx c) {
        if (Config.fightAuto && (!prevAuto || !anchorSet || anchorLevel != c.level)) anchorHere(c);
        if (Config.fightAuto && FOLLOW_PLAYER && c.me != null) { anchorX = c.me.x; anchorY = c.me.y; } // centre = player
        prevAuto = Config.fightAuto;
    }

    /** "prefix" or "prefix + mob name", rebuilt only when either changes (no string building per tick). */
    private static void setState(int f, String prefix, Mob m) {
        int id = m == null ? Integer.MIN_VALUE : m.getUniqueID();
        if (prefix == statePrefix[f] && id == stateId[f] && state[f] != null) return;
        statePrefix[f] = prefix;
        stateId[f] = id;
        if (m == null) { state[f] = prefix; return; }
        String name;
        try { name = m.getDisplayName(); } catch (Throwable t) { name = "?"; }
        state[f] = prefix.endsWith(" ") ? prefix + name : prefix + " " + name;
    }

    private static boolean targetable(PlayerMob me, Mob m) {
        return m != null && m != me && !m.removed() && m.isHostile && m.isVisible() && m.getLevel() == me.getLevel()
                && m.canBeTargeted(me, me.getNetworkClient());
    }

    /** Hostile whose select box (or hit box) contains the cursor; the smallest box wins when several overlap. */
    private static Mob underCursor(PlayerMob me, int cx, int cy) {
        Mob best = null;
        long bestArea = Long.MAX_VALUE;
        Mob mount = me.getMount();
        for (Mob m : me.getLevel().entityManager.mobs) {
            if (m == null || m == mount || !m.isHostile || m.removed() || !m.isVisible()) continue;
            Rectangle r = m.getSelectBox();
            if (r == null || !r.contains(cx, cy)) {
                r = m.getHitBox();
                if (r == null || !r.contains(cx, cy)) continue;
            }
            long area = (long) r.width * r.height;
            if (area >= bestArea) continue;
            if (!m.canBeTargeted(me, me.getNetworkClient())) continue;
            best = m;
            bestArea = area;
        }
        return best;
    }

    // ---- auto combat

    private static int autoMode() {
        int mode = Config.aimPriority;
        return mode == FightTargets.CURSOR ? FightTargets.PLAYER : mode;
    }

    /**
     * Auto combat target. Only enemies the player may actually fight count: inside the radius around the start point
     * (not just near it), within autoCombatTiles, visible and not given up on. Among them, ones that can be hit right
     * now (in reach, clear shot) win over ones that need walking, and ones in sight over ones behind walls; the
     * priority mode decides inside each group. The current target is kept unless it becomes invalid, stays
     * unhittable while another is hittable, or a clearly better one shows up (25 % margin, held at least 1 s).
     */
    private static void updateAutoTarget(Ctx c, long now) {
        PlayerMob me = c.me;
        float range = Config.autoCombatTiles * 32f;
        Mob t = autoTarget;
        if (t != null && (!targetable(me, t) || blacklisted(t.getUniqueID(), now) || !inLeash(t.x, t.y, 48f)
                || Combat.edgeDistance(me, t) > range * 1.5f)) {
            t = null;
        }
        if (t != null && hittableNow(me, t)) lastHittableMs = now;
        boolean rescan = t == null || (ticks % Math.max(2, Reaction.scanTicks()) == 0 && now - autoSince >= MIN_HOLD_MS
                && (Config.autoSwitchTarget || now - lastHittableMs > 1500));
        if (rescan) {
            int mode = autoMode();
            float cx = c.camera.getMouseLevelPosX(), cy = c.camera.getMouseLevelPosY();
            Mob cand = scanAuto(c, range, mode, cx, cy, now);
            if (t == null) t = cand;
            else if (cand != null && cand != t) {
                double cur = autoScore(mode, me, t, cx, cy), nw = autoScore(mode, me, cand, cx, cy);
                boolean stuckOnCur = now - lastHittableMs > 1500 && hittableNow(me, cand);
                double margin = Math.max(Math.abs(cur) * 0.25, 1e-3);
                if (stuckOnCur || (Config.autoSwitchTarget && nw < cur - margin)) t = cand;
            }
        }
        if (t != autoTarget) {
            edgeWait = 0;
            autoTarget = t;
            autoSince = now;
            lastHittableMs = now;
            chaseTicks = 0;
            stuckTicks = 0;
            stuckX = me.x;
            stuckY = me.y;
        }
    }

    /** Hit-now and in-sight groups first (big offsets), the priority mode inside each group. */
    private static double autoScore(int mode, PlayerMob me, Mob m, float cx, float cy) {
        double s = FightTargets.score(mode, me, m, cx, cy);
        if (Config.bossFocus && m.isBoss()) s -= 4e9;
        if (!hittableNow(me, m)) s += Combat.edgeDistance(me, m) <= LOS_PROBE_PX && ChaserAINode.hasLineOfSightToTarget(me, m) ? 1e9 : 2e9;
        return s;
    }

    private static Mob scanAuto(Ctx c, float range, int mode, float cx, float cy, long now) {
        PlayerMob me = c.me;
        Mob best = null;
        double bestScore = Double.MAX_VALUE, bestEdge = Double.MAX_VALUE;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null || m == me || !m.isHostile || m.removed() || !m.isVisible()) continue;
            double edge = Combat.edgeDistance(me, m);
            if (edge > range) continue;
            if (!inLeash(m.x, m.y, 0f)) continue;
            if (blacklisted(m.getUniqueID(), now)) continue;
            if (!m.canBeTargeted(me, me.getNetworkClient())) continue;
            double s = autoScore(mode, me, m, cx, cy);
            if (s < bestScore || (s == bestScore && edge < bestEdge)) {
                best = m;
                bestScore = s;
                bestEdge = edge;
            }
        }
        return best;
    }

    /** inReach already includes the clear-shot test (walls, NPCs). */
    private static boolean hittableNow(PlayerMob me, Mob m) {
        return Combat.inReach(me, m);
    }

    // ---- auto combat movement

    private static final int MV_NONE = 0, MV_PATH = 1, MV_KEYS = 2, MV_STOP = 3;
    private static final int STUCK_TICKS = 30;            // 1.5 s walking without getting 16 px anywhere
    private static final float STUCK_PX = 16f;
    private static int autoDx, autoDy;
    private static final float LOS_PROBE_PX = 640f;      // line-of-sight ranking only for candidates this close
    private static int edgeWait;
    private static boolean returning, kiteRetreating;
    private static int npcShownId = Integer.MIN_VALUE;
    private static String npcShownPrefix = "contornando NPC para acertar ";

    /**
     * One movement decision for auto combat (kite, when on, already handled too-close / in-band with a ranged weapon).
     * Order: back inside the radius > reposition around an NPC in the line > hold when the target can be hit >
     * walk towards it (never past the radius edge) > back to the start point when there is nothing to fight.
     */
    private static int autoMove(Ctx c, PlayerMob me, boolean kiteDone, long now) {
        // pushed out by a dodge / escape / knockback: come back first
        if (!inLeash(me.x, me.y, 32f)) {
            setState(F_AUTO, "voltando para dentro do raio", null);
            return walk(c, me, anchorX, anchorY, now, null);
        }
        Mob t = autoTarget;
        if (t == null) {
            edgeWait = 0;
            float dx = anchorX - me.x, dy = anchorY - me.y;
            if (anchorSet && dx * dx + dy * dy > 64f * 64f) {
                if (!returning) { returning = true; stuckTicks = 0; stuckX = me.x; stuckY = me.y; }
                setState(F_AUTO, "sem inimigos, voltando ao ponto", null);
                return walk(c, me, anchorX, anchorY, now, null);
            }
            returning = false;
            stuckTicks = 0;
            setState(F_AUTO, "aguardando inimigos", null);
            MoveIntent.hold("Auto combate", state[F_AUTO]);
            return MV_STOP;
        }

        returning = false;
        Rectangle hb = t.getHitBox();
        float tx = hb.x + hb.width / 2f, ty = hb.y + hb.height / 2f;
        boolean ranged = Combat.holdingRanged(c);
        double edge = Combat.edgeDistance(me, t);
        int reach = Combat.weaponReach(c);
        boolean inReach = Combat.inRawReach(me, t); // walls and NPCs are judged separately below
        boolean sight = ChaserAINode.hasLineOfSightToTarget(me, t);
        Mob npc = Config.avoidNpcFire && inReach && sight ? Combat.npcInLine(me, t) : null;
        boolean shot = inReach && sight && npc == null && Combat.clearShot(me, t);

        // kite owns the feet this tick (ranged, in or under its band) unless the shot is blocked: then reposition here
        if (kiteDone && ((sight && npc == null) || kiteRetreating)) { stuckTicks = 0; return MV_NONE; }
        if (npc != null) {
            // someone friendly stands in the line: step sideways (the side away from the NPC) until the line is free
            int d = sidestep(c.level, me, tx - me.x, ty - me.y, npc.x - me.x, npc.y - me.y);
            stuckTicks = 0;
            String who;
            try { who = npc.getDisplayName(); } catch (Throwable e) { who = "NPC"; }
            if (npc.getUniqueID() != npcShownId) { npcShownId = npc.getUniqueID(); npcShownPrefix = "contornando " + who + " para acertar "; }
            setState(F_AUTO, npcShownPrefix, t);
            if (d < 0) { MoveIntent.hold("Auto combate", state[F_AUTO]); return MV_STOP; }
            autoDx = Dir8.DX[d];
            autoDy = Dir8.DY[d];
            MoveIntent.dir("Auto combate", me, autoDx, autoDy, 48f, state[F_AUTO]);
            return MV_KEYS;
        }
        // close enough: ranged holds as soon as the shot is clear, melee closes in to most of its reach
        boolean hold = shot && (ranged || edge <= Math.max(reach * 0.7, 20));
        if (hold) {
            chaseTicks = 0;
            stuckTicks = 0;
            setState(F_AUTO, "atacando ", t);
            MoveIntent.hold("Auto combate", state[F_AUTO]);
            return MV_STOP;
        }
        // walk towards it, but never past the radius edge: the goal is clamped onto the circle
        float gx = tx, gy = ty;
        boolean clamped = false;
        if (!inLeash(gx, gy, -24f)) {
            float ax = gx - anchorX, ay = gy - anchorY;
            float len = (float) Math.sqrt(ax * ax + ay * ay);
            float rr = Math.max(16f, Config.autoCombatLeash * 32f - 24f);
            if (len > 1f) { gx = anchorX + ax / len * rr; gy = anchorY + ay / len * rr; clamped = true; }
        }
        if (clamped) {
            float dx = gx - me.x, dy = gy - me.y;
            if (dx * dx + dy * dy <= 24f * 24f) {
                // at the edge and still not able to hit it: wait 2 s, then try another one
                if (++edgeWait > 40) { dropUnreachable(t, now); setState(F_AUTO, "alvo fora do raio", null); }
                else setState(F_AUTO, "no limite do raio, esperando ", t);
                MoveIntent.hold("Auto combate", state[F_AUTO]);
                return MV_STOP;
            }
        }
        edgeWait = 0;
        if (++chaseTicks > CHASE_GIVE_UP_TICKS) {
            dropUnreachable(t, now);
            setState(F_AUTO, "desisti: nao alcancei", null);
            return MV_STOP;
        }
        setState(F_AUTO, clamped ? "indo ate a borda do raio, alvo " : (sight ? "indo ate " : "procurando caminho ate "), t);
        return walk(c, me, gx, gy, now, t);
    }

    /** Walks with the COMBAT owner; no route or no progress for 1.5 s gives up on the target (when there is one). */
    private static int walk(Ctx c, PlayerMob me, float x, float y, long now, Mob target) {
        String why = state[F_AUTO];
        MoveIntent.set("Auto combate", x, y, why);
        if (!Autonomous.walkTo(c, InputFake.COMBAT, x, y, Autonomous.NEAR_TILE)) {
            if (target != null) dropUnreachable(target, now);
            setState(F_AUTO, target != null ? "sem caminho ate o alvo" : "sem caminho de volta", null);
            MoveIntent.hold("Auto combate", state[F_AUTO]);
            return MV_STOP;
        }
        float dx = me.x - stuckX, dy = me.y - stuckY;
        if (dx * dx + dy * dy >= STUCK_PX * STUCK_PX) { stuckX = me.x; stuckY = me.y; stuckTicks = 0; }
        else if (++stuckTicks > STUCK_TICKS) {
            stuckTicks = 0;
            Autonomous.resetOwnerPath(); // the route is stale: plan again next tick
            if (target != null) { dropUnreachable(target, now); setState(F_AUTO, "preso, trocando de alvo", null); }
            else setState(F_AUTO, "preso, tentando outro caminho", null);
        }
        return MV_PATH;
    }

    /** Perpendicular to the shot line, on the side away from the NPC; -1 when both sides are walls. */
    private static int sidestep(Level level, PlayerMob me, float tx, float ty, float nx, float ny) {
        float px = -ty, py = tx;                     // one perpendicular
        if (px * nx + py * ny > 0f) { px = -px; py = -py; } // away from the NPC
        int d = Dir8.of(px, py);
        if (d >= 0 && clearance(level, me, d, 1) > 0 && inLeash(me.x + Dir8.DX[d] * 32f, me.y + Dir8.DY[d] * 32f, 0f)) return d;
        d = Dir8.of(-px, -py);
        if (d >= 0 && clearance(level, me, d, 1) > 0 && inLeash(me.x + Dir8.DX[d] * 32f, me.y + Dir8.DY[d] * 32f, 0f)) return d;
        return -1;
    }

    private static boolean blacklisted(int id, long now) {
        for (int i = 0; i < BL; i++) if (blId[i] == id && now < blUntil[i]) return true;
        return false;
    }

    private static void dropUnreachable(Mob m, long now) {
        int slot = 0;
        long oldest = Long.MAX_VALUE;
        for (int i = 0; i < BL; i++) {
            if (blId[i] == m.getUniqueID() || now >= blUntil[i]) { slot = i; break; }
            if (blUntil[i] < oldest) { oldest = blUntil[i]; slot = i; }
        }
        blId[slot] = m.getUniqueID();
        blUntil[slot] = now + BLACKLIST_MS;
        if (autoTarget == m) autoTarget = null;
        chaseTicks = 0;
        attackId = -1;
    }

    /**
     * Auto combat has no fixed point: its centre is always the player (see prevAutoUpdate), so there is no radius to
     * stay inside and this is always true. Kept so the movement code reads the same if a leash ever comes back.
     */
    private static boolean inLeash(float x, float y, float slack) {
        if (FOLLOW_PLAYER || !Config.fightAuto || !anchorSet) return true;
        float r = Config.autoCombatLeash * 32f + slack;
        float dx = x - anchorX, dy = y - anchorY;
        return dx * dx + dy * dy <= r * r;
    }

    // ---- movement helpers (tile checks only: no allocation)

    private static boolean solidAt(Level level, float x, float y) {
        int tx = (int) Math.floor(x / 32f), ty = (int) Math.floor(y / 32f);
        if (level.isSolidTile(tx, ty)) return true;
        GameObject o = level.getObject(tx, ty);
        return o != null && o.isSolid(level, tx, ty);
    }

    /** Free tiles straight ahead in direction d (0..look); a diagonal also needs both side tiles of its first step free. */
    private static int clearance(Level level, PlayerMob me, int d, int look) {
        int dx = Dir8.DX[d], dy = Dir8.DY[d];
        if (dx != 0 && dy != 0 && (solidAt(level, me.x + dx * 32f, me.y) || solidAt(level, me.x, me.y + dy * 32f))) return 0;
        int n = 0;
        for (int k = 1; k <= look; k++) {
            if (solidAt(level, me.x + dx * 32f * k, me.y + dy * 32f * k)) break;
            n++;
        }
        return n;
    }

    /**
     * Of the 8 directions, the one that best follows (fx, fy) with the most room ahead; directions under minCos are
     * skipped, the current one gets a small bonus (no flapping) and, with leash, leaving the auto combat radius is
     * avoided. -1 when every direction is blocked.
     */
    private static int bestDir(Level level, PlayerMob me, float fx, float fy, int look, float minCos, int current, boolean leash) {
        int best = -1;
        float bestScore = -Float.MAX_VALUE;
        for (int d = 0; d < 8; d++) {
            float cos = Dir8.cos(d, fx, fy);
            if (cos < minCos) continue;
            int cl = clearance(level, me, d, look);
            if (cl == 0) continue;
            float s = cos * 2f + cl / (float) look;
            if (d == current) s += 0.3f;
            if (leash && !inLeash(me.x + Dir8.DX[d] * 64f, me.y + Dir8.DY[d] * 64f, 0f)) s -= 3f;
            if (s > bestScore) { bestScore = s; best = d; }
        }
        return best;
    }

    /** Sideways around the target inside the kite band, drifting out near the inner edge and in near the outer one. */
    private static int strafeDir(Level level, PlayerMob me, float tx, float ty, double edge, int minPx, int maxPx, long now) {
        int base = Dir8.of(tx, ty);
        if (base < 0) return -1;
        if (now >= strafeFlipAt) { strafeSign = -strafeSign; strafeFlipAt = now + STRAFE_FLIP_MS; }
        int turn = edge < minPx + 24 ? 3 : (edge > maxPx - 24 ? 1 : 2);
        for (int attempt = 0; attempt < 2; attempt++) {
            int d = Dir8.rot(base, turn * strafeSign);
            if (clearance(level, me, d, 1) > 0 && inLeash(me.x + Dir8.DX[d] * 32f, me.y + Dir8.DY[d] * 32f, 0f)) return d;
            strafeSign = -strafeSign;           // blocked: go round the other way
            strafeFlipAt = now + STRAFE_FLIP_MS;
        }
        return -1;
    }
}
