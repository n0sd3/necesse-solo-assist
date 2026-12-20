package soloassist;

import java.awt.Color;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import necesse.engine.input.Input;
import necesse.engine.input.controller.ControllerInput;
import necesse.engine.network.client.Client;
import necesse.engine.network.packet.PacketSummonFocus;
import necesse.engine.util.GameMath;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.ai.behaviourTree.leaves.ChaserAINode;
import necesse.entity.mobs.attackHandler.AttackHandler;
import necesse.entity.projectile.Projectile;
import necesse.gfx.camera.GameCamera;
import necesse.gfx.forms.components.FormTypingComponent;
import necesse.inventory.InventoryItem;
import necesse.inventory.PlayerInventorySlot;
import necesse.inventory.item.Item;
import necesse.inventory.item.arrowItem.ArrowItem;
import necesse.inventory.item.bulletItem.BulletItem;
import necesse.inventory.item.toolItem.glaiveToolItem.GlaiveToolItem;
import necesse.inventory.item.toolItem.miscToolItem.NetToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.ProjectileToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.bowProjectileToolItem.BowProjectileToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.gunProjectileToolItem.GunProjectileToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.DynamiteStickToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.IronBombToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.ThrowToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.TileBombToolItem;
import necesse.inventory.item.toolItem.spearToolItem.SpearToolItem;
import necesse.inventory.item.toolItem.swordToolItem.SwordToolItem;
import necesse.level.maps.Level;
import soloassist.auto.FightTargets;
import soloassist.util.FightMath;

/**
 * Mild aim assist: while the hold key is down, an attack aimed near a hostile mob is redirected onto it.
 * Only the local client player, only weapons, only mobs near the cursor with line of sight.
 */
public final class AimAssist {
    /** Current candidate, for overlays. targetUniqueID is -1 when there is none; targetTime is System.currentTimeMillis(). */
    public static volatile int targetUniqueID = -1;
    public static volatile int targetX, targetY;   // select box centre, level px
    public static volatile int aimX, aimY;         // point the attack is redirected to (lead included), level px
    public static volatile long targetTime;

    // target lock: client thread only (Keys hotkeys, find(), the overlay)
    private static Mob lock;
    private static boolean lockLost;   // released by itself since tick() last looked
    private static int focusFor = -1;  // lock id the summons were last pointed at (-1: none), see syncFocus
    private static final Color LOCK = new Color(255, 215, 0, 230);

    private static final int SLOT = 8;   // Hooks.report slot (7 belongs to Dps)
    private static final float MAX_LEAD = 96f;          // level px; keeps a bad velocity guess from throwing the aim away
    private static final long CACHE_NANOS = 30000000L;  // attacks and handlers ask several times per frame
    private static final Color RING = new Color(255, 255, 255, 45);
    private static final Color RETICLE = new Color(255, 80, 60, 220);

    // scan cache, client thread only
    private static long scanAt;
    private static int scanX, scanY, scanRadius;
    private static Level scanLevel;
    private static Mob scanResult;
    private static int scanFov;

    // smoothed aim point (only without silent aim), client thread only
    private static int smoothId = -1;
    private static float smoothX, smoothY;
    private static long smoothAt;
    private static final long SMOOTH_RESET_NANOS = 300000000L; // a pause this long starts again from the cursor
    private static final int CONE_SEGMENTS = 24;

    private AimAssist() {}

    // ---------------------------------------------------------------- patch delegates

    /** PlayerMob.runClientAttack enter. @return x in the high int, y in the low int (unchanged when not assisting). */
    public static long attack(PlayerMob player, PlayerInventorySlot slot, int x, int y) {
        try {
            if (enabled() && isLocal(player) && cursorAim()) {
                // an interact-started handler only forwards these coordinates as a "mouse interacted" event
                AttackHandler h = player.getAttackHandler();
                if (h == null || !h.isFromInteract()) {
                    InventoryItem item = player.getInv().getItem(slot);
                    if (isWeapon(item)) {
                        Mob m = find(player, x, y);
                        if (m != null) return aimPoint(player, item, m, Config.aimLead, x, y);
                    }
                }
            }
        } catch (Throwable t) { Hooks.report(SLOT, "aim", t); }
        return pack(x, y);
    }

