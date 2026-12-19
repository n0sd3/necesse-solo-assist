package soloassist.auto;

import java.awt.Rectangle;
import java.awt.geom.Line2D;
import java.awt.geom.Point2D;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.ai.behaviourTree.leaves.ChaserAINode;
import necesse.entity.mobs.attackHandler.AttackHandler;
import necesse.entity.mobs.attackHandler.GreatbowAttackHandler;
import necesse.entity.mobs.attackHandler.GreatswordAttackHandler;
import necesse.engine.util.LineHitbox;
import necesse.entity.projectile.Projectile;
import necesse.inventory.InventoryItem;
import necesse.inventory.PlayerInventory;
import necesse.level.maps.CollisionFilter;
import necesse.inventory.item.Item;
import necesse.inventory.item.toolItem.ToolDamageItem;
import necesse.inventory.item.toolItem.ToolItem;
import necesse.inventory.item.toolItem.glaiveToolItem.GlaiveToolItem;
import necesse.inventory.item.toolItem.miscToolItem.NetToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.ProjectileToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.DynamiteStickToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.IronBombToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.ThrowToolItem;
import necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.TileBombToolItem;
import necesse.inventory.item.toolItem.spearToolItem.SpearToolItem;
import necesse.inventory.item.toolItem.swordToolItem.SwordToolItem;
import soloassist.AimAssist;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;
import soloassist.Keys;

/**
 * Combat helpers: auto-attack the aim-assist target while the aim key is held (Config.aimAutoAttack) and
 * "best weapon on the hotbar". Also the attack step the autonomous guard mode uses.
 * Client thread only. Reference: actions.md (c), (f); combat_aim.md.
 */
public final class Combat {
    private static final int SLOT = 15;
    private static final long TARGET_FRESH_MILLIS = 250; // AimAssist refreshes its candidate every drawn frame
    private static final float MAX_LEAD = 96f;           // same cap as AimAssist
    private static final int MAX_PROJECTILE_REACH = 640; // "sane" distance: roughly what is on screen
    private static final int MAX_CHARGE_TICKS = 80;      // never hold a charge longer than 4 s
    private static final int RELEASE_TICKS = 3;          // button-up time that lets a charged shot go

    private static int ticks;
    // auto-attack (aim key held)
    private static boolean holdActive;      // conditions were met on the previous tick
    private static boolean swappedThisHold;
    private static int lastTargetID = -1;
    private static int attackFromTick;      // reaction delay after a new target
    // charge handling, one slot per InputFake owner (index = owner)
    private static final int[] chargeTicks = new int[4];
    private static final int[] releaseUntil = new int[4];
    private static long lastChatAt;

    private Combat() {}

    /** Called by Automation.tick at 20 Hz (gates checked, no menu open, no autonomous mode running). */
    public static void tick(Ctx c) {
        ticks++;
        PlayerMob me = c.me;
        boolean want = Config.aimAutoAttack && Config.aimAssist && Keys.aimHeld() && !Keys.userClicking()
                && holdingWeapon(c) && !c.game.formManager.isMouseOver();
        int id = want ? AimAssist.targetUniqueID : -1;
        if (id == -1 || System.currentTimeMillis() - AimAssist.targetTime > TARGET_FRESH_MILLIS) {
            // letting go of the faked button is also what fires a half-charged shot
            if (holdActive) InputFake.release(InputFake.COMBAT);
            holdActive = false;
            if (!want) swappedThisHold = false;
            lastTargetID = -1;
            return;
        }
        holdActive = true;
        if (id != lastTargetID) {
            lastTargetID = id;
            attackFromTick = ticks + 2 + (ticks & 3); // 100..250 ms before reacting to a new target
        }
        AttackHandler h = me.getAttackHandler();
        if (h != null) {
            // charged / continuous weapon already running: the patched handlers follow the assist target
            if (!h.isFromInteract()) holdButton(me, InputFake.COMBAT, h);
            return;
        }
        if (ticks < attackFromTick || !buttonRested(InputFake.COMBAT) || !Act.readyToAttack(me)) return;
        Mob tgt = AimAssist.pick(me, c.camera.getMouseLevelPosX(), c.camera.getMouseLevelPosY());
        if (tgt != null && autoWeapon(c, tgt)) {
            attackFromTick = ticks + 3; // let the swap reach the server before the first swing
            return;
        }
        // no swing before the target is in reach and visible (the swap above is free, so it happens regardless)
        if (!inReach(me, tgt)) return;
        // the runClientAttack patch snaps this onto the target and adds the lead
        if (Act.attackAt(me, AimAssist.targetX, AimAssist.targetY)) afterAttackStarted(me, InputFake.COMBAT);
    }

