# Completeness critic: corrections + resolved gaps (Necesse 1.4.1, javap-verified)

Sources: the 8 reference files in this folder, re-checked against `javap -p [-c]` of the installed `Necesse.jar`.
Marks: **[javap]** signature copied from javap; **[bytecode]** behaviour read from `javap -c`;
**[tested]** executed in an isolated ByteBuddy experiment (bundled `Resources/jre/bin/java` 17.0.21.1 + `lib/byte-buddy-1.12.8.jar`
+ `byte-buddy-agent-1.12.8.jar`, same AgentBuilder chain as the game; the game itself was NOT run); **[compiled]** compiled with
`javac --release 8 -cp Necesse.jar`.

---------------------------------------------------------------------------------------------------
## 1. Spot-check result

About 130 load-bearing members across all 8 files were re-run through javap. **No wrong class name, member name, descriptor,
static/instance or field/method classification was found.** Everything below in 1.1 matched exactly.

### 1.1 Verified OK (exact match)
- modloading: `GlobalData.appDataPath()/cfgPath()`, `ModSettings` (2 abstract methods), `Settings.clientModDir(LoadedMod)`,
  `Settings.loadModSettings(boolean)` public / `saveModSettings()` private / `saveClientSettings()` public,
  `LoadedMod.loadClasses` (appendToSystemClassLoaderSearch + `getSystemClassLoader().loadClass`), `ModPatchClasses.applyPatches`
  (`Advice.to(Class).on(isMethod().and(named).and(takesArguments))`, `disableClassFormatChanges`, RETRANSFORMATION,
  `ElementMatchers.is(target)`), `ByteBuddyAgent.install()` as the Instrumentation supplier (ModLoader constant pool), MANIFEST Class-Path.
- clientstate_render: `GlobalData.getCurrentState()/getCurrentGameLoop()`, `MainGame.getClient()/getCamera()/formManager/frameTick/
  drawScene/drawSceneOverlay/drawHud/setupHudDraw/onClientDrawnLevelChanged`, `WindowManager.getWindow()`, `GameWindow.getHudWidth/
  getSceneWidth/mousePos/getInput/isFocused`, all `Renderer.drawLine*/drawCircle/drawRectangleLines/drawShape*/initQuadDraw/hudManager`,
  `FontManager.bit`, `GameFontHandler.drawString/getWidthCeil/getHeightCeil`, `FontOptions(int)/color/outline`, `GameCamera.getDrawX/Y,
  getMouseLevelPos*, getX/getY/getBounds/getTileDrawX/getStartTileX`, `InputPosition` fields + `fromScenePos`, `HudManager.addElement/
  removeElements`, `HudDrawElement`, `ScreenHudElement`, `TextureDrawOptionsEnd.color/alpha/draw`, `Settings.hideUI/reduceUIFramerate`.
- combat_aim: `PlayerMob.runClientAttack(PlayerInventorySlot,int,int)` public boolean, 3 `tryAttack` overloads, `tickControls`,
  `AttackHandler.item/attackerMob/slot/updateInterval`, `MousePositionAttackHandler.getNextClientLevelPos(PlayerMob,GameCamera)`,
  `MouseAngleAttackHandler.getNextClientAngle(PlayerMob,GameCamera)`, all 8 `GameUtils.streamTargets*`, `rangeBounds`, both Level
  `castRayFirstHit`, 5 `ChaserAINode.hasLineOfSightToTarget` overloads, `Projectile.getPredictedTargetPos` (both), `canHit`, `getOwner`,
  `ProjectileToolItem.getFlatVelocity/getVelocity/getProjectileVelocity/getThrowingVelocity`, `ToolItem.getAttackRange/
  getAttackDamageValue/getCritChance`, `Level.collides` (4 overloads), `CollisionFilter.projectileCollision()/mobCollision()`,
  `Mob.canBeTargeted(Mob,NetworkClient)/canBeHit(Attacker)`, `Entity.getTravelTimeMillis/getPositionAfterMillis`.
- entities: `EntityManager` fields (`mobs`, `players` as EntityRegionList, `pickups`, `projectiles`, `objectEntities`, `events`, `lock`),
  `EntityList.iterator/stream/get(int,boolean)/streamArea`, `Mob.isHostile` (field), `isBoss()/isVisible()/getHealth()/getMaxHealth()/
  getHealthPercent()/getSelectBox()/getHitBox()/getDistance/shouldEnemyTrackerGlow/buffManager/dx`, `BuffManager.getArrayBuffs/hasBuff/
  getBuff/getBuffDurationLeft[Seconds]`, `ActiveBuff.buff/getDurationLeft/getDurationText/getStacks/isVisible/shouldDrawDuration/getAttacker`.