    /** MousePositionAttackHandler.getNextClientLevelPos exit (charged bows etc.). */
    public static Point handlerPos(AttackHandler handler, PlayerMob player, Point ret) {
        try {
            if (ret == null || handler == null || !enabled() || !isLocal(player) || !cursorAim()) return ret;
            if (handler.attackerMob != player || !isWeapon(handler.item)) return ret;
            Mob m = find(player, ret.x, ret.y);
            if (m == null) return ret;
            long p = aimPoint(player, handler.item, m, Config.aimLead, ret.x, ret.y);
            return new Point((int) (p >> 32), (int) p);
        } catch (Throwable t) { Hooks.report(SLOT, "aim", t); }
        return ret;
    }

    /** MouseAngleAttackHandler.getNextClientAngle exit (greatswords, beams). Angles are degrees as the game computes them. */
    public static int handlerAngle(AttackHandler handler, PlayerMob player, GameCamera camera, int ret) {
        try {
            if (camera == null || handler == null || !enabled() || !isLocal(player) || !cursorAim()) return ret;
            if (handler.attackerMob != player || !isWeapon(handler.item)) return ret;
            Mob m = find(player, camera.getMouseLevelPosX(), camera.getMouseLevelPosY());
            if (m == null) return ret;
            long p = aimPoint(player, handler.item, m, false, camera.getMouseLevelPosX(), camera.getMouseLevelPosY());
            float dx = (int) (p >> 32) - player.x, dy = (int) p - player.y;
            if (dx == 0f && dy == 0f) return ret;
            return (int) GameMath.fixAngle(GameMath.getAngle(new Point2D.Float(dx, dy)));
        } catch (Throwable t) { Hooks.report(SLOT, "aim", t); }
        return ret;
    }

    // ---------------------------------------------------------------- overlay

    /** Scene coordinates; call from Hooks.drawWorld. Faint radius ring at the cursor plus a reticle on the candidate. */
    public static void drawWorld(Ctx c) {
        drawLock(c);
        if (!enabled() || !cursorAim() || !isLocal(c.me) || !isWeapon(c.me.getSelectedItem())) {
            targetUniqueID = -1;
            scanLevel = null; // do not keep a level/mob reachable while the assist is idle
            scanResult = null;
            return;
        }
        int mx = c.camera.getMouseLevelPosX(), my = c.camera.getMouseLevelPosY();
        if (Config.aimRing) {
            if (Config.aimFovMode == Config.FOV_ANGLE) drawCone(c, mx, my);
            else Draw.circle(c.camera.getDrawX(mx), c.camera.getDrawY(my), Config.aimRadius, RING, false);
        }
        Mob m = find(c.me, mx, my);
        if (m == null) return;
        Rectangle r = m.getSelectBox();
        int x = c.camera.getDrawX(r.x + r.width / 2), y = c.camera.getDrawY(r.y + r.height / 2);
        int s = Math.max(8, Math.min(r.width, r.height) / 2), g = s / 2;
        Draw.circle(x, y, s, RETICLE, false);
        Draw.line(x - s - 4, y, x - g, y, 2f, RETICLE);
        Draw.line(x + g, y, x + s + 4, y, 2f, RETICLE);
        Draw.line(x, y - s - 4, x, y - g, 2f, RETICLE);
        Draw.line(x, y + g, x, y + s + 4, 2f, RETICLE);
    }

