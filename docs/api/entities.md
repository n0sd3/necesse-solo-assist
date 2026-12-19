# Necesse API — Entities (from javap of Necesse.jar, build dated Dec 2026)

All signatures copied from `javap -p` output. Semantics notes come from `javap -c` bytecode.
The snippet class at the bottom was compiled with `javac -cp Necesse.jar` (JDK 17) with zero errors.

Units: world coordinates are pixels, 1 tile = 32 px. Buff durations are milliseconds.

---------------------------------------------------------------------------------------------------
## 0. Getting at things (client side)

```java
necesse.engine.network.client.Client client;          // obtained elsewhere (see client topic)
necesse.entity.mobs.PlayerMob me = client.getPlayer(); // public PlayerMob getPlayer();   (may be null)
necesse.level.maps.Level level   = client.getLevel();  // public Level getLevel();        (may be null)
necesse.entity.manager.EntityManager em = level.entityManager; // public final EntityManager entityManager;
```
Other `Client` members seen: `getPlayer(int slot)`, `getPlayerByAuth(long)`, `getClient()` / `getClient(int)` -> `ClientClient`,
`getSlot()`, `getSlots()`, `getTeam()`, `streamClients()` -> `Stream<ClientClient>`, `isSingleplayer()`.
In single-player the integrated server has its OWN Level/Mob instances on another thread; always go through
`client.getLevel()` so you read client-thread objects.

---------------------------------------------------------------------------------------------------
## 1. necesse.entity.Entity (abstract base of Mob, Projectile, PickupEntity)

| member | kind |
|---|---|
| `public float x;` `public float y;` | instance FIELDS (pixels) |
| `public int getX(); public int getY();` | int-cast position |
| `public int getTileX(); public int getTileY();` | tile coords |
| `public java.awt.Point getPositionPoint(); public java.awt.Point getTilePoint();` | |
| `public static int getTileCoordinate(int|float|double);` | static px -> tile |
| `public boolean removed();` | METHOD (field `removed` is private) |
| `public boolean isDisposed(); public boolean isInitialized();` | |
| `public int getUniqueID(); public int getRealUniqueID();` | |
| `public necesse.level.maps.Level getLevel();` | |
| `public boolean isClient(); public boolean isServer(); public necesse.engine.network.client.Client getClient();` | |
| `public boolean isSamePlace(necesse.entity.Entity); public boolean isSamePlace(necesse.level.maps.Level);` | |
| `public int getDrawX(); public int getDrawY(); public java.awt.Point getDrawPos();` | smoothed draw pos |
| `public static final float SPEED_DELTA_DIV = 250.0f;` | movement delta divisor |

---------------------------------------------------------------------------------------------------
## 2. necesse.entity.mobs.Mob  (`public class Mob extends Entity implements Attacker`)

### Position / motion
- `public float x, y;` (inherited fields)  `public float dx; public float dy;` (velocity FIELDS)
- `public float colDx, colDy, moveX, moveY;` (fields)
- `public float getSpeed();` = `(speed + SPEED_FLAT buff) * getSpeedModifier()`; `public float getCurrentSpeed();` (actual, field `currentSpeed` is protected)
- `public float getSpeedModifier(); public float getSwimSpeed(); public float getFriction();`
- `public float getDistance(necesse.entity.mobs.Mob);` `public float getDistance(float, float);` (euclidean px)
- `public float getDiagonalMoveDistance(Mob)` / `(float,float)`
- `public int getDir(); public java.awt.Point getDirVector();`
- `public boolean isAccelerating(); public boolean inLiquid(); public final boolean isFlying(); public int getFlyingHeight();`

### Health / mana / armor  (all METHODS; backing fields private)
- `public int getHealth();` (clamped 0..max) `public int getHealthUnlimited(); public int getMaxHealth(); public final int getMaxHealthFlat(); public float getHealthPercent();`
- `public float getMana(); public int getMaxMana(); public int getMaxManaFlat(); public float getMissingMana(); public boolean usesMana();` `public boolean isManaExhausted;` (field)
- `public float getResilience(); public int getMaxResilience();`
- `public float getArmor(); public int getArmorFlat(); public float getRegen(); public float getCombatRegen();`
- `public boolean isInCombat();` (last combat < 5000 ms) `public long getTimeSinceLastCombat(); public long getTimeSinceLastHit();`

