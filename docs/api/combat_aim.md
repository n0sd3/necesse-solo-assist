# Necesse combat & aiming API (from javap of Necesse.jar, build dated Dec 2026)

All names/signatures below copied from `javap -p [-c]`. "LP" = level pixels (32 px per tile), ints unless noted.
ByteBuddy 1.12.8 ships in `Resources/lib/byte-buddy-1.12.8.jar` (+ `byte-buddy-agent-1.12.8.jar`); it is NOT inside Necesse.jar.
Patch annotation: `necesse.engine.modLoader.annotations.ModMethodPatch { Class<?> target(); String name(); Class<?>[] arguments(); int priority(); }`
(also `ModConstructorPatch`, `ModCustomPatch`, `ModCustomPatchMethod`, `ModEntry` in the same package).

## 0. Call chain: input -> attack packet (client, local player)

```
MOUSE path
 necesse.engine.state.MainGame  private void lambda$frameTick$7(PlayerMob, TickManager, GameWindow)
   -> player.tickControls(MainGame, boolean isGameTick, GameCamera)          // handles CONTROLLER attack + hotkeys, not mouse click
   -> for each unused InputEvent: player.submitInputEvent(MainGame, InputEvent, GameCamera)
        // computes x = event.pos.sceneX + camera.getX(), y = event.pos.sceneY + camera.getY()
        // if event id == Control.MOUSE1.getKey() and pressed and !formManager.isMouseOver(): tryAttack(x, y)
        // if MOUSE2: runClientInteract(x, y, boolean)
   -> HOLD: if Control.MOUSE1.isDown() && player.constantAttack  -> player.tryAttack(GameCamera)   (every frame)
            if Control.MOUSE2.isDown() && player.constantInteract -> player.runClientInteract(boolean, GameCamera)

 PlayerMob.tryAttack(GameCamera)
   if (Input.lastInputIsController && !ControllerInput.isCursorVisible()) tryControllerAttack();
   else tryAttack(camera.getMouseLevelPosX(), camera.getMouseLevelPosY());
 PlayerMob.tryAttack(int x, int y)                  -> tryAttack(getSelectedItemSlot(), x, y)
 PlayerMob.tryAttack(PlayerInventorySlot, int, int) -> runClientAttack(slot, x, y)        <== ALL mouse paths converge here

CONTROLLER path
 tickControls: if ControllerInput.ATTACK.isJustPressed(): cursor visible ? tryAttack(mouseLP) : tryControllerAttack()
 PlayerMob.tryControllerAttack() -> tryControllerAttack(getSelectedItemSlot()) -> runClientControllerAttack(slot)
 PlayerMob.runClientControllerAttack(PlayerInventorySlot):
     Point2D.Float dir = getControllerAimDir(); lastControllerAimX/Y = dir.x/y;
     Point p = item.item.getControllerAttackLevelPos(getLevel(), dir.x, dir.y, this, item);
     return runClientAttack(slot, p.x, p.y);                                               <== converges too

 PlayerMob.runClientAttack(PlayerInventorySlot slot, int x, int y)   (public boolean)
   - returns false if !GlobalData.getCurrentState().isRunning()
   - if attackHandler != null && attackHandler.isFromInteract(): attackHandler.onMouseInteracted(x, y);
        send PacketPlayerAttackHandler.clientInteractMouse(x, y); return false
   - PARALYZED / INTIMIDATED buff modifiers, objectUser.canAttack(...) gates
   - if isAttacking (multi-hit anim continuation, canAnimAttackAgain && getNextAnimAttackCooldown()<=0): re-attack with x,y
   - if onCooldown return false; if attackHandler!=null && !fromInteract && !attackHandler.canRunAttack(level,x,y,this,item,slot) return false
   - attackSlot = slot; attackingItem = inv item; attackDir = GameMath.normalize(x - this.x, y - this.y)
   - constantAttack = item.item.getConstantUse(item)
   - item.item.canAttack(level, x, y, this, item) must return null
   - Settings.smartMining (or controller w/o cursor) + ToolDamageItem: x,y replaced by ToolDamageItem.getFirstSmartHitTile(...).x/.y
   - seed = Item.getRandomAttackSeed(GameRandom); map = new GNDItemMap(); item.item.setupAttackMapContent(map, level, x, y, this, seed, item)
   - runClientItemAttack(item, x, y, animAttack, slot, seed, map)

 PlayerMob.runClientItemAttack(InventoryItem, int x, int y, int animAttack, PlayerInventorySlot, int seed, GNDItemMap)  (protected)
   - runItemAttack(item, x, y, seed, animAttack, new PlayerInventoryItemAttackSlot(this, slot), map)
        -> ItemAttackerMob.runItemAttack -> Item.onAttack(level, x, y, attackerMob, attackHeight, item, slot, animAttack, seed, map)
   - network.sendPacket(new PacketPlayerAttack(this, attackSlot, item.item, x, y, animAttack, seed, map))
```