    /** Angular FOV: two edges and an arc of Config.espRange around the player->cursor direction. No allocation. */
    private static void drawCone(Ctx c, int mx, int my) {
        PlayerMob me = c.me;
        double base = Math.atan2(my - me.y, mx - me.x);
        double half = Math.toRadians(Math.min(180, Config.aimFovDeg));
        float rad = Config.espRange;
        int ox = c.camera.getDrawX((int) me.x), oy = c.camera.getDrawY((int) me.y);
        double a0 = base - half, step = 2 * half / CONE_SEGMENTS;
        int px = ox + (int) Math.round(Math.cos(a0) * rad), py = oy + (int) Math.round(Math.sin(a0) * rad);
        if (half < Math.PI) Draw.line(ox, oy, px, py, 1f, RING);
        for (int i = 1; i <= CONE_SEGMENTS; i++) {
            double a = a0 + step * i;
            int qx = ox + (int) Math.round(Math.cos(a) * rad), qy = oy + (int) Math.round(Math.sin(a) * rad);
            Draw.line(px, py, qx, qy, 1f, RING);
            px = qx; py = qy;
        }
        if (half < Math.PI) Draw.line(ox, oy, px, py, 1f, RING);
    }

    /** Client thread, whenever Ctx.current() stops being available (menu, level change, respawn). */
    public static void onLeftWorld() {
        smoothId = -1;
        Lead.reset();
        Keys.resetAim();
        scanLevel = null;
        scanResult = null;
        targetUniqueID = -1;
        lock = null;
        lockLost = false;
        focusFor = -1;
    }

    /** Marker on the locked mob; drawn whenever a lock holds, with the aim key up or down. */
    private static void drawLock(Ctx c) {
        if (c.me == null) return;
        Mob m = currentLock(c.me);
        if (m == null) return;
        Rectangle r = m.getSelectBox();
        int x = c.camera.getDrawX(r.x + r.width / 2), y = c.camera.getDrawY(r.y + r.height / 2);
        int s = Math.max(12, Math.min(r.width, r.height) / 2 + 6);
        Draw.circle(x, y, s, LOCK, false);
        int top = c.camera.getDrawY(r.y) - 6;   // small arrow above the box
        Draw.line(x - 6, top - 10, x, top, 2f, LOCK);
        Draw.line(x + 6, top - 10, x, top, 2f, LOCK);
    }

    // ---------------------------------------------------------------- target lock (hotkeys, Keys.fire)

    /** Lock hotkey: releases the current lock, or locks the mob the cursor would pick. Client thread. */
    public static void toggleLock(Ctx c) {
        PlayerMob me = c.me;
        if (!isLocal(me)) return;
        Mob cur = currentLock(me);
        if (cur != null) {
            releaseFocus(c, cur);
            lock = null;
            lockLost = false;
            Hooks.chat(c, "Alvo destravado.");
            return;
        }
        Mob m = search(me, c.camera.getMouseLevelPosX(), c.camera.getMouseLevelPosY());
        if (m == null) { Hooks.chat(c, "Nenhum inimigo perto do cursor para travar."); return; }
        lockTo(c, m);
    }

