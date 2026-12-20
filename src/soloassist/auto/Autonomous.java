package soloassist.auto;

import java.awt.Color;
import java.awt.Point;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.function.BiPredicate;
import necesse.engine.Settings;
import necesse.engine.util.pathfinding.PathResult;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.ai.path.FinalPathPoint;
import necesse.entity.mobs.ai.path.PathOptions;
import necesse.entity.mobs.ai.path.TilePathfinding;
import necesse.entity.pickup.ItemPickupEntity;
import necesse.entity.pickup.PickupEntity;
import necesse.inventory.InventoryItem;
import necesse.inventory.item.toolItem.ToolDamageItem;
import necesse.level.gameObject.GameObject;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;
import soloassist.Keys;
import soloassist.ui.Panels;

/**
 * Autonomous modes: run by themselves after one key press, with a visible indicator, and stop on anything that
 * looks like the player taking over. The start / stop envelope comes first, the per-mode behaviour (step*
 * methods) after it. Client thread only.
 *
 *   MODE_GUARD  - stands still and attacks hostiles that come into reach of the held weapon.
 *   MODE_FISH   - cast, reel, cast again with the rod in hand.
 *   MODE_GATHER - stands still and mines ores / chops trees within tool reach.
 *   MODE_PROTECT- follows the nearest other player and fights hostiles that come near them (like the active guard).
 *   MODE_FARM   - harvests ripe crops inside the leash and plants the matching seed again (see Farm).
 *   MODE_ROAM   - EXPERIMENTAL: walks to ores, trees and dropped items inside a leash radius of the start point.
 */
public final class Autonomous {
    private static final int SLOT = 16;
    private static final long NOTICE_MILLIS = 6000;
    private static final int GRACE_TICKS = 10; // the key that started the mode may still be travelling

    private static volatile int active;        // 0 = none, else Config.MODE_*
    private static Level startLevel;
    private static float startX, startY;
    private static int ticksActive;
    private static String status = "";         // one short line under the mode name
    private static String notice;              // why the last run ended
    private static long noticeAt;

    private Autonomous() {}

    public static boolean isActive() { return active != 0; }

    /** Running mode (Config.MODE_*), 0 when none. */
    public static int mode() { return active; }

    public static String modeName(int mode) {
        switch (mode) {
            case Config.MODE_GUARD: return "Vigia";
            case Config.MODE_FISH: return "Pesca";
            case Config.MODE_GATHER: return "Coleta parada";
            case Config.MODE_ROAM: return "Coleta andando";
            case Config.MODE_PROTECT: return "Protecao";
            case Config.MODE_FARM: return "Fazenda";
            default: return "-";
        }
    }

    /** Level position the current run started at (leash centre). */
    public static float startX() { return startX; }
    public static float startY() { return startY; }

    /** Hotkey: stop the running mode, or start Config.autoMode. */
    public static void toggle(Ctx c) {
        if (isActive()) stop(c, "parado pelo atalho");
        else start(c, Config.autoMode);
    }

    /** @return true when the mode started. Refuses (with a chat line) while the master switch is off. */
    public static boolean start(Ctx c, int mode) {
        if (mode < Config.MODE_GUARD || mode > Config.MODE_FARM) return false;
        if (!Config.automation) {
            Hooks.chat(c, "Ligue a automacao (" + Keys.BINDS[Keys.AUTOMATION].keyName() + ") antes de iniciar um modo autonomo.");
            return false;
        }
        if (!Act.canAct(c) || Act.inMenu(c)) return false;
        if (isActive()) stop(c, null);
        String why = cannotStart(c, mode);
        if (why != null) {
            Hooks.chat(c, "Modo " + modeName(mode) + " nao iniciado: " + why);
            return false;
        }
        startLevel = c.level;
        startX = c.me.x;
        startY = c.me.y;
        ticksActive = 0;
        resetRun();
        status = "";
        notice = null;
        active = mode;
        protectChoose = mode == Config.MODE_PROTECT && Config.protectWho == Config.PROTECT_CLICK;
        if (protectChoose) Hooks.chat(c, "Protecao: clique em um aliado ou criatura para proteger.");
        Hooks.chat(c, "Modo autonomo " + modeName(mode) + " iniciado. " + Keys.BINDS[Keys.AUTONOMOUS].keyName()
                + " ou qualquer movimento para parar.");
        return true;
    }

    /** Stops the running mode and lets go of every faked input. {@code reason} (pt-BR) may be null for silence. */
    public static void stop(Ctx c, String reason) {
        int was = active;
        active = 0;
        boolean ours = InputFake.owner() == InputFake.AUTONOMOUS;
        InputFake.release(InputFake.AUTONOMOUS);
        startLevel = null;
        resetRun();
        if (was == 0) return;
        try {
            // only end attacks this mode started, and never the click the player just used to take over
            if (ours && !soloassist.Keys.userClicking() && c != null && c.me != null) Act.stopAttack(c.me);
        } catch (Throwable t) { Hooks.report(SLOT, "autonomo stop", t); }
        if (reason != null) {
            notice = modeName(was) + " parou: " + reason;
            noticeAt = System.currentTimeMillis();
            Hooks.chat(c, "Modo autonomo " + notice);
        }
    }

    /** Called by Automation.tick at 20 Hz while the master switch is on and the game accepts input. */
    public static void tick(Ctx c) {
        int mode = active;
        if (mode == 0) return;
        ticksActive++;
        frameOk = false;
        PlayerMob me = c.me;
        String why = null;
        if (c.level != startLevel) why = "mudou de area";
        else if (Act.inMenu(c)) why = "menu aberto";
        else if (Settings.hideUI) why = "interface escondida (o indicador nao apareceria)";
        else if (ticksActive > GRACE_TICKS && Keys.userMoving()) why = "voce se moveu";
        else if (ticksActive > GRACE_TICKS && ticksActive > clickGrace && Keys.userClicking()
                && !(mode == Config.MODE_PROTECT && protectChoose)) why = "voce clicou";
        else if (me.getHealthPercent() < Config.autoStopHealth) why = "vida baixa";
        else if (mode != Config.MODE_GUARD && mode != Config.MODE_PROTECT && Config.autoStopHostile
                && Act.nearestHostile(me, Config.autoHostileTiles * 32, false) != null) why = "inimigo por perto";
        if (why != null) { stop(c, why); return; }

        String end;
        switch (mode) {
            case Config.MODE_GUARD: end = stepGuard(c); break;
            case Config.MODE_FISH: end = stepFish(c); break;
            case Config.MODE_GATHER: end = stepGather(c); break;
            case Config.MODE_ROAM: end = stepRoam(c); break;
            case Config.MODE_PROTECT: end = stepProtect(c); break;
            case Config.MODE_FARM: end = Farm.step(c, ticksActive); break;
            default: end = "modo desconhecido"; break;
        }
        if (end != null) stop(c, end);
    }