- input_chat_commands: 4 `Control` ctors, `Control.addModControl/getControl/isPressed/isDown/isPressedIgnoreMouseOver`, private
  `addControl`, `InputID.KEY_F6/KEY_LEFT_ALT`, `StaticMessage(String)`, `ChatMessageList.addMessage/addOrModifyMessage`,
  `Client.chat/commandsManager/setMessage(4)/tick()/frameTick(TickManager)/loading/isDead/hasFocusForm`, `CommandsManager.
  registerClientCommand`, `VoidClientCommand` ctor, `FormTypingComponent.isCurrentlyTyping()`, `GameLoop.addGameLoopListener`,
  `NetworkClient.hasSpawned()/playerMob`, `ClientLoading.isDone()`, `TickManager.isGameTick()`.
- inventory_automation: `PacketPlayerAction(PlayerAction,int)` + 4 enum constants, `PlayerMob.runPlayerAction`, `getInv()`,
  `getSelectedItem()`, `hungerLevel`, `Item.getRandomAttackSeed(GameRandom)`, `ClientNetwork.sendPacket(Packet)`, `Client.network/
  getContainer()`, `PacketContainerAction(int,ContainerAction,int)`, `FishingEvent.isMine()/reel()/getTicksToNextCatch()/isReeled`,
  `PacketFishingStatus.getReelPacket`, `LevelEventsManager.iterator()/stream()`, `Level.getWorldSettings()`, `WorldSettings.playerHunger()`,
  `PlayerInventoryManager.main/getItem(PlayerInventorySlot)`; lure bite test **[bytecode]** re-confirmed (`catchTick - tickCounter < 0 && caught != null` -> negative).
- level_world: `Level.regionManager/entityManager/hudManager/weatherLayer/getObjectID(2+3 arg)/getIdentifier/getClient/getWorldEntity/
  getStaticLightLevelFloat`, `RegionManager.getRegion(int,int,boolean)/getRegionCoordByTile/isTileLoaded/REGION_SIZE`,
  `ObjectRegionLayer.getObjectIDByRegion(int,int,int)`, `ObjectRegistry.getObjects()/getObjectsCount()/getObjectID(String)`,
  `GameObject.isOre/mapColor/getStringID`, `InventoryObject`, `OEInventory.getInventory()`, `ClientLevelManager.getMap()/addMapMarker(2)/
  isRegionLoadedAtTile/loading()`, `ClientDiscoveredMap.addDrawElement/isTileKnown`, `MapDrawElement` (ctor + 2 abstract methods),
  `WorldEntity.getDay/getDayTimeHour/getDayTimeReadable/getTimeOfDay/isNight/getDayTimeMax`, `LightManager.getStaticLight/
  getAmbientAndStaticLightLevelFloat`, `EventStatusBarManager.getStatusBars()`, `ClientLoading.objectEntities`, `LevelEvent.level/isOver()`.
- settlement: 4 static `SettlementsWorldData.getSettlementsData` overloads, `streamSettlements/getNetworkData/getNetworkDataAtTile`,
  `NetworkSettlementData.notifications/isRaidActive/isRaidApproaching/isRaidActiveOrApproaching/doIHaveAccess`,
  `SettlementNotificationManager.getNotifications()/getGNDData(String)`, `ActiveNotification` members, `LowFoodSettlementNotification`
  statics, `Server.world/serverThread/getLocalServerClient()`, `ServerTickThread.gameLoop`, `ServerSettlementData.storageRecords/
  countTotalSettlers/getSettlers/isRaidOngoing/getNextRaidDifficultyMod` (+ private `nextRaid`), `HumanMob.isOnStrike()/getHungerLevel()/
  isVisitor()`, `HumanSettlerMob.isSettler()/getSettlerName()/getSettlerHappiness()` (default methods).