### Flags (note field vs method!)
| name | kind | notes |
|---|---|---|
| `public boolean isHostile;` | FIELD | set true by HostileMob/FlyingHostileMob/JumpingHostileMob/HostileItemAttackerMob/worm ctors; false by FriendlyMob, SummonedMob. Some mobs toggle it at runtime (HumanMob, RetaliatingMob, PolarBearMob, CrocodileMob, ChieftainMob, VoidWizard, FallenWizardMob, TheCursedCroneMob...) |
| `public boolean isCritter;` | FIELD | set by CritterMob ctor |
| `public final boolean isHuman;` | FIELD | `this instanceof necesse.entity.mobs.friendly.human.HumanMob` |
| `public final boolean isPlayer;` | FIELD | `this instanceof PlayerMob` |
| `public final boolean isItemAttacker;` | FIELD | `instanceof necesse.entity.mobs.itemAttacker.ItemAttackerMob` |
| `public boolean isSummoned;` | FIELD | set by boss minions/portals etc. (NOT a "player summon" flag — see classification) |
| `public boolean isBoss();` | METHOD | = `MobRegistry.isBossMob(getID())`; no subclass overrides it |
| `public boolean isSecondaryIncursionBoss();` + `public boolean isSecondaryIncursionBoss;` | method + field | |
| `public boolean isVisible();` | METHOD | base returns true; overridden by PlayerMob (not spawned), HumanMob (on mission), several bosses, PolymorphMob, worm parts |
| `public boolean removed();` | METHOD | from Entity |
| `public boolean hasDied();` | METHOD | |
| `public boolean isAttacking; public boolean onCooldown;` | FIELDS | |
| `public boolean canTakeDamage();` | METHOD | `!isStatic` |
| `public boolean canBeHit(necesse.entity.mobs.Attacker);` | METHOD | |
| `public boolean canBeTargeted(necesse.entity.mobs.Mob attacker, necesse.engine.network.NetworkClient attackerClient);` | METHOD | 2 args (no 0-arg version). false if UNTARGETABLE buff, !canTakeDamage, same uniqueID, same team, other level, in owner chain, `!attacker.canTarget(this)`, pvp rules |
| `public boolean canTarget(necesse.entity.mobs.Mob);` | METHOD | |
| `public boolean shouldEnemyTrackerGlow(necesse.entity.mobs.PlayerMob);` | METHOD | returns rider's value if mounted else `isHostile` — the game's own "is enemy" test for tracker potion |
| `public boolean isHealthBarVisible();` | METHOD | Settings.showMobHealthBars && isVisible && hp<max && !(boss && Settings.showBossHealthBars) |
| `public boolean isMounted(); public boolean isRiding(); public Mob getMount(); public Mob getRider();` | | `public int mount; public int rider;` fields are uniqueIDs |
| `public boolean isFollowing(); public Mob getFollowingMob(); public int getFollowingUniqueID(); public NetworkClient getFollowingClient(); public ItemAttackerMob getFollowingItemAttacker();` | | owner of pet/summon |

### Team
- `public int getTeam();` (field `team` private; -1 = none) `public void setTeam(int);`
- `public boolean isSameTeam(necesse.entity.mobs.Mob);` — false if either team is -1, else equality. (HumanMob overrides.)

### Identity / name
- `public final java.lang.String getStringID(); public final int getID();` (registry id, e.g. "zombie"; PlayerMob = id -1 / "player")
- `public final java.lang.String getDisplayName();` = `getLocalization().translate()`
- `public necesse.engine.localization.message.GameMessage getLocalization();`
- `public final necesse.engine.registries.IDData idData;`
- `public necesse.gfx.gameTexture.GameTexture getMobIcon();`
- `public java.lang.String secondType;` (field)

### Boxes — all return `java.awt.Rectangle` in WORLD pixels (new object each call)
- `public java.awt.Rectangle getSelectBox();` / `getSelectBox(int x, int y)` — mouse-hover box (accounts for mount + swim offset); best for ESP boxes
- `public java.awt.Rectangle getCollision();` / `getCollision(int, int)` — movement collision
- `public java.awt.Rectangle getHitBox();` / `getHitBox(int, int)` — damage hitbox (capital B)
- `public java.awt.Shape getHitCollision();` / `getHitCollision(int, int)` — returns `java.awt.Shape`
- `public java.awt.Rectangle getMountUnionSelectBox(int, int);`
- `public java.awt.Rectangle getHealthBarBounds(int, int);`
- protected raw offsets: `protected java.awt.Rectangle collision, hitBox, selectBox;`
- To convert to screen: subtract camera (`necesse.gfx.camera.GameCamera`, see camera topic).

### Buff manager
- `public necesse.entity.mobs.buffs.BuffManager buffManager;` (FIELD)