    /** HUD, every draw: the indicator while a mode runs, and for a few seconds the reason it stopped. */
    public static void drawHud(Ctx c) {
        int mode = active;
        String title, line;
        Color tint = null;
        if (mode != 0) {
            title = "AUTONOMO: " + modeName(mode);
            line = status == null || status.isEmpty() ? "[" + Keys.BINDS[Keys.AUTONOMOUS].keyName() + "] para parar" : status;
        } else if (notice != null && System.currentTimeMillis() - noticeAt < NOTICE_MILLIS) {
            title = "AUTONOMO";
            line = notice;
        } else {
            return;
        }
        int id = Panels.STATUS;
        int big = Panels.s(id, 16), small = Panels.s(id, 12), pad = Panels.s(id, Panels.PAD);
        int w = Math.max(soloassist.Draw.textWidth(title, big), soloassist.Draw.textWidth(line, small)) + pad * 2;
        int h = pad * 2 + big + small + Panels.s(id, 4);
        Panels.Box b = Panels.begin(c, id, w, h, (c.window.getHudWidth() - w) / 2, defaultY(c));
        if (b == null) return;
        // pulse while running so it is hard to miss
        boolean on = mode == 0 || (System.currentTimeMillis() / 500) % 2 == 0;
        b.text(title, b.x + b.pad, b.y + b.pad, big, mode == 0 ? b.dim : (on ? b.warn : b.text));
        b.text(line, b.x + b.pad, b.y + b.pad + big + b.s(4), small, b.text);
    }

    // below the colony alerts when they are showing, so the two centred panels do not stack
    private static int defaultY(Ctx c) {
        int y = c.window.getHudHeight() / 4;
        java.awt.Rectangle col = Panels.bounds(Panels.COLONY);
        return col == null ? y : Math.max(y, col.y + col.height + 8);
    }

    public static void onLeftWorld() {
        active = 0;
        ringMob = null;
        startLevel = null;
        resetRun();
        InputFake.release(InputFake.AUTONOMOUS);
    }

    /** Modes call this to describe what they are doing ("minerando ferro", "esperando peixe"). */
    private static int labelMode = -1;
    private static String labelText = "Modo autonomo";

    /** "Modo Vigia" etc., cached so the movement overlay does not build a string every tick. */
    static String modeLabel() {
        if (labelMode != Config.autoMode) { labelMode = Config.autoMode; labelText = "Modo " + modeName(labelMode); }
        return labelText;
    }

    public static void setStatus(String s) { status = s == null ? "" : s; }

    // ------------------------------------------------------------------ per-mode behaviour

    private static final int A = InputFake.AUTONOMOUS;
    private static final int REACH_SCAN_TILES = 8;   // scan bound for "hittable from here" (Gather filters by real reach)
    private static final int IDLE_STOP_TICKS = 60;   // ~3 s with nothing to do
    private static final int HIT_MAX_TICKS = 400;    // 20 s on one tile = the tool cannot break it
    private static final int BLOCKER_TICKS = 20;     // a fishing blocker must hold for 1 s before it stops the mode
    private static final int PATH_ITERATIONS = 2000;
    private static final int MAX_PATH_FAILS = 8;
    private static final int GOAL_NONE = 0, GOAL_TILE = 1, GOAL_PICKUP = 2;

    // guard
    private static Mob guardTarget;
    private static int guardScanTick;
    private static long guardEngageMs;             // wall clock: the first swing at a new target waits for this
    private static boolean frameOk;                // this tick ended in 'attack the guard target': frame() may swing
    // fish
    private static int blockerTicks;
    // gather + roam: the tile being hit
    private static Point hitTile;
    private static int hitTicks, idleTicks;
    // roam
    private static int goal, goalX, goalY;           // tile coordinates of the goal (pickups: their tile)
    private static ItemPickupEntity goalPickup;
    private static ArrayList<FinalPathPoint> path;
    private static int pathIdx, arriveTicks, stuckCount, probeTick, nextDecideTick, pathFails;
    private static float probeX, probeY, lastX, lastY;
    private static boolean haveLast;
    private static final HashSet<Long> badTiles = new HashSet<Long>();
    private static final HashSet<Integer> badPickups = new HashSet<Integer>();

    /** Forgets everything a run accumulated (also drops entity / level references). */
    private static void resetRun() {
        Farm.reset();
        guardTarget = null;
        guardChaseTicks = 0;
        protectId = -1;
        protectPickTick = 0;
        protectRef = null;
        protectChoose = false;
        prevClick = false;
        clickGrace = 0;
        badMobs.clear();
        guardScanTick = 0;
        guardEngageMs = 0;
        frameOk = false;
        gPath = null;
        gPathFailed = false;
        blockerTicks = 0;
        hitTile = null;
        hitTicks = idleTicks = 0;
        clearGoal();
        stuckCount = pathFails = nextDecideTick = 0;
        haveLast = false;
        badTiles.clear();
        badPickups.clear();
    }