### 1.2 Corrections / inconsistencies between files (semantic, not signature)
| # | File | Issue | Correction |
|---|---|---|---|
| C1 | input_chat_commands 4.2, 6 | "Not verified: whether the game loop is already set when mod init()/postInit() runs" | **It is NOT set.** [bytecode] `GlobalData.setCurrentGameLoop` is only called in `necesse.engine.loading.ClientLoader.startGame()`, which runs after `loadGame(...)` -> `GlobalData.loadAll(Z)`. `GlobalData.getCurrentGameLoop()` returns null in every `@ModEntry` lifecycle method. Register a `GameLoopListener` lazily (first run of a patch) or just use patches. |
| C2 | modloading 5, clientstate, combat_aim, input (patch snippets) | Advice rules marked [inferred]; three files show package-private advice methods / non-public patch classes while modloading says "public static, in a public class" | [tested] Both statements reconcile: a **package-private advice class with package-private static advice methods works** (body is inlined), but **everything the advice body touches must be `public` in a `public` class** (see section 2). Use public everywhere to be safe. |
| C3 | modloading 8 | "Whether ByteBuddyAgent.install() self-attach succeeds on the bundled JRE cannot be confirmed" | [tested] `ByteBuddyAgent.install()` succeeded on the bundled `Resources/jre/bin/java` (Temurin 17.0.21.1, `jdk.attach.allowAttachSelf` unset, same as `Necesse.json` vmArgs). JRE `release` lists `jdk.attach` + `java.instrument`. |
| C4 | entities 9 | "`PlayerMob.hungerLevel` scale not traced" | inventory_automation is right: 0..1 (`addHunger` = `min(hungerLevel+f, 1)`; HUNGRY at `<= 0.1f`, STARVING at `<= 0`). |
| C5 | entities 9 | "unit of Mob.dx/dy not traced" | combat_aim is right: same unit as speed = level px per 250 ms (`Entity.getPositionAfterMillis(v, ms) = v*ms/250`). [bytecode] `Projectile.getPredictedTargetPos(Mob,...)` passes `target.x, target.y, target.dx, target.dy` straight through. |
| C6 | settlement (e)1 | "Whether client `streamSettlements()` lists unloaded settlements is UNRESOLVED" | Still not fully resolvable statically, but [bytecode] the game's own client UI (`necesse.gfx.forms.presets.SettlementNotificationForm.draw`) only ever uses `SettlementsWorldData.getSettlementsData(client).getNetworkDataAtTile(player.getLevel().getIdentifier(), player.getTileX(), player.getTileY())`. Treat client-side settlement data as "the settlement I am standing in" only; for alerts while away use the server path (section 3.6). |
| C7 | inventory (e) | "No weapon DPS exists" | True for tooltips, but a reusable DPS accumulator exists: `necesse.engine.util.DPSTracker` (section 3.4). |
| C8 | clientstate (b) snippet | two top-level classes shown in one listing (`public class WorldOverlayPatch` + `class HudOverlayPatch`) | Notation only; put each in its own file or use `public static` nested classes (nested patch classes compile and are picked up because the loader scans every `.class` entry) [compiled]. |
| C9 | modloading 4 + input 0 | Load order described slightly differently | Both right, combined [bytecode]: `Settings.loadModSettings(Z)` runs once inside `ModLoader.loadMods` (before `preInit`, controls not yet registered -> only SETTINGS applied; file created with defaults if missing) and again from `Settings.loadClientSettings()` (after `init`, restores CONTROLS). => `applyLoadData` is called TWICE; keep it idempotent. Register controls in `init()`. |
| C10 | modloading 7 | clientside mods "limited to patches, controls, settings" | Confirmed and extended [bytecode]: `Control.addModControl`, `Control.addControl` and `CommandsManager.registerClientCommand` contain NO `isRunningModClientSide` check (only the 36 `*Registry` classes + LoadedMod reference it). So `clientside = true` mods may register controls AND client chat commands. |

---------------------------------------------------------------------------------------------------
## 2. ByteBuddy Advice inlining vs mod classes (classloader / access) - RESOLVED [tested]

Experiment reproduced the game's exact pipeline: `ByteBuddyAgent.install()`, `inst.appendToSystemClassLoaderSearch(modJar)`,
`ClassLoader.getSystemClassLoader().loadClass("mod.X")`, `new AgentBuilder.Default().disableClassFormatChanges()
.with(RedefinitionStrategy.RETRANSFORMATION).type(is(Target.class)).transform(b -> b.visit(Advice.to(adviceClass).on(...)))`.

Results:
| Case | Result |
|---|---|
| mod class loader vs target class loader | identical: `jdk.internal.loader.ClassLoaders$AppClassLoader`. **No classloader visibility conflict**: inlined advice inside a game class resolves mod classes normally. |
| package-private advice class, package-private `static` advice method, body calls `public static` method of a `public` mod class, writes `@Advice.Return(readOnly=false)`, string concat (`--release 8`) | works |
| advice body contains a **lambda** (or method reference) | patch installs, then the patched game method throws at CALL time: `IllegalAccessError: class <Target> tried to access private method '<Advice>.lambda$onExit$0()'` |
| advice body calls a **private static helper of the advice class** | same `IllegalAccessError` at call time |
| advice body calls a **package-private** member of a mod class | same `IllegalAccessError` at call time |