### Misc
- `public java.util.ArrayList<necesse.entity.pickup.ItemPickupEntity> itemsDropped;`
- `public boolean isOnGenericCooldown(String); public long getGenericCooldownLeft(String);`
- `public necesse.inventory.lootTable.LootTable getLootTable();`
- `public java.util.LinkedList<java.lang.Runnable> runOnNextClientTick;`
- `public boolean isClientPlayerNearby(); public boolean isClientPlayerNearby(int);`

## 2b. necesse.entity.mobs.PlayerMob
`public class PlayerMob extends necesse.entity.mobs.itemAttacker.ItemAttackerMob implements FishingMob, HungerMob, AmmoUserMob, ObjectUserMob`

- Mana: inherited `getMana()` (float), `getMaxMana()` (int); `public boolean isManaBarVisible();`
- Hunger: `public float hungerLevel;` (FIELD) and `public float getHungerLevel();` (returns the field)
- `public necesse.inventory.InventoryItem getSelectedItem();` `public necesse.inventory.InventoryItem getSelectedHotbarItem();`
  `public necesse.inventory.PlayerInventorySlot getSelectedItemSlot(); public int getSelectedSlot(); public void setSelectedSlot(int);`
- `isAttacking` — inherited public boolean FIELD on Mob (no `isAttacking()` method). Also `public float getAttackAnimProgress();`, `public boolean constantAttack;`
- `public java.lang.String playerName;` (field) — `getDisplayName()` works too
- `public necesse.inventory.PlayerInventoryManager getInv();`
- `public necesse.engine.network.NetworkClient getNetworkClient(); public ClientClient getClientClient(); public boolean isClientClient(); public int getPlayerSlot();`
- `public boolean hasGodMode(); public boolean hasInvincibility;` `public int getRemainingSpawnInvincibilityTime();`
- `public necesse.entity.mobs.EquipmentBuffManager equipmentBuffManager; public necesse.entity.mobs.HealthUpgradeManager healthUpgradeManager;`
- Attack entry points (for aim assist): `public void tryAttack(int, int); public boolean tryAttack(necesse.inventory.PlayerInventorySlot, int, int); public void tryAttack(necesse.gfx.camera.GameCamera); public boolean runClientAttack(necesse.inventory.PlayerInventorySlot, int, int);`
- `public int getAvailableArrows(String); public int getAvailableBullets(String);`
- `public java.util.stream.Stream<Mob> streamPossibleInteractableMobs();`
- `public boolean isSittingDown(); public boolean autoOpenDoors; public boolean hotbarLocked;`
- InventoryItem basics: `public final necesse.inventory.item.Item item; public int getAmount(); public String getItemDisplayName();`; Item: `getStringID()`, `getDisplayName(InventoryItem)`, `getRarity(InventoryItem)` -> `Item$Rarity`.

---------------------------------------------------------------------------------------------------
## 3. necesse.entity.manager.EntityManager  (`level.entityManager`, public final field)

```
public final java.lang.Object lock;
public final necesse.entity.manager.EntityList<necesse.entity.mobs.Mob> mobs;
public final necesse.entity.manager.EntityRegionList<necesse.entity.mobs.PlayerMob> players;   // NOT an EntityList, NOT Iterable
public final necesse.entity.manager.EntityList<necesse.entity.pickup.PickupEntity> pickups;    // element type PickupEntity (abstract)
public final necesse.entity.manager.EntityList<necesse.entity.projectile.Projectile> projectiles;
public final necesse.entity.manager.TileEntityList<necesse.entity.objectEntity.ObjectEntity> objectEntities;
public final necesse.entity.manager.EntityList<necesse.entity.particle.Particle> particles;
public final necesse.entity.manager.LevelEventsManager events;
```
Helpers:
```
public <T extends Entity> GameAreaStream<T> streamArea(float x, float y, int rangePx, EntityRegionList<? extends T>... lists);
public <T extends Entity> GameAreaStream<T> streamAreaTileRange(int x, int y, int tileRange, EntityRegionList<? extends T>... lists);
public GameAreaStream<Mob> streamAreaMobsAndPlayers(float x, float y, int rangePx);       // mobs.regionList + players
public GameAreaStream<Mob> streamAreaMobsAndPlayersTileRange(int x, int y, int tileRange);
public java.util.stream.Stream<Mob> streamMobsAndPlayers(float x, float y, int rangePx);   // Stream.concat(mobs, players)
public java.util.stream.Stream<Mob> streamMobsAndPlayersTileRange(int x, int y, int tileRange);
public necesse.entity.objectEntity.ObjectEntity getObjectEntity(int tileX, int tileY);
public <T extends ObjectEntity> T getObjectEntity(int, int, Class<T>);
public int getSize();
```
(GameAreaStream = `necesse.engine.util.gameAreaSearch.GameAreaStream`.) `mobs` does NOT contain players — the helpers concat both.