    /** @return pt-BR reason the mode cannot start (wrong item in hand...), or null. */
    private static String cannotStart(Ctx c, int mode) {
        switch (mode) {
            case Config.MODE_GUARD:
            case Config.MODE_PROTECT:
                if (Combat.holdingWeapon(c)) return null;
                if (Config.guardAutoWeapon && Combat.bestWeaponSlot(c) != -1) return null;
                return "segure uma arma";
            case Config.MODE_FISH:
                return Fishing.blocker(c);
            case Config.MODE_ROAM:
                if (c.client.hasStrictServerAuthority()) return "o servidor controla o movimento (autoridade estrita)";
                if (!Config.autoOres && !Config.autoTrees && !Config.autoPickups) return "nenhum alvo ativado no menu";
                if ((Config.autoOres || Config.autoTrees) && !hasTool(c) && !Config.autoPickups) return "sem ferramenta na barra";
                return null;
            case Config.MODE_FARM:
                return Farm.cannotStart(c);
            case Config.MODE_GATHER:
                if (!Config.autoOres && !Config.autoTrees) return "ative minerios ou arvores no menu";
                return hasTool(c) ? null : "segure uma picareta ou um machado";
            default:
                return "modo desconhecido";
        }
    }

    /** Each step returns null to keep going or a pt-BR reason to stop. Use InputFake owner AUTONOMOUS only. */
    private static final String WAIT = "\u0000wait";
    private static int noAmmoTicks;

    /**
     * Shared by Vigia and Protecao: makes sure the hand holds a weapon that can fire. @return null when it does,
     * WAIT when this tick was spent fixing it, or a pt-BR reason to stop.
     */
    private static String weaponGate(Ctx c) {
        PlayerMob me = c.me;
        if (!Combat.holdingWeapon(c)) {
            // the hotbar keys are not a stop condition, so the item in hand can change under us
            int best = Config.guardAutoWeapon ? Combat.bestWeaponSlot(c) : -1;
            if (best == -1) return "sem arma na mao";
            Act.selectHotbar(me, best);
            return WAIT;
        }
        if (!Combat.canUse(me, Act.heldItem(me))) {
            // out of ammo or mana: another weapon, or wait a few seconds for mana, then give up
            int alt = Config.guardAutoWeapon ? Combat.bestWeaponSlot(c) : -1;
            if (alt != -1 && alt != me.getSelectedSlot()) { Act.selectHotbar(me, alt); return WAIT; }
            setStatus("sem municao ou mana");
            InputFake.move(A, 0, 0);
            return ++noAmmoTicks > 100 ? "sem municao ou mana" : WAIT;
        }
        noAmmoTicks = 0;
        return null;
    }

    private static String stepGuard(Ctx c) {
        PlayerMob me = c.me;
        String gate = weaponGate(c);
        if (gate != null) return gate == WAIT ? null : gate;
        if (Config.guardMove) {
            anchorX = startX;
            anchorY = startY;
            anchorLeash = Config.autoLeashTiles * 32f;
            return stepGuardMobile(c, null);
        }
        if (guardTarget != null) {
            if (System.currentTimeMillis() < guardEngageMs) return null;
            if (Combat.autoWeapon(c, guardTarget, Config.guardAutoWeapon, A)) { guardEngageMs = System.currentTimeMillis() + 50; return null; } // let the swap settle
            frameOk = true;
            if (Combat.attack(c, A, guardTarget)) return null;
            frameOk = false;
            guardTarget = null;
            dropAttackInput();
            setStatus("vigiando");
        }
        if (ticksActive < guardScanTick) return null;
        guardScanTick = ticksActive + Reaction.scanTicks();
        int reach = Combat.maxWeaponReach(c, Config.guardAutoWeapon);
        // never walks, so looking further than the weapons reach is pointless; the margin covers big hit boxes
        int range = Config.guardRange > 0 ? Math.min(Config.guardRange, reach + 48) : reach + 48;
        Mob m = Act.nearestHostile(me, range, true);
        if (m == null) {
            setStatus("vigiando");
            return null;
        }
        guardTarget = m;
        guardEngageMs = System.currentTimeMillis() + Combat.reactionMs(me);
        setStatus("atacando " + m.getDisplayName());
        return null;
    }

    private static final HashSet<Integer> badMobs = new HashSet<Integer>();
    private static int guardChaseTicks;