`necesse.engine.network.packet.PacketPlayerAttack` public final fields: `float playerX, playerY; int inventoryID, inventorySlot, itemID, attackX, attackY, animAttack, seed; GNDItemMap mapContent`.
Ctor: `PacketPlayerAttack(PlayerMob, PlayerInventorySlot, Item, int attackX, int attackY, int animAttack, int seed, GNDItemMap)`. Server side: `PlayerMob.runServerAttack(PacketPlayerAttack)`.

`necesse.engine.network.packet.PacketPlayerAttackHandler` static factories: `clientEnd()`, `serverEnd()`, `clientInteractMouse(int,int)`, `clientInteractController(float,float)`, `update(Packet)`.

Callers of tryAttack/runClientAttack in the whole jar: `PlayerMob`, `PlayerMob$11`, `MainGame`, `inventory/item/placeableItem/consumableItem/ConsumableItem` only.

## (a) Best interception point

**`necesse.entity.mobs.PlayerMob#runClientAttack(necesse.inventory.PlayerInventorySlot, int, int)`** - `public boolean`, instance.
- arg 0 = slot, **arg 1 = target X, arg 2 = target Y, both int level pixels** (same space as `Mob.x/y`, `GameCamera.getMouseLevelPosX()`).
- Called only on the client for the local player; it is upstream of canAttack, attackDir, smart mining, setupAttackMapContent, Item.onAttack AND the PacketPlayerAttack - so rewriting args keeps the local simulation and the packet consistent.
- Covers: click, held constant attack, controller attack, multi-hit anim continuation, torch hotkey (`tickControls` calls `tryAttack(slot,x,y)` for PLACE_TORCH - filter by item type so you do not redirect torch/placeable/tool use!).

```java
import net.bytebuddy.asm.Advice;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.PlayerMob;
import necesse.inventory.InventoryItem;
import necesse.inventory.PlayerInventorySlot;

@ModMethodPatch(target = PlayerMob.class, name = "runClientAttack",
        arguments = {PlayerInventorySlot.class, int.class, int.class})
public class RunClientAttackPatch {
    @Advice.OnMethodEnter
    static void onEnter(@Advice.This PlayerMob player,
                        @Advice.Argument(0) PlayerInventorySlot slot,
                        @Advice.Argument(value = 1, readOnly = false) int x,
                        @Advice.Argument(value = 2, readOnly = false) int y) {
        InventoryItem inv = player.getInv().getItem(slot);       // PlayerInventoryManager.getItem(PlayerInventorySlot)
        java.awt.Point p = AimAssist.adjust(player, inv, x, y);   // your code; return null to leave untouched
        if (p != null) { x = p.x; y = p.y; }
    }
}
```
Caveat: when an attack handler started from *interact* is active, the same x,y are forwarded to `attackHandler.onMouseInteracted(x, y)`; harmless but be aware.

### Continuous aim (attack handlers) - they do NOT go through runClientAttack
`PlayerMob.attackHandler` (protected field, declared in `necesse.entity.mobs.itemAttacker.ItemAttackerMob`; public getter `ItemAttackerMob.getAttackHandler()`). Base: `necesse.entity.mobs.attackHandler.AttackHandler` (`public final ItemAttackerMob attackerMob; public final ItemAttackSlot slot; public final InventoryItem item; public final int updateInterval;` `public final void tickUpdate(float)` -> `public abstract void onUpdate()`; `protected final void sendPacketUpdate(boolean)` -> `protected void setupClientUpdatePacket(PlayerMob, PacketWriter)` -> `PacketPlayerAttackHandler.update(Packet)`).

Two (and only two) places read the mouse for handlers; both are called from `onUpdate()` (change detection) and `setupClientUpdatePacket` (value sent), via `GlobalData.getCurrentState().getCamera()`:

1. **`necesse.entity.mobs.attackHandler.MousePositionAttackHandler#getNextClientLevelPos(PlayerMob, GameCamera)`** -> `public java.awt.Point` (LP).
   Controller: `item.item.getControllerAttackLevelPos(level, aimDir.x, aimDir.y, player, item)`; mouse: `new Point(camera.getMouseLevelPosX(), camera.getMouseLevelPosY())`. Result stored in `protected int lastX, lastY`.
   Subclasses: `GreatbowAttackHandler` (charged bows), `MouseProjectileAttackHandler` (overrides it: calls super then adds projectile `getHeight()` to y; controller uses `currentAimX/currentAimY`), others in the package.
2. **`necesse.entity.mobs.attackHandler.MouseAngleAttackHandler#getNextClientAngle(PlayerMob, GameCamera)`** -> `public int` degrees = `(int) GameMath.fixAngle(GameMath.getAngle(new Point2D.Float(mouseLPx - player.x, mouseLPy - player.y)))`; if camera == null returns `targetAngle`. Stored in `protected int targetAngle` (`protected float currentAngle` eases toward it at `speed`).
   Subclasses: `GreatswordAttackHandler`, `MouseBeamAttackHandler`, etc.

```java
@ModMethodPatch(target = necesse.entity.mobs.attackHandler.MousePositionAttackHandler.class,
        name = "getNextClientLevelPos", arguments = {PlayerMob.class, necesse.gfx.camera.GameCamera.class})
public class HandlerPosPatch {
    @Advice.OnMethodExit
    static void onExit(@Advice.This necesse.entity.mobs.attackHandler.MousePositionAttackHandler h,
                       @Advice.Argument(0) PlayerMob player,
                       @Advice.Return(readOnly = false) java.awt.Point ret) {
        java.awt.Point p = AimAssist.adjust(player, h.item, ret.x, ret.y);
        if (p != null) ret = p;
    }
}
@ModMethodPatch(target = necesse.entity.mobs.attackHandler.MouseAngleAttackHandler.class,
        name = "getNextClientAngle", arguments = {PlayerMob.class, necesse.gfx.camera.GameCamera.class})
public class HandlerAnglePatch {
    @Advice.OnMethodExit
    static void onExit(@Advice.Argument(0) PlayerMob player, @Advice.Return(readOnly = false) int ret) {
        Float a = AimAssist.adjustAngle(player, ret);   // target angle = GameMath.fixAngle(GameMath.getAngle(new Point2D.Float(tx-player.x, ty-player.y)))
        if (a != null) ret = (int) (float) a;
    }
}
```
Note `MouseProjectileAttackHandler.getNextClientLevelPos` overrides and calls super - patching the base method is enough for the mouse branch (the override then adds the height offset).

Other direct mouse readers (constant-pool search for `getMouseLevelPosX`): `PlayerMob`, `MousePositionAttackHandler`, `MouseAngleAttackHandler`, `PlaceItemAttackHandler`, set-bonus/trinket buffs (`VoidPhasingStaffTrinketBuff`, `DeepfrostSetBonusBuff`, `SpideriteSetBonusBuff`, `ThiefSetBonusBuff`, `MakeshiftMeleeSetBonusBuff`), `FollowingProjectile.drawDebug` (debug only), `WallTrapObject`, `BookshelfObject`, `CabinetObject`, `gfx/ui/HUD`, `LevelDrawUtils`, `GameCamera`. Do NOT patch `GameCamera.getMouseLevelPosX/Y` globally - it also drives placement, HUD and interaction.

`necesse.gfx.camera.GameCamera` (instance, public): `int getMouseLevelPosX()`, `int getMouseLevelPosY()`, `Point getMouseLevelPos()`, overloads taking `InputPosition` / `InputEvent`; `int getMouseLevelTilePosX()/Y()`; `int getX()`, `int getY()` (camera origin in LP); `int getDrawX(int|float)`, `int getDrawY(int|float)` (LP -> screen). Get it via `necesse.engine.GlobalData.getCurrentState()` (static) `.getCamera()` (`State.getCamera()` abstract; `MainGame.getCamera()` returns `MainGameCamera`).

## (b) Controller aim / built-in auto aim