### necesse.entity.manager.EntityList<T extends Entity> implements java.lang.Iterable<T>
Backed by `protected final java.util.concurrent.ConcurrentHashMap<Integer, T> map` -> `iterator()` returns `map.values().iterator()`
(weakly consistent, never throws ConcurrentModificationException). So a plain for-each on the client tick/draw thread is safe.
```
public java.util.Iterator<T> iterator();
public void forEach(java.util.function.Consumer<? super T>);
public java.util.stream.Stream<T> stream();            // takes manager.lock, then map.values().stream()
public int count();
public T get(int uniqueID, boolean searchCache);       // lookup by uniqueID
public boolean hasUniqueID(int, boolean);
public necesse.entity.manager.EntityRegionList<T> getRegionList();
public java.util.stream.Stream<T> streamInRegionsShape(java.awt.Shape, int);
public java.util.stream.Stream<T> streamInRegionsInRange(float x, float y, int rangePx);
public java.util.stream.Stream<T> streamInRegionsInTileRange(int x, int y, int tileRange);   // x,y in PIXELS, range in tiles (range*32)
public GameAreaStream<T> streamArea(float x, float y, int rangePx);
public GameAreaStream<T> streamAreaTileRange(int x, int y, int tileRange);
public necesse.engine.util.GameLinkedList<T> getInRegion(int regionX, int regionY);
public necesse.engine.util.GameLinkedList<T> getInRegionTileByTile(int tileX, int tileY);
public java.util.ArrayList<T> getInRegionRange(int regionX, int regionY, int regionRange);
public java.util.ArrayList<T> getInRegionRangeByTile(int tileX, int tileY, int regionRange);  // range counted in REGIONS
public java.util.ArrayList<T> getInRegionByTileRange(int tileX, int tileY, int tileRange);
```
IMPORTANT: every area/region helper is a coarse REGION prefilter (returns everything in the regions overlapping the square);
none does an exact radius test. Always add `.filter(m -> m.getDistance(me) <= R)`.
Also check `!e.removed()`; removed entities may linger until the manager's next tick.

### necesse.entity.manager.EntityRegionList<T> extends RegionTrackerList<T>   (type of `players`)
Same region methods as above (`streamArea(float,float,int)`, `streamInRegionsInRange`, `getInRegionRangeByTile`, `getInRegion`, `getSize()`),
but no `iterator()`/`stream()`/`get(id)`. To enumerate all players use `client.streamClients()` / `client.getPlayer(slot)`.

### GameAreaStream<T> (interface) — NOT a java.util.stream.Stream
`filter(Predicate)`, `map(Function)`, `distinct()`, `forEach(Consumer)`, `count()`, `anyMatch/allMatch/noneMatch`, `findFirst()` -> Optional<T>,
`collect(java.util.stream.Collector)`, `findBestDistance(int extraDist, Comparator)` -> Optional<T>, `findExtraDistanceSorted(int, Comparator)` -> TreeSet<T>.
No `sorted()`/`toList()`; use `.collect(Collectors.toList())`.

---------------------------------------------------------------------------------------------------
## 4. Buffs

### necesse.entity.mobs.buffs.BuffManager  (`mob.buffManager`)
```
public java.util.HashMap<java.lang.Integer, ActiveBuff> getBuffs();     // live map (buffID -> ActiveBuff) — do not iterate directly
public java.util.ArrayList<ActiveBuff> getArrayBuffs();                 // snapshot copy — iterate this
public ActiveBuff getBuff(int); getBuff(Buff); getBuff(java.lang.String);          // null if absent
public boolean hasBuff(int); hasBuff(Buff); hasBuff(java.lang.String);
public int   getBuffDurationLeft(int|String|Buff);            // ms
public float getBuffDurationLeftSeconds(int|String|Buff);     // = ms / 1000f
public int getStacks(Buff);
public <T> T getModifier(necesse.engine.modifiers.Modifier<T>);   // inherited from ModifierManager, e.g. BuffModifiers.UNTARGETABLE
public java.util.ArrayList<StatusIconBuffDrawOption> getStatusIconDrawOptions(PlayerMob);
```
### necesse.entity.mobs.buffs.ActiveBuff
```
public final necesse.entity.mobs.buffs.staticBuffs.Buff buff;   // FIELD
public final necesse.entity.mobs.Mob owner;                     // FIELD
public int getDuration();            // ms total
public int getDurationLeft();        // ms; returns 0 when buff.isPassive()
public int getModifiedDurationLeft();
public java.lang.String getDurationText();
public static java.lang.String convertSecondsToText(float);
public int getStacks(); public int getMaxStacks();
public boolean isVisible(); public boolean isExpired(); public boolean isRemoved(); public boolean canCancel(); public boolean shouldDrawDuration();
public necesse.entity.mobs.Attacker getAttacker();
public necesse.engine.network.gameNetworkData.GNDItemMap getGndData();
public void drawIcon(int x, int y);
```
### necesse.entity.mobs.buffs.staticBuffs.Buff (abstract)
`public final String getStringID(); public final int getID(); public String getDisplayName(); public GameMessage getLocalization();`
`public boolean isPassive(); public boolean isPotionBuff(); public boolean isVisible(ActiveBuff); public boolean isImportant(ActiveBuff);`
`public GameTexture getDrawIcon(ActiveBuff);`