    /** Vigia ativo: chase melee targets, kite ranged ones, walk back to the start point when idle. */
    private static String stepGuardMobile(Ctx c, Mob protectee) {
        PlayerMob me = c.me;
        if (c.client.hasStrictServerAuthority()) return "o servidor controla o movimento";
        if (ticksActive % 200 == 0) badMobs.clear();
        if (guardTarget != null) {
            boolean drop = guardTarget.removed() || !guardTarget.isHostile || guardTarget.getLevel() != me.getLevel();
            if (!drop && ++guardChaseTicks > 300) { badMobs.add(guardTarget.getUniqueID()); drop = true; } // cannot get to it
            if (!drop && !inAnchor((int) Math.floor(guardTarget.x / 32f), (int) Math.floor(guardTarget.y / 32f))) drop = true;
            if (drop) { guardTarget = null; dropAttackInput(); }
        }
        if (guardTarget == null) {
            Mob m = ticksActive < guardScanTick ? null
                    : (protectee != null ? Act.nearestHostile(me, protectee.x, protectee.y, Config.protectRangeTiles * 32, false)
                            : Act.nearestHostile(me, Config.guardChaseTiles * 32, false));
            if (ticksActive >= guardScanTick) guardScanTick = ticksActive + Reaction.scanTicks();
            if (m != null && (badMobs.contains(m.getUniqueID())
                    || !inAnchor((int) Math.floor(m.x / 32f), (int) Math.floor(m.y / 32f)))) m = null;
            if (m == null) {
                float hx = anchorX - me.x, hy = anchorY - me.y;
                float hold = protectee != null ? Config.protectFollowTiles * 32f : 48f;
                String name = protectee != null ? protectee.getDisplayName() : null;
                if (hx * hx + hy * hy > hold * hold) {
                    if (walkTo(c, anchorX, anchorY, protectee != null ? NEAR_TILE : SAME_TILE)) setStatus(protectee != null ? "seguindo " + name : "voltando ao ponto");
                    else { InputFake.move(A, 0, 0); setStatus(protectee != null ? "sem caminho ate " + name : "sem caminho de volta"); }
                }
                else { InputFake.move(A, 0, 0); setStatus(protectee != null ? "protegendo " + name : "vigiando"); }
                return null;
            }
            guardTarget = m;
            guardChaseTicks = 0;
            guardEngageMs = System.currentTimeMillis() + Combat.reactionMs(me);
            setStatus("atacando " + m.getDisplayName());
        }
        if (System.currentTimeMillis() < guardEngageMs) return null;
        Mob t = guardTarget;
        if (Combat.autoWeapon(c, t, Config.guardAutoWeapon, A)) { guardEngageMs = System.currentTimeMillis() + 50; return null; } // short / long range weapon for this distance
        boolean ranged = Act.heldItem(me) != null && Act.heldItem(me).item instanceof necesse.inventory.item.toolItem.projectileToolItem.ProjectileToolItem;
        java.awt.Rectangle hb = t.getHitBox();
        float tx = hb.x + hb.width / 2f, ty = hb.y + hb.height / 2f;
        float dx = tx - me.x, dy = ty - me.y;
        double dist = Math.sqrt(dx * dx + dy * dy);
        frameOk = true;
        boolean can = Combat.attack(c, A, t);
        int reach = Combat.weaponReach(c);
        if (ranged && Config.guardRetreat && !Combat.hasMeleeOption(c, Config.guardAutoWeapon) && dist < Config.guardRetreatTiles * 32) {
            // too close for a ranged weapon: step away, never into a wall or out of the leash radius
            int rx = dx > 8 ? -1 : (dx < -8 ? 1 : 0), ry = dy > 8 ? -1 : (dy < -8 ? 1 : 0);
            if (!retreatOk(me, rx, ry)) {
                // try one axis at a time before giving up and just shooting
                if (rx != 0 && retreatOk(me, rx, 0)) ry = 0;
                else if (ry != 0 && retreatOk(me, 0, ry)) rx = 0;
                else { rx = 0; ry = 0; }
            }
            InputFake.move(A, rx, ry);
            if (rx != 0 || ry != 0) MoveIntent.dir(modeLabel(), me, rx, ry, 64f, "recuando do alvo");
        } else if (!can || (!ranged && dist > Math.max(reach * 0.6, 40))) {
            if (!walkTo(c, tx, ty, NEAR_TILE)) { // no route to it: give up on this one for a while
                badMobs.add(t.getUniqueID());
                guardTarget = null;
                dropAttackInput();
                InputFake.move(A, 0, 0);
            }
        } else {
            InputFake.move(A, 0, 0);
        }
        return null;
    }

    private static boolean retreatOk(PlayerMob me, int dx, int dy) {
        if (dx == 0 && dy == 0) return false;
        if (Evade.blocked(me.getLevel(), me, dx, dy)) return false;
        return inAnchor((int) Math.floor((me.x + dx * 32f) / 32f), (int) Math.floor((me.y + dy * 32f) / 32f));
    }

    // Vigia ativo / Protecao work around an anchor: the start point, or the player being protected.
    private static float anchorX, anchorY, anchorLeash;
    private static int protectId = -1, protectPickTick;

    private static boolean inAnchor(int tx, int ty) {
        float dx = tx * 32 + 16 - anchorX, dy = ty * 32 + 16 - anchorY;
        return dx * dx + dy * dy <= anchorLeash * anchorLeash;
    }

    // Protecao: who is protected. protectRef is set by a click (Config.protectWho == PROTECT_CLICK), else the nearest player.
    private static Mob protectRef;
    private static boolean protectChoose, prevClick;
    private static int clickGrace;
    private static final int CHOOSE_TIMEOUT_TICKS = 600; // 30 s to click somebody

    /** Protecao: follows who was clicked (or the nearest other player) and fights what comes near them, like the active guard. */
    private static String stepProtect(Ctx c) {
        if (protectChoose) return chooseProtectee(c);
        String gate = weaponGate(c);
        if (gate != null) return gate == WAIT ? null : gate;
        if (c.client.hasStrictServerAuthority()) return "o servidor controla o movimento";
        Mob p;
        if (Config.protectWho == Config.PROTECT_CLICK) {
            p = protectRef;
            if (p == null || p.removed() || p.getLevel() != c.level) return "o protegido sumiu";
        } else {
            p = protectee(c);
        }
        if (p == null) {
            guardTarget = null;
            dropAttackInput();
            InputFake.move(A, 0, 0);
            setStatus("sem jogador para proteger");
            return null;
        }
        anchorX = p.x;
        anchorY = p.y;
        anchorLeash = (Config.protectRangeTiles + 3) * 32f;
        return stepGuardMobile(c, p);
    }

    /** Waits for a left click on an ally or creature. The click is only read; the game still handles it as usual. */
    private static String chooseProtectee(Ctx c) {
        InputFake.move(A, 0, 0);
        setStatus("clique em um aliado ou criatura");
        boolean click = Keys.userLeftClick();
        boolean edge = click && !prevClick;
        prevClick = click;
        if (edge) {
            Mob m = mobUnderCursor(c);
            if (m != null) {
                protectRef = m;
                protectChoose = false;
                clickGrace = ticksActive + 10; // the same press must not stop the mode afterwards
                Hooks.chat(c, "Protecao: protegendo " + m.getDisplayName() + ".");
                return null;
            }
        }
        return ticksActive > CHOOSE_TIMEOUT_TICKS ? "ninguem escolhido" : null;
    }

    /** The mob (any creature or other player, never hostile ones or yourself) whose select box is under the cursor. */
    private static Mob mobUnderCursor(Ctx c) {
        int mx = c.camera.getMouseLevelPosX(), my = c.camera.getMouseLevelPosY();
        Mob best = null;
        float bestSq = Float.MAX_VALUE;
        PlayerMob me = c.me;
        for (Mob m : c.level.entityManager.mobs) {
            if (m == null) continue;
            float sq = cursorSq(c, me, m, mx, my);
            if (sq < bestSq) { bestSq = sq; best = m; }
        }
        for (java.util.Iterator<necesse.engine.network.client.ClientClient> it = c.client.streamClients().iterator(); it.hasNext();) {
            necesse.engine.network.client.ClientClient cc = it.next();
            Mob m = cc == null ? null : cc.playerMob;
            if (m == null) continue;
            float sq = cursorSq(c, me, m, mx, my);
            if (sq < bestSq) { bestSq = sq; best = m; }
        }
        return best;
    }