Rules that follow:
1. The advice body executes *as code of the game class* (`necesse.*` package). Only `public` members of `public` mod classes
   (and anything the game class itself could access, incl. its own private fields via `@Advice.FieldValue`) are legal.
2. Failures are **not** detected at load/patch time - the log still prints "transformed ..." and the game crashes the first time
   the patched method runs (for `MainGame.drawHud`/`Client.tick` that is the first frame in a world). Keep advice bodies to ONE
   line delegating to a `public static` method of a `public` class; put all logic (lambdas, streams, try/catch) there.
3. No lambdas, method refs, anonymous/inner-class private access, `switch` on enum (uses a synthetic `$SwitchMap$` class that is
   package-private), or private/package-private fields inside the advice method itself.
4. Wrap the delegate body in `try { ... } catch (Throwable t) { /* log once */ }` - an exception escaping advice propagates into
   the game method (`suppress` default = none) and patched signatures blame the mod in the crash dialog.
5. Mod state referenced from advice: `public static` (use `volatile` / thread-safe types when the target also runs on
   "Server Thread", e.g. `Mob.isHit`, `Mob.clientTick` is client-only but `Mob`/`PlayerMob` shared methods are not).
6. `target` must be the class that DECLARES the method (matcher is `is(target)` + `ForDeclaredMethods`). Overrides that do not call
   `super` bypass the patch (checked for `Mob.isHit`, see 3.4).
7. Compile with `--release 8` (game classes are major 52); verified string concatenation in advice is fine then.
8. Every `.class` in the jar is loaded eagerly with `loadClass` (no initialisation) - a class whose supertypes cannot be resolved
   aborts the whole mod; nested classes are fine.

Recommended shape [compiled]:
```java
@ModMethodPatch(target = MainGame.class, name = "drawHud", arguments = {TickManager.class})
public class DrawHudPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This MainGame game, @Advice.Argument(0) TickManager tm) {
        soloassist.Hooks.drawHud(game, tm);          // public final class Hooks { public static void drawHud(...) { try {...} catch (Throwable t) {...} } }
    }
}
```

---------------------------------------------------------------------------------------------------
## 3. Gaps per feature, resolved

### 3.1 ESP boxes + tracers on mobs - nothing missing
Hook `MainGame.drawSceneOverlay(TickManager)` exit (scene coords). Per mob: `Rectangle r = mob.getSelectBox();`
`Renderer.drawRectangleLines(new Rectangle(cam.getDrawX(r.x), cam.getDrawY(r.y), r.width, r.height), red, green, blue, alpha)`;
tracer `Renderer.drawLine(cam.getDrawX(me.x), cam.getDrawY(me.y), cam.getDrawX(m.x), cam.getDrawY(m.y), 2f, color)`.
Cull with `cam.getBounds().intersects(r)` for boxes (tracers intentionally not culled). Iterate `level.entityManager.mobs`
(ConcurrentHashMap-backed, safe). Label: `FontManager.bit.drawString(x, y, mob.getDisplayName() + " " + mob.getHealth() + "/" + mob.getMaxHealth(), new FontOptions(12).outline())`.
Added detail: text drawn in the scene overlay scales with zoom; to keep constant size draw labels in `MainGame.drawHud` using
`InputPosition.fromScenePos(WindowManager.getWindow(), sx, sy).hudX/.hudY`.

### 3.2 Radar / minimap with ores, chests, mobs
Two options, both fully specified now:
- **Own radar panel** (HUD space, `MainGame.drawHud` exit): scan with the region loop from level_world (a) using an `boolean[] interesting`
  table (`GameObject.isOre`, `instanceof InventoryObject`, id contains "cluster"); mobs from `entityManager.mobs`. Plot
  `px = cx + (tileX - me.getTileX()) * scale`. Background `Renderer.initQuadDraw(w, h).color(0f, 0f, 0f, 0.5f).draw(x, y)`
  ([javap] `TextureDrawOptionsEnd color(float,float,float,float)`, `color(java.awt.Color)`, `alpha(float)`, `draw(int,int)`).
  Place it relative to the game's minimap: `MainGame.formManager.minimap` is a `necesse.gfx.forms.presets.MapForm`
  (`public final boolean isMinimap; public final FormTextureMapBox map; boolean isMinimized(); Form.getWidth()/getHeight()/isHidden()`,
  `FormComponent.getBoundingBox()` -> Rectangle).
