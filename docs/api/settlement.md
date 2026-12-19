# Necesse settlement / colony API (singleplayer, in-process server)

All names below were copied from `javap -p` / `javap -p -c` output of this build's Necesse.jar.
"(bytecode)" = behaviour read from bytecode, not just a signature. "UNVERIFIED" = inferred, not proven.

Package shorthands:
- `SD.` = `necesse.level.maps.levelData.settlementData.`
- `RAID.` = `necesse.entity.levelEvent.settlementRaidEvent.`

---------------------------------------------------------------------------------------------------
## (a) Client -> local Server, and threading

### Reaching the server
`necesse.engine.network.client.Client`
- `private necesse.engine.network.server.Server server;`
- `public Server getLocalServer();`  (instance; returns the private field; null when connected to a remote server)
- `public boolean isSingleplayer();`  `public boolean hasDisconnected();`  `public int getSlot();`  `public int getTeam();`
- `public necesse.engine.world.WorldEntity worldEntity;` (public field, the CLIENT's own WorldEntity copy)
- `public necesse.level.maps.Level getLevel();`  `public necesse.entity.mobs.PlayerMob getPlayer();`

`necesse.engine.network.server.Server`
- `public necesse.engine.world.World world;`  -> `World.worldEntity` (public field, SERVER WorldEntity), `World.levelManager`, `World.settings` (`WorldSettings`, has `public GameRaidFrequency raidFrequency`)
- `public necesse.engine.server.ServerTickThread serverThread;`
- `public boolean isSingleplayer();` `public boolean isHosted();` `public boolean isPaused();` `public boolean hasStarted();` `public boolean isStopped();` `public boolean hasClosed();`
- `public Client getLocalClient();`  `public ServerClient getLocalServerClient();`
- `public java.util.stream.Stream<ServerClient> streamClients();`  `public Iterable<ServerClient> getClients();`
- `public void frameTick(TickManager);`  `public void tick();`
- `public TickManager tickManager();`

`necesse.engine.network.NetworkClient` (superclass of ServerClient): `public final int slot; public final long authentication; public PlayerMob playerMob; public int getTeamID();`

### Threading (bytecode-verified)
- The singleplayer server is NOT ticked on the client thread. `Server.<init>` does
  `new ServerTickThread(this, "Server Thread", 60)`; `Server.start(ServerHostSettings, boolean)` calls `serverThread.start()`.
- `necesse.engine.server.ServerTickThread extends java.lang.Thread`:
  `public Server server; public necesse.engine.gameLoop.ServerGameLoop gameLoop; public boolean isRunning();`
  `run()` calls `gameLoop.runMainGameLoop()`.
- `ServerGameLoop.update()` (per frame on "Server Thread"): `runGameLoopListenersFrameTick(null)` then `server.frameTick(this)`,
  and on game ticks `server.tick()` -> `world.serverTick()` -> ... `SettlementsWorldData.tick()` -> `ServerSettlementData.serverTick()`.
- So ServerSettlementData / LevelSettler / SettlementRoom / storage indexes (plain HashMap / LinkedList / PointHashMap) are mutated on
  "Server Thread" while the client/render thread runs concurrently. Iterating them from the client thread risks
  ConcurrentModificationException / torn reads. (Only `LevelEventsManager.events` is a ConcurrentHashMap.)

### Recommended safe read: a GameLoopListener on the server loop (no bytecode patch needed)
`necesse.engine.gameLoop.GameLoop` (superclass of ServerGameLoop, itself extends TickManager):
- `public void addGameLoopListener(necesse.engine.gameLoop.GameLoopListener);`   (LinkedList.add, NOT synchronized)
- `public void runGameLoopListenersFrameTick(necesse.engine.window.GameWindow);` (removes listeners whose `isDisposed()` is true)

`necesse.engine.gameLoop.GameLoopListener` (interface):
- `void frameTick(TickManager, necesse.engine.window.GameWindow);`  (on the server loop the window arg is null)
- `void drawTick(TickManager);`
- `boolean isDisposed();`

```java
// Runs on "Server Thread" every server frame; build an immutable snapshot and publish via volatile.
public final class SettlementProbe implements necesse.engine.gameLoop.GameLoopListener {
    public static volatile java.util.List<SettlementSnap> latest = java.util.Collections.emptyList();
    private final necesse.engine.network.server.Server server;
    private volatile boolean disposed;
    private long lastTick = -1;
    public SettlementProbe(necesse.engine.network.server.Server server) { this.server = server; }

    public void frameTick(necesse.engine.gameLoop.tickManager.TickManager tm, necesse.engine.window.GameWindow w) {
        if (server.isStopped() || server.hasClosed()) { disposed = true; return; }
        if (!tm.isGameTick()) return;
        long t = server.world.worldEntity.getGameTicks();
        if (t - lastTick < 20) return;            // once per second is plenty (settlementTick is every 20 ticks)
        lastTick = t;
        latest = SnapshotBuilder.build(server);    // only primitives/Strings/Points copied out
    }
    public void drawTick(necesse.engine.gameLoop.tickManager.TickManager tm) {}
    public boolean isDisposed() { return disposed; }
}
// install (client thread, once per world, after client.getLocalServer() != null && server.hasStarted()):
//   server.serverThread.gameLoop.addGameLoopListener(new SettlementProbe(server));
```
Caveat: `addGameLoopListener` does an unsynchronized `LinkedList.add` while the server thread may be iterating the list.
Safer installs: (1) add it before the loop runs (patch `Server.start` / `ServerTickThread.run` prefix), or
(2) patch `ServerSettlementData.settlementTick()` / `SettlementsWorldData.tick()` suffix and snapshot from there (already on server thread),
or (3) accept the tiny race and add it once, right after world load. Never translate GameMessages or touch GL on the server thread;
copy `GameMessage` objects (or call `translate()` later on the client thread).

---------------------------------------------------------------------------------------------------
## (b) Server-side settlement data

### World-level registry: `necesse.engine.world.worldData.SettlementsWorldData extends WorldData`
Static accessors (all exist):
- `public static SettlementsWorldData getSettlementsData(necesse.engine.network.server.Server);`   (= server.world.worldEntity world data "settlements")
- `public static SettlementsWorldData getSettlementsData(necesse.engine.network.client.Client);`   (= client.worldEntity; CLIENT copy, see (e))
- `public static SettlementsWorldData getSettlementsData(necesse.engine.world.WorldEntity);`
- `public static SettlementsWorldData getSettlementsData(necesse.engine.world.WorldEntityGameClock);`

Instance:
- `public java.util.stream.Stream<SD.CachedSettlementData> streamSettlements();`   (ALL settlements, loaded or not)
- `public java.util.List<SD.CachedSettlementData> collectCachedSettlements(java.util.function.Predicate<SD.CachedSettlementData>);`
- `public SD.CachedSettlementData getCachedData(int uniqueID);`
- `public SD.NetworkSettlementData getNetworkData(int uniqueID);`   (null if not loaded)
- `public SD.ServerSettlementData getServerData(int uniqueID);`     (null if not loaded; does NOT load)
- `public SD.ServerSettlementData getOrLoadServerData(int uniqueID);`  (LOADS - side effects, avoid in a read-only mod)
- `public int getSettlementUniqueIDAtTile(necesse.engine.util.LevelIdentifier, int tileX, int tileY);`
- `public SD.ServerSettlementData getServerDataAtTile(LevelIdentifier, int, int);`  `getNetworkDataAtTile`, `getCachedDataAtTile` same shape
- `public boolean hasSettlementAtTile(necesse.level.maps.Level, int, int);`
- `public int getTotalSettlements();`  `public int getTotalLoadedSettlements();`
- private maps: `settlements`, `loadedSettlements` (`HashMap<Integer, SettlementsWorldData$SettlementData>`; inner class has protected `cachedData/networkData/serverData`).

`SD.CachedSettlementData`: `public final LevelIdentifier levelIdentifier; public final int uniqueID;`
`getTileX() getTileY() getFlagTier() GameMessage getName() long getOwnerAuth() int getTeamID() boolean isLoaded() NetworkSettlementData getLoadedData() boolean hasAccess(ServerClient) Rectangle getRegionRectangle()`

Enumerating the player's settlements (server thread):
```java
necesse.engine.network.server.ServerClient me = server.getLocalServerClient();
necesse.engine.world.worldData.SettlementsWorldData swd =
        necesse.engine.world.worldData.SettlementsWorldData.getSettlementsData(server);
swd.streamSettlements()
   .filter(c -> c.getOwnerAuth() == me.authentication || c.hasAccess(me))
   .forEach(c -> {
       necesse.level.maps.levelData.settlementData.ServerSettlementData sd = swd.getServerData(c.uniqueID); // null if unloaded
       ...
   });
```

### `SD.NetworkSettlementData` (exists on server AND client)
- `public final necesse.level.maps.Level level; public final int uniqueID;`
- `public final SD.notifications.SettlementNotificationManager notifications;`
- `getTileX() getTileY() getFlagTier() hasFlag() hasOwner() GameMessage getSettlementName() long getOwnerAuth() String getOwnerName() int getTeamID() boolean isPrivate()`
- `boolean isRaidActive(); boolean isRaidApproaching(); boolean isRaidActiveOrApproaching();`
  (bytecode: true while `raidActiveTick`/`raidApproachingTick` is within 20 game ticks of `level.getWorldEntity().getGameTicks()`;
   refreshed by `SettlementRaidLevelEvent.clientTick()` AND `.serverTick()` -> works on both sides)
- `boolean doIHaveAccess(Client); boolean doIHaveOwnerAccess(Client); boolean isClientPartOf(NetworkClient); boolean doesClientHaveAccess(ServerClient);`
- `java.awt.Rectangle getTileRectangle() / getLoadedTileRectangle() / getRegionRectangle() / getLevelRectangle(); boolean isTileWithinBounds(int,int);`
- `SD.ServerSettlementData getServerData();` (null on client)
- `long getDisbandTime(); boolean isDisbanding(); boolean isUnloaded(); boolean isDisbanded();`

### `SD.ServerSettlementData` (server only)
Public fields: `worldData` (SettlementsWorldData), `networkData` (NetworkSettlementData), `int uniqueID`, `stats` (SettlementStats, has `spawned_raids`),
`settlers` (`necesse.engine.util.ObjectKeyMap<Integer, LevelSettler>`), `rooms` (SettlementRoomsManager), `groups`,
`missionBoardManager`, `storageManager` (SettlementStorageManager), `boundsManager`, `storageRecords` (SD.storage.SettlementStorageRecords),
`storyObjectives`, `boolean hasTickedFirstJobs`.
Methods:
- `public necesse.level.maps.Level getLevel();`  `public Server getServer();`  `public WorldEntity getWorldEntity();`
- `public Iterable<SD.LevelSettler> getSettlers();`  `public java.util.stream.Stream<SD.LevelSettler> streamSettlers();`
- `public SD.LevelSettler getSettler(int mobUniqueID);`  `public boolean hasSettler(int);`
- `public int countTotalSettlers(); public int countSettlersWithBed(); public int countSettlersWithoutBed();`  (bytecode: without = `getBed()==null`)
- `public Iterable<SD.SettlementBed> getBeds();`
- `public boolean isMobPartOf(SD.settler.SettlerMob);`
- `public java.awt.Point getFlagTile(); public int getFlagTier(); public boolean hasFlag(); public GameMessage getSettlementName();`
- `public java.awt.Point getHomestoneTile(); getPandaShrineTile(); getMissionBoardTile(); ArrayList<SD.Waystone> getWaystones();`
- raid/visitor members: see (c) and (f).
- `public necesse.gfx.gameTooltips.GameTooltips getDebugTooltips();` (StringTooltips with "Next visitor: ", "Current visitor: ", "Next raid: ", "Raid difficulty: " ...)
- Tick cadence (bytecode): `serverTick()` every game tick; every 20th call -> `settlementTick()` (= once per second at 20 TPS);
  inside it `settlementTicks++`, `tickJobs()` (rebuilds storage index) when `settlementTicks % 10 == 5`, beds/settler validation when `% 10 == 0`,
  each LevelSettler gets `updateHome(); settlementTick();`, then `tickNextVisitor(); tickNextRaid();` only if `networkData.hasOwner() && !isDisbanding()`.

### `SD.LevelSettler`
- `public final ServerSettlementData data; public final SD.settler.Settler settler; public final int mobUniqueID; public final int settlerSeed;`
- `public final ItemCategoriesFilter dietFilter; public final ItemCategoriesFilter equipmentFilter; public boolean preferArmorSets; public int restrictZoneUniqueID;`
- `public SD.settler.SettlerMob getMob();`   (may be null if the mob isn't currently found; server increments `notFoundBuffer`)
- `public SD.SettlementBed getBed();`        (null == no bed assigned -> "missing a bed")
- `public boolean canMoveOut(); public boolean canBanish();`

### `SD.SettlementBed`
- `public final ServerSettlementData data; public final int tileX; public final int tileY; public boolean isLocked;`
- `public SD.LevelSettler getSettler();`  `public SD.SettlementRoom getRoom();`  `public boolean isValidBed();`
- `public SD.settler.SettlerThoughtsList getSettlerThoughts();`  `public int getHappinessScore();`

### `SD.SettlementRoom`
- `public final int tileX, tileY;`  `int getRoomSize(); int getFurnitureScore(); int getOccupiedBeds(); int getHappinessScore();`
- `int getRoomProperty(String); int getFurnitureTypes(String); boolean containsTile(int,int); Iterable<Point> getRoomTiles();`
- `SD.settler.SettlerThoughtsList getBaseThoughts(); java.util.List<String> getDebugTooltips(); boolean isInvalidated();`
- `SD.SettlementRoomsManager.getRoom(int tileX, int tileY)` via `serverData.rooms`.

### `SD.settler.SettlerMob` (interface) / `necesse.entity.mobs.friendly.human.HumanSettlerMob` (default impls) / `HumanMob`
SettlerMob (all public instance):
- `boolean isSettler(); int getSettlementUniqueID(); boolean hasBedAssigned(); boolean isMovingIn(); boolean isMovingOut();`
- `String getSettlerName(); String getSettlerStringID(); SD.settler.Settler getSettler(); int getSettlerSeed();`
- `int getSettlerQualityOfLife(); int getSettlerHappiness(); default int getSettlerTotalHappinessIncludingQualityOfLife(); default boolean shouldIgnoreQualityOfLifeAndHappiness();`
- `boolean doesEatFood(); boolean hasCommandOrders(); GameMessage getCurrentActivity(); necesse.entity.mobs.Mob getMob();`
- `default boolean isSettlerWithinSettlement(); default boolean isSettlerOnCurrentLevel(); default ServerSettlementData getSettlerSettlementServerData(); default NetworkSettlementData getSettlerSettlementNetworkData();`
- `default boolean canSubmitNoBedNotification();`
- `InventoryItem getSettlerWeapon()/getSettlerHeadArmor()/getSettlerChestArmor()/getSettlerBootsArmor()` ...
HumanSettlerMob adds `default HumanMob getHumanMob();` and (bytecode) implements
`isSettler()` = `settlementUniqueID != 0`; `hasBedAssigned()` = `levelSettler != null && levelSettler.getBed() != null` (SERVER ONLY - `levelSettler` is null on client);
`getSettlerHappiness()`/`getSettlerQualityOfLife()` = the HumanMob fields; `getCurrentActivity()` = `currentActivity.getCurrentActivity()` (fallback LocalMessage).

`necesse.entity.mobs.friendly.human.HumanMob` (abstract; extends ItemAttackerMob; implements HumanSettlerMob, CommandMob, EntityJobWorker, HungerMob, ActivityDescriptionMob, ...):
- public fields: `java.awt.Point home; int settlerSeed; final String settlerStringID; SD.LevelSettler levelSettler; float hungerLevel;`
  `FoodConsumableItem lastFoodEaten; LinkedList<Integer> recentFoodItemIDsEaten; necesse.entity.mobs.ActivityDescription currentActivity;`
  `BooleanNetworkField isOnStrike; float leaveBuffer; float leaveBufferWarnings; boolean isHiding; JobTypeHandler jobTypeHandler;`
  `boolean completedMission; boolean missionFailed; IntNetworkField team; LongNetworkField owner; final AdventurePartyHumanHandler adventureParty;`
  `Mob commandFollowMob; Point commandGuardPoint; Mob commandAttackMob;`
- protected fields (reflection needed from a mod): `settlementUniqueID, settlerQualityOfLife, settlerHappiness, settlerRecreationLevel, settlerName,`
  `personalities, activeThoughts, visitorSettlementUniqueID, travelOutTime, downedState, settlerHealth, nonSettlerHealth, currentMission`
- public methods: `float getHungerLevel(); boolean isOnStrike(); boolean isVisitor(); boolean isVisitor(int settlementUniqueID); int getVisitorToSettlementUniqueID();`
  `boolean isDowned(); boolean isTrapped(); boolean hasActiveJob(); boolean isRestingTime(); int getHomeX(); int getHomeY();`
  `SD.settler.ActiveSettlerThoughtsManager getActiveThoughts(); SD.settler.SettlerThoughtsList getStaticThoughts(); void updateHappiness();` (do not call updateHappiness - mutates)
  `ArrayList<SettlerPersonality> getPersonalities(); SettlerMission getCurrentMission(); boolean hasCompletedMission();`
  `ServerSettlementData getSettlementServerData(); NetworkSettlementData getSettlementNetworkData(); getVisitorSettlementServerData(); getVisitorSettlementNetworkData();`
  `boolean doIHaveAccessToSettlement(Client); JobTypeHandler getJobTypeHandler(); WorkInventory getWorkInventory();`
- statics: `visitorStayTimeSeconds=480, timeToTravelOut=240, secondsToPassAtFullHunger=1200, HAPPINESS_QOL_DECREASE_THRESHOLD=50, HAPPINESS_QOL_INCREASE_THRESHOLD=80` (values from `<clinit>`)
- Health: inherited `necesse.entity.mobs.Mob`: `public int getHealth(); public int getMaxHealth(); public float getHealthPercent();`
  plus `public final String getStringID(); public final String getDisplayName(); public GameMessage getLocalization(); public int getTeam(); public boolean isHostile;`
  and `necesse.entity.Entity`: `public float x, y; public int getUniqueID(); public boolean removed(); public Level getLevel();`

Hunger (bytecode of `tickHunger()`): only for settlers not on a mission; uses `50.0 / 1000.0 / secondsToPassAtFullHunger` per tick (x0.25 while being interacted with,
x`adventurePartyHungerUsageMod`=2 in party outside the settlement, none while resting); `hungerLevel <= 0` -> strike logic (`attemptStartStrike`, `addLeaveBuffer(0.2f)`);
`hungerLevel < 0.1f` clears `lastFoodEaten`. So `hungerLevel` is a 0..1 fraction, 1 = full (scale UNVERIFIED but consistent with the constants).
`necesse.entity.mobs.HungerMob`: `float getHungerLevel(); default void submitHungryNotification(); default void removeHungryNotification();`

Activity: `necesse.entity.mobs.ActivityDescription`: `public GameMessage getCurrentActivity();` (protected `currentActivity`, `currentActivities` map). Synced in the spawn packet + ability.

### Happiness breakdown ("thoughts")
Total (bytecode of `HumanMob.updateHappiness()`): `settlerHappiness = sum(getStaticThoughts() stacks.getHappinessModifier(mob)) + getActiveThoughts().getTotalHappinessModifier()`.
- `SD.settler.SettlerThoughtsList implements Iterable<SD.settler.SettlerThoughtStacks>`: `stream(), size(), isEmpty(), getThought(String)`
- `SD.settler.SettlerThoughtStacks`: `public final SD.settler.thoughts.SettlerThought thought; public int stacks;`
  `public GameMessage getDescription(HumanMob); public int getHappinessModifier(HumanMob);`
- `SD.settler.ActiveSettlerThoughtsManager implements Iterable<SD.settler.ActiveSettlerThought>`: `public final HumanMob owner; stream(); size(); int getTotalHappinessModifier(); hasThought(String);`
- `SD.settler.ActiveSettlerThought`: `public final SettlerThought thought; GameMessage getDescription(HumanMob); int getHappinessModifier(HumanMob); int getStacks(); long getFirstStackExpirationTime(); boolean hasExpired();`
- `SD.settler.thoughts.SettlerThought` (abstract, IDDataContainer): `public final IDData idData;` (`getIDData().getStringID()` UNVERIFIED accessor name on IDData), `boolean shouldShowThought(HumanMob)`.
  NOTE `SettlerThought.getDescription/getHappinessModifier` are PROTECTED - go through the Stacks / ActiveSettlerThought wrappers.
- `getStaticThoughts()` (bytecode) builds a NEW list from: bed thoughts (`levelSettler.getBed().getSettlerThoughts()` = room size/quality/sharing), personalities,
  romance, population (`SettlerThoughtRegistry.getPopulationThought(countTotalSettlers())`), recreation ("recreationfulfilled"/"recreationsatisfied"/"recreationdeprived"),
  last food quality (`lastFoodEaten.quality.getThought()`), diet variety. It dereferences `levelSettler` -> server side only, and read-only (safe to call on server thread).
- Quality of life labels: `SD.settler.Settler` statics: `public static QualityOfLifeDescriptionAbstract getQualityOfLife(int); public static GameMessage getMoodDescription(int); getMoodMessage(int);`
  `getQualityOfLifeAndMoodMessage(int, int, java.awt.Color, boolean, boolean); public static TreeSet<FoodQuality> foodQualities; FOOD_SIMPLE / FOOD_FINE / FOOD_GOURMET`.
- Wire form used by settler dialogue containers: `necesse.inventory.container.mob.NetworkSettlerThought` (`thought, stacks, firstExpirationTime, gndData; getDescription(HumanMob); getHappinessModifier(HumanMob)`).

Per-settler snapshot (server thread):
```java
for (necesse.level.maps.levelData.settlementData.LevelSettler ls : sd.getSettlers()) {
    necesse.level.maps.levelData.settlementData.settler.SettlerMob sm = ls.getMob();
    if (sm == null) continue;                               // mob not loaded right now
    necesse.entity.mobs.Mob mob = sm.getMob();
    boolean noBed = ls.getBed() == null;
    java.awt.Point bed = noBed ? null : new java.awt.Point(ls.getBed().tileX, ls.getBed().tileY);
    int happy = sm.getSettlerHappiness(), qol = sm.getSettlerQualityOfLife();
    int hp = mob.getHealth(), maxHp = mob.getMaxHealth();
    necesse.engine.localization.message.GameMessage activity = sm.getCurrentActivity();
    if (mob instanceof necesse.entity.mobs.friendly.human.HumanMob) {
        necesse.entity.mobs.friendly.human.HumanMob h = (necesse.entity.mobs.friendly.human.HumanMob) mob;
        float hunger = h.getHungerLevel();
        boolean strike = h.isOnStrike(), downed = h.isDowned(), onMission = h.getCurrentMission() != null;
        for (necesse.level.maps.levelData.settlementData.settler.SettlerThoughtStacks st : h.getStaticThoughts()) {
            int mod = st.getHappinessModifier(h);
            necesse.engine.localization.message.GameMessage desc = st.getDescription(h);   // translate() later on client thread
        }
        for (necesse.level.maps.levelData.settlementData.settler.ActiveSettlerThought at : h.getActiveThoughts()) {
            int mod = at.getHappinessModifier(h);
        }
    }
}
```

---------------------------------------------------------------------------------------------------
## (c) Raids

### Timer - `ServerSettlementData` (all PRIVATE, no getter for the timer):
- `private long nextRaid;`            seconds countdown (bytecode: `tickNextRaid()` does `nextRaid -= 1` once per settlementTick = 1/s)
- `private int currentRaid;`          uniqueID of the running raid LevelEvent, 0 = none
- `private float nextRaidDifficultyMod;`   -> `public float getNextRaidDifficultyMod();`  `public void setRaidDifficultyMod(float);`
- `private int raidsCounter;`         -> `public int getRaidsCounter();`
- `private boolean lastRaidCheckWasNight; private boolean hasNonAFKTeamMembers; private GameRaidFrequency lastRaidFrequencySetting;`
- `public boolean isRaidOngoing();`   (bytecode: `currentRaid != 0` and `level.entityManager.events.get(currentRaid,false)` non-null and `!isOver()`)
- `public SettlementRaidOptions getRaidOptions(boolean);` `public RAID.SettlementRaidLevelEvent getNextRaid(SettlementRaidOptions);` (these roll RNG/wealth - do NOT call for a read-only overlay)
- statics (values from `<clinit>`): `MIN_SECONDS_RAID_TIMER=5400, MAX_SECONDS_RAID_TIMER=9000, INCREASES_RAID_TIMER_SECONDS_PER_RAID=1800, UPPER_LIMIT_RAID_TIMER_SECONDS=18000`
- No public `getNextRaid` timer getter exists. Options: reflection on `nextRaid`, or parse `getDebugTooltips()`.

`tickNextRaid()` semantics (bytecode):
- returns immediately if `storyObjectives.getTotalMajorObjectivesCompleted() == 0` (no raids before first major objective);
- countdown only decrements if `hasNonAFKTeamMembers` and `level.getWorldSettings().raidFrequency != GameRaidFrequency.NEVER`;
- a raid starts only when `nextRaid <= 0` AND `worldEntity.isNight()` AND the previous check was not night (i.e. at nightfall),
  and some non-AFK team member matches a level-mob predicate (lambda `noneMatch` over that client's level mobs - likely "no boss alive", UNVERIFIED);
  otherwise `resetNextRaidTimer(true,false)` -> short retry `GameRandom.getIntBetween(300, 1200)` seconds.
  => "time until next raid" = max(nextRaid, time until next nightfall). `World.getTimeToNextTimeOfDay(int)` / `WorldEntity.isNight()`, `getDayTimeInt()`, `getDayTimeMax()` exist.
- `resetNextRaidTimer(false, x)`: random between `MIN*mod` and `min((MAX + INCREASES*raidsCounter)*mod, UPPER_LIMIT)` with mod 0.5 / 4.0 for two of the
  GameRaidFrequency values (switch on ordinal; enum = `OFTEN, OCCASIONALLY, RARELY, NEVER`; presumably OFTEN=0.5, RARELY=4.0).
- Direction is NOT known in advance: `spawnRaid()` picks `GameRandom.globalRandom.getOneOf(RaidDir.values())` at spawn time. Raid type is also rolled at spawn (`addRaidChances`).

```java
static long readNextRaidSeconds(necesse.level.maps.levelData.settlementData.ServerSettlementData sd) throws ReflectiveOperationException {
    java.lang.reflect.Field f = necesse.level.maps.levelData.settlementData.ServerSettlementData.class.getDeclaredField("nextRaid");
    f.setAccessible(true);
    return f.getLong(sd);     // seconds; can be <= 0 while waiting for nightfall
}
float diff = sd.getNextRaidDifficultyMod();
boolean ongoing = sd.isRaidOngoing();
```

### Running raid - `RAID.SettlementRaidLevelEvent extends necesse.entity.levelEvent.LevelEvent` (abstract; exists on server AND client)
Subclasses: `Human-, Pirates-, Ninja-, Mummies-, FrozenDwarves-, Vampires-, VoidApprentices-, Fishian-, ChickenPeople-, RogueHunters-SettlementRaidLevelEvent`, `AncientSkeletonRaidLevelEvent`, `TheMafiaRaidLevelEvent`, `BasicSettlementRaidLevelEvent`.
- protected fields: `int settlementUniqueID; NetworkSettlementData networkData; ArrayList<RAID.SettlementRaidStage> stages; int currentStage;`
  `ApproachSettlementRaidStage approachStage; PreparingSettlementRaidStage preparingStage; ActiveSettlementRaidStage activeStage;`
  `int startSettlers; int spawnedRaiders; float difficultyModifier; java.awt.Point centerSpawnTile; RAID.SettlementRaidLevelEvent$RaidDir direction; boolean started;`
  `LinkedList<ItemAttackerRaiderMob> raiders; ServerSettlementData serverData; ArrayList<Point> attackTiles; ArrayList<Point> spawnTiles;`
- public: `boolean combatStarted;` `NetworkSettlementData getNetworkSettlementData(); ServerSettlementData getServerSettlementData(); int getCurrentSettlers(); int getCurrentSettlerMobs();`
  `float getSpawnWaves(); float getTotalSpawns(); GameMessage getApproachMessage(GameMessage, boolean); ...` plus LevelEvent `isOver()`, `getUniqueID()`.
- `RaidDir` enum: `NorthWest, North, NorthEast, West, East, SouthWest, South, SouthEast`; `public final GameMessage displayName;`
- Spawn packet (bytecode of `setupSpawnPacket`/`applySpawnPacket`) carries to the CLIENT: `settlementUniqueID`, every stage's data (`remainingTime`), `difficultyModifier`,
  `centerSpawnTile` (nullable), `direction` ordinal, `started`, `combatStarted`. => direction/difficulty/stage timers of a RUNNING raid are readable client-side.
- Stages (ctor bytecode): `"approach"` 120 s, `"preparing"` (60, 20) s, `"active"` 300 s.
  `RAID.TimerSettlementRaidStage`: `public int remainingTime;` in ms (ctor: seconds*1000; tick: `-= 50 * getTimerDecreaseMod()`); `boolean isComplete();`
  `RAID.SettlementRaidStage`: `public final String stringID; public final SettlementRaidLevelEvent event;`
- Find it: `level.entityManager.events` is `necesse.entity.manager.LevelEventsManager implements Iterable<LevelEvent>` (`stream()`, `get(int uniqueID, boolean)`; backing map is a ConcurrentHashMap).

```java
// works with client.getLevel() (client thread) or sd.getLevel() (server thread); protected fields -> reflection
for (necesse.entity.levelEvent.LevelEvent ev : level.entityManager.events) {
    if (!(ev instanceof necesse.entity.levelEvent.settlementRaidEvent.SettlementRaidLevelEvent) || ev.isOver()) continue;
    Class<?> c = necesse.entity.levelEvent.settlementRaidEvent.SettlementRaidLevelEvent.class;
    java.lang.reflect.Field fDir = c.getDeclaredField("direction");        fDir.setAccessible(true);
    java.lang.reflect.Field fDiff = c.getDeclaredField("difficultyModifier"); fDiff.setAccessible(true);
    java.lang.reflect.Field fStage = c.getDeclaredField("currentStage");    fStage.setAccessible(true);
    java.lang.reflect.Field fStages = c.getDeclaredField("stages");         fStages.setAccessible(true);
    java.lang.reflect.Field fCenter = c.getDeclaredField("centerSpawnTile"); fCenter.setAccessible(true);
    Object dir = fDir.get(ev);                       // RaidDir, may be null before init
    int idx = fStage.getInt(ev);
    java.util.ArrayList<?> stages = (java.util.ArrayList<?>) fStages.get(ev);
    if (idx >= 0 && idx < stages.size() && stages.get(idx) instanceof necesse.entity.levelEvent.settlementRaidEvent.TimerSettlementRaidStage) {
        necesse.entity.levelEvent.settlementRaidEvent.TimerSettlementRaidStage st =
            (necesse.entity.levelEvent.settlementRaidEvent.TimerSettlementRaidStage) stages.get(idx);
        String stageName = st.stringID;              // "approach" | "preparing" | "active"
        int msLeft = st.remainingTime;
    }
}
```
Cheap booleans without reflection: `networkData.isRaidApproaching()`, `networkData.isRaidActive()`.
Raider mobs: `necesse.entity.mobs.hostile.ItemAttackerRaiderMob` (+ `HumanRaiderMob`, `PirateRaiderMob`, ...), `necesse.entity.mobs.RaiderMobPhase`.

---------------------------------------------------------------------------------------------------
## (d) Settlement storage totals

- `ServerSettlementData.storageManager` : `SD.SettlementStorageManager`
  - `public java.util.Collection<SD.SettlementInventory> getStorage();`  `public SD.SettlementInventory getStorage(int tileX, int tileY);`
  - `public java.util.Collection<SD.SettlementWorkstation> getWorkstations();`
- `SD.SettlementInventory extends SettlementOEInventory extends LevelStorage`:
  `public final Level level; public final int tileX, tileY;` `public ItemCategoriesFilter filter; public int priority;`
  `public necesse.inventory.InventoryRange getInventoryRange();` `public GameMessage getInventoryName();` `public boolean isStorageValid();`
  `public int getItemCount(java.util.function.Predicate<InventoryItem>, int, boolean);` (LevelStorage; int/boolean arg meaning UNVERIFIED)
- `necesse.inventory.InventoryRange`: `public final Inventory inventory; public final int startSlot; public final int endSlot;`
- `necesse.inventory.Inventory`: `int getSize(); InventoryItem getItem(int slot); int getAmount(int slot); Item getItemSlot(int slot);`
- `necesse.inventory.InventoryItem`: `public final necesse.inventory.item.Item item; public int getAmount();`
- Food: `necesse.inventory.item.placeableItem.consumableItem.food.FoodConsumableItem`: `public FoodQuality quality; public int nutrition;`

Prebuilt indexes (rebuilt by `tickJobs()` every ~10 s): `ServerSettlementData.storageRecords` : `SD.storage.SettlementStorageRecords`
- `public <T extends SettlementStorageIndex> T getIndex(Class<T>);`  `public final SettlementStorageIndex[] indexes;`
- `SD.storage.SettlementStorageItemIDIndex`: `int getTotalItems(int itemID); int getTotalItems(Item); int getTotalItems(String itemStringID);`
- `SD.storage.SettlementStorageFoodQualityIndex`: `int getTotalNutrition(); int getTotalItems(); SettlementStorageRecordsRegionData getFoodQuality(FoodQuality);`
- `SD.storage.SettlementStorageRecordsRegionData`: `int getTotalItems(); Stream<...> streamAllRecords();`
- registry ids: `necesse.engine.registries.SettlementStorageIndexRegistry.ITEM_IDS / GLOBAL_INGREDIENT_IDS / FOOD_QUALITY / ARMOR_TYPE` (public static int)

The game's own low-food rule - `SD.notifications.LowFoodSettlementNotification` (public statics, bytecode-verified):
- `public static int getTotalNutrition(ServerSettlementData)` = `storageRecords.getIndex(SettlementStorageFoodQualityIndex.class).getTotalNutrition()`
- `public static int getTotalItems(ServerSettlementData)`
- `public static int getExpectedFood(ServerSettlementData)` = `(int)((countTotalSettlers() - 1) * (worldEntity.getDayTimeMax() / (double)HumanMob.secondsToPassAtFullHunger * 100.0))`
- `tickShow`: submits notification `"lowfood"` (severity NOTE, gnd int `"nutrition"`) when `getTotalNutrition < getExpectedFood`.

```java
import necesse.level.maps.levelData.settlementData.notifications.LowFoodSettlementNotification;
int nutrition = LowFoodSettlementNotification.getTotalNutrition(sd);
int expectedPerDay = LowFoodSettlementNotification.getExpectedFood(sd);
int foodItems = LowFoodSettlementNotification.getTotalItems(sd);
int wheat = sd.storageRecords.getIndex(necesse.level.maps.levelData.settlementData.storage.SettlementStorageItemIDIndex.class).getTotalItems("wheat");

// manual total across all storages (server thread):
java.util.HashMap<String, Integer> totals = new java.util.HashMap<>();
for (necesse.level.maps.levelData.settlementData.SettlementInventory si : sd.storageManager.getStorage()) {
    necesse.inventory.InventoryRange r = si.getInventoryRange();
    if (r == null) continue;
    for (int s = r.startSlot; s <= r.endSlot; s++) {
        necesse.inventory.InventoryItem it = r.inventory.getItem(s);
        if (it != null) totals.merge(it.item.getStringID(), it.getAmount(), Integer::sum);
    }
}
```
(`Item.getStringID()` not re-checked here; `Mob.getStringID()` is confirmed. endSlot inclusive is UNVERIFIED.)

---------------------------------------------------------------------------------------------------
## (e) What is available purely CLIENT-side (no Server object)

1. Client settlement registry: `SettlementsWorldData.getSettlementsData(client)` (= `client.worldEntity`), then `getNetworkData(uniqueID)` /
   `getNetworkDataAtTile(level.getIdentifier(), tileX, tileY)` / `getSettlementUniqueIDAtTile(...)`.
   Data arrives via `PacketSettlementData` (`applyNetworkDataPacket`); `public boolean ensureClientRequestedSettlement(int uniqueID)` queues a
   `PacketRequestSettlementData` (throws IllegalStateException if called on the server-side instance). `NetworkSettlementData.writePacket` (bytecode) syncs:
   tileX/tileY, flagTier, settlementName, ownerAuth, ownerName, teamID, look, disbandTime, isPrivate, and (full packet) the notifications.
   Whether `streamSettlements()` lists unloaded settlements on the client is UNRESOLVED.
2. Settlement notifications (the game's own alerts) - synced to every client with any settlement region loaded (`PacketSettlementNotificationFull/Update`):
   `networkData.notifications` : `SD.notifications.SettlementNotificationManager`
   - `Collection<SettlementNotificationManager$ActiveNotification> getNotifications(); Set<Integer> getNotificationIDs(); GNDItemMap getGNDData(String stringID);`
   - `ActiveNotification`: `public final SettlementNotification notification; getHighestSeverity(); Collection<SettlerSubmission> getSettlerSubmissions(); boolean isSettlementSubmitted(); GNDItemMap getGndData();`
   - `SettlerSubmission`: `public final int submitterUniqueID; SettlerMob getMob(); getSeverity();`
   - `SettlementNotification`: `getStringID(); getTooltip(ActiveNotification); List<String> getSubmitterNames(ActiveNotification);`
   - `SettlementNotificationSeverity`: `NOTE, WARNING, URGENT`
   - registered stringIDs (registry bytecode): `"lowfood", "hungry", "fullinventory", "nobed", "noflag", "lowqol", "lifepartnersapart", "exlifepartnerssharingroom"`
   => low food, hungry settlers, settlers without a bed, low QoL are all detectable client-side without touching the server:
   ```java
   necesse.level.maps.levelData.settlementData.NetworkSettlementData nd =
       necesse.engine.world.worldData.SettlementsWorldData.getSettlementsData(client)
           .getNetworkDataAtTile(client.getLevel().getIdentifier(), client.getPlayer().getTileX(), client.getPlayer().getTileY());
   if (nd != null) for (necesse.level.maps.levelData.settlementData.notifications.SettlementNotificationManager.ActiveNotification n : nd.notifications.getNotifications()) {
       String id = n.notification.getStringID();          // "nobed", "lowfood", ...
       for (necesse.level.maps.levelData.settlementData.notifications.SettlementNotificationManager.SettlerSubmission s : n.getSettlerSubmissions()) { int mobUID = s.submitterUniqueID; }
   }
   ```
   (`PlayerMob.getTileX()/getTileY()` not re-checked in this pass.)
3. Per-settler mob state on the client `HumanMob` (for mobs in loaded regions; iterate `client.getLevel().entityManager.mobs`):
   spawn packet (bytecode) syncs `settlementUniqueID`, `visitorSettlementUniqueID`, `settlerSeed`, personalities, look, `settlerName`, `currentActivity`, equipment;
   movement packet syncs `settlerQualityOfLife`, `settlerHappiness`, `settlerRecreationLevel`, `hungerLevel`, `isOnStrike`, `completedMission`, `missionFailed`, `downedState`, current mission.
   => client-side OK: `isSettler()`, `getSettlementUniqueID()`, `getSettlerName()`, `getSettlerHappiness()`, `getSettlerQualityOfLife()`, `getHungerLevel()`, `isOnStrike()`,
      `isDowned()`, `isVisitor()`, `getCurrentActivity()`, `getHealth()/getMaxHealth()`, `getSettlementNetworkData()`.
   => client-side NOT available: `hasBedAssigned()` / `levelSettler` (null), bed/room, thought breakdown (`getStaticThoughts()` needs levelSettler; `activeThoughts` not in these packets),
      storage contents, next-raid timer, next-visitor timer.
4. Running raid: `SettlementRaidLevelEvent` in `client.getLevel().entityManager.events` (direction, difficulty, stage timers - see (c)); `isRaidActive()/isRaidApproaching()`.
5. Only while the settlement menu is open: `necesse.inventory.container.settlement.SettlementContainer extends SettlementDependantContainer`
   (`public SettlementDataEvent settlementData; getSettlementUniqueID(); hasSettlement()`), with request actions as public fields
   (`requestSettlerBasics, subscribeSettlerBasics, requestSettlerActivityData, requestSettlerOverviewData, requestSettlerGearData, subscribeStorage, ...`), and
   `necesse.inventory.container.settlement.data.SettlementClientDataManager` (`streamSettlers(), getSettlers(), getSettler(int), getTotalSettlers(), public ArrayList<SettlementLockedBedData> lockedBeds`).
   `SettlementSettlerData`: `public final int mobUniqueID; public final Settler settler; public java.awt.Point bedPosition;` (null bedPosition = no bed - meaning UNVERIFIED)
   `activityData (SettlerActivityData: GameMessage currentActivity; boolean hasCommands), overviewData (canMoveOut, canBanish), dietData, gearData, ...; SettlerMob getSettlerMob(Level); String getSettlerName(Level, String)`.
   The container field holding the SettlementClientDataManager was not located (it is not a field of SettlementContainer; probably owned by the form `SettlementSettlersForm` / container form) - UNRESOLVED.
   Opening needs `PacketSettlementOpen` (a client->server action), so it is not a passive source.
6. Thought breakdown client-side exists only inside settler dialogue containers (`necesse.inventory.container.mob.ShopContainer` family, `NetworkSettlerThought`) - not inspected further.

---------------------------------------------------------------------------------------------------
## (f) Visitors / recruits / travelling merchant

There is NO class named TravelingMerchant*. Visitors are ordinary `HumanMob`s flagged as visitors:
- `HumanMob.isVisitor()` (bytecode: `visitorSettlementUniqueID != 0`), `isVisitor(int settlementUniqueID)`, `getVisitorToSettlementUniqueID()`;
  `visitorSettlementUniqueID` is in the spawn packet -> works client-side. `startVisitor(ServerSettlementData)` sets `travelOutTime` (protected long) from
  `HumanMob.visitorStayTimeSeconds` (480) * 1000; `timeToTravelOut` = 240.
- Visitor kinds (`ServerSettlementData.<clinit>` identifiers of `SD.SettlementVisitorOdds`): `"recruit"`, `"exoticmerchant"`, `"pawnbroker"`, `"animalmerchant"`;
  mob classes: `necesse.entity.mobs.friendly.human.humanShop.ExoticMerchantHumanMob`, `PawnBrokerHumanMob`, `TraderHumanMob`, etc.;
  animal merchant via `SD.AnimalMerchantSettlementVisitorSpawner` (its mob class not identified; no class with "AnimalMerchant" in mobs/).
  Distinguish by `mob.getStringID()` / `HumanMob.settlerStringID` / `instanceof`.
- Server-side state in `ServerSettlementData` (all PRIVATE): `long nextVisitorTimer` (seconds, decremented 1/s in `tickNextVisitor()`), `int currentVisitorUniqueID`
  (mob uniqueID, 0 = none), `boolean nextVisitorIsRecruit`, `String lastVisitorIdentifier`, `ArrayList<String> diedSettlerRecruitStringIDs`.
  statics `MIN_SECONDS_VISITOR_TIMER=300, MAX_SECONDS_VISITOR_TIMER=1200`; `public static final ArrayList<SettlementVisitorOdds> visitorOdds; visitorRecruitsOdds; deadRecruitsOdds`.
  No public getters -> reflection, or `getDebugTooltips()`.
- Recruit-related on HumanMob: `protected int recruitReservedSettlementUniqueID; protected long recruitReservedTimeout; protected boolean recruitOnlyByVillageQuest;`
  `public int getRecruitedToSettlementUniqueID(ServerClient); public boolean isValidRecruitment(CachedSettlementData, ServerClient);` `isTrapped()` (rescuable settlers).

Client-side detection (no server):
```java
for (necesse.entity.mobs.Mob m : client.getLevel().entityManager.mobs) {
    if (m instanceof necesse.entity.mobs.friendly.human.HumanMob) {
        necesse.entity.mobs.friendly.human.HumanMob h = (necesse.entity.mobs.friendly.human.HumanMob) m;
        if (h.isVisitor()) {
            String kind = h.getStringID();                // e.g. exotic merchant / pawnbroker / a recruitable settler type
            int settlementUID = h.getVisitorToSettlementUniqueID();
        }
    }
}
```
Server-side (server thread):
```java
java.lang.reflect.Field f = necesse.level.maps.levelData.settlementData.ServerSettlementData.class.getDeclaredField("currentVisitorUniqueID");
f.setAccessible(true);
int uid = f.getInt(sd);
necesse.entity.mobs.Mob visitor = uid == 0 ? null : sd.getLevel().entityManager.mobs.get(uid, false);
```

---------------------------------------------------------------------------------------------------
## Unresolved / not verified
- Client-side `SettlementsWorldData.streamSettlements()` coverage (all vs only loaded/requested settlements).
- Where the client keeps its `SettlementClientDataManager` instance (form vs container).
- Exact predicate in `tickNextRaid` lambda (`noneMatch` over the team member's level mobs) and which GameRaidFrequency ordinals map to 0.5 / 4.0.
- `hungerLevel` scale (assumed 0..1), `WorldEntity.getDayTimeMax()` unit (assumed seconds), `LevelStorage.getItemCount` arg semantics, InventoryRange.endSlot inclusivity.
- `IDData` accessor names, `Item.getStringID()`, `PlayerMob.getTileX()/getTileY()` were not re-checked in this pass.
- Mod-loader hooks (how to get the Client instance / patch methods) are outside this topic.