    /** Squared distance from the cursor to the mob's box centre, or MAX_VALUE when the mob is not a candidate. */
    private static float cursorSq(Ctx c, PlayerMob me, Mob m, int mx, int my) {
        if (m == me || m == me.getMount() || m.removed() || !m.isVisible() || m.getLevel() != c.level) return Float.MAX_VALUE;
        if (m.isHostile && m.getFollowingMob() != me) return Float.MAX_VALUE;
        java.awt.Rectangle r = m.getSelectBox();
        if (r == null || !r.contains(mx, my)) return Float.MAX_VALUE;
        float dx = r.x + r.width / 2f - mx, dy = r.y + r.height / 2f - my;
        return dx * dx + dy * dy;
    }

    /**
     * Every drawn frame: Vigia / Protecao swing the moment the weapon is ready instead of at the next 20 Hz tick.
     * Only after a tick decided to attack the current target with the weapon in hand; never moves or swaps.
     */
    public static void frame(Ctx c) {
        int mode = active;
        if ((mode != Config.MODE_GUARD && mode != Config.MODE_PROTECT) || !frameOk || guardTarget == null) return;
        PlayerMob me = c.me;
        if (System.currentTimeMillis() < guardEngageMs || !Act.readyToAttack(me) || Act.inMenu(c) || !Act.canAct(c)) return;
        if (guardTarget.removed() || c.level != startLevel) return;
        Combat.attack(c, A, guardTarget);
    }

    private static final Color RING_CHOOSE = new Color(250, 220, 60, 220), RING_PROTECT = new Color(110, 220, 110, 220);
    private static long ringAt;
    private static Mob ringMob;

    /** World overlay, every frame: ring under the protected one (green) or under the candidate being hovered (yellow). */
    public static void drawWorld(Ctx c) {
        if (active != Config.MODE_PROTECT || c.camera == null) return;
        Mob m = protectChoose ? mobUnderCursor(c) : protectRef;
        if (m == null && !protectChoose && Config.protectWho == Config.PROTECT_NEAREST_PLAYER) {
            long now = System.nanoTime();
            if (now - ringAt >= 100000000L) { ringAt = now; ringMob = protectee(c); } // the ring does not need frame rate
            m = ringMob;
        }
        if (m == null || m.removed()) return;
        int x = c.camera.getDrawX(m.x), y = c.camera.getDrawY(m.y);
        Color col = protectChoose ? RING_CHOOSE : RING_PROTECT;
        necesse.gfx.Renderer.drawCircle(x, y, 22, 20, col, false);
        necesse.gfx.Renderer.drawCircle(x, y, 23, 20, col, false);
    }

    /** Nearest other player on this level; sticks with the current one unless another is clearly closer. */
    private static PlayerMob protectee(Ctx c) {
        PlayerMob me = c.me, cur = null, best = null;
        float curSq = Float.MAX_VALUE, bestSq = Float.MAX_VALUE;
        for (java.util.Iterator<necesse.engine.network.client.ClientClient> it = c.client.streamClients().iterator(); it.hasNext();) {
            necesse.engine.network.client.ClientClient cc = it.next();
            PlayerMob p = cc == null ? null : cc.playerMob;
            if (p == null || p == me || p.removed() || cc.isDead() || p.getLevel() != c.level) continue;
            float dx = p.x - me.x, dy = p.y - me.y, sq = dx * dx + dy * dy;
            if (p.getUniqueID() == protectId) { cur = p; curSq = sq; }
            if (sq < bestSq) { bestSq = sq; best = p; }
        }
        if (cur != null && (best == cur || bestSq > curSq * 0.5625f || ticksActive - protectPickTick < 20)) return cur; // 0.75 distance
        if (best != null) { protectId = best.getUniqueID(); protectPickTick = ticksActive; }
        return best;
    }

    // ------------------------------------------------------------------ walking around obstacles (Vigia ativo)

    private static ArrayList<FinalPathPoint> gPath;
    private static int gPathIdx, gPathTick, gGoalX = Integer.MIN_VALUE, gGoalY;
    /** The last search for (gGoalX, gGoalY) found no route: do not run A* again for it until the re-plan interval. */
    private static boolean gPathFailed;
    static final BiPredicate<Point, Point> NEAR_TILE = new NearTile();

    private static final class NearTile implements BiPredicate<Point, Point> {
        @Override
        public boolean test(Point a, Point b) {
            return a != null && b != null && Math.abs(a.x - b.x) <= 1 && Math.abs(a.y - b.y) <= 1;
        }
    }

    /** Nothing solid on the straight line, with roughly the width of the player. */
    private static boolean walkClear(Level level, float x1, float y1, float x2, float y2) {
        return !level.collides(new necesse.engine.util.LineHitbox(new java.awt.geom.Line2D.Float(x1, y1, x2, y2), 22f),
                new necesse.level.maps.CollisionFilter().mobCollision());
    }