- **Blips on the game's own minimap/full map**: a `HudDrawElement` that also implements `HudDrawOnMap`, added with
  `level.hudManager.addElement(...)` (per level; re-add in `MainGame.onClientDrawnLevelChanged()` exit). Argument meaning of
  `void drawOnMap(TickManager, Client, int, int, double, Rectangle, boolean, int, int)` resolved from `FormMapBox.drawMapOverlays`
  [bytecode]: `(tickManager, client, drawX, drawY, tileScale, mapDrawBounds, isMinimap, <2 ints passed through from the caller's own args>)`
  where drawX/drawY are already HUD pixels = `getHudPosX/Y(scale, offset, getMapLevelPos().x/y)`; it is only called when
  `shouldDrawOnMap(client, map)` is true and the element's `getMapLevelDrawBounds()` translated to the map intersects the map box.
  `getMapLevelPos()` is in LEVEL PIXELS. [compiled]
  ```java
  public class Blip extends HudDrawElement implements HudDrawOnMap {
      public final int levelX, levelY;
      public Blip(int lx, int ly) { levelX = lx; levelY = ly; }
      public void addDrawables(java.util.List<SortedDrawable> list, GameCamera camera, PlayerMob perspective) {}
      public java.awt.Rectangle getMapLevelDrawBounds() { return new java.awt.Rectangle(-8, -8, 16, 16); }
      public java.awt.Point getMapLevelPos() { return new java.awt.Point(levelX, levelY); }
      public void drawOnMap(TickManager tm, Client client, int drawX, int drawY, double tileScale, java.awt.Rectangle bounds, boolean isMinimap, int a, int b) {
          Renderer.drawCircle(drawX, drawY, 3, 12, java.awt.Color.RED, true);
      }
      public boolean shouldDrawOnMap(Client client, ClientDiscoveredMap map) { return true; }
  }
  ```
  For moving mobs prefer the own-panel route (a HudDrawOnMap position is polled each draw, so a single element that draws all
  blips relative to its own drawX/drawY and `tileScale` also works).
Chest contents: `((OEInventory) level.entityManager.getObjectEntity(tx, ty)).getInventory()` (client copy is filled shortly after
region load, see level_world (c)).

### 3.3 Aim assist (snap to nearest valid hostile near cursor, LOS, lead) - nothing missing
Patch `PlayerMob.runClientAttack(PlayerInventorySlot,int,int)` enter with `@Advice.Argument(value=1/2, readOnly=false)`, plus
`MousePositionAttackHandler.getNextClientLevelPos` / `MouseAngleAttackHandler.getNextClientAngle` exits for charged weapons.
Target: `GameUtils.streamTargetsRange(player, x, y, r)` (already applies `canBeTargeted(player, client)`), then
`!m.removed() && m.isVisible() && m.isHostile`, real distance filter, `ChaserAINode.hasLineOfSightToTarget(player, m)`.
Lead: `held.item instanceof ProjectileToolItem` -> `Projectile.getPredictedTargetPos(target, player.x, player.y,
pti.getProjectileVelocity(held, player), 0f)`. Resolved extra: direct subclasses of `ProjectileToolItem` in this build are
`BowProjectileToolItem, AscendedBowProjectileToolItem, GunProjectileToolItem, MagicProjectileToolItem, MeleeProjectileToolItem,
ThrowToolItem`; direct subclasses of `ToolItem` are `SwordToolItem, SpearToolItem, GlaiveToolItem, SummonToolItem, ToolDamageItem
(pickaxes/axes - never redirect), PipetteItem, ProjectileToolItem`. Gate the assist with
`held.item instanceof ProjectileToolItem || held.item instanceof SwordToolItem || SpearToolItem || GlaiveToolItem`, and skip when
`player.getLevel().getClient().hasFocusForm()` or the hold-key control is not `isDown()`.
Remaining caveat (unchanged): bows use ammo-dependent projectile speed in `onAttack`; `getProjectileVelocity` is the weapon part only.