### necesse.engine.registries.BuffRegistry (all static)
`public static Buff getBuff(int); getBuff(String); public static int getBuffID(String); public static String getBuffStringID(int); public static java.util.List<Buff> getBuffs();`
Nested constant holders: `BuffRegistry.Debuffs`, `BuffRegistry.Potions`, `BuffRegistry.SetBonuses`, `BuffRegistry.Banners`, `BuffRegistry.ArmorBuffs`.

**Potion cooldown ids (from registerCore bytecode):**
- health potion cooldown: string id **`"healthpotionfatigue"`**, class `HealthPotionFatigueBuff`, constant `BuffRegistry.Debuffs.HEALTH_POT_FATIGUE`
  (HealthPotionItem checks `buffManager.hasBuff(String)`). There is NO buff called "potionsickness".
- mana potion cooldown: `"manapotionfatigue"` / `BuffRegistry.Debuffs.MANA_POT_FATIGUE`; mana exhaustion: `"manaexhaustion"` / `Debuffs.MANA_EXHAUSTION`
- others: `"teleportsickness"` (`Debuffs.TELEPORT_SICKNESS`), `"dashcooldown"` (`Debuffs.DASH_COOLDOWN`), `"lifelinecooldown"`,
  `BuffRegistry.BOSS_NEARBY`, `BuffRegistry.HUNGRY_BUFF`, `BuffRegistry.STARVING_BUFF`, `BuffRegistry.SUMMONED_PET/SUMMONED_MOUNT/SUMMONED_MOB`,
  `BuffRegistry.SETTLEMENT_FLAG`, `BuffRegistry.SLEEPING`, `Debuffs.ON_FIRE`, `Debuffs.SPIDER_VENOM`, `Debuffs.BLEED` ...
- potion buff ids: speedpotion, healthregenpotion, manaregenpotion, attackspeedpotion, invisibilitypotion, fireresistancepotion, fishingpotion,
  battlepotion, resistancepotion, spelunkerpotion, treasurepotion, trackerpotion, passivepotion, buildingpotion, miningpotion, thornspotion,
  knockbackpotion, rapidpotion, accuracypotion, webpotion, strengthpotion, rangerpotion, wisdompotion, minionpotion (+ "greater..." variants).

---------------------------------------------------------------------------------------------------
## 5. necesse.entity.projectile.Projectile  (`public abstract class Projectile extends Entity implements Attacker`)

Public FIELDS: `x, y` (Entity), `public float dx, dy;` (direction; per-tick move = `getMoveDist(dx, speed)`), `public float targetX, targetY;`
`public float speed; public float traveledDistance; public int distance;` (max range px) `public float height; public int knockback;`
`public boolean canHitMobs; public boolean doesImpactDamage; public boolean isSolid; public boolean clientHandlesHit; public int piercing; public int bouncing;`
`public boolean isCircularHitbox; public final boolean hasHitbox;`
Not public: `private int owner; private Mob ownerMob;` and `int team;` (package-private) -> use getters.

Methods:
```
public necesse.entity.mobs.Mob getOwner();      // lazily resolves ownerMob from owner id; CAN BE NULL
public int getOwnerID();
public int getTeam();  public boolean isSameTeam(necesse.entity.mobs.Mob);   // same -1 rule as Mob
public boolean canHit(necesse.entity.mobs.Mob);  // = mob.canBeHit(this) — NOT a friend/foe test
public necesse.entity.mobs.GameDamage getDamage();
public java.awt.Rectangle getHitbox();           // lower-case b here (Mob uses getHitBox)
public java.awt.Shape getSelectBox();            // LineHitbox (Shape), not Rectangle
public float getAngle(); public float getWidth(); public float getHeight(); public float getLifeTime(); public long getTimeSinceSpawned();
public boolean returningToOwner();
public final String getStringID(); public final int getID();
public static java.awt.geom.Point2D.Float getPredictedTargetPos(necesse.entity.mobs.Mob, float, float, float, float);          // aim-lead helper
public static java.awt.geom.Point2D.Float getPredictedTargetPos(float, float, float, float, float, float, float, float);
public static float getAngleToTarget(float, float, float, float);
```
There is NO `isHostile` on Projectile. Hostility must be derived: `Mob o = p.getOwner();` hostile if `o != null && o.isHostile`,
or more generally `o != me && !p.isSameTeam(me) && p.canHitMobs`. Owner-less projectiles (traps) have `getOwner()==null`.