    /** Cycle hotkey: moves the lock to the next valid hostile by distance from the player (wraps around). */
    public static void cycleLock(Ctx c) {
        PlayerMob me = c.me;
        if (!isLocal(me)) return;
        ArrayList<Mob> list = rangeCandidates(me);
        if (list.isEmpty()) { Hooks.chat(c, "Nenhum inimigo ao alcance para trocar de alvo."); return; }
        Mob cur = currentLock(me);
        int next = 0;
        if (cur != null) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).getUniqueID() == cur.getUniqueID()) next = (i + 1) % list.size();
            }
        }
        lockTo(c, list.get(next));
    }

    /** Client tick: keeps the summons on the lock, and says once when the lock released by itself. */
    public static void tick(Ctx c) {
        PlayerMob me = c.me;
        if (me == null) return;
        if (!Config.summonFocus) focusFor = -1; // switched on again later: point the summons once more
        Mob m = currentLock(me);
        if (m == null) {
            if (lockLost) {
                lockLost = false;
                clearFocus(c);
                Hooks.chat(c, "Alvo travado perdido.");
            }
            return;
        }
        syncFocus(c, m);
    }

    /** Mob the assist would aim at right now: the lock, or the best candidate near the cursor. Client thread. */
    /** The locked target while it is still valid (client thread), else null. */
    public static Mob lockedMob() {
        Ctx c = Ctx.current();
        return c == null ? null : currentLock(c.me);
    }

    public static Mob pick(PlayerMob player, int cx, int cy) {
        return find(player, cx, cy);
    }

    private static void lockTo(Ctx c, Mob m) {
        lock = m;
        lockLost = false;
        Hooks.chat(c, "Alvo travado: " + m.getDisplayName() + ".");
        syncFocus(c, m);
    }

    /** The lock while it is still a valid target; otherwise the lock is dropped here. */
    private static Mob currentLock(PlayerMob player) {
        Mob m = lock;
        if (m == null) return null;
        if (!lockValid(player, m)) { lock = null; lockLost = true; return null; }
        return m;
    }

    /** Dead, hidden, untargetable, in another level or farther than 1.5 x Config.espRange releases a lock. */
    private static boolean lockValid(PlayerMob player, Mob m) {
        if (m.removed() || m.getHealth() <= 0 || !m.isHostile || !m.isVisible()) return false;
        if (m.getLevel() != player.getLevel() || !m.canBeTargeted(player, player.getNetworkClient())) return false;
        double r = Config.espRange * 1.5;
        return distSq(player, m) <= r * r;
    }

    /** Hostile mobs the player could lock on (targetable, line of sight, within the lock range), nearest first. */
    private static ArrayList<Mob> rangeCandidates(final PlayerMob player) {
        ArrayList<Mob> out = new ArrayList<Mob>();
        Level level = player.getLevel();
        double r = Config.espRange * 1.5;
        double maxSq = r * r;
        for (Mob m : level.entityManager.mobs) {
            if (m == null || !m.isHostile || m == player || m.removed() || !m.isVisible() || m.getHealth() <= 0) continue;
            if (distSq(player, m) > maxSq) continue;
            if (!m.canBeTargeted(player, player.getNetworkClient())) continue;
            if (!soloassist.auto.Combat.clearShot(player, m)) continue;
            out.add(m);
        }
        Collections.sort(out, new Comparator<Mob>() {
            public int compare(Mob a, Mob b) {
                int c = Double.compare(distSq(player, a), distSq(player, b));
                return c != 0 ? c : Integer.compare(a.getUniqueID(), b.getUniqueID());
            }
        });
        return out;
    }

    /**
     * Points the summons at the locked mob, once per lock. Does the same three steps as the game's
     * SummonToolItem.runSummonFocus (local field, mob callback, focus packet) for this mob; runSummonFocus itself
     * re-picks a mob near a point, so it cannot be used to pick the locked one. Never re-sent for the same lock,
     * so a focus the player sets by hand with a summon weapon is not overridden.
     */
    private static void syncFocus(Ctx c, Mob m) {
        if (!Config.summonFocus) return;
        int id = m.getUniqueID();
        if (focusFor == id) return;
        focusFor = id;
        PlayerMob me = c.me;
        me.summonFocusUniqueID = id;
        m.onFocussedBySummons(me);
        c.client.network.sendPacket(new PacketSummonFocus(m));
    }

    /** Manual unlock: clears the focus only while it is still this lock's mob (same as the game with no target). */
    private static void releaseFocus(Ctx c, Mob m) {
        int id = m.getUniqueID();
        if (focusFor != id) return;
        focusFor = -1;
        PlayerMob me = c.me;
        if (me.summonFocusUniqueID != id) return;
        me.summonFocusUniqueID = -1;
        c.client.network.sendPacket(new PacketSummonFocus((Mob) null));
    }

    /** The lock released by itself: take the summons off it too, unless the player has pointed them elsewhere since. */
    private static void clearFocus(Ctx c) {
        int id = focusFor;
        if (id == -1) return;
        focusFor = -1;
        PlayerMob me = c.me;
        if (me.summonFocusUniqueID != id) return;
        me.summonFocusUniqueID = -1;
        c.client.network.sendPacket(new PacketSummonFocus((Mob) null));
    }

    private static double distSq(PlayerMob player, Mob m) {
        double dx = m.x - player.x, dy = m.y - player.y;
        return dx * dx + dy * dy;
    }

    // ---------------------------------------------------------------- internals

    private static boolean enabled() {
        return !Panic.on && Config.aimAssist && Keys.aimHeld() && !FormTypingComponent.isCurrentlyTyping();
    }

    /** The assist is defined around the mouse cursor; stick-aimed controller attacks are left alone. */
    private static boolean cursorAim() {
        return !Input.lastInputIsController || ControllerInput.isCursorVisible();
    }

    /** True only for the local player's client-side mob, with no form holding focus. Rejects server-thread objects. */
    private static boolean isLocal(PlayerMob player) {
        if (player == null || !player.isClient()) return false;
        Level level = player.getLevel();
        if (level == null || !level.isClient()) return false;
        Client client = level.getClient();
        // singleplayer only: these hooks are called by the game directly and do not go through Ctx.current()
        return client != null && client.isSingleplayer() && client.getPlayer() == player && !client.hasFocusForm();
    }

    private static boolean isWeapon(InventoryItem inv) {
        if (inv == null) return false;
        Item i = inv.item;
        // class-wise weapons that are really tools: the bug net and the terrain-breaking explosives
        if (i instanceof NetToolItem || i instanceof DynamiteStickToolItem || i instanceof IronBombToolItem
                || i instanceof TileBombToolItem) return false;
        return i instanceof ProjectileToolItem || i instanceof SwordToolItem
                || i instanceof SpearToolItem || i instanceof GlaiveToolItem;
    }

    /** The lock while it holds, otherwise the candidate search around (cx, cy). Client thread. */
    private static Mob find(PlayerMob player, int cx, int cy) {
        Mob locked = currentLock(player);
        if (locked != null) {
            // the lock holds behind a wall, but attacks are not pulled into the wall: the aim stays with the cursor
            if (!soloassist.auto.Combat.clearShot(player, locked)) {
                targetUniqueID = -1;
                return null;
            }
            publish(locked);
            return locked;
        }
        return search(player, cx, cy);
    }

    /**
     * Hostile mob inside the FOV with line of sight, ranked by Config.aimPriority (FightTargets.score), or null.
     * FOV_RADIUS: within Config.aimRadius of (cx, cy). FOV_ANGLE: within Config.aimFovDeg of the player->cursor
     * direction and Config.espRange of the player. The priority only chooses among what is inside the FOV.
     */
    private static Mob search(PlayerMob player, int cx, int cy) {
        Level level = player.getLevel();
        int radius = Config.aimRadius;
        int fov = Config.aimFovMode == Config.FOV_ANGLE ? Config.aimFovDeg : -1;
        long now = System.nanoTime();
        if (level == scanLevel && radius == scanRadius && fov == scanFov && now - scanAt < CACHE_NANOS
                && Math.abs(cx - scanX) <= 2 && Math.abs(cy - scanY) <= 2) {
            Mob cached = scanResult;
            if (cached == null || !cached.removed()) return cached;
        }
        int prio = Config.aimPriority;
        long radiusSq = (long) radius * radius;
        double rangeSq = (double) Config.espRange * Config.espRange;
        Mob best = null;
        double bestS = 0;
        for (Mob m : level.entityManager.mobs) {
            if (m == null || !m.isHostile || m == player || m.removed() || !m.isVisible()) continue;
            Rectangle r = m.getSelectBox();
            int sx = r.x + r.width / 2, sy = r.y + r.height / 2;
            long dx = sx - cx, dy = sy - cy;
            long sq = dx * dx + dy * dy;
            if (fov < 0) {
                if (sq > radiusSq) continue;
            } else {
                if (distSq(player, m) > rangeSq) continue;
                if (!FightMath.inCone(player.x, player.y, cx, cy, sx, sy, fov)) continue;
            }
            if (!m.canBeTargeted(player, player.getNetworkClient())) continue;
            if (!soloassist.auto.Combat.clearShot(player, m)) continue;
            double s = FightTargets.score(prio, player, m, cx, cy);   // lower wins, cursor distance breaks ties
            if (best == null || s <= bestS) { best = m; bestS = s; }
        }
        scanLevel = level; scanRadius = radius; scanFov = fov; scanX = cx; scanY = cy; scanAt = now; scanResult = best;
        if (best != null) publish(best);
        else targetUniqueID = -1;
        return best;
    }

    private static void publish(Mob m) {
        Rectangle r = m.getSelectBox();
        targetX = r.x + r.width / 2;
        targetY = r.y + r.height / 2;
        targetUniqueID = m.getUniqueID();
        targetTime = System.currentTimeMillis();
    }

    /**
     * Hit box centre of the mob, moved along its velocity for projectile weapons, then pulled from the cursor
     * (cursorX, cursorY) towards it by Config.aimStrength. Packed like {@link #attack}.
     */
    private static long aimPoint(PlayerMob player, InventoryItem inv, Mob m, boolean lead, int cursorX, int cursorY) {
        Rectangle hb = m.getHitBox();
        float tx = hb.x + hb.width / 2f, ty = hb.y + hb.height / 2f;
        if (lead && inv.item instanceof ProjectileToolItem) {
            float v = projectileSpeed((ProjectileToolItem) inv.item, inv, player);
            if (v > 0) {
                Point2D.Float p = Lead.predict(player, m, v);
                tx = p.x;
                ty = p.y;
            }
        }
        if (!Config.aimSilent) {
            long p = smooth(m.getUniqueID(), tx, ty, cursorX, cursorY);
            aimX = (int) (p >> 32); aimY = (int) p;
            return p;
        }
        int ax = Math.round(tx), ay = Math.round(ty);
        int strength = Config.aimStrength;
        if (strength < 100) { // 100 keeps the plain aim point, untouched
            ax = cursorX + Math.round((ax - cursorX) * (strength / 100f));
            ay = cursorY + Math.round((ay - cursorY) * (strength / 100f));
        }
        aimX = ax; aimY = ay;
        return pack(ax, ay);
    }

    /**
     * Visible (non-silent) aim: the aim point follows the target with FightMath smoothing, frame-rate independent.
     * A new target, or a pause in aiming, starts again from the cursor.
     */
    private static long smooth(int id, float tx, float ty, int cursorX, int cursorY) {
        long now = System.nanoTime();
        if (id != smoothId || now - smoothAt > SMOOTH_RESET_NANOS) {
            smoothId = id;
            smoothX = cursorX;
            smoothY = cursorY;
            smoothAt = now;
        }
        double dt = Math.min(0.1, (now - smoothAt) / 1e9);
        smoothAt = now;
        int k = Config.aimSmooth;
        smoothX = (float) FightMath.smoothStep(smoothX, tx, k, dt);
        smoothY = (float) FightMath.smoothStep(smoothY, ty, k, dt);
        return pack(Math.round(smoothX), Math.round(smoothY));
    }

    /**
     * Projectile speed the game uses for this weapon. Bows and guns scale it by the ammo they will fire, which is
     * the item their client-side getArrowItem / getBulletItem picks (the one sent with the attack, then consumed).
     */
    public static float projectileSpeed(ProjectileToolItem pti, InventoryItem inv, PlayerMob player) {
        float v = pti instanceof ThrowToolItem ? pti.getThrowingVelocity(inv, player) : pti.getProjectileVelocity(inv, player);
        if (v <= 0) return v;
        Level level = player.getLevel();
        if (pti instanceof BowProjectileToolItem) {
            Item ammo = ((BowProjectileToolItem) pti).getArrowItem(level, player, 0, inv);
            if (ammo instanceof ArrowItem) v = ((ArrowItem) ammo).modVelocity(v);
        } else if (pti instanceof GunProjectileToolItem) {
            Item ammo = ((GunProjectileToolItem) pti).getBulletItem(level, player, 0, inv);
            if (ammo instanceof BulletItem) v = ((BulletItem) ammo).modVelocity(v);
        }
        return v;
    }

    private static long pack(int x, int y) { return soloassist.util.Num.pack(x, y); }
}
