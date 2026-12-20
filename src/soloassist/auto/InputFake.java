package soloassist.auto;

import java.awt.Point;
import java.awt.geom.Point2D;
import necesse.engine.input.Control;
import necesse.engine.util.GameMath;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.attackHandler.AttackHandler;
import necesse.gfx.camera.GameCamera;
import necesse.inventory.PlayerInventorySlot;
import soloassist.AimAssist;
import soloassist.Hooks;

/**
 * The only place where the game is made to see input that the player is not giving: held movement keys, a held
 * attack button and a forced aim point. Everything the game does with it is its own code path (movement packets,
 * attack handlers), nothing is written into the player directly.
 *
 * One owner at a time (first claim wins). Every request expires after TTL unless refreshed, so a module that dies
 * or stops ticking (pause, death, world exit) lets go of the keys by itself. Real keys always win.
 */
public final class InputFake {
    public static final int NONE = 0, GATHER = 1, COMBAT = 2, AUTONOMOUS = 3;

    private static final int SLOT = 17;
    private static final long TTL_NANOS = 300000000L; // 6 game ticks

    private static volatile boolean evLive;
    private static volatile long evUntil;
    private static volatile int evX, evY;
    private static volatile boolean live; // fast path for the Control.isDown hook
    private static volatile int owner;
    private static volatile long until;
    private static volatile int moveX, moveY;
    private static volatile boolean mouse1;
    private static volatile boolean aimSet;
    private static volatile int aimX, aimY;

    private InputFake() {}

    // ------------------------------------------------------------------ module API (client thread)

    /** @return true when {@code who} holds (or just took) the fake input; refreshes the expiry. */
    public static boolean claim(int who) {
        if (who == NONE) return false;
        long now = System.nanoTime();
        if (live && owner != who && now - until < 0) return false;
        if (!live || owner != who) clear();
        owner = who;
        until = now + TTL_NANOS;
        live = true;
        return true;
    }

    /** Holds the movement keys: dx/dy are -1, 0 or 1 (0,0 stands still). Call every tick while walking. */
    public static boolean move(int who, int dx, int dy) {
        if (!claim(who)) return false;
        moveX = dx < 0 ? -1 : (dx > 0 ? 1 : 0);
        moveY = dy < 0 ? -1 : (dy > 0 ? 1 : 0);
        return true;
    }

    /** Steers towards a level position; stops on an axis within {@code slack} pixels of it. */
    public static boolean moveTowards(int who, PlayerMob me, float levelX, float levelY, float slack) {
        float dx = levelX - me.x, dy = levelY - me.y;
        return move(who, Math.abs(dx) <= slack ? 0 : (dx < 0 ? -1 : 1), Math.abs(dy) <= slack ? 0 : (dy < 0 ? -1 : 1));
    }

    /** Holds the attack button (keeps attack handlers alive: charged weapons, pickaxes, axes). Call every tick. */
    public static boolean mouse1(int who, boolean down) {
        if (!claim(who)) return false;
        mouse1 = down;
        return true;
    }

    /** Every attack and attack handler of the local player aims at this level position. Call every tick. */
    public static boolean aim(int who, int levelX, int levelY) {
        if (!claim(who)) return false;
        aimX = levelX;
        aimY = levelY;
        aimSet = true;
        return true;
    }

    /** Evade layer: overrides any other faked movement for ~150 ms. Call every tick while dodging. */
    public static void evade(int dx, int dy) {
        evX = dx;
        evY = dy;
        evUntil = System.nanoTime() + 150000000L;
        evLive = true;
    }

    public static void clearAim(int who) {
        if (owner == who) aimSet = false;
    }

    public static void release(int who) {
        if (owner == who) releaseAll();
    }

    public static void releaseAll() {
        evLive = false;
        live = false;
        clear();
        owner = NONE;
    }

    /** Current owner, or NONE when nothing is being faked. */
    public static int owner() {
        return isLive() ? owner : NONE;
    }

    /** Movement keys being faked right now (-1/0/1): the evade layer when live, else the owner's keys. */
    public static int currentMoveX() { return evadeLive() ? evX : (isLive() ? moveX : 0); }