---------------------------------------------------------------------------------------------------
## 6. Pickups

`necesse.entity.pickup.PickupEntity` (abstract, extends Entity): `x, y` fields, `public float dx, dy;`
`public java.awt.Rectangle getSelectBox(); public java.awt.Rectangle getCollision(); public long getTimeSinceSpawned(); public long getLifespanMillis();`
`public boolean isOnPickupCooldown(); public final String getStringID();`

`necesse.entity.pickup.ItemPickupEntity extends PickupEntity`:
`public necesse.inventory.InventoryItem item;` (FIELD) `public boolean droppedByPlayer; public boolean showsLightBeam; public float height;`
`public long playerDeathAuth;` (non-zero-ish for death drops) `public int getAvailableAmount(); public java.awt.Rectangle getSelectBox();`

`em.pickups` is `EntityList<PickupEntity>` -> must `instanceof ItemPickupEntity` and cast.

---------------------------------------------------------------------------------------------------
## 7. Classification

Class hierarchy (all verified):
```
Mob
 ├─ AttackAnimMob
 │   ├─ hostile.HostileMob                       (ctor: isHostile = true)
 │   │    └─ hostile.bosses.BossMob              (most ground bosses)
 │   ├─ friendly.FriendlyMob                     (isHostile = false)
 │   │    ├─ friendly.critters.CritterMob        (isCritter = true)
 │   │    └─ ... FriendlyRopableMob -> friendly.HusbandryMob (cows/sheep/pigs, abstract)
 │   └─ summon.SummonedMob                       (isHostile = false)
 │        └─ summon.summonFollowingMob.SummonedFollowingMob
 │             ├─ .attackingFollowingMob.AttackingFollowingMob   (combat summons, abstract)
 │             ├─ .petFollowingMob.PetFollowingMob               (cosmetic pets)
 │             └─ .mountFollowingMob.MountFollowingMob           (mounts)
 ├─ hostile.FlyingHostileMob -> hostile.bosses.FlyingBossMob   (NOT a BossMob subclass!)
 ├─ itemAttacker.ItemAttackerMob
 │    ├─ PlayerMob
 │    └─ friendly.human.HumanMob (abstract; implements HumanSettlerMob -> ...settlementData.settler.SettlerMob)
 │         └─ humanShop.*HumanMob (Alchemist, Angler, AnimalKeeper, Blacksmith, Explorer, Farmer, Gunsmith, Hunter, Mage, Miner, PawnBroker, Pirate, Stylist, Trader, ExoticMerchant...), GuardHumanMob, ElderHumanMob, GenericHumanMob
 └─ BossSimpleChainChildMob / HostileSimpleChainChildMob / WormMobHead / WormMobBody (multi-part bosses)
```
- **Boss**: use `mob.isBoss()` (registry flag `MobRegistry$MobRegistryElement.isBossMob`; static `necesse.engine.registries.MobRegistry.isBossMob(int mobID)`).
  `instanceof BossMob` misses FlyingBossMob and worm/chain bosses. Registered with boss=true in this build:
  evilsprotector queenspider voidwizard chieftain swampguardian(+body,tail) ancientvulture piratecaptain reaper cryoqueen thecursedcrone
  pestwarden(+body) grit sage flyingspiritsbody sageandgrit fallenwizard motherslime nightswarm spiderempress sunlightchampion moonlightdancer
  crystaldragon(+body) mutanthydra(+neck,head) ascendedwizard thevoid corruptedcryoqueen corruptedpestwarden(+body) corruptedgrit corruptedsage
  corruptedflyingspiritsbody corruptedsageandgrit corruptedreaper.  Body-part ids are flagged too -> dedupe by display name for a boss list.
- **Hostile**: field `mob.isHostile` (dynamic for retaliating animals, angry humans, phase bosses). Game's own test: `mob.shouldEnemyTrackerGlow(player)`.
- **Settler / NPC**: `mob.isHuman` then `((HumanMob) mob).isSettler()` (default method: `settlementUniqueID != 0`). Useful HumanMob members:
  `getSettlerName()`, `getSettlerHappiness()`, `getCurrentActivity()` (GameMessage), `public float hungerLevel;`, `public boolean isHiding;`,
  `public BooleanNetworkField isOnStrike;`, `isVisitor()`, `isMovingOut()`, `hasBedAssigned()`, `getSettlerWeapon()`, `doIHaveAccessToSettlement(Client)`.
  A hostile-ised settler mob exists separately: `necesse.entity.mobs.hostile.PossessedSettlerMob`.