### 3.4 DPS meter - RESOLVED: yes, it can be fed purely client-side
**Hook: `necesse.entity.mobs.Mob#isHit(necesse.entity.mobs.MobWasHitEvent, necesse.entity.mobs.Attacker)`** (`public MobWasHitEvent`, instance, declared in Mob).
[bytecode] chain on the client: server -> `necesse.engine.network.packet.PacketHitMob.processClient(NetworkPacket, Client)`:
`GameUtils.getLevelMob(uniqueID, client.getLevel())`, position/health sync (`setHealthHidden(mobHealth)`),
`Attacker a = GameUtils.getLevelAttacker(attackerUniqueID, level)`, `mob.isHit(new MobWasHitEvent(mob, a, reader), a)`.
So every direct hit on any mob the client knows about arrives with its damage and attacker.
`MobWasHitEvent` public final fields [javap]: `Mob target; Attacker attacker; int beforeHealth; DamageType damageType; int damage;
float knockbackX, knockbackY, knockbackAmount; boolean isCrit; GNDItemMap gndData; boolean showDamageTip, playHitSound, wasPrevented;`
`Attacker` (interface): `Mob getFirstAttackOwner(); default Mob getAttackOwner(); default PlayerMob getFirstPlayerOwner();
default LinkedList<Mob> getAttackOwnerChain(); default int getAttackerUniqueID();` - `getFirstPlayerOwner() == client.getPlayer()`
attributes own weapon hits, projectiles and summons.
- The same method runs on "Server Thread" for the server-side mob (`Mob.isServerHit(GameDamage,float,float,float,Attacker)` calls
  `sendHitPacket` then `isHit`) -> **filter `mob.isClient()`** or every hit is counted twice in singleplayer, and keep the sink thread-safe.
- Overrides: `FurnaceGolemMob`, `TrainingDummyMob` call super; `SimpleChainChildMob` / `WormMobBody` relay to `next`/master and end in
  exactly one `Mob.isHit` (invokespecial) -> the patch on `Mob` fires exactly once per hit, `@Advice.This` may be the head/master.
- `isHit` returns early (no damage) when `!canTakeDamage()`; when `event.wasPrevented` no health is removed -> skip those.
  `event.damage` includes the part absorbed by resilience.
- Ready-made accumulator [javap]: `necesse.engine.util.DPSTracker` - `public DPSTracker(); public int DPS_TRACKING_TIME` (ctor: 5000 ms)
  `; public int DPS_RESET_TIME` (2000 ms); `public void tick(long timeMs); public void addHit(long timeMs, float damage);
  public int getDPS(long timeMs); public boolean isLastHitBeforeReset(long timeMs);` (not thread-safe; the game uses it server-side for
  the training dummy: `ServerClient.trainingDummyDPSTracker`, result sent with `PacketShowDPS(int mobUniqueID, float dps)` and shown as
  an orange `FloatTextFade` - only for `TrainingDummyMob`).
```java
@ModMethodPatch(target = Mob.class, name = "isHit", arguments = {MobWasHitEvent.class, Attacker.class})
public class MobIsHitPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This Mob mob, @Advice.Argument(0) MobWasHitEvent event, @Advice.Argument(1) Attacker attacker) {
        soloassist.Dps.onMobHit(mob, event, attacker);
    }
}
public final class Dps {                                   // [compiled]
    public static final DPSTracker TRACKER = new DPSTracker();
    public static volatile int lastHitMobUniqueID = -1;    // also gives "current target" for the HP panel
    public static void onMobHit(Mob mob, MobWasHitEvent e, Attacker attacker) {
        if (e == null || e.wasPrevented || e.damage <= 0 || !mob.isClient() || attacker == null) return;
        Client c = mob.getLevel() == null ? null : mob.getLevel().getClient();
        if (c == null) return;
        PlayerMob me = c.getPlayer();
        if (me == null || attacker.getFirstPlayerOwner() != me) return;
        long now = mob.getWorldEntity().getTime();
        synchronized (TRACKER) { TRACKER.addHit(now, e.damage); }
        lastHitMobUniqueID = mob.getUniqueID();
    }
    public static int current(Client c) { long now = c.worldEntity.getTime(); synchronized (TRACKER) { TRACKER.tick(now); return TRACKER.getDPS(now); } }
}
```
Damage-over-time (poison/fire/frost/bleed) does NOT pass through `isHit`: [bytecode] `BuffManager` tick -> `tickDamageOverTime(...)`
and, on the client when `Settings.showDoTText`, `owner.spawnDamageText(int damage, int fontSize, boolean isCrit)`
(`public void Mob.spawnDamageText(int,int,boolean)`; also called from `isHit` when `Settings.showDamageText && event.showDamageTip`,
size 16 or 20 for crits; `spawnResistedDamageText(int,int,boolean)` for the resilience part). A patch on `Mob.spawnDamageText` is
therefore a "hit numbers" hook, but it carries no attacker and depends on two user settings - use it only to add DoT on mobs that
carry one of the player's debuffs (`ActiveBuff.getAttacker()` exists) and avoid double counting direct hits.
Other sources:
- `necesse.entity.manager.MobHealthChangeListenerEntityComponent.onLevelMobHealthChanged(Mob, int, int, float, float, Attacker)` is
  an entity-component callback (implemented only by two incursion LevelEvents) - not usable without registering a LevelEvent.