    /**
     * Selects the hotbar slot with the strongest weapon (approximate DPS). Hotkey / menu button: works with the
     * automation master switch off. @return the slot selected, or -1 when nothing changed.
     */
    public static int selectBestWeapon(Ctx c, boolean announce) {
        if (!Act.canAct(c)) return -1;
        PlayerMob me = c.me;
        if (me.hotbarLocked) {
            if (announce) say(c, "Barra de atalhos travada: troca de arma ignorada.");
            return -1;
        }
        int best = bestWeaponSlot(c);
        if (best == -1) {
            if (announce) say(c, "Nenhuma arma utilizavel na barra de atalhos.");
            return -1;
        }
        if (best == me.getSelectedSlot()) {
            if (announce) say(c, "A melhor arma ja esta na mao.");
            return -1;
        }
        if (!Act.selectHotbar(me, best)) return -1; // mid-attack: try again after the swing
        if (announce) {
            InventoryItem ii = me.getInv().main.getItem(best);
            if (ii != null) say(c, "Arma: " + ii.item.getDisplayName(ii) + " (slot " + (best + 1) + ").");
        }
        return best;
    }

    /** Hotbar slot (0..9) of the strongest weapon, or -1 when the hotbar holds none. */
    public static int bestWeaponSlot(Ctx c) {
        PlayerMob me = c.me;
        if (me.hotbarLocked) return -1;
        PlayerInventory main = me.getInv().main;
        int best = -1;
        double bestDps = 0;
        for (int i = 0; i <= 9; i++) {
            double d = weaponDps(me, main.getItem(i));
            // a small bonus keeps the current weapon on near ties so the selection does not flip back and forth
            if (i == me.getSelectedSlot()) d *= 1.05;
            if (d > bestDps) { bestDps = d; best = i; }
        }
        return best;
    }

    /** The selected hotbar item is something auto-attack may use (a weapon, not a tool / placeable). */
    public static boolean holdingWeapon(Ctx c) {
        return isWeapon(Act.heldItem(c.me));
    }

    /** Same notion of "weapon" the aim assist uses. */
    public static boolean isWeapon(InventoryItem inv) {
        if (inv == null) return false;
        Item i = inv.item;
        if (i instanceof ToolDamageItem || i instanceof NetToolItem || i instanceof DynamiteStickToolItem
                || i instanceof IronBombToolItem || i instanceof TileBombToolItem) return false;
        return i instanceof ProjectileToolItem || i instanceof SwordToolItem
                || i instanceof SpearToolItem || i instanceof GlaiveToolItem;
    }

    /** Reach of the selected weapon in level pixels (melee range or a sane projectile distance), 0 without one. */
    public static int weaponReach(Ctx c) {
        return reach(Act.heldItem(c.me));
    }

    /**
     * One step of attacking a mob for {@code owner} (InputFake.COMBAT or InputFake.AUTONOMOUS) with the selected
     * weapon: forced aim (lead included), click when ready, held button for charged weapons. Never moves.
     * @return true while the mob is a valid target in reach.
     */
    public static boolean attack(Ctx c, int owner, Mob target) {
        PlayerMob me = c.me;
        InventoryItem held = Act.heldItem(me);
        if (target == null || !isWeapon(held) || !validTarget(me, target)) return false;
        Rectangle hb = target.getHitBox();
        float tx = hb.x + hb.width / 2f, ty = hb.y + hb.height / 2f;
        float dx = tx - me.x, dy = ty - me.y;
        double edge = Math.sqrt(dx * dx + dy * dy) - Math.max(hb.width, hb.height) / 2.0;
        if (edge > reach(held)) return false;
        if (!clearShot(me, target)) return false;

        if (Config.aimLead && held.item instanceof ProjectileToolItem) {
            ProjectileToolItem pti = (ProjectileToolItem) held.item;
            float v = AimAssist.projectileSpeed(pti, held, me);
            if (v > 0) {
                Point2D.Float p = Projectile.getPredictedTargetPos(target, me.x, me.y, v, 0f);
                float lx = p.x - target.x, ly = p.y - target.y;
                float len = (float) Math.sqrt(lx * lx + ly * ly);
                if (len > MAX_LEAD) { lx *= MAX_LEAD / len; ly *= MAX_LEAD / len; }
                if (!Float.isNaN(lx) && !Float.isNaN(ly)) { tx += lx; ty += ly; }
            }
        }
        int ax = Math.round(tx), ay = Math.round(ty);
        if (!InputFake.aim(owner, ax, ay)) return true; // another owner holds the input right now: wait

        AttackHandler h = me.getAttackHandler();
        if (h != null) {
            if (!h.isFromInteract()) holdButton(me, owner, h);
            return true;
        }
        InputFake.mouse1(owner, false);
        if (buttonRested(owner) && Act.readyToAttack(me) && Act.attackAt(me, ax, ay)) afterAttackStarted(me, owner);
        return true;
    }