- **No auto-aim / aim-assist exists**: no class or constant matching `autoAim`, `aimAssist`, `AutoTarget`, `findBestTarget` anywhere in the jar.
- `necesse.engine.input.controller.ControllerInput`: `public static float getAimX()`, `getAimY()`, `public static boolean isCursorVisible()`, `public static void setAimIsCursor(boolean)`; fields `public static final ControllerAnalogState MOVE, AIM, CURSOR, DESKTOP_CURSOR; public static final ControllerButtonState ATTACK, TOGGLE_AIM, INTERACT`; private statics `aimX, aimY, isAimCursor`. `necesse.engine.input.Input.lastInputIsController` (public static boolean).
- `PlayerMob.getControllerAimDir()` -> `public Point2D.Float`: uses `ControllerInput.getAimX/Y()`; if (0,0) falls back to `ControllerInput.MOVE.getX()/getY()`; if (0,0) falls back to private `lastControllerAimX/Y`; if still (0,0) uses facing dir (`getDir()`, or `beforeAttackDir` while `isAttacking`): 0->(0,-1) 1->(1,0) 2->(0,1) 3->(-1,0). `getControllerAimDirNormalized()` = `GameMath.normalize(...)`.
- `necesse.inventory.item.Item#getControllerAttackLevelPos(Level, float aimX, float aimY, PlayerMob, InventoryItem)` -> `public java.awt.Point`; base impl = `new Point((int)(player.x + aimX*100f), (int)(player.y + aimY*100f))`. Overridden by PlaceableItem, FishingRodItem, bombs, some staffs/bows, SummonToolItem, KatanaToolItem, BloodClawToolItem, etc. Patching this (exit advice on return) is an alternative controller-only hook, but runClientAttack already covers it.
- `Settings.smartMining` (`necesse.engine.Settings`, public static boolean) + `Control.SMART_MINING`: the only built-in "assist"; `ToolDamageItem.getFirstSmartHitTile(Level, PlayerMob, InventoryItem, int, int)` returns `ToolDamageItem$SmartMineTarget` (fields `x`, `y`, `tileDamageOption`).
- Built-in target enumeration helpers (usable as target finder), `necesse.engine.util.GameUtils` (all public static, return `java.util.stream.Stream<Mob>`):
  `streamTargetsRange(Mob attacker, int range)`; `streamTargetsRange(Mob attacker, int x, int y, int range)` (= square `rangeBounds(x,y,range)`, so filter by real distance afterwards); `streamTargetsTileRange(Mob, int)` / `(Mob,int,int,int)`; `streamTargets(Mob attacker, Shape)`; `streamTargets(Mob, Level, Shape)`; `streamTargets(Mob, Shape, int)`; `streamTargets(Mob, Level, Shape, int)`.
  They stream `level.entityManager.mobs` in the shape filtered by `m.canBeTargeted(attacker, attackerClient)` plus pvp players. Also `GameUtils.rangeBounds(int x, int y, int range)` -> Rectangle.
- Built-in "settler AI" aiming helpers on the item (interface `necesse.inventory.item.ItemAttackerWeaponItem`, default methods; `PlayerMob extends ItemAttackerMob` so they accept the player):
  - `Point getItemAttackerAttackPosition(Level, ItemAttackerMob attacker, Mob target, int seed, InventoryItem)` - default: target pos + `applyInaccuracy(...)`; `ProjectileToolItem` override: `applyInaccuracy(attacker, item, getPredictedItemAttackerAttackPosition(attacker, target, getProjectileVelocity(item, attacker), itemAttackerPredictionDistanceOffset))`. NOTE applyInaccuracy adds settler inaccuracy - prefer the prediction call directly.
  - `Point getPredictedItemAttackerAttackPosition(ItemAttackerMob attacker, Mob target, float projectileSpeed, float distanceOffset)` = `Projectile.getPredictedTargetPos(target, attacker.x, attacker.y, projectileSpeed, distanceOffset)` truncated to int.
  - `Point getPredictedItemAttackerAttackPositionMillis(Mob target, int millis)`
  - `boolean canItemAttackerHitTarget(ItemAttackerMob, float fromX, float fromY, Mob target, InventoryItem)` (default = line of sight; ProjectileToolItem uses its `itemAttackerProjectileCanHitWidth`)
  - `boolean itemAttackerHasLineOfSightToTarget(ItemAttackerMob, float fromX, float fromY, Mob target, float width)` / `(ItemAttackerMob, Mob, float)`
  - `int getItemAttackerAttackRange(ItemAttackerMob, InventoryItem)` (default: ToolItem ? `getAttackRange(item)` : 50; ProjectileToolItem: `getAttackRange(item) * 2`... bytecode shows `iconst_2` after the call - multiplier/divisor not fully traced)