    public static int currentMoveY() { return evadeLive() ? evY : (isLive() ? moveY : 0); }

    /** True while the evade layer (dodge / escape) drives the movement keys. */
    public static boolean evadeLive() { return evLive && System.nanoTime() - evUntil < 0; }

    public static boolean isMoving() {
        return isLive() && (moveX != 0 || moveY != 0);
    }

    private static void clear() {
        moveX = 0;
        moveY = 0;
        mouse1 = false;
        aimSet = false;
    }

    private static boolean isLive() {
        if (!live) return false;
        if (System.nanoTime() - until >= 0) {
            live = false;
            clear();
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ patch delegates

    /** Control.isDown exit. Hot path: one volatile read when nothing is faked. */
    public static boolean controlDown(Control c, boolean real) {
        if (real) return real;
        if (evLive && (c == Control.MOVE_LEFT || c == Control.MOVE_RIGHT || c == Control.MOVE_UP || c == Control.MOVE_DOWN)) {
            if (System.nanoTime() - evUntil >= 0) evLive = false;
            else if (c == Control.MOVE_LEFT) return evX < 0;
            else if (c == Control.MOVE_RIGHT) return evX > 0;
            else if (c == Control.MOVE_UP) return evY < 0;
            else return evY > 0;
        }
        if (!live) return real;
        try {
            if (!isLive()) return false;
            if (c == Control.MOUSE1) return mouse1;
            int x = moveX, y = moveY;
            if (x == 0 && y == 0) return false;
            if (c == Control.MOVE_LEFT) return x < 0;
            if (c == Control.MOVE_RIGHT) return x > 0;
            if (c == Control.MOVE_UP) return y < 0;
            if (c == Control.MOVE_DOWN) return y > 0;
        } catch (Throwable t) {
            live = false;
            Hooks.report(SLOT, "input", t);
        }
        return real;
    }

    /** PlayerMob.runClientAttack enter. @return x in the high int, y in the low int. */
    public static long attackPoint(PlayerMob player, PlayerInventorySlot slot, int x, int y) {
        try {
            if (live && aimSet && isLive() && player != null && player.isClient() && !soloassist.Keys.userClicking()) return pack(aimX, aimY);
        } catch (Throwable t) { Hooks.report(SLOT, "input", t); }
        return AimAssist.attack(player, slot, x, y);
    }

    /** MousePositionAttackHandler.getNextClientLevelPos exit. */
    public static Point handlerPos(AttackHandler handler, PlayerMob player, Point ret) {
        try {
            if (live && aimSet && isLive() && player != null && player.isClient() && !soloassist.Keys.userClicking()) return new Point(aimX, aimY);
        } catch (Throwable t) { Hooks.report(SLOT, "input", t); }
        return AimAssist.handlerPos(handler, player, ret);
    }

    /** MouseAngleAttackHandler.getNextClientAngle exit. */
    public static int handlerAngle(AttackHandler handler, PlayerMob player, GameCamera camera, int ret) {
        try {
            if (live && aimSet && isLive() && player != null && player.isClient() && !soloassist.Keys.userClicking()) {
                float dx = aimX - player.x, dy = aimY - player.y;
                if (dx != 0f || dy != 0f) return (int) GameMath.fixAngle(GameMath.getAngle(new Point2D.Float(dx, dy)));
                return ret;
            }
        } catch (Throwable t) { Hooks.report(SLOT, "input", t); }
        return AimAssist.handlerAngle(handler, player, camera, ret);
    }

    /** PlaceItemAttackHandler.getNextClientLevelPos exit (held pickaxe / axe / shovel, also block placing). */
    public static Point toolPos(PlayerMob player, Point ret) {
        try {
            if (live && aimSet && isLive() && player != null && player.isClient() && !soloassist.Keys.userClicking()) return new Point(aimX, aimY);
        } catch (Throwable t) { Hooks.report(SLOT, "input", t); }
        return ret;
    }

    private static long pack(int x, int y) { return soloassist.util.Num.pack(x, y); }
}