    public static void onLeftWorld() {
        holdActive = false;
        swappedThisHold = false;
        lastTargetID = -1;
        for (int i = 0; i < chargeTicks.length; i++) { chargeTicks[i] = 0; releaseUntil[i] = 0; }
    }

    // ------------------------------------------------------------------ line of fire

    private static final float SHOT_WIDTH = 20f;

    /**
     * Can the held weapon hit this mob without something solid in between? Melee uses the game's own thin-line check.
     * A projectile has a width, so the line is also tested with that width (the thin line slips between a tree and a
     * wall corner that the arrow would hit); it stops at the edge of the target so a mob standing against a wall
     * is still shootable.
     */
    public static boolean clearShot(PlayerMob me, Mob target) {
        if (!ChaserAINode.hasLineOfSightToTarget(me, target)) return false;
        InventoryItem held = Act.heldItem(me);
        if (held == null || !(held.item instanceof ProjectileToolItem)) return true;
        Rectangle hb = target.getHitBox();
        float tx = hb.x + hb.width / 2f, ty = hb.y + hb.height / 2f;
        float dx = tx - me.x, dy = ty - me.y;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        float stop = Math.min(len, Math.max(hb.width, hb.height) / 2f + 4f);
        if (len - stop < 6f) return true; // practically touching
        float ex = tx - dx / len * stop, ey = ty - dy / len * stop;
        return !me.getLevel().collides(new LineHitbox(new Line2D.Float(me.x, me.y, ex, ey), SHOT_WIDTH),
                new CollisionFilter().projectileCollision());
    }

    // ------------------------------------------------------------------ short / long range weapon choice

    private static final int MELEE_IN = 90, MELEE_OUT = 150; // edge distance (px): swap to melee inside, back to ranged outside
    private static final int SWAP_COOLDOWN_TICKS = 20;
    private static int lastSwapTick = -1000;

    public static boolean isRanged(InventoryItem ii) {
        return ii != null && ii.item instanceof ProjectileToolItem && isWeapon(ii);
    }

    /** Best usable weapon slot of one kind (ranged or melee), or -1. Ammo, mana and cooldown rules apply (weaponDps). */
    public static int bestSlotOfKind(Ctx c, boolean ranged) {
        PlayerMob me = c.me;
        PlayerInventory main = me.getInv().main;
        int best = -1;
        double bestDps = 0;
        for (int i = 0; i <= 9; i++) {
            InventoryItem ii = main.getItem(i);
            if (!isWeapon(ii) || isRanged(ii) != ranged) continue;
            double d = weaponDps(me, ii);
            if (i == me.getSelectedSlot()) d *= 1.05;
            if (d > bestDps) { bestDps = d; best = i; }
        }
        return best;
    }

    /**
     * Swaps the hotbar to the right kind of weapon for this target: melee when it is close, a ranged weapon when it
     * is further away, with hysteresis so the choice does not flip at the border. Falls back to whatever kind is
     * usable (no ammo, no mana, no sword). Only when auto best weapon is on, the hotbar is free and nothing is mid-swing.
     * @return true when the selected slot changed.
     */
    public static boolean autoWeapon(Ctx c, Mob target) {
        if (!Config.autoBestWeapon || target == null) return false;
        PlayerMob me = c.me;
        if (me.hotbarLocked || !Act.readyToAttack(me) || ticks - lastSwapTick < SWAP_COOLDOWN_TICKS) return false;
        Rectangle hb = target.getHitBox();
        float dx = hb.x + hb.width / 2f - me.x, dy = hb.y + hb.height / 2f - me.y;
        double edge = Math.sqrt(dx * dx + dy * dy) - Math.max(hb.width, hb.height) / 2.0;
        boolean heldRanged = isRanged(Act.heldItem(me));
        boolean wantMelee = edge <= (heldRanged ? MELEE_IN : MELEE_OUT);
        int melee = bestSlotOfKind(c, false), ranged = bestSlotOfKind(c, true);
        int slot = wantMelee ? (melee != -1 ? melee : ranged) : (ranged != -1 ? ranged : melee);
        if (slot == -1 || slot == me.getSelectedSlot()) return false;
        if (!Act.selectHotbar(me, slot)) return false;
        lastSwapTick = ticks;
        return true;
    }

    /** Longest reach among the weapons auto-attack may use: the held one, or any usable hotbar weapon with auto weapon on. */
    public static int maxWeaponReach(Ctx c) {
        PlayerMob me = c.me;
        int r = weaponReach(c);
        if (!Config.autoBestWeapon || me.hotbarLocked) return r;
        PlayerInventory main = me.getInv().main;
        for (int i = 0; i <= 9; i++) {
            InventoryItem ii = main.getItem(i);
            if (isWeapon(ii) && weaponDps(me, ii) > 0) r = Math.max(r, reach(ii));
        }
        return r;
    }