## (c) Projectile velocity, lead, ranges

`necesse.inventory.item.toolItem.projectileToolItem.ProjectileToolItem` (extends ToolItem; instance, public):
- `int getFlatVelocity(InventoryItem)` - gnd key `"velocity"` override else `protected IntUpgradeValue velocity` at upgrade tier
- `int getProjectileVelocity(InventoryItem, Mob owner)` - flat * enchantment modifier * owner buff modifier, rounded
- `int getThrowingVelocity(InventoryItem, Mob owner)` - same shape, different modifier
- `int getVelocity(InventoryItem, Mob)` -> delegates to `getProjectileVelocity`
- protected fields `float itemAttackerProjectileCanHitWidth`, `float itemAttackerPredictionDistanceOffset`
`necesse.inventory.item.toolItem.ToolItem`: `int getFlatAttackRange(InventoryItem)`, **`int getAttackRange(InventoryItem)`** (flat * `ToolItemModifiers.RANGE` enchant, LP) - used for melee reach and projectile distance; `GameDamage getAttackDamage(InventoryItem)`, `int getKnockback(InventoryItem, Attacker)`, `ArrayList<Shape> getHitboxes(InventoryItem, AttackAnimMob, int, int, ToolItemMobAbilityEvent, boolean)`, `boolean canHitMob(Mob, ToolItemMobAbilityEvent)` (= `mob.canBeHit(event)`), protected `float width`.
`necesse.inventory.item.Item`: `int getAttackAnimTime(InventoryItem, ItemAttackerMob)`, `int getAttackCooldownTime(InventoryItem, ItemAttackerMob)`, `boolean getConstantUse(InventoryItem)`, `String canAttack(Level, int x, int y, ItemAttackerMob, InventoryItem)` (null = ok), `InventoryItem onAttack(Level, int x, int y, ItemAttackerMob, int attackHeight, InventoryItem, ItemAttackSlot, int animAttack, int seed, GNDItemMap)`, `void setupAttackMapContent(GNDItemMap, Level, int x, int y, ItemAttackerMob, int seed, InventoryItem)`, `public final Item.Type type`. `InventoryItem.item` is a public field (`necesse.inventory.item.Item`).

Speed units (from `necesse.entity.Entity` statics): speed S means S level-pixels per 250 ms.
- `public static float Entity.getTravelTimeMillis(float speed, float distance)` = `distance / (speed / 250f)` (0 if speed <= 0)
- `public static float Entity.getPositionAfterMillis(float speedOrDx, float millis)` = `speed * millis / 250f`
- `public static float Entity.getTravelSpeedForMillis(int, float)`
- `Mob.dx`, `Mob.dy` (public float) are in the same units; `Mob.getCurrentSpeed()`, `Mob.getSpeed()`.

Built-in lead helper - `necesse.entity.projectile.Projectile`:
- `public static Point2D.Float getPredictedTargetPos(float targetX, float targetY, float targetDx, float targetDy, float fromX, float fromY, float projectileSpeed, float distanceOffset)`
  = single-step: `t = getTravelTimeMillis(projectileSpeed, dist(from,target) + distanceOffset)`; returns `(targetX + getPositionAfterMillis(targetDx, t), targetY + getPositionAfterMillis(targetDy, t))`.
- `public static Point2D.Float getPredictedTargetPos(Mob target, float fromX, float fromY, float projectileSpeed, float distanceOffset)`
- instance: `setTarget(float,float)`, `setTargetPrediction(Mob, float)`, `setTargetPrediction(Mob)`, `setTargetPrediction(float,float,float,float,float)`; fields `public float speed; public int distance; public boolean canHitMobs, isSolid; public int piercing`; `public boolean canHit(Mob)` (= `mob.canBeHit(this)`); `protected CollisionFilter getLevelCollisionFilter()` (= `new CollisionFilter().projectileCollision()` [+ filter if canBreakObjects] then `owner.modifyChasingCollisionFilter(filter, ...)`).