- **Critter**: field `mob.isCritter` (or `instanceof CritterMob`). **Livestock**: `instanceof necesse.entity.mobs.friendly.HusbandryMob`.
- **Pet / mount / combat summon**: `instanceof PetFollowingMob` / `MountFollowingMob` / `AttackingFollowingMob`; owner = `mob.getFollowingMob()`;
  mine if `mob.getFollowingMob() == me`. (`mob.isSummoned` is for enemy-spawned minions/portals and means "no loot/kill-stat", don't use it for player summons.)
- **Rare mobs**: there is NO rare/elite/champion flag or modifier system in this build (no such field on Mob, no class matching Rare|Elite; "AgedChampionMob"
  and "SunlightChampionMob" are ordinary specific mobs). Closest alternative: keep your own set of string ids (`mob.getStringID()`), e.g. mimic/caveling/"agedchampion"
  style special spawns, or look at `mob.getLootTable()`. Caveling critters live in `necesse.entity.mobs.friendly.critters.caveling.*`.

---------------------------------------------------------------------------------------------------
## 8. Compiling snippets (verified with javac 17 against the jar)

```java
import java.awt.Rectangle;
import java.awt.Shape;
import java.util.ArrayList;
import java.util.List;
import necesse.engine.network.client.Client;
import necesse.engine.registries.BuffRegistry;
import necesse.engine.registries.MobRegistry;
import necesse.entity.manager.EntityManager;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.buffs.ActiveBuff;
import necesse.entity.mobs.friendly.critters.CritterMob;
import necesse.entity.mobs.friendly.human.HumanMob;
import necesse.entity.mobs.friendly.HusbandryMob;
import necesse.entity.mobs.hostile.bosses.BossMob;
import necesse.entity.mobs.summon.SummonedMob;
import necesse.entity.mobs.summon.summonFollowingMob.SummonedFollowingMob;
import necesse.entity.mobs.summon.summonFollowingMob.attackingFollowingMob.AttackingFollowingMob;
import necesse.entity.mobs.summon.summonFollowingMob.mountFollowingMob.MountFollowingMob;
import necesse.entity.mobs.summon.summonFollowingMob.petFollowingMob.PetFollowingMob;
import necesse.entity.pickup.ItemPickupEntity;
import necesse.entity.pickup.PickupEntity;
import necesse.entity.projectile.Projectile;
import necesse.inventory.InventoryItem;
import necesse.level.maps.Level;

public class EntSnip {
    public static final class HostileInfo {
        public final String name; public final int hp, maxHp; public final float x, y, dist; public final boolean boss;
        HostileInfo(String n, int hp, int max, float x, float y, float d, boolean b) { name = n; this.hp = hp; maxHp = max; this.x = x; this.y = y; dist = d; boss = b; }
    }

    /** Every hostile mob within radiusPx of the local player: name, hp, max hp, position. Region-prefiltered. */
    public static List<HostileInfo> hostilesNear(Client client, int radiusPx) {
        List<HostileInfo> out = new ArrayList<>();
        if (client == null) return out;
        PlayerMob me = client.getPlayer();
        Level level = client.getLevel();
        if (me == null || level == null) return out;
        EntityManager em = level.entityManager;
        em.mobs.streamArea(me.x, me.y, radiusPx)
            .filter(m -> m != null && !m.removed() && m.isHostile && m.isVisible())
            .filter(m -> m.getDistance(me) <= radiusPx)
            .forEach(m -> out.add(new HostileInfo(m.getDisplayName(), m.getHealth(), m.getMaxHealth(), m.x, m.y, m.getDistance(me), m.isBoss())));
        return out;
    }

    /** Same thing, plain iteration over all loaded mobs (ConcurrentHashMap-backed, safe to for-each). */
    public static List<HostileInfo> hostilesNearSimple(Client client, int radiusPx) {
        List<HostileInfo> out = new ArrayList<>();
        PlayerMob me = client.getPlayer();
        Level level = client.getLevel();
        if (me == null || level == null) return out;
        for (Mob m : level.entityManager.mobs) {
            if (m.removed() || !m.isHostile || !m.isVisible()) continue;
            float d = m.getDistance(me);
            if (d > radiusPx) continue;
            out.add(new HostileInfo(m.getDisplayName(), m.getHealth(), m.getMaxHealth(), m.x, m.y, d, m.isBoss()));
        }
        return out;
    }

    public static String classify(Mob m, PlayerMob me) {
        if (m.isPlayer) return "player";
        if (m.isBoss() || m instanceof BossMob) return "boss";
        if (m.isHuman) return ((HumanMob) m).isSettler() ? "settler" : (m.isHostile ? "hostile-human" : "human-npc");
        if (m instanceof PetFollowingMob) return "pet";
        if (m instanceof MountFollowingMob) return "mount";
        if (m instanceof AttackingFollowingMob) return "summon";
        if (m instanceof SummonedFollowingMob || m instanceof SummonedMob) return "summon-other";
        if (m.isHostile) return "hostile";
        if (m.isCritter || m instanceof CritterMob) return "critter";
        if (m instanceof HusbandryMob) return "livestock";
        return "friendly";
    }

    public static void buffs(PlayerMob me) {
        for (ActiveBuff ab : me.buffManager.getArrayBuffs()) {   // snapshot list
            String id = ab.buff.getStringID();
            String name = ab.buff.getDisplayName();
            int msLeft = ab.getDurationLeft();                    // 0 for passive buffs
            int stacks = ab.getStacks();
            boolean shown = ab.isVisible();
            String txt = ab.getDurationText();
        }
        boolean potionSick = me.buffManager.hasBuff("healthpotionfatigue");
        boolean potionSick2 = me.buffManager.hasBuff(BuffRegistry.Debuffs.HEALTH_POT_FATIGUE);
        float secLeft = me.buffManager.getBuffDurationLeftSeconds("healthpotionfatigue");
        ActiveBuff ab = me.buffManager.getBuff("manapotionfatigue"); // null if absent
        int id = BuffRegistry.getBuffID("healthpotionfatigue");
    }

    public static void projectiles(Level level, PlayerMob me) {
        for (Projectile p : level.entityManager.projectiles) {
            if (p.removed()) continue;
            Mob owner = p.getOwner();                              // may be null
            boolean mine = owner == me || p.isSameTeam(me);
            boolean danger = !mine && p.canHitMobs && (owner == null || owner.isHostile || owner.canTarget(me));
            float vx = p.dx * p.speed, vy = p.dy * p.speed;
            Rectangle hb = p.getHitbox();
            Shape sel = p.getSelectBox();
            String id = p.getStringID();
            int team = p.getTeam();
            float remaining = p.distance - p.traveledDistance;
        }
    }

    public static void pickups(Level level) {
        for (PickupEntity pe : level.entityManager.pickups) {
            if (pe.removed() || !(pe instanceof ItemPickupEntity)) continue;
            ItemPickupEntity ip = (ItemPickupEntity) pe;
            InventoryItem it = ip.item;
            if (it == null) continue;
            String name = it.getItemDisplayName();
            String sid = it.item.getStringID();
            int amount = it.getAmount();
            float px = ip.x, py = ip.y;
            Rectangle box = ip.getSelectBox();
        }
    }

    public static void misc(Mob m, PlayerMob me, Client client) {
        Rectangle a = m.getSelectBox(), b = m.getCollision(), c = m.getHitBox();
        Shape s = m.getHitCollision();
        float spd = m.getSpeed(), cur = m.getCurrentSpeed(), hpPct = m.getHealthPercent();
        int team = m.getTeam(); boolean ally = m.isSameTeam(me);
        boolean targetable = m.canBeTargeted(me, me.getNetworkClient());
        float mana = me.getMana(); int maxMana = me.getMaxMana(); float hunger = me.getHungerLevel();
        InventoryItem sel = me.getSelectedItem(); boolean atk = me.isAttacking;
        String sid = m.getStringID(); boolean boss2 = MobRegistry.isBossMob(m.getID());
        Mob byId = client.getLevel().entityManager.mobs.get(m.getUniqueID(), false);
        long n = client.getLevel().entityManager.players.streamArea(me.x, me.y, 500).count();
    }
}
```

---------------------------------------------------------------------------------------------------
## 9. Unresolved / caveats
- Exact unit of `Mob.dx/dy` and `Projectile.dx/dy` (projectile dx/dy look like a direction vector multiplied by `speed` in `tickMovement`; not fully traced). Use `getPredictedTargetPos` for lead instead of hand-rolling.
- `PlayerMob.hungerLevel` scale (0..1 vs 0..100) not traced.
- Whether the local PlayerMob is registered in `em.players` on the client was not traced (ClientClient does reference `EntityManager.players`); use `client.getPlayer()` for the local player regardless.
- `Projectile.getOwner()` may be null on the client when the owner mob is not loaded; treat unknown-owner projectiles as potentially dangerous.
- No rare-mob concept exists; needs a hand-maintained string-id list.