    /**
     * Walks towards a level position: straight when the way is clear, otherwise along a route found with the game's
     * tile pathfinder (re-planned about once a second, since the target moves). @return false when there is no route.
     */
    static boolean walkTo(Ctx c, float x, float y, BiPredicate<Point, Point> at) {
        PlayerMob me = c.me;
        MoveIntent.set(modeLabel(), x, y, status);
        if (walkClear(c.level, me.x, me.y, x, y)) {
            gPath = null;
            MoveIntent.straight();
            InputFake.moveTowards(A, me, x, y, 6f);
            return true;
        }
        int gx = (int) Math.floor(x / 32f), gy = (int) Math.floor(y / 32f);
        if (gPathFailed && gx == gGoalX && gy == gGoalY && ticksActive - gPathTick < 20) return false;
        gPathFailed = false;
        if (gPath == null || gx != gGoalX || gy != gGoalY || ticksActive - gPathTick >= 20) {
            gPath = null;
            gPathIdx = 0;
            gGoalX = gx;
            gGoalY = gy;
            gPathTick = ticksActive;
            PathResult<Point, TilePathfinding> res = TilePathfinding.findPath(c.client.tickManager(), me, gx, gy,
                    new PathOptions(), at, PATH_ITERATIONS);
            if (res != null && res.foundTarget && res.path != null) gPath = TilePathfinding.reducePathPoints(res.finder, res.path);
            if (gPath == null) { gPathFailed = true; return false; }
        }
        while (gPathIdx < gPath.size()) {
            FinalPathPoint wp = gPath.get(gPathIdx);
            float wx = wp.x * 32 + 16, wy = wp.y * 32 + 16;
            if (Math.abs(wx - me.x) <= 10f && Math.abs(wy - me.y) <= 10f) { gPathIdx++; continue; }
            MoveIntent.route(gPath, gPathIdx);
            InputFake.moveTowards(A, me, wx, wy, 6f);
            return true;
        }
        InputFake.moveTowards(A, me, x, y, 6f); // route walked: close the last stretch directly
        return true;
    }

    // owner-parameterised walking (FightCore): own route state and a wall-clock tick, since ticksActive only runs
    // while an autonomous mode is active
    private static ArrayList<FinalPathPoint> oPath;
    private static int oPathIdx, oPathTick, oGoalX = Integer.MIN_VALUE, oGoalY;
    private static boolean oPathFailed;

    private static int wallTick() { return (int) (System.nanoTime() / 50000000L); }

    /** Same as walkTo, for any InputFake owner (FightCore walks with InputFake.COMBAT). @return false without a route. */
    static boolean walkTo(Ctx c, int owner, float x, float y, BiPredicate<Point, Point> at) {
        PlayerMob me = c.me;
        if (walkClear(c.level, me.x, me.y, x, y)) {
            oPath = null;
            MoveIntent.straight();
            InputFake.moveTowards(owner, me, x, y, 6f);
            return true;
        }
        int now = wallTick();
        int gx = (int) Math.floor(x / 32f), gy = (int) Math.floor(y / 32f);
        if (oPathFailed && gx == oGoalX && gy == oGoalY && now - oPathTick < 20) return false;
        oPathFailed = false;
        if (oPath == null || gx != oGoalX || gy != oGoalY || now - oPathTick >= 20) {
            oPath = null;
            oPathIdx = 0;
            oGoalX = gx;
            oGoalY = gy;
            oPathTick = now;
            PathResult<Point, TilePathfinding> res = TilePathfinding.findPath(c.client.tickManager(), me, gx, gy,
                    new PathOptions(), at, PATH_ITERATIONS);
            if (res != null && res.foundTarget && res.path != null) oPath = TilePathfinding.reducePathPoints(res.finder, res.path);
            if (oPath == null) { oPathFailed = true; return false; }
        }
        while (oPathIdx < oPath.size()) {
            FinalPathPoint wp = oPath.get(oPathIdx);
            float wx = wp.x * 32 + 16, wy = wp.y * 32 + 16;
            if (Math.abs(wx - me.x) <= 10f && Math.abs(wy - me.y) <= 10f) { oPathIdx++; continue; }
            MoveIntent.route(oPath, oPathIdx);
            InputFake.moveTowards(owner, me, wx, wy, 6f);
            return true;
        }
        InputFake.moveTowards(owner, me, x, y, 6f);
        return true;
    }

    /** Forgets the owner-parameterised route (FightCore.onLeftWorld). */
    static void resetOwnerPath() {
        oPath = null;
        oPathIdx = 0;
        oPathFailed = false;
        oGoalX = Integer.MIN_VALUE;
    }

    private static String stepFish(Ctx c) {
        String blocker = Fishing.blocker(c);
        if (blocker != null) {
            if (++blockerTicks >= BLOCKER_TICKS) return blocker;
            return null;
        }
        blockerTicks = 0;
        if (Fishing.myEvent(c.level) != null) {
            setStatus("esperando peixe"); // the reel itself is done by Fishing.tick
            return null;
        }
        setStatus(Fishing.recast(c) ? "linha lancada" : "lancando a linha");
        return null;
    }

    private static String stepGather(Ctx c) {
        String end = hitStep(c);
        if (end != null) return end;
        if (hitTile != null) return null;
        if (ticksActive % 5 == 0) {
            Point p = Gather.findTarget(c, REACH_SCAN_TILES, Config.autoOres, Config.autoTrees, true);
            if (p != null && !badTiles.contains(key(p.x, p.y))) {
                beginHit(c, p);
                return null;
            }
        }
        if (++idleTicks >= IDLE_STOP_TICKS) return "nada ao alcance";
        setStatus("procurando");
        return null;
    }