```java
InventoryItem held = player.getSelectedItem();                // PlayerMob.getSelectedItem()
if (held != null && held.item instanceof ProjectileToolItem) {
    ProjectileToolItem pti = (ProjectileToolItem) held.item;
    float v = pti.getProjectileVelocity(held, player);
    Point2D.Float lead = Projectile.getPredictedTargetPos(target, player.x, player.y, v, 0f);
    int range = pti.getAttackRange(held);
} else if (held != null && held.item instanceof ToolItem) {
    int meleeRange = ((ToolItem) held.item).getAttackRange(held);
}
```

## (d) Line of sight

`necesse.level.maps.Level` (instance, public):
- `boolean collides(java.awt.geom.Line2D line, necesse.level.maps.CollisionFilter filter)` - ray cast along the line; true if blocked before the end
- `boolean collides(java.awt.geom.Line2D line, float width, float step, CollisionFilter filter)` - center ray plus parallel rays offset by `step`, 2*step... up to `width/2` on both sides (null filter -> false)
- `boolean collides(java.awt.Shape, CollisionFilter)`; `boolean collides(Shape, Function<TilePosition, Boolean>)`
- `ArrayList<LevelObjectHit> getCollisions(Shape, CollisionFilter)`; `IntersectionPoint<LevelObjectHit> getCollisionPoint(List<LevelObjectHit>, Line2D, boolean)`
- `boolean isSolidTile(int tileX, int tileY)`; `public final EntityManager entityManager`
`necesse.level.maps.CollisionFilter`: `public CollisionFilter()`; fluent instance methods returning CollisionFilter: `mobCollision()`, `projectileCollision()`, `wallCollision()`, `attackThroughCollision()`, `attackThroughCollision(Predicate<TilePosition>)`, `summonedMobCollision()`, `addFilter(Predicate<TilePosition>)`, `overrideFilter(...)`, `customAdder(...)`, `copy()`, `allLandTiles()`, `allLiquidTiles()`...
`necesse.engine.util.GameUtils.castRayFirstHit(Level, Line2D, CollisionFilter)` / `castRayFirstHit(Level, double x, double y, double dx, double dy, double dist, CollisionFilter)` -> `Ray<LevelObjectHit>` or null.
`necesse.engine.util.LineHitbox extends java.awt.Polygon`: `LineHitbox(float x1, float y1, float x2, float y2, float width)`, `LineHitbox(Line2D, float width)`.

Game's own LOS helper (what AI + ItemAttackerWeaponItem use) - `necesse.entity.mobs.ai.behaviourTree.leaves.ChaserAINode`, public static boolean:
- `hasLineOfSightToTarget(Mob attacker, Mob target)`; `(Mob, Mob, float width)`; `(Mob attacker, float fromX, float fromY, Mob target)`; `(Mob, float fromX, float fromY, Mob target, float width)`; `(Mob, float fromX, float fromY, float startOffset, Mob target, float width)`
  impl: `filter = attacker.modifyChasingCollisionFilter(new CollisionFilter().projectileCollision(), target)`; width > 0 ? `!level.collides(new LineHitbox(fromX, fromY, target.x, target.y, width), filter)` : `!level.collides(new Line2D.Float(fromX, fromY, target.x, target.y), filter)`.
- `isTargetHitboxWithinRange(Mob attacker, float fromX, float fromY, Mob target, float range)`

```java
boolean los = !level.collides(new java.awt.geom.Line2D.Float(player.x, player.y, mob.x, mob.y),
                              new CollisionFilter().projectileCollision());
// or simply: ChaserAINode.hasLineOfSightToTarget(player, mob)
```

## (e) Can this mob be hit / targeted

