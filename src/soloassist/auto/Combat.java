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
    private static final int RELEASE_TICKS = 2;          // button-up time that lets a charged shot go

    private static int ticks;
    // auto-attack (aim key held)
    private static boolean holdActive;      // conditions were met on the previous tick
    private static boolean swappedThisHold;
    private static int lastTargetID = -1;
    private static long attackFromMs;      // reaction delay after a new target (wall clock)
    private static boolean armed;           // the last tick wanted to attack: frame() may fire the moment the weapon is ready
    // charge handling, one slot per InputFake owner (index = owner)
    private static final int[] chargeTicks = new int[4];
    private static final int[] releaseUntil = new int[4];
    private static long lastChatAt, lastAmmoNotice;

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
            armed = false;
            return;
        }
        armed = false;
        // a thrown boomerang blocks the next throw until it returns: that is waiting, not missing ammo
        if (inFlight(me, Act.heldItem(me))) { InputFake.mouse1(InputFake.COMBAT, false); return; }
        if (!canUse(me, Act.heldItem(me)) && me.getAttackHandler() == null) {
            InventoryItem held = Act.heldItem(me);
            if (System.currentTimeMillis() - lastAmmoNotice > 8000L && held != null) {
                lastAmmoNotice = System.currentTimeMillis();
                Hooks.chat(c, "Sem municao ou mana para " + held.item.getDisplayName(held) + ": ataque automatico parado."
                        + (Config.autoBestWeapon ? "" : " Ligue a troca automatica de arma no menu."));
            }
            InputFake.mouse1(InputFake.COMBAT, false);
            if (!Config.autoBestWeapon || !autoWeapon(c, AimAssist.pick(me, c.camera.getMouseLevelPosX(), c.camera.getMouseLevelPosY()), true, InputFake.COMBAT)) return;
        }
        holdActive = true;
        if (id != lastTargetID) {
            lastTargetID = id;
            attackFromMs = System.currentTimeMillis() + reactionMs(me);
        }
        AttackHandler h = me.getAttackHandler();
        if (h != null) {
            // charged / continuous weapon already running: the patched handlers follow the assist target
            if (!h.isFromInteract()) holdButton(me, InputFake.COMBAT, h);
            return;
        }
        armed = true;
        fire(c, true);
    }

    /** True while the hold-key auto attack owns the attack (FightCore yields to it). */
    public static boolean engaged() { return holdActive; }

    public static int reactionMs(PlayerMob me) {
        return Reaction.attackMs();
    }

    /**
     * Every drawn frame (same thread as the game tick): swings the moment the weapon is ready instead of waiting for
     * the next 20 Hz tick, which would add up to 50 ms to every attack.
     */
    public static void frame(Ctx c) {
        if (!armed || !holdActive || c.me.getAttackHandler() != null) return;
        if (Autonomous.isActive() || Act.inMenu(c) || !Act.canAct(c)) return;
        fire(c, false);
    }

    /**
     * The first swing is a click; after it the game repeats the attack by itself, every frame and at the weapon's own
     * speed, for as long as the attack button is down (PlayerMob.constantAttack). So from then on this only holds the
     * faked button while the target is in reach and visible, and lets go when it is not.
     */
    private static void fire(Ctx c, boolean mayWait) {
        PlayerMob me = c.me;
        if (System.currentTimeMillis() < attackFromMs) return;
        Mob tgt = AimAssist.pick(me, c.camera.getMouseLevelPosX(), c.camera.getMouseLevelPosY());
        if (mayWait && tgt != null && autoWeapon(c, tgt, Config.autoBestWeapon, InputFake.COMBAT)) {
            attackFromMs = System.currentTimeMillis() + 50; // let the swap reach the server before the first swing
            return;
        }
        // no swing before the target is in reach and visible (the swap above is free, so it happens regardless)
        if (!inReach(me, tgt)) { InputFake.mouse1(InputFake.COMBAT, false); return; }
        if (!buttonRested(InputFake.COMBAT)) return;
        if (me.constantAttack) { InputFake.mouse1(InputFake.COMBAT, true); return; }
        if (!Act.readyToAttack(me)) return;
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
        if (target == null || !isWeapon(held) || !validTarget(me, target) || !canUse(me, held)) return false;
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
                Point2D.Float p = soloassist.Lead.predict(me, target, v);
                tx = p.x;
                ty = p.y;
            }
        }
        int ax = Math.round(tx), ay = Math.round(ty);
        if (!InputFake.aim(owner, ax, ay)) return true; // another owner holds the input right now: wait

        AttackHandler h = me.getAttackHandler();
        if (h != null) {
            if (!h.isFromInteract()) holdButton(me, owner, h);
            return true;
        }
        if (me.constantAttack && buttonRested(owner)) {
            // the game repeats the attack by itself every frame while the button is down, at the weapon's own speed
            InputFake.mouse1(owner, true);
            return true;
        }
        InputFake.mouse1(owner, false);
        if (buttonRested(owner) && Act.readyToAttack(me) && Act.attackAt(me, ax, ay)) afterAttackStarted(me, owner);
        return true;
    }

    /**
     * One step of attacking at a level point (the cursor) for {@code owner} without a forced aim: the aim assist may
     * still redirect it. Same click / held button / charge rules as attack(). Never moves.
     * @return false when the held weapon cannot be used now.
     */
    public static boolean attackPoint(Ctx c, int owner, int x, int y) {
        PlayerMob me = c.me;
        InventoryItem held = Act.heldItem(me);
        if (!isWeapon(held) || !canUse(me, held)) return false;
        if (!InputFake.claim(owner)) return true; // another owner holds the input right now: wait
        InputFake.clearAim(owner);
        AttackHandler h = me.getAttackHandler();
        if (h != null) {
            if (!h.isFromInteract()) holdButton(me, owner, h);
            return true;
        }
        if (me.constantAttack && buttonRested(owner)) {
            InputFake.mouse1(owner, true);
            return true;
        }
        InputFake.mouse1(owner, false);
        if (buttonRested(owner) && Act.readyToAttack(me) && Act.attackAt(me, x, y)) afterAttackStarted(me, owner);
        return true;
    }

    /** Edge distance (hit box centre distance minus half its larger side) from the player to a mob, level px. */
    public static double edgeDistance(PlayerMob me, Mob m) {
        Rectangle hb = m.getHitBox();
        float dx = hb.x + hb.width / 2f - me.x, dy = hb.y + hb.height / 2f - me.y;
        return Math.sqrt(dx * dx + dy * dy) - Math.max(hb.width, hb.height) / 2.0;
    }

    /** Reach in level px of any weapon item (0 for non weapons). */
    public static int reachOf(InventoryItem ii) {
        return reach(ii);
    }

    /** A ranged weapon is held (anything past the short range class: bows, guns, staffs, throwables). */
    public static boolean holdingRanged(Ctx c) {
        InventoryItem held = Act.heldItem(c.me);
        return isWeapon(held) && (held.item instanceof ProjectileToolItem || tierOf(held) != TIER_SHORT);
    }

    /**
     * autoWeapon with context: with Config.fightWeaponContext and a boss close by, the strongest weapon on the
     * hotbar (DPS) instead of the range class choice. Same swap cooldown and mid-swing rules.
     * @return true when the selected slot changed.
     */
    public static boolean autoWeaponContext(Ctx c, Mob target, boolean enabled, int owner) {
        if (!enabled || target == null) return false;
        if (Config.fightWeaponContext && bossClose(c, target)) {
            PlayerMob me = c.me;
            if (me.hotbarLocked || ticks - lastSwapTick < SWAP_COOLDOWN_TICKS) return false;
            int slot = bestWeaponSlot(c);
            if (slot == -1 || slot == me.getSelectedSlot()) return false;
            if (!Act.readyToAttack(me)) { InputFake.mouse1(owner, false); return false; }
            if (!Act.selectHotbar(me, slot)) return false;
            me.constantAttack = false;
            lastSwapTick = ticks;
            return true;
        }
        return autoWeapon(c, target, true, owner);
    }

    private static final float BOSS_CONTEXT_PX = 25 * 32f;

    private static boolean bossClose(Ctx c, Mob target) {
        if (target.isBoss()) return true;
        Mob b = FightBosses.boss();
        if (b == null) b = Act.bossNearby(c.me);
        if (b == null || b.removed()) return false;
        float dx = b.x - c.me.x, dy = b.y - c.me.y;
        return dx * dx + dy * dy <= BOSS_CONTEXT_PX * BOSS_CONTEXT_PX;
    }

    public static void onLeftWorld() {
        holdActive = false;
        armed = false;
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
        if (Config.avoidNpcFire && npcInLine(me, target) != null) return false;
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

    /** Extra width (px, each side) of the attack line when looking for friendly mobs standing in it. */
    private static final int NPC_MARGIN = 6;

    /**
     * A non-hostile mob (settler, villager, traveller, animal...) standing between the player and the target, or
     * null. Summons, pets and mounts (anyone's) are ignored: they are always around and are not hit by your attacks.
     * Only mobs closer than the target count. Cached per target for one game tick (clearShot calls it per candidate).
     */
    public static Mob npcInLine(PlayerMob me, Mob target) {
        if (target == null) return null;
        long tick = System.nanoTime() / 50000000L;
        int id = target.getUniqueID();
        int slot = (id & 0x7fffffff) % NPC_CACHE;
        if (npcTick[slot] == tick && npcId[slot] == id && npcMeX[slot] == me.x && npcMeY[slot] == me.y) return npcHit[slot];
        Mob r = npcInLineScan(me, target);
        npcTick[slot] = tick; npcId[slot] = id; npcMeX[slot] = me.x; npcMeY[slot] = me.y; npcHit[slot] = r;
        return r;
    }

    private static final int NPC_CACHE = 32;
    private static final long[] npcTick = new long[NPC_CACHE];
    private static final int[] npcId = new int[NPC_CACHE];
    private static final float[] npcMeX = new float[NPC_CACHE], npcMeY = new float[NPC_CACHE];
    private static final Mob[] npcHit = new Mob[NPC_CACHE];

    /** Drops cached mob references (world exit). */
    public static void clearNpcCache() {
        for (int i = 0; i < NPC_CACHE; i++) { npcHit[i] = null; npcTick[i] = 0; }
    }

    private static Mob npcInLineScan(PlayerMob me, Mob target) {
        Rectangle thb = target.getHitBox();
        float tx = thb.x + thb.width / 2f, ty = thb.y + thb.height / 2f;
        float dx = tx - me.x, dy = ty - me.y;
        float distSq = dx * dx + dy * dy;
        if (distSq < 1f) return null;
        float len = (float) Math.sqrt(distSq);
        Mob mount = me.getMount();
        Mob found = null;
        float foundSq = Float.MAX_VALUE;
        for (Mob m : me.getLevel().entityManager.mobs) {
            if (m == null || m == me || m == target || m == mount || m.isHostile || m.removed() || !m.isVisible()) continue;
            float mx = m.x - me.x, my = m.y - me.y;
            float mSq = mx * mx + my * my;
            if (mSq >= distSq || mx * dx + my * dy <= 0f) continue; // behind the target or behind the player
            if (Math.abs(mx * dy - my * dx) / len > 80f) continue;  // far off the line: no hit box needed
            if (m.isSummoned || m.getRider() != null) continue;
            try { if (m.getFollowingMob() != null) continue; } catch (Throwable t) { /* no follow info: count it */ }
            Rectangle r = m.getHitBox();
            if (r == null) continue;
            int x0 = r.x - NPC_MARGIN, y0 = r.y - NPC_MARGIN, w = r.width + 2 * NPC_MARGIN, h = r.height + 2 * NPC_MARGIN;
            if (!soloassist.util.FightMath.segmentHitsRect(me.x, me.y, tx, ty, x0, y0, w, h)) continue;
            if (mSq < foundSq) { found = m; foundSq = mSq; }
        }
        return found;
    }


    // ------------------------------------------------------------------ short / medium / long range weapon choice

    public static final int TIER_SHORT = 0, TIER_MEDIUM = 1, TIER_LONG = 2;
    /** A weapon is short range up to this reach (swords, spears, glaives), medium up to the next, long beyond. */
    private static final int SHORT_REACH = 170, MEDIUM_REACH = 420;
    private static final int HYSTERESIS = 40;           // px past a band border before the choice flips back
    private static final int SWAP_COOLDOWN_TICKS = 10;
    private static int lastSwapTick = -1000;

    /** Range class of a weapon by its real reach (data driven, so mods and odd weapons land where they belong). */
    public static int tierOf(InventoryItem ii) {
        int r = reach(ii);
        return r <= SHORT_REACH ? TIER_SHORT : (r <= MEDIUM_REACH ? TIER_MEDIUM : TIER_LONG);
    }

    /** Best usable weapon slot of one range class, or -1. Ammo, mana and cooldown rules apply (weaponDps). */
    public static int bestSlotOfTier(Ctx c, int tier) {
        PlayerMob me = c.me;
        PlayerInventory main = me.getInv().main;
        int best = -1;
        double bestDps = 0;
        for (int i = 0; i <= 9; i++) {
            InventoryItem ii = main.getItem(i);
            if (!isWeapon(ii) || tierOf(ii) != tier) continue;
            double d = weaponDps(me, ii);
            if (i == me.getSelectedSlot()) d *= 1.05;
            if (d > bestDps) { bestDps = d; best = i; }
        }
        return best;
    }

    /** Upper edge distance of a range class under the menu settings (long has none). */
    private static int upper(int tier) {
        return tier == TIER_SHORT ? Config.weaponShortPx : (tier == TIER_MEDIUM ? Config.weaponMediumPx : Integer.MAX_VALUE);
    }

    /** The range class that suits an edge distance, sticking with the held one near a border (hysteresis). */
    static int desiredTier(double edge, int held) {
        int t = edge <= Config.weaponShortPx ? TIER_SHORT : (edge <= Config.weaponMediumPx ? TIER_MEDIUM : TIER_LONG);
        if (held < 0 || held == t) return t;
        if (held < t && edge <= upper(held) + HYSTERESIS) return held;                 // target moved out, keep the shorter weapon a bit longer
        if (held > t && edge >= upper(held - 1) - HYSTERESIS) return held;            // target came in, keep the longer weapon a bit longer
        return t;
    }

    /**
     * Swaps the hotbar to the weapon class that suits this target: short range up close, medium range in between,
     * long range far away, with hysteresis at the borders. When the wanted class has no usable weapon (no ammo, no
     * mana, none on the hotbar) the nearest class is used, the longer one first. Only with auto weapon on, a free
     * hotbar and nothing mid-swing. @return true when the selected slot changed.
     */
    public static boolean autoWeapon(Ctx c, Mob target, boolean enabled, int owner) {
        int slot = pickSlot(c, target, enabled);
        if (slot == -1) return false;
        PlayerMob me = c.me;
        if (!Act.readyToAttack(me)) {
            // a held button keeps the next swing starting the moment the weapon is ready: let go so the swap can happen
            InputFake.mouse1(owner, false);
            return false;
        }
        if (!Act.selectHotbar(me, slot)) return false;
        me.constantAttack = false; // the new weapon decides on its own after its first swing
        lastSwapTick = ticks;
        return true;
    }

    /** The hotbar slot autoWeapon would switch to, or -1 (not enabled, locked hotbar, recently swapped, already right). */
    private static int pickSlot(Ctx c, Mob target, boolean enabled) {
        if (!enabled || target == null) return -1;
        PlayerMob me = c.me;
        if (me.hotbarLocked || ticks - lastSwapTick < SWAP_COOLDOWN_TICKS) return -1;
        Rectangle hb = target.getHitBox();
        float dx = hb.x + hb.width / 2f - me.x, dy = hb.y + hb.height / 2f - me.y;
        double edge = Math.sqrt(dx * dx + dy * dy) - Math.max(hb.width, hb.height) / 2.0;
        InventoryItem held = Act.heldItem(me);
        int want = desiredTier(edge, isWeapon(held) ? tierOf(held) : -1);
        int slot = -1;
        for (int off = 0; off <= 2 && slot == -1; off++) {
            int up = want + off, down = want - off;
            if (up <= TIER_LONG) slot = bestSlotOfTier(c, up);
            if (slot == -1 && off > 0 && down >= TIER_SHORT) slot = bestSlotOfTier(c, down);
        }
        return slot == me.getSelectedSlot() ? -1 : slot;
    }

    /** Longest reach among the weapons auto-attack may use: the held one, or any usable hotbar weapon with auto weapon on. */
    public static int maxWeaponReach(Ctx c, boolean allWeapons) {
        PlayerMob me = c.me;
        int r = weaponReach(c);
        if (!allWeapons || me.hotbarLocked) return r;
        PlayerInventory main = me.getInv().main;
        for (int i = 0; i <= 9; i++) {
            InventoryItem ii = main.getItem(i);
            if (isWeapon(ii) && weaponDps(me, ii) > 0) r = Math.max(r, reach(ii));
        }
        return r;
    }

    /** True when a melee weapon is usable from the hotbar (auto weapon on): ranged guards then fight up close instead of retreating. */
    public static boolean hasMeleeOption(Ctx c, boolean enabled) {
        return enabled && !c.me.hotbarLocked && bestSlotOfTier(c, TIER_SHORT) != -1;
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
        // handler weapons live while the button is down; the rest repeat by themselves while it is held (constantAttack)
        if (me.getAttackHandler() != null || me.constantAttack) InputFake.mouse1(owner, true);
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

    /** Inside the held weapon's reach (edge distance), ignoring walls and NPCs in the line. */
    public static boolean inRawReach(PlayerMob me, Mob target) {
        if (target == null) return false;
        InventoryItem held = Act.heldItem(me);
        if (!isWeapon(held) || !validTarget(me, target) || !canUse(me, held)) return false;
        return edgeDistance(me, target) <= reach(held);
    }

    /** The same rule attack() applies before it swings: inside the weapon's reach and with line of sight. */
    public static boolean inReach(PlayerMob me, Mob target) {
        if (target == null) return false;
        InventoryItem held = Act.heldItem(me);
        if (!isWeapon(held) || !validTarget(me, target) || !canUse(me, held)) return false;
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

    /**
     * The weapon can fire right now: enough mana and whatever canAttack checks (ammo for bows and guns, a target for
     * bombs...). canAttack answers null when it can, an error text otherwise.
     */
    static boolean inFlight(PlayerMob me, InventoryItem ii) {
        if (ii == null || !(ii.item instanceof necesse.inventory.item.toolItem.projectileToolItem.throwToolItem.boomerangToolItem.BoomerangToolItem)) return false;
        ToolItem t = (ToolItem) ii.item;
        return t.getManaCost(ii) <= me.getMana() && !canUse(me, ii);
    }

    public static boolean canUse(PlayerMob me, InventoryItem ii) {
        if (!isWeapon(ii)) return false;
        try {
            ToolItem t = (ToolItem) ii.item;
            if (t.getManaCost(ii) > me.getMana()) return false;
            return t.canAttack(me.getLevel(), (int) me.x, (int) me.y, me, ii) == null;
        } catch (Throwable t) {
            Hooks.report(SLOT, "combate", t);
            return false;
        }
    }

    /** actions.md (f): damage per second from the item's own numbers; 0 for anything auto-attack would not use. */
    private static double weaponDps(PlayerMob me, InventoryItem ii) {
        if (!canUse(me, ii)) return 0; // no ammo, no mana, wrong place...
        try {
            ToolItem t = (ToolItem) ii.item;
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