    private static String stepRoam(Ctx c) {
        PlayerMob me = c.me;
        if (c.client.hasStrictServerAuthority()) return "o servidor controla o movimento";
        if (haveLast) {
            float jx = me.x - lastX, jy = me.y - lastY;
            // far more than one tick of walking or riding: a snap-back or a teleport
            if (jx * jx + jy * jy > 96f * 96f) return "a posicao mudou de repente";
        }
        haveLast = true;
        lastX = me.x;
        lastY = me.y;
        float leash = Config.autoLeashTiles * 32f;
        float sx = me.x - startX, sy = me.y - startY;
        if (sx * sx + sy * sy > (leash + 96f) * (leash + 96f)) return "saiu do limite de distancia";
        if (ticksActive % 20 == 0 && inventoryFull(c)) return "inventario cheio";

        // 1. keep hitting the current tile
        if (hitTile != null) {
            InputFake.move(A, 0, 0);
            hitStep(c); // a tile that will not break is blacklisted there; it does not end a roam
            if (hitTile == null) nextDecideTick = ticksActive + 6 + (ticksActive & 7);
            return null;
        }

        // 2. anything hittable from where the player stands (also while walking somewhere else)
        if ((Config.autoOres || Config.autoTrees) && ticksActive % 5 == 0) {
            Point p = Gather.findTarget(c, REACH_SCAN_TILES, Config.autoOres, Config.autoTrees, true);
            if (p != null && inLeash(p.x, p.y) && !badTiles.contains(key(p.x, p.y))) {
                clearGoal();
                InputFake.move(A, 0, 0);
                beginHit(c, p);
                return null;
            }
        }

        // 3. walk to the goal
        if (goal != GOAL_NONE) return followGoal(c);

        // 4. pick the next goal (not every tick: scans and pathfinding are not free, and a short pause looks sane)
        InputFake.move(A, 0, 0);
        if (ticksActive < nextDecideTick) return null;
        nextDecideTick = ticksActive + 20;
        Point far = null;
        if (Config.autoOres || Config.autoTrees) {
            far = Gather.findTarget(c, Config.autoLeashTiles, Config.autoOres, Config.autoTrees, false);
            if (far != null && (!inLeash(far.x, far.y) || badTiles.contains(key(far.x, far.y)))) far = null;
            if (far == null && hasTool(c)) far = scanLeash(c);
        }
        if (far != null) {
            goal = GOAL_TILE;
            goalX = far.x;
            goalY = far.y;
            goalPickup = null;
        } else if (Config.autoPickups) {
            ItemPickupEntity p = nearestPickup(c);
            if (p != null) {
                goal = GOAL_PICKUP;
                goalX = (int) Math.floor(p.x / 32f);
                goalY = (int) Math.floor(p.y / 32f);
                goalPickup = p;
            }
        }
        if (goal == GOAL_NONE) {
            idleTicks += 20;
            if (idleTicks >= IDLE_STOP_TICKS) return "nada para coletar por perto";
            setStatus("procurando");
            return null;
        }
        idleTicks = 0;
        stuckCount = 0;
        if (!computePath(c)) {
            failGoal();
            if (++pathFails >= MAX_PATH_FAILS) return "nenhum alvo alcancavel";
            nextDecideTick = ticksActive + 6;
            return null;
        }
        pathFails = 0;
        setStatus(goal == GOAL_PICKUP ? "indo pegar item" : "indo ate " + c.level.getObject(goalX, goalY).getDisplayName());
        return null;
    }

    // ------------------------------------------------------------------ shared pieces

    private static void beginHit(Ctx c, Point p) {
        hitTile = p;
        hitTicks = 0;
        idleTicks = 0;
        GameObject o = c.level.getObject(p.x, p.y);
        setStatus((o.isTree ? "cortando " : "minerando ") + o.getDisplayName());
    }

    /**
     * One tick on {@link #hitTile}. @return null while fine (hitTile is null when the tile is finished), or a
     * reason when the tile would not break.
     */
    private static String hitStep(Ctx c) {
        if (hitTile == null) return null;
        Point p = hitTile;
        if (isWanted(c.level, p.x, p.y) && Gather.hitTile(c, A, p.x, p.y)) {
            if (++hitTicks < HIT_MAX_TICKS) return null;
            badTiles.add(key(p.x, p.y));
            hitTile = null;
            dropAttackInput();
            return "nao consegui quebrar o alvo";
        }
        // not wanted any more (broken, or a protected settlement tile): never pick this tile again this run,
        // otherwise a scan that does not filter it hands it straight back and the mode loops on it
        if (!isWanted(c.level, p.x, p.y)) badTiles.add(key(p.x, p.y));
        hitTile = null;
        dropAttackInput();
        return null;
    }

    /** Lets go of the attack button and the forced aim, keeps the ownership (and any movement). */
    static void dropAttackInput() {
        if (InputFake.owner() != A) return;
        InputFake.mouse1(A, false);
        InputFake.clearAim(A);
    }

    private static boolean isWanted(Level level, int tx, int ty) {
        GameObject o = level.getObject(tx, ty);
        return o != null && ((Config.autoOres && o.isOre) || (Config.autoTrees && Gather.isTree(o)))
                && !Gather.inSettlement(level, tx, ty);
    }

    static boolean hasTool(Ctx c) {
        InventoryItem held = Act.heldItem(c.me);
        if (held != null && held.item instanceof ToolDamageItem) return true;
        if (!Config.autoSwapTool || c.me.hotbarLocked) return false;
        for (int i = 0; i <= 9; i++) {
            InventoryItem ii = c.me.getInv().main.getItem(i);
            if (ii != null && ii.item instanceof ToolDamageItem) return true;
        }
        return false;
    }

    private static long key(int x, int y) {
        return ((long) x << 32) | (y & 0xffffffffL);
    }

    // ------------------------------------------------------------------ roam internals

    private static boolean inLeash(int tx, int ty) {
        float dx = tx * 32 + 16 - startX, dy = ty * 32 + 16 - startY;
        float leash = Config.autoLeashTiles * 32f;
        return dx * dx + dy * dy <= leash * leash;
    }

    private static void clearGoal() {
        goal = GOAL_NONE;
        goalPickup = null;
        path = null;
        pathIdx = 0;
        arriveTicks = 0;
    }

    /** The goal cannot be reached: never pick it again during this run. */
    private static void failGoal() {
        if (goal == GOAL_TILE) badTiles.add(key(goalX, goalY));
        else if (goal == GOAL_PICKUP && goalPickup != null) badPickups.add(goalPickup.getUniqueID());
        clearGoal();
    }