`necesse.entity.mobs.Mob` (instance, public):
- `boolean canBeTargeted(Mob attacker, necesse.engine.network.NetworkClient attackerClient)` - the full hostility check: false if `BuffModifiers.UNTARGETABLE`, `!canTakeDamage()`, same uniqueID, is attacker's mount, `isSameTeam(attacker)`, `!isSamePlace(attacker)`, `isInAttackOwnerChain(attacker)`, `!attacker.canTarget(this)`, follower of same team / own follower, or PvP rules (both clients must have `pvpEnabled()`). `PlayerMob` overrides (super + pvp check). For the local player: `mob.canBeTargeted(player, player.getNetworkClient())` (`PlayerMob.getNetworkClient()` public).
- `boolean canBeHit(necesse.entity.mobs.Attacker)` - `canTakeDamage()`, delegates to rider if any, then hit cooldown (`attacker == null ? !isOnHitCooldown() : !attacker.isTargetOnHitCooldown(this)`). `PlayerMob.canBeHit` additionally false during `getRemainingSpawnInvincibilityTime() > 0`. This is a per-hit gate (invulnerability frames), not a hostility test.
- `boolean canTakeDamage()` = `!isStatic`
- `boolean isSameTeam(Mob)` - false if either `getTeam() == -1`, else team equality; `int getTeam()`
- `boolean canTarget(Mob)` (base true), `boolean isVisible()` (base true), `boolean canHitThroughCollision()` (base false), `boolean isBoss()`, `int getHealth()`, `boolean removed()` (Entity), `boolean isFollowing()`, `int getFlyingHeight()`
- public fields: `boolean isHostile, isCritter, isSummoned, countStats, isAttacking, onCooldown; final boolean isPlayer, isHuman; float dx, dy; BuffManager buffManager`; from `necesse.entity.Entity`: `public float x, y`, `int getX()/getY()`, `getTileX()/getTileY()`, `Point getPositionPoint()`, `int getUniqueID()`, `Level getLevel()`, `boolean isClient()/isServer()`.
- geometry: `Rectangle getHitBox()`, `getHitBox(int x, int y)`, `getSelectBox()`, `getCollision()`; `float getDistance(Mob)`, `getDistance(float, float)`.
- `necesse.entity.mobs.Attacker` (interface): `Mob getFirstAttackOwner()` (abstract), defaults `getAttackOwner()`, `getFirstPlayerOwner()`, `isInAttackOwnerChain(Mob)`, `isTargetOnHitCooldown(Mob)`.

Recommended target filter for the assist:
```java
PlayerMob p = client.getPlayer();                                   // necesse.engine.network.client.Client.getPlayer()
java.util.Optional<Mob> best = GameUtils.streamTargetsRange(p, x, y, snapRadius)   // already applies canBeTargeted(p, client)
    .filter(m -> !m.removed() && m.isVisible() && m.isHostile)       // isHostile: drop critters/passives if desired
    .filter(m -> m.getDistance(x, y) <= snapRadius)
    .filter(m -> ChaserAINode.hasLineOfSightToTarget(p, m))
    .min(java.util.Comparator.comparingDouble(m -> m.getDistance(x, y)));
```

## Misc verified facts
- `PlayerMob` public fields: `boolean constantAttack, constantInteract; PlayerInventorySlot attackSlot`; `AttackAnimMob.attackDir` (public Point2D.Float), `attackAnimTime`, `attackSeed`; `ItemAttackerMob.animAttack`, `beforeAttackDir`, `isInteractAttack` (public), `attackingItem` (protected).
- `PlayerMob.getSelectedItem()`, `getSelectedItemSlot()`, `getInv()` (PlayerInventoryManager; `getItem(PlayerInventorySlot)`), `getCurrentSelectedAttackSlot()`.
- `necesse.engine.util.GameMath` statics: `float getAngle(Point2D.Float)`, `Point2D.Float getAngleDir(float)`, `float fixAngle(float)`, `float getAngleDifference(float, float)`, `Point2D.Float normalize(float, float)`, `float getExactDistance(float,float,float,float)`, `float preciseDistance(...)`, `float dot(Point2D.Float, Point2D.Float)`.

## Not resolved / not verified
- How the mod loader requires patch classes to be shaped (static advice methods, package scanning) was not traced; only the `ModMethodPatch` annotation members were confirmed.
- `ProjectileToolItem.getItemAttackerAttackRange`: bytecode shows `getAttackRange(item)` followed by `iconst_2`; the arithmetic op was not read.
- Per-item `onAttack` overrides (how each weapon turns x,y into projectile target / swing angle) were not individually inspected; all receive the same x,y from `runItemAttack`.
- Exact semantics of `GreatbowAttackHandler/GreatswordAttackHandler.onMouseInteracted/onControllerInteracted` (cancel-by-interact) not traced.
- `Mob.modifyChasingCollisionFilter(CollisionFilter, Mob)` exists (seen as a call target) but its body was not read.