    /** True when a melee weapon is usable from the hotbar (auto weapon on): ranged guards then fight up close instead of retreating. */
    public static boolean hasMeleeOption(Ctx c) {
        return Config.autoBestWeapon && !c.me.hotbarLocked && bestSlotOfKind(c, false) != -1;
    }

    // ------------------------------------------------------------------ internals

    /** False for the few ticks the button is deliberately up after a charged shot. */
    private static boolean buttonRested(int owner) {
        return owner < 0 || owner >= releaseUntil.length || now() >= releaseUntil[owner];
    }

    // wall-clock tick counter: attack() is driven by Autonomous, tick() by Automation, never both at once
    private static int now() {
        return (int) (System.nanoTime() / 50000000L);
    }

    /** A handler-driven weapon only lives while the attack button is down: hold it from the first tick on. */
    private static void afterAttackStarted(PlayerMob me, int owner) {
        if (owner < 0 || owner >= chargeTicks.length) return;
        chargeTicks[owner] = 0;
        if (me.getAttackHandler() != null) InputFake.mouse1(owner, true);
    }

    /** Keeps the faked button down on a live handler, and lets go when a charge weapon is fully drawn. */
    private static void holdButton(PlayerMob me, int owner, AttackHandler h) {
        if (owner < 0 || owner >= chargeTicks.length) return;
        int n = now();
        if (n < releaseUntil[owner]) { InputFake.mouse1(owner, false); return; }
        boolean charge = false, full = false;
        if (h instanceof GreatbowAttackHandler) {
            charge = true;
            GreatbowAttackHandler g = (GreatbowAttackHandler) h;
            full = g.fullyCharged || g.getChargePercent() >= 1f;
        } else if (h instanceof GreatswordAttackHandler) {
            charge = true;
            full = ((GreatswordAttackHandler) h).getChargePercent() >= 1f;
        }
        if (charge && (full || ++chargeTicks[owner] > MAX_CHARGE_TICKS)) {
            // the game ends the handler (= fires) on its next movement tick once MOUSE1 reads as up
            chargeTicks[owner] = 0;
            releaseUntil[owner] = n + RELEASE_TICKS;
            InputFake.mouse1(owner, false);
            return;
        }
        InputFake.mouse1(owner, true);
    }

    /** The same rule attack() applies before it swings: inside the weapon's reach and with line of sight. */
    private static boolean inReach(PlayerMob me, Mob target) {
        if (target == null) return false;
        InventoryItem held = Act.heldItem(me);
        if (!isWeapon(held) || !validTarget(me, target)) return false;
        Rectangle hb = target.getHitBox();
        float dx = hb.x + hb.width / 2f - me.x, dy = hb.y + hb.height / 2f - me.y;
        double edge = Math.sqrt(dx * dx + dy * dy) - Math.max(hb.width, hb.height) / 2.0;
        return edge <= reach(held) && clearShot(me, target);
    }

    private static boolean validTarget(PlayerMob me, Mob m) {
        return !m.removed() && m.isHostile && m.isVisible() && m.getLevel() == me.getLevel()
                && m.canBeTargeted(me, me.getNetworkClient());
    }

    private static int reach(InventoryItem ii) {
        if (!isWeapon(ii)) return 0;
        int r = ((ToolItem) ii.item).getAttackRange(ii);
        if (ii.item instanceof ProjectileToolItem) return r <= 0 ? 400 : Math.min(r, MAX_PROJECTILE_REACH);
        return Math.max(r, 0);
    }

    /** actions.md (f): damage per second from the item's own numbers; 0 for anything auto-attack would not use. */
    private static double weaponDps(PlayerMob me, InventoryItem ii) {
        if (!isWeapon(ii)) return 0;
        try {
            ToolItem t = (ToolItem) ii.item;
            if (t.getManaCost(ii) > me.getMana()) return 0;
            if (t.canAttack(me.getLevel(), (int) me.x, (int) me.y, me, ii) != null) return 0; // no ammo, wrong place...
            int dmg = t.getAttackDamageValue(ii, me);
            int ms = Math.max(t.getAttackAnimTime(ii, me), t.getAttackCooldownTime(ii, me));
            return ms <= 0 ? 0 : dmg * 1000.0 / ms * (1.0 + t.getCritChance(ii, me));
        } catch (Throwable t) {
            Hooks.report(SLOT, "combate", t);
            return 0;
        }
    }

    private static void say(Ctx c, String msg) {
        long now = System.currentTimeMillis();
        if (now - lastChatAt < 1000) return;
        lastChatAt = now;
        Hooks.chat(c, msg);
    }
}