    private static String followGoal(Ctx c) {
        PlayerMob me = c.me;
        if (goal == GOAL_TILE && !isWanted(c.level, goalX, goalY)) { clearGoal(); return null; }
        if (goal == GOAL_PICKUP && (goalPickup == null || goalPickup.removed())) { clearGoal(); return null; }
        if (path == null) { failGoal(); return null; }

        if (ticksActive - probeTick >= 20) {
            float mx = me.x - probeX, my = me.y - probeY;
            if (mx * mx + my * my < 10f * 10f && arriveTicks == 0) {
                if (++stuckCount >= 2) return "caminho bloqueado";
                if (!computePath(c)) { failGoal(); return null; }
            }
            probeTick = ticksActive;
            probeX = me.x;
            probeY = me.y;
        }

        while (pathIdx < path.size()) {
            FinalPathPoint wp = path.get(pathIdx);
            float wx = wp.x * 32 + 16, wy = wp.y * 32 + 16;
            if (Math.abs(wx - me.x) <= 10f && Math.abs(wy - me.y) <= 10f) { pathIdx++; continue; }
            MoveIntent.route(path, pathIdx);
            MoveIntent.set(modeLabel(), path.get(path.size() - 1).x * 32 + 16, path.get(path.size() - 1).y * 32 + 16, status);
            InputFake.moveTowards(A, me, wx, wy, 6f);
            return null;
        }

        // waypoints done
        if (goal == GOAL_PICKUP) {
            float dx = goalPickup.x - me.x, dy = goalPickup.y - me.y;
            // inside the server's attraction range the item flies in by itself
            if (dx * dx + dy * dy > 36f * 36f && ++arriveTicks <= 40) {
                InputFake.moveTowards(A, me, goalPickup.x, goalPickup.y, 6f);
                return null;
            }
            InputFake.move(A, 0, 0);
            if (++arriveTicks > 60) failGoal(); // still lying there: not for us (cooldown, reserved, full stack)
            return null;
        }
        // next to the tile: the in-reach scan takes over within a few ticks; if it does not, no tool can hit it
        InputFake.move(A, 0, 0);
        if (++arriveTicks > 12) failGoal();
        return null;
    }

    /** Path from the player to the goal; every waypoint has to stay inside the leash. */
    private static boolean computePath(Ctx c) {
        path = null;
        pathIdx = 0;
        arriveTicks = 0;
        probeTick = ticksActive;
        probeX = c.me.x;
        probeY = c.me.y;
        BiPredicate<Point, Point> at = goal == GOAL_TILE
                ? TilePathfinding.isAtOrAdjacentObject(c.level, goalX, goalY) : SAME_TILE;
        PathResult<Point, TilePathfinding> res = TilePathfinding.findPath(c.client.tickManager(), c.me, goalX, goalY,
                new PathOptions(), at, PATH_ITERATIONS);
        if (res == null || !res.foundTarget || res.path == null) return false;
        ArrayList<FinalPathPoint> pts = TilePathfinding.reducePathPoints(res.finder, res.path);
        if (pts == null) return false;
        float limit = Config.autoLeashTiles * 32f + 64f;
        for (int i = 0; i < pts.size(); i++) {
            FinalPathPoint p = pts.get(i);
            float dx = p.x * 32 + 16 - startX, dy = p.y * 32 + 16 - startY;
            if (dx * dx + dy * dy > limit * limit) return false;
        }
        path = pts;
        return true;
    }

    /** Nearest wanted tile inside the leash circle that is not blacklisted. Runs at most once per second. */
    private static Point scanLeash(Ctx c) {
        Level level = c.level;
        int r = Config.autoLeashTiles;
        int cx = (int) Math.floor(startX / 32f), cy = (int) Math.floor(startY / 32f);
        float px = c.me.x, py = c.me.y;
        int bestX = 0, bestY = 0;
        float bestSq = Float.MAX_VALUE;
        for (int x = cx - r; x <= cx + r; x++) {
            if (level.tileWidth > 0 && (x < 0 || x >= level.tileWidth)) continue;
            for (int y = cy - r; y <= cy + r; y++) {
                if (level.tileHeight > 0 && (y < 0 || y >= level.tileHeight)) continue;
                if (!isWanted(level, x, y) || !inLeash(x, y)) continue;
                float dx = x * 32 + 16 - px, dy = y * 32 + 16 - py;
                float sq = dx * dx + dy * dy;
                if (sq >= bestSq || badTiles.contains(key(x, y))) continue;
                bestSq = sq;
                bestX = x;
                bestY = y;
            }
        }
        return bestSq == Float.MAX_VALUE ? null : new Point(bestX, bestY);
    }

    /** Nearest dropped item inside the leash that the inventory can take; the player's own throw-aways are skipped. */
    private static ItemPickupEntity nearestPickup(Ctx c) {
        PlayerMob me = c.me;
        ItemPickupEntity best = null;
        float bestSq = Float.MAX_VALUE;
        for (PickupEntity p : c.level.entityManager.pickups) {
            if (!(p instanceof ItemPickupEntity) || p.removed()) continue;
            ItemPickupEntity ip = (ItemPickupEntity) p;
            if (ip.droppedByPlayer || ip.item == null || badPickups.contains(ip.getUniqueID())) continue;
            if (!inLeash((int) Math.floor(ip.x / 32f), (int) Math.floor(ip.y / 32f))) continue;
            float dx = ip.x - me.x, dy = ip.y - me.y;
            float sq = dx * dx + dy * dy;
            if (sq >= bestSq || sq < 48f * 48f) continue; // closer than that it is already being pulled in
            if (me.getInv().canAddItem(ip.item, false, "itempickup") <= 0) continue;
            best = ip;
            bestSq = sq;
        }
        return best;
    }

    /** A drop lying right at the player's feet that the inventory cannot take. */
    private static boolean inventoryFull(Ctx c) {
        PlayerMob me = c.me;
        for (PickupEntity p : c.level.entityManager.pickups) {
            if (!(p instanceof ItemPickupEntity) || p.removed()) continue;
            ItemPickupEntity ip = (ItemPickupEntity) p;
            if (ip.droppedByPlayer || ip.item == null) continue;
            float dx = ip.x - me.x, dy = ip.y - me.y;
            if (dx * dx + dy * dy > 48f * 48f) continue;
            if (me.getInv().canAddItem(ip.item, false, "itempickup") <= 0) return true;
        }
        return false;
    }

    private static final BiPredicate<Point, Point> SAME_TILE = new SameTile();

    private static final class SameTile implements BiPredicate<Point, Point> {
        @Override
        public boolean test(Point a, Point b) {
            return a != null && a.equals(b);
        }
    }
}