- No GameEvent for damage exists (`necesse.engine.events` has loot/interaction/server events only).
- Singleplayer cross-check counter: `client.getLocalServer().getLocalServerClient().newStats.damage_dealt.get()` +
  `.characterStats().damage_dealt.get()` (`PlayerStats.damage_dealt` is `IncIntGameStat`, `public int get()`; incremented in server
  `isHit` for every player in the attack-owner chain when `countStats`). `Client.characterStats` (public field) is the client copy,
  sync cadence not traced.

### 3.5 HUD info panel
- Buffs with time: `me.buffManager.getArrayBuffs()` -> filter `ab.isVisible()`; text `ab.buff.getDisplayName()`; time
  `ab.shouldDrawDuration() ? ab.getDurationText() : ""` (or `ActiveBuff.convertSecondsToText(ab.getDurationLeft() / 1000f)`); icon
  `ab.drawIcon(x, y)`. (Game's own widgets: `MainGame.formManager.importantBuffs / unimportantBuffs`, type `FormBuffHud`.)
- HP of targeted mob: there is no "current target" concept for players. Use (a) hovered mob [compiled]:
  ```java
  int mx = cam.getMouseLevelPosX(), my = cam.getMouseLevelPosY();
  for (Mob m : level.entityManager.mobs) if (!m.removed() && m.isVisible() && m.getSelectBox().contains(mx, my)) { ... m.getHealth(), m.getMaxHealth() }
  ```
  and/or (b) last mob hit from 3.4: `GameUtils.getLevelMob(Dps.lastHitMobUniqueID, level)` (`public static Mob getLevelMob(int, Level)`),
  (c) bosses: `EventStatusBarManager.getStatusBars()`.
- DPS: 3.4. World time: `client.worldEntity.getDayTimeReadable()`, `getDay()`, `getTimeOfDay().displayName`, `isNight()`.
  Coordinates: `me.getTileX()/getTileY()` (Entity), biome `level.getBiome(tx, ty).getDisplayName()`, `level.getIdentifier().stringID`.
- Number/time formatting helpers [javap] `GameUtils.formatNumber(long|double)`, `formatSeconds(long[, boolean])`, `getTimeStringMillis(long)`.
- Draw at `MainGame.drawHud(TickManager)` exit; honour `Settings.hideUI`. With `Settings.reduceUIFramerate` the HUD buffer is only
  redrawn on game ticks (fine for a panel).

### 3.6 Auto-potion / auto-eat / auto-reel - nothing missing; operational notes
- Run from the client thread on game ticks: `Client.tick()` exit advice with the `activeClient()` guard from input 4.4, plus
  `!c.isPaused() && !c.isDead`. Never call `runPlayerAction` / `FishingEvent.reel()` from "Server Thread" hooks.
- Potion: `me.getHealthPercent() < t && !me.buffManager.hasBuff(BuffRegistry.Debuffs.HEALTH_POT_FATIGUE)` -> send
  `PacketPlayerAction(USE_HEALTH_POTION, seed)` + `me.runPlayerAction(...)`. Add own rate limit (e.g. 10 ticks) because the fatigue
  buff arrives via server sync. Mana: `USE_MANA_POTION` + `Debuffs.MANA_POT_FATIGUE` ("manapotionfatigue").
- Eat: `level.getWorldSettings().playerHunger() && me.hungerLevel <= t` -> `EAT_FOOD`.
- Reel: iterate `level.entityManager.events` for `FishingEvent fe` with `fe.isMine() && !fe.isReeled && fe.getTicksToNextCatch() < 0`
  -> `network.sendPacket(PacketFishingStatus.getReelPacket(fe)); fe.reel();`.

### 3.7 Settlement alerts
- Standing inside the settlement (pure client, exactly what the vanilla notification form does) [compiled]:
  ```java
  NetworkSettlementData nd = SettlementsWorldData.getSettlementsData(client)
          .getNetworkDataAtTile(client.getLevel().getIdentifier(), me.getTileX(), me.getTileY());
  if (nd != null) {
      boolean raidSoon = nd.isRaidApproaching(), raidNow = nd.isRaidActive();
      for (SettlementNotificationManager.ActiveNotification n : nd.notifications.getNotifications()) {
          String id = n.notification.getStringID();   // "lowfood" "hungry" "nobed" "lowqol" "fullinventory" "noflag" ...
          SettlementNotificationSeverity sev = n.getHighestSeverity();   // NOTE / WARNING / URGENT
      }
  }
  ```
  Unhappy settlers on screen: `HumanMob h` with `h.isSettler()` -> `h.getSettlerHappiness()`, `h.isOnStrike()`, `h.getHungerLevel()`.
- Away from the settlement (singleplayer only): the client has no data (C6). Use the in-process server on its own thread - install
  the `SettlementProbe` listener from settlement (a) on `server.serverThread.gameLoop` and snapshot
  `SettlementsWorldData.getSettlementsData(server).streamSettlements()` -> `getServerData(uid)` (null when the settlement level is
  not loaded - then nothing is ticking there either) -> `sd.networkData.isRaidApproaching()/isRaidActive()`, `sd.isRaidOngoing()`,
  `sd.networkData.notifications.getNotifications()`, `LowFoodSettlementNotification.getTotalNutrition(sd) < getExpectedFood(sd)`,
  per-settler happiness via `sd.getSettlers()` -> `ls.getMob()` -> `getSettlerHappiness()`.
  Publish primitives/Strings through a `volatile` immutable snapshot; alert on the client thread with
  `client.chat.addMessage(GameColor.RED.getColorCode() + "...")` or `client.setMessage(String, Color, float)`.
- Edge-trigger alerts (remember last state per settlement uniqueID) so they fire once.

### 3.8 Hotkeys + persistent settings - nothing missing
- `Control.addModControl(new Control(InputID.KEY_F6, "soloassist_esp", new StaticMessage("Toggle ESP")))` inside `init()`
  (throws outside lifecycle methods; allowed for clientside mods, C10). Poll `isPressed()` per FRAME (`MainGame.frameTick` exit),
  not per tick. Rebinds persist automatically in `cfg/mods/<id>.cfg` (CONTROLS section).
- Settings: `ModSettings` subclass returned from `initSettings()`; `SaveData.addBoolean/addInt/addFloat/addEnum/addSafeString(String, T)`,
  `LoadData.getBoolean/getInt/getFloat/getSafeString(String name, T default, boolean printWarning)` [javap], also
  `getInt(String, int default, int min, int max, boolean)`, `getEnum(Class<T>, String, T default, boolean)`. Persist a runtime toggle
  with `Settings.saveClientSettings()`. `applyLoadData` runs twice at startup (C9).
- Chat commands (`/esp`, `/radar 40`): `CommandsManager.registerClientCommand(...)` in `init()`/`postInit()`.

---------------------------------------------------------------------------------------------------
## 4. Suggested minimal patch set (all targets verified as DECLARED in the named class)
| Purpose | Target | Advice |
|---|---|---|
| per-frame logic, hotkey edges | `MainGame.frameTick(TickManager, GameWindow)` | exit |
| 20 Hz automation | `Client.tick()` | exit (+ activeClient guard) |
| world overlay (ESP/tracers) | `MainGame.drawSceneOverlay(TickManager)` | exit |
| HUD panel / radar | `MainGame.drawHud(TickManager)` | exit |
| re-add per-level HUD/map elements | `MainGame.onClientDrawnLevelChanged()` | exit |
| aim assist | `PlayerMob.runClientAttack(PlayerInventorySlot, int, int)` | enter, args 1/2 writable |
| aim assist, charged weapons | `MousePositionAttackHandler.getNextClientLevelPos(PlayerMob, GameCamera)`, `MouseAngleAttackHandler.getNextClientAngle(PlayerMob, GameCamera)` | exit, `@Advice.Return(readOnly=false)` |
| DPS meter | `Mob.isHit(MobWasHitEvent, Attacker)` | exit, filter `mob.isClient()` |

---------------------------------------------------------------------------------------------------
## 5. Still unresolved
- Whether the client-side `SettlementsWorldData.streamSettlements()` ever lists settlements the player is not standing in (C6).
- Sync cadence of `Client.characterStats` (client copy of cumulative stats).
- Ammo-dependent projectile speed for bows/guns (per-item `onAttack` not traced) - lead may be slightly off for special arrows.
- Meaning of the last two `int` args of `HudDrawOnMap.drawOnMap` (passed through from `drawMapOverlays`' own trailing int args).
- Attribution of DoT damage to the local player (no attacker on `spawnDamageText`; `ActiveBuff.getAttacker()` untested on client).
- Nothing was verified in the running game: draw order/visual results, and patch behaviour on live classes, remain to be checked in-game.
