# Necesse API map: Level & world (from javap of Necesse.jar, build dated Dec 2026)

Everything below was copied from `javap -p` / `javap -p -c` output. "bytecode:" notes describe behaviour read from bytecode.
Items marked UNVERIFIED were not confirmed in bytecode.

## 0. Entry points (client side)

```java
necesse.engine.network.client.Client client;            // obtain elsewhere (see client topic)
public necesse.level.maps.Level            Client.getLevel();          // method
public necesse.entity.mobs.PlayerMob       Client.getPlayer();         // method
public necesse.engine.world.WorldEntity    Client.worldEntity;         // public FIELD
public final necesse.engine.network.client.ClientLevelManager Client.levelManager; // public final FIELD
public boolean                             Client.isSingleplayer();
public necesse.engine.network.server.Server Client.getLocalServer();   // in-process server in single player (null otherwise - null-check)
// server side (same JVM in single player):
public necesse.engine.world.World          Server.world;               // public FIELD
public necesse.level.maps.Level            World.getLevel(necesse.engine.util.LevelIdentifier);
```
bytecode: `FormMapBox.drawMapOverlays` itself does `client.getLocalServer().world.getLevel(client.getLevel().getIdentifier())`
when `necesse.engine.Settings.serverPerspective` is set, so reading the server Level from the client thread is something the game does.
The server Level has authoritative data (all loaded regions, chest contents). It is ticked on another thread: lock on
`level.entityManager.lock` (public final Object) when iterating, as RegionManager does.

## (a) necesse.level.maps.Level

`public class necesse.level.maps.Level implements WorldEntityGameClock, GameState, WorldSettingsGetter`

Public fields (all instance):
```
public final int tileWidth;  public final int tileHeight;     // bytecode: <= 0 means unbounded axis (bounds checks are skipped when tileWidth <= 0)
public boolean isCave;       public boolean isProtected;
public final boolean isIncursionLevel;  public final boolean isTrialRoom;
public final necesse.level.maps.regionSystem.RegionManager regionManager;
public final necesse.level.maps.regionSystem.managers.BiomeLayerManager  biomeLayer;
public final necesse.level.maps.regionSystem.managers.TileLayerManager   tileLayer;
public final necesse.level.maps.regionSystem.managers.ObjectLayerManager objectLayer;
public final necesse.level.maps.layers.WeatherLevelLayer weatherLayer;
public final necesse.entity.manager.EntityManager entityManager;
public final necesse.level.maps.light.LightManager lightManager;
public final necesse.level.maps.hudManager.HudManager hudManager;
public final necesse.level.maps.levelData.LevelDataManager levelDataManager;
public final necesse.level.maps.levelBuffManager.LevelBuffManager buffManager;
public necesse.level.maps.biomes.Biome baseBiome;
private necesse.engine.util.LevelIdentifier identifier;      // use getIdentifier()
```
Tile / object reads (all public instance methods):
```
necesse.level.gameTile.GameTile     getTile(int tileX, int tileY);
int                                 getTileID(int tileX, int tileY);
necesse.level.maps.LevelTile        getLevelTile(int, int);
necesse.level.gameObject.GameObject getObject(int tileX, int tileY);             // bytecode: == getObject(0, x, y)
int                                 getObjectID(int tileX, int tileY);           // bytecode: == getObjectID(0, x, y)
necesse.level.gameObject.GameObject getObject(int layerID, int tileX, int tileY);   // NOTE: layer is the FIRST int
int                                 getObjectID(int layerID, int tileX, int tileY);
byte                                getObjectRotation(int tileX, int tileY);  /  getObjectRotation(int layerID, int, int);
necesse.level.maps.LevelObject      getLevelObject(int tileX, int tileY);  /  getLevelObject(int layerID, int, int);
necesse.level.maps.LevelObject      getMasterLevelObject(int, int);  /  getMasterLevelObject(int, int, int);
GameMessage                         getObjectName(int, int);   getTileName(int, int);
boolean isSolidTile(int,int);  boolean isOutside(int,int);  boolean isProtected(int,int);  boolean isShore(int,int);
boolean isTileWithinBounds(int,int);
int     getBiomeID(int tileX,int tileY);   necesse.level.maps.biomes.Biome getBiome(int tileX,int tileY);
```
bytecode (ObjectLayerManager.getObjectID / getObject): `Region r = level.regionManager.getRegionByTile(x, y, false); if (r == null) return 0;`
(resp. `ObjectRegistry.getObject(0)`), else `r.objectLayer.getObjectIDByRegion(layerID, x - r.tileXOffset, y - r.tileYOffset)`.
So reads on an unloaded region are safe, never trigger loading, and return ID 0 (air). ID 0 therefore does NOT prove "empty": check loaded first.
bytecode (Level.getBiome): returns `baseBiome` when the layer value is `BiomeRegistry.UNKNOWN`.

Object layers: `necesse.engine.registries.ObjectLayerRegistry` — `public static int BASE_LAYER, TILE_LAYER, WALL_DECOR, FENCE_AND_TABLE_DECOR;`
`public static int getTotalLayers();` Ores/chests are on layer 0 (the 2-arg overloads hard-code `iconst_0`).

`necesse.level.maps.LevelObject`: `public final GameObject object; public final byte rotation; public final Level level; public final int layerID, tileX, tileY; public final boolean isPlayerPlaced;`
`public ObjectEntity getObjectEntity(); public ObjectEntity getCurrentObjectEntity(); public <T extends ObjectEntity> T getCurrentObjectEntity(Class<T>);`
`ObjectLayerManager`: `public boolean isPlayerPlaced(int tileX,int tileY)` / `isPlayerPlaced(int layerID,int,int)` — useful to tell world-gen chests from the player's own.

Identity / kind of level:
```
public necesse.engine.util.LevelIdentifier getIdentifier();   public int getIdentifierHashCode();
public boolean isSurfaceLevel();    // bytecode: identifier.equals(LevelIdentifier.SURFACE_IDENTIFIER)
public boolean isBasicCaveLevel();  // equals CAVE_IDENTIFIER
public boolean isDeepCaveLevel();   // equals DEEP_CAVE_IDENTIFIER
public boolean isIncursionLevel();  public boolean isOneWorldLevel();   // base impl returns false; subclasses override
public boolean isClient(); public boolean isServer(); public Client getClient(); public Server getServer();
public necesse.engine.world.WorldEntity getWorldEntity();
public boolean isLoadingComplete(); public boolean isDisposed();
```
`necesse.engine.util.LevelIdentifier`: `public final String stringID;` statics `SURFACE_IDENTIFIER` (bytecode: `new LevelIdentifier("surface")`), `CAVE_IDENTIFIER`, `DEEP_CAVE_IDENTIFIER`;
`isSurface() isCave() isDeepCave() isOneWorldDimension() getOneWorldDimension() isIslandPosition() getIslandX() getIslandY() getIslandDimension() toString() equals(LevelIdentifier)`.
Level subclasses present: `SurfaceLevel, CaveLevel, DeepCaveLevel, IncursionLevel, BiomeGeneratorStackLevel, DebugLevel, TemporaryDummyLevel, AscendedVoidLevel, DeathsDomainLevel` (all in necesse.level.maps).
`necesse.level.maps.biomes.Biome`: `public final String getStringID(); public final int getID(); public String getDisplayName(); public GameMessage getLocalization();`

### Region system (necesse.level.maps.regionSystem)

`RegionManager` constants (javap -constants): `public static final int REGION_SIZE_BITS = 4; public static final int REGION_SIZE = 16;` => a region is 16x16 tiles.
```
public final Level level;
public int  getRegionCoordByTile(int tile);     // -> necesse.engine.util.GameMath.getRegionCoordByTile(int) (static)
public int  getTileCoordByRegion(int region);   // -> GameMath.getTileCoordByRegion(int) (static)
public Region getRegion(int regionX, int regionY, boolean loadIfNotLoaded);   // 3rd arg forwarded to RegionStructureDataAbstract.getRegion(II Z Z); the game passes false for pure reads
public Region getRegionByTile(int tileX, int tileY, boolean);                 // null when out of bounds / not loaded (with false)
public boolean isRegionLoaded(int regionX, int regionY);
public boolean isTileLoaded(int tileX, int tileY);                  // bytecode: isRegionLoaded(getRegionCoordByTile(x), getRegionCoordByTile(y))
public boolean isRegionLoadingComplete(int regionX, int regionY);   // bytecode: getRegion(x,y,false) != null && region.isLoadingComplete()
public boolean isRegionLoadingCompleteByTile(int tileX, int tileY);
public boolean isRegionGenerated(int, int);
public int getLoadedRegionsSize();
public java.util.Collection<Region> collectLoadedRegions();          // bytecode: copies into ArrayList while synchronized on level.entityManager.lock
public void forEachLoadedRegions(java.util.function.Consumer<Region>); // same lock held during the callback
public int getRegionsWidth(); public int getRegionsHeight(); public boolean isRegionWithinBounds(int,int);
// DO NOT call from a client mod: ensureRegionIsLoaded / ensureTilesAreLoaded / unloadRegion (they mutate/load)
```
`Region` public fields: `public final int regionX, regionY, tileWidth, tileHeight, tileXOffset, tileYOffset;`
`public final layers.ObjectRegionLayer objectLayer; public final layers.TileRegionLayer tileLayer; public final layers.BiomeRegionLayer biomeLayer; public final layers.lighting.LightingRegionLayer lightLayer; ...`
`public boolean isLoadingComplete(); public boolean hasTickedOnce(); public boolean isDisposed();`
`ObjectRegionLayer`: `public int getObjectIDByRegion(int layerID, int regionTileX, int regionTileY); public GameObject getObjectByRegion(int,int,int); public byte getObjectRotationByRegion(int,int,int); public boolean isPlayerPlacedByRegion(int,int,int);`
`TileRegionLayer`: `public int getTileIDByRegion(int regionTileX, int regionTileY);`

Client-side "is it loaded on MY client" (ClientLevelManager, reached via `client.levelManager`):
```
public Level getLevel();
public boolean isRegionLoaded(int regionX, int regionY);        // bytecode: loading != null && loading.isRegionLoaded(x,y)  (ClientLevelLoading)
public boolean isRegionLoadedAtTile(int tileX, int tileY);
public boolean isLevelLoaded(int levelIdentifierHashCode);
public necesse.engine.network.client.ClientLevelLoading loading();
```
Either `client.getLevel().regionManager.isTileLoaded(x,y)` or `client.levelManager.isRegionLoadedAtTile(x,y)` works; the first is what the object read itself depends on.

`RegionBoundsExecutor extends RegionBoundsExecutorAbstract<Region>` — the game's own bulk tile-rect reader (used by map + light code):
```
public RegionBoundsExecutor(RegionManager manager, int startTileX, int startTileY, int endTileX, int endTileY, boolean loadIfNotLoaded);
public void runCoordinates(RegionBoundsExecutorAbstract.CoordinateExecutor<Region>);   // interface: void run(T region, int regionTileX, int regionTileY)
public void runBounds(RegionBoundsExecutorAbstract.BoundsExecutor<Region>);            // void run(T, int, int, int, int)
public boolean isTileLoaded(int,int); public Region getRegionByTile(int,int); public Region getRegion(int,int);
public final int startTileX, startTileY, endTileX, endTileY, regionStartX, regionStartY, regionEndX, regionEndY;
```

Scan snippet (fast path: one region lookup per 256 tiles, primitive IDs only):
```java
import necesse.level.maps.Level;
import necesse.level.maps.regionSystem.Region;
import necesse.level.maps.regionSystem.RegionManager;

static void scan(Level level, int centerTileX, int centerTileY, int tileRadius, boolean[] interesting /* indexed by object ID */) {
    RegionManager rm = level.regionManager;
    int rx0 = rm.getRegionCoordByTile(centerTileX - tileRadius), rx1 = rm.getRegionCoordByTile(centerTileX + tileRadius);
    int ry0 = rm.getRegionCoordByTile(centerTileY - tileRadius), ry1 = rm.getRegionCoordByTile(centerTileY + tileRadius);
    for (int rx = rx0; rx <= rx1; rx++) for (int ry = ry0; ry <= ry1; ry++) {
        Region r = rm.getRegion(rx, ry, false);          // false = never load
        if (r == null || !r.isLoadingComplete()) continue;
        for (int x = 0; x < r.tileWidth; x++) for (int y = 0; y < r.tileHeight; y++) {
            int id = r.objectLayer.getObjectIDByRegion(0, x, y);
            if (id > 0 && id < interesting.length && interesting[id]) {
                int tileX = r.tileXOffset + x, tileY = r.tileYOffset + y;
                // record hit
            }
        }
    }
}
```
Player tile: `Entity.getTileX()` / `getTileY()` (used by Level.getLightLevel(Entity) bytecode); `getX()/getY()` are level pixels (32 px per tile — FormMapBox multiplies marker tileX by 32 and adds 16).
Cache results and rescan on a timer; there is no cheap "region changed" hook confirmed here (Level has `addDirtyRegion`, server sync only).

## (b) Ores, valuables, containers

`necesse.engine.registries.ObjectRegistry` (all static):
```
public static GameObject getObject(int);  public static GameObject getObject(String);
public static int getObjectID(String);    public static int getObjectIDRaw(String) throws NoSuchElementException;
public static String getObjectStringID(int);
public static java.util.stream.Stream<GameObject> streamObjects();  public static Iterable<GameObject> getObjects();
public static int getObjectsCount();      public static String[] getObjectStringIDs();
public static int rockID, snowRockID, sandstoneRockID, swampRockID, graniteRockID, deepRockID, basaltRockID, ... , cobWebID, thornsID;
```
`necesse.level.gameObject.GameObject` relevant public fields: `public boolean isOre; public boolean isRock; isTree; isGrass; isSeed; isWall; isSolid; public final boolean isDoor; public java.awt.Color mapColor; public boolean displayMapTooltip; public int lightLevel; public float toolTier; public int objectHealth;`
methods: `public final String getStringID(); public final int getID(); public final String getDisplayName(); public Color getMapColor(Level,int,int); public GameTooltips getMapTooltips(Level,int,int); public ObjectEntity getCurrentObjectEntity(Level,int,int);`

bytecode: `isOre = true` is set in the constructors of `necesse.level.gameObject.RockOreObject` and `necesse.level.gameObject.SingleOreRockSmall`
(the field is also referenced in RockObject, PearlescentShardObject, FuelSkullEncasingObject). Crystal clusters do NOT set isOre.
`RockOreObject extends RockObject`: `public RockObject parentRock; public String droppedOre; public int droppedOreMin, droppedOreMax, placedDroppedOre; public float droppedOreLootMultiplier;`
`SingleOreRockSmall extends GameObject` also has a `droppedOre` field (seen via putfield).

Recommended: build the ID table once after registries load instead of hard-coding IDs:
```java
boolean[] interesting = new boolean[ObjectRegistry.getObjectsCount()];
for (GameObject o : ObjectRegistry.getObjects()) {
    if (o.isOre || o instanceof necesse.level.gameObject.container.InventoryObject
        || o.getStringID().contains("cluster")) interesting[o.getID()] = true;
}
// item dropped by an ore: ((RockOreObject) o).droppedOre  -> item string id, e.g. "ironore"
```

Ore object string IDs, from `ObjectRegistry.registerCore()` string constants (format `objectID -> droppedOre item`):
- RockOreObject, surface/cave: `ironorerock, copperorerock, goldorerock` | snow: `ironoresnow, copperoresnow, goldoresnow, frostshardsnow` | sandstone: `ironoresandstone, copperoresandstone, goldoresandstone, quartzsandstone` | swamp: `ironoreswamp, copperoreswamp, goldoreswamp, ivyoreswamp` | granite: `ironoregraniterock, copperoregraniterock, goldoregraniterock`
- deep rock: `ironoredeeprock, copperoredeeprock, goldoredeeprock, tungstenoredeeprock, lifequartzdeeprock, upgradesharddeeprock, alchemysharddeeprock, shadowessencedeeprock`
- deep snow: `ironoredeepsnowrock, copperoredeepsnowrock, goldoredeepsnowrock, tungstenoredeepsnowrock, lifequartzdeepsnowrock, glacialoredeepsnowrock, upgradesharddeepsnowrock, alchemysharddeepsnowrock, cryoessencedeepsnowrock`
- basalt: `ironorebasaltrock, copperorebasaltrock, goldorebasaltrock, tungstenorebasaltrock, lifequartzbasaltrock, amberbasaltrock`
- deep swamp: `ironoredeepswamprock, copperoredeepswamprock, goldoredeepswamprock, tungstenoredeepswamprock, lifequartzdeepswamprock, myceliumoredeepswamprock, upgradesharddeepswamprock, alchemysharddeepswamprock, bioessencedeepswamprock`
- deep sandstone: `ironoredeepsandstonerock, copperoredeepsandstonerock, goldoredeepsandstonerock, ancientfossiloredeepsnowrock` (sic, literal constant), `lifequartzdeepsandstonerock, upgradesharddeepsandstonerock, alchemysharddeepsandstonerock, primordialessencedeepsandstonerock`
- incursion rocks: `slimeumslimerock, upgradeshardslimerock, alchemyshardslimerock, slimeessenceslimerock, spideritespiderrock, upgradeshardspiderrock, alchemyshardspiderrock, spideressencespiderrock, upgradeshardcrystalrock, alchemyshardcrystalrock, crystalessencecrystalrock, upgradeshardscraprock, alchemyshardscraprock, radiatedessencescraprock`
- SingleOreRockSmall: `cryptnightsteelorerocksmall, cryptupgradeshardorerocksmall, cryptalchemyshardorerocksmall, bloodessenceoreorerocksmall`
- Crystal clusters (`registerCrystalCluster` helper + CrystalClusterSmallObject): `amethystcluster, amethystclusterpure, sapphirecluster, sapphireclusterpure, emeraldcluster, emeraldclusterpure, rubycluster, rubyclusterpure, topazcluster, topazclusterpure, amethystclustersmall, sapphireclustersmall, emeraldclustersmall, rubyclustersmall, topazclustersmall`
- CAVEAT: the "...essence..." IDs and `bloodessenceoreorerocksmall` appear as the LAST string of their registration (ID string loaded after the constructor); they are literal constants but their role as the registered ID is inferred from position. Resolve at runtime with `ObjectRegistry.getObjectID(String)` (returns -1/throws via getObjectIDRaw if wrong) or just use `isOre`.

Containers (package `necesse.level.gameObject.container`): `InventoryObject extends necesse.level.gameObject.furniture.FurnitureObject` (`public int slots;`).
Subclasses registered: `StorageBoxInventoryObject` (`storagebox, demonchest, merchantsbackpack, sack, oakchest, sprucechest, pinechest, willowchest, palmchest, maplechest, birchchest, dungeonchest, bonechest, dryadchest, bamboochest, deadwoodchest`),
`WaterproofStorageBoxInventoryObject` (`piratechest`), `MimicStorageBoxInventoryObject` (`mimicchest`), `CoolingBoxInventoryObject` (`coolingbox`), `IncineratorInventoryObject` (`incinerator`), plain `InventoryObject` (`barrel`).
Also `CoffinObject` via `registerCoffinObject` (`stonecoffin, basaltcoffin, cryptcoffin`), `SarcophagusObject` (`sarcophagus`), `ShippingChestObject` (registerShippingChest), `BookshelfObject`, `CabinetObject`, `DresserObject`, `DisplayStandObject`, `ArmorStandObject`.
Breakable loot (not inventories): `necesse.level.gameObject.RandomCrateObject` (`crate, corruptedcrate, snowcrate, corruptedsnowcrate, swampcrate, corruptedswampcrate, christmascrates, arcaniccrates`), `RandomVaseObject` (`vase`).
Not every container extends InventoryObject — the reliable test is the object entity: `oe instanceof necesse.entity.objectEntity.interfaces.OEInventory`.

## (c) ObjectEntity / chest contents on the client

`necesse.entity.manager.EntityManager` (via `level.entityManager`), public final fields:
```
public final Object lock;
public final EntityList<necesse.entity.mobs.Mob> mobs;
public final EntityRegionList<necesse.entity.mobs.PlayerMob> players;
public final EntityList<necesse.entity.pickup.PickupEntity> pickups;
public final EntityList<necesse.entity.projectile.Projectile> projectiles;
public final TileEntityList<necesse.entity.objectEntity.ObjectEntity> objectEntities;
public final LevelEventsManager events;
public ObjectEntity getObjectEntity(int tileX, int tileY);
public <T extends ObjectEntity> T getObjectEntity(int tileX, int tileY, Class<T>);
public LevelEvent getLevelEvent(int uniqueID, boolean);
public java.util.LinkedList<necesse.entity.DrawOnMapEntity> getEntityDrawOnMap();
```
`TileEntityList<T> implements Iterable<T>`: `iterator(), stream(), count(), get(int,int,boolean), getInRegion(int regionX,int regionY) -> necesse.engine.util.GameLinkedList<T>, getInRegionByTileRange(int,int,int) -> ArrayList<T>, streamInRegionsInTileRange(int,int,int)` (arg units of the *Range methods UNVERIFIED — use getInRegion or plain iteration).
`EntityList<T>`: `iterator(), stream(), count(), get(int uniqueID, boolean), getInRegion(int,int), streamInRegionsInTileRange(int,int,int), getInRegionByTileRange(int,int,int)`.

`necesse.entity.objectEntity.interfaces.OEInventory` (interface): `necesse.inventory.Inventory getInventory(); GameMessage getInventoryName(); default void triggerInteracted(); ...`
`necesse.entity.objectEntity.InventoryObjectEntity extends ObjectEntity implements OEInventory, OEUsers`:
`public final necesse.inventory.Inventory inventory; public final int slots; private boolean interactedWith; private String name; public Inventory getInventory();`
`ObjectEntity`: `public GameObject getObject(); public LevelObject getLevelObject(); public boolean shouldRequestPacket();` (base returns true) `setupContentPacket(PacketWriter) / applyContentPacket(PacketReader)`.

Is the content on the client before opening? YES (verified in bytecode):
- `InventoryObjectEntity.setupContentPacket` writes: users, `inventory.writeContent(writer)`, name, `interactedWith`.
- `applyContentPacket` does `inventory.override(Inventory.getInventory(reader))`, sets name and `interactedWith`.
- Client asks for it without the player interacting: `necesse.engine.network.client.loading.ClientObjectEntityLoading` (`client.loading.objectEntities`) queues `addObjectEntityRequest(int,int)` (called from Level.class) and its `tick()` sends `PacketRequestObjectEntity(level, x, y)`; the server answers with `PacketObjectEntity(objectEntity)` with no range/permission check other than same level (`PacketRequestObjectEntity.processServer`).
- Ongoing sync: `OEInventory.serverTickInventorySync` sends `PacketObjectEntity` (full dirty) or `PacketOEInventoryUpdate(oeInventory, slot)` to `sendToClientsWithEntity`.
- So `((OEInventory) oe).getInventory()` on the CLIENT level holds the real items shortly after the region loads (requests are throttled: 250 ms wait, 2000 ms retry — a just-loaded chest can briefly look empty).

Opened/looted flag: `interactedWith` (private, no public getter; set by `triggerInteracted()`, saved as "interactedWith", synced in the content packet). Read by reflection:
```java
java.lang.reflect.Field f = necesse.entity.objectEntity.InventoryObjectEntity.class.getDeclaredField("interactedWith");
f.setAccessible(true);
for (necesse.entity.objectEntity.ObjectEntity oe : level.entityManager.objectEntities) {
    if (oe instanceof necesse.entity.objectEntity.InventoryObjectEntity) {
        necesse.entity.objectEntity.InventoryObjectEntity ioe = (necesse.entity.objectEntity.InventoryObjectEntity) oe;
        boolean opened = f.getBoolean(ioe);
        necesse.inventory.Inventory inv = ioe.getInventory();   // inv.getSize() is used by the game's own sync loop
    }
}
```
Only InventoryObjectEntity has this flag; other OEInventory implementations were not checked. Combine with `level.objectLayer.isPlayerPlaced(x,y)` to hide the player's own storage.

## (d) Time, weather, events, bosses

`necesse.engine.world.WorldEntity implements GameClock, GameState` — client instance: `client.worldEntity` (field) or `level.getWorldEntity()`.
```
public long getTime(); public long getWorldTime(); public long getLocalTime(); public long getGameTicks(); public long getFrameTicks();
public int   getDay();              // bytecode: worldTime / 1000.0 / getDayTimeMax()
public float getDayTime();          // seconds into the current day: (worldTime / 1000.0) % getDayTimeMax()
public int   getDayTimeInt();       // (int) getDayTime()
public float getDayTimePercent();   public float getDayTimeHourFloat();   public int getDayTimeHour(); public int getDayTimeMinute();
public String getDayTimeReadable();
public WorldEntity.TimeOfDay getTimeOfDay();   // enum MORNING, NOON, AFTERNOON, EVENING, NIGHT (field: public GameMessage displayName)
public boolean isNight();           // bytecode: getTimeOfDay() == TimeOfDay.NIGHT
public int getDayTimeMax();         // total day length in seconds
public int getDayDuration(); public int getDayToNightDuration(); public int getNightDuration(); public int getNightToDayDuration();
public float getSunProgress(); public float getMoonProgress(); public float getAmbientLightFloat(); public float getAmbientLight();
public boolean isSleeping();
public static int DEFAULT_DAY_TOTAL;      // static init: 960 (seconds = 16 min)
public static float[] DEFAULT_DAY_MODS;   // static init: {0.4f, 0.1f, 0.4f, 0.1f} = day, day->night, night, night->day
public necesse.engine.network.client.Client client;   // public field, non-null on the client instance
```
There is no `getDayTimeInt`-based "isDay"; use `!isNight()` or `getTimeOfDay()`. Level also implements `WorldEntityGameClock` (default `getTime()/getWorldTime()/getLocalTime()`).
```java
necesse.engine.world.WorldEntity we = client.worldEntity;
int secondsLeftInDay = we.getDayTimeMax() - we.getDayTimeInt();
boolean night = we.isNight();
```
Rain: `level.weatherLayer` is `necesse.level.maps.layers.WeatherLevelLayer`: `public boolean isRaining(); public long getRemainingRainTime(); public float getRainAlpha(); public float getWindSpeed(); public double getWindAngle();`
(has `readLevelDataPacket`, so the state is synced to clients). `Level.canRain()` bytecode: `!isCave`. Per-biome: `Biome.canRain(Level)`.

Level events: `level.entityManager.events` is `necesse.entity.manager.LevelEventsManager implements Iterable<LevelEvent>`:
`iterator(), stream(), count(), get(int uniqueID, boolean), hasUniqueID(int)`; backing store is a ConcurrentHashMap (safe to iterate).
`necesse.entity.levelEvent.LevelEvent`: `public final String getStringID(); public final int getID(); public Level level; public int getUniqueID(); public final boolean isOver(); public boolean isNetworkImportant();`

Raids: abstract `necesse.entity.levelEvent.settlementRaidEvent.SettlementRaidLevelEvent extends LevelEvent`
(overrides `isNetworkImportant()`, has `setupSpawnPacket/applySpawnPacket` + `clientTick()` => exists on the client).
Public: `public boolean combatStarted; public NetworkSettlementData getNetworkSettlementData(); public int getCurrentSettlers();`
Protected (reflection needed): `int currentStage; ArrayList<SettlementRaidStage> stages; boolean started; ApproachSettlementRaidStage approachStage; PreparingSettlementRaidStage preparingStage; ActiveSettlementRaidStage activeStage; Point centerSpawnTile; RaidDir direction; int settlementUniqueID;`
`SettlementRaidStage`: `public final String stringID; public abstract boolean isComplete();`
Concrete classes (same package): `HumanSettlementRaidLevelEvent, FishianSettlementRaidLevelEvent, ChickenPeopleSettlementRaidLevelEvent, NinjaSettlementRaidLevelEvent, RogueHuntersSettlementRaidLevelEvent, FrozenDwarvesSettlementRaidLevelEvent, VoidApprenticesSettlementRaidLevelEvent, VampiresSettlementRaidLevelEvent, MummiesSettlementRaidLevelEvent, PiratesSettlementRaidLevelEvent, AncientSkeletonRaidLevelEvent, TheMafiaRaidLevelEvent, BasicSettlementRaidLevelEvent`.
Registered event string IDs containing "raid" (LevelEventRegistry constants): `humanraid, fishianraid, chickenpeopleraid, ninjasraid, roguehuntersraid, frozendwarvesraid, voidapprenticeraid, vampireraid, mummyraid, pirateraid, ancientskeletonraid, themafiaraid`.
```java
for (necesse.entity.levelEvent.LevelEvent e : level.entityManager.events) {
    if (e instanceof necesse.entity.levelEvent.settlementRaidEvent.SettlementRaidLevelEvent && !e.isOver()) {
        necesse.entity.levelEvent.settlementRaidEvent.SettlementRaidLevelEvent raid =
            (necesse.entity.levelEvent.settlementRaidEvent.SettlementRaidLevelEvent) e;
        boolean fighting = raid.combatStarted;
    }
}
```
Raider mobs: `necesse.entity.mobs.hostile.ItemAttackerRaiderMob` (+ HumanRaiderMob, FishianRaiderMob, ChickenRaiderMob, FrozenDwarfRaiderMob, AncientSkeletonRaiderMob ...).

Bosses: `public boolean Mob.isBoss();` bytecode: `necesse.engine.registries.MobRegistry.isBossMob(getID())`. Also `public boolean Mob.isHostile;` (field), base class `necesse.entity.mobs.hostile.bosses.BossMob extends HostileMob`.
`necesse.engine.eventStatusBars.EventStatusBarManager`: `public static Iterable<EventStatusBarData> getStatusBars();` (the on-screen boss/event bars; `EventStatusBarData.category`, `getLatest()`).
```java
boolean bossPresent = level.entityManager.mobs.stream().anyMatch(necesse.entity.mobs.Mob::isBoss);
```

## (e) Map / minimap

Storage: `client.levelManager.getMap()` -> `necesse.level.maps.mapData.ClientDiscoveredMap` (bytecode: returns the private `cheatMap` when `necesse.engine.GlobalData.debugCheatActive()`, else `map`).
```
public final Client client; public final Level level; public final boolean shouldSave, useDiscoverRange, alwaysLight;
public static final necesse.engine.GameTileRange DISCOVER_RANGE, DISCOVER_RANGE_EXTENDED;
public boolean isTileKnown(int tileX, int tileY);
public void addDrawElement(necesse.level.maps.mapData.MapDrawElement);     // bytecode: cleans removed ones, adds, calls element.init(level)
public Iterable<MapDrawElement> getDrawElements();
public void tickDiscovery(Level, int, int);
```
Per-region pixel data: `ClientDiscoveredMapRegion` / `DiscoveredMapData` (`public int getRGB(int,int); public boolean setRGBA(int,int,int);` region getters on ClientDiscoveredMap are protected).

Drawing is done by `necesse.gfx.forms.components.FormMapBox` (`public final boolean isMinimap;` — the same class draws the minimap and the full map) in
`drawMapOverlays(TickManager, PlayerMob, int, double, double, double, int, int)`. From bytecode it draws, in order of appearance:
1. `level.entityManager.getEntityDrawOnMap()` (LinkedList<necesse.entity.DrawOnMapEntity>) filtered by `isVisibleOnMap(client, map)` — this is how mob icons get on the map.
   `DrawOnMapEntity` (interface, implemented by Entity and TileEntity): `default boolean shouldDrawOnMap(); boolean isVisibleOnMap(Client, ClientDiscoveredMap); default Rectangle drawOnMapBox(double, boolean); Point getMapPos(); default void drawOnMap(TickManager, Client, int, int, double, Rectangle, boolean); default GameTooltips getMapTooltips(); default String getMapInteractTooltip(); default void onMapInteract(InputEvent, PlayerMob);`
   bytecode `Entity.isVisibleOnMap`: `GlobalData.debugCheatActive() || map.isTileKnown(getTileX(), getTileY())`; `Mob.isVisibleOnMap`: `isBoss() || super`. `Entity.getMapPos()` = `new Point(getX(), getY())` (level pixels).
   The list is filled by `EntityList.clientTick(Consumer<T>, List<DrawOnMapEntity>)` from entities whose `shouldDrawOnMap()` is true — a mod cannot add arbitrary mobs here without patching.
2. Other players (`ClientClient.playerMob`).
3. `level.hudManager.getMapDraws()` -> `necesse.level.maps.hudManager.HudDrawOnMap` (interface: `default boolean shouldDrawOnMap(Client, ClientDiscoveredMap); Rectangle getMapLevelDrawBounds(); Point getMapLevelPos(); void drawOnMap(TickManager, Client, int, int, double, Rectangle, boolean, int, int);`).
   Register with `public <T extends HudDrawElement> T HudManager.addElement(T)`; a `HudDrawElement` subclass that also implements `HudDrawOnMap` is drawn in the world (`addDrawables(List<SortedDrawable>, GameCamera, PlayerMob)`) AND on the map. Remove with `HudDrawElement.remove()` (final) or `HudManager.removeElements(Predicate<HudDrawElement>)`. The HudManager belongs to one Level instance, so re-add after a level change.
4. `map.getDrawElements()` -> `MapDrawElement` (abstract): ctor `MapDrawElement(int x, int y, java.awt.Rectangle boundingBox)`; `public abstract void draw(int drawX, int drawY, PlayerMob perspective); public abstract GameTooltips getTooltips(int, int, PlayerMob); public boolean shouldRemove(); public final void remove(); public void onRemove(); public String getMapInteractTooltip(); public void onMapInteract(InputEvent, PlayerMob); protected final Level getLevel();`
   bytecode: `getX()/getY()` are passed straight to `getHudPosX/getHudPosY` like Entity.getX() => x,y are LEVEL PIXELS (tile*32+16), bounding box is relative to the draw point. The game's own user is `ClientLevelManager$ClientDeathLocation` (death marker). Not persisted.
5. `client.levelManager.getMapMarkers()` -> `ClientLevelManager.MapMarker` (`public GameMapIcon icon; public GameMessage name; public LevelIdentifier levelIdentifier; public final int tileX, tileY;`), drawn at `tileX*32+16` with `icon.drawIcon(int, int, Color)`.

Official marker API (ClientLevelManager):
```
public MapMarker addMapMarker(necesse.level.maps.mapData.GameMapIcon icon, GameMessage name, LevelIdentifier id, int tileX, int tileY);  // throws IllegalArgumentException("Icon cannot be null")
public MapMarker addMapMarker(String iconStringID, GameMessage name, LevelIdentifier id, int tileX, int tileY);   // MapIconRegistry.getIcon(String)
public void deleteMapIcon(MapMarker);
public Iterable<MapMarker> getMapMarkers();
```
WARNING: bytecode of `saveMap()` writes all `mapMarkers` ("ICONS"/"ICON" via `MapMarker.getSaveData`) to `getLevelWorldMapIconsFile()` — markers are PERSISTENT user markers. For transient radar blips use `MapDrawElement` (4) or `HudDrawOnMap` (3) instead.
Icons: `necesse.engine.registries.MapIconRegistry` — `public static GameMapIcon getIcon(String); getIcon(int); public static Iterable<GameMapIcon> getAllIcons(); public static <T extends GameMapIcon> T registerIcon(String, T); public static GameMapIcon defaultIcon;`
Core icon IDs (constants): `poi, checkmark, cross, village, voidwizard, piratebanner, strikebanner, bannerofpeace, bannerofwar, chieftain, thecursedcrone, sageandgrit`.
Icon classes: `TextureGameMapIcon(String texturePath[, int drawYOffset])`, `MobGameMapIcon(String mobStringID)`, `ItemGameMapIcon(String itemStringID)`, `ButtonIconGameMapIcon`; abstract `GameMapIcon`: `getDrawBoundingBox(); drawIcon(int,int,Color); loadTextures();`
```java
necesse.level.maps.mapData.ClientDiscoveredMap map = client.levelManager.getMap();
if (map != null) map.addDrawElement(new necesse.level.maps.mapData.MapDrawElement(tileX * 32 + 16, tileY * 32 + 16, new java.awt.Rectangle(-8, -8, 16, 16)) {
    public void draw(int x, int y, necesse.entity.mobs.PlayerMob perspective) { /* draw icon centred on x,y */ }
    public necesse.gfx.gameTooltips.GameTooltips getTooltips(int x, int y, necesse.entity.mobs.PlayerMob perspective) { return null; }
});
```
(returning null from getTooltips: null-handling in FormMapBox UNVERIFIED — return a `necesse.gfx.gameTooltips.StringTooltips` to be safe.)

## (f) Light at a tile

`necesse.level.maps.light.LightManager` (via `level.lightManager`), constants: `fullLight = 255, maxLight = 150, oneThirdsLight = 50, twoThirdsLight = 100, lightDistance = 25`.
```
public GameLight getLightLevel(int tileX, int tileY);               // DRAW light: only valid inside the current draw area (bytecode clamps to LightArea bounds; newLight(0) if no draw area) — includes particle lights
public GameLight getStaticLight(int tileX, int tileY);              // placed/static light sources only; newLight(0) when region not loaded
public GameLight getAmbientAndStaticLightLevel(int tileX, int tileY);
public float     getAmbientAndStaticLightLevelFloat(int tileX, int tileY);  // bytecode: max(ambientLight.level * getAmbientLightReach..., staticLight.level)
public float     getAmbientLight();   public GameLight ambientLight; public GameLight ambientLightOverride;   // public fields
```
Level shortcuts: `public GameLight getLightLevel(int,int); public GameLight getLightLevel(Entity); public float getStaticLightLevelFloat(int tileX,int tileY)` (bytecode: == `lightManager.getAmbientAndStaticLightLevelFloat`), `getStaticLightLevelFloat(Entity)`.
`GameLight`: `public float getLevel();` (raw 0..150+), `public float getFloatLevel();` (bytecode: `min(1, getLevel()/150f)`), `getFloatRed/Green/Blue()`.

Mob-spawn darkness rule (bytecode, `necesse.entity.mobs.MobSpawnLocation`, used by `HostileMob.isValidSpawnLocation`):
`checkLightThreshold(ServerClient)` -> `checkMaxLightThreshold(threshold)` whose lambda passes when
`level.lightManager.getAmbientAndStaticLightLevelFloat(tileX, tileY) <= threshold`. The threshold is the player's
`BuffModifiers.MOB_SPAWN_LIGHT_THRESHOLD` (modifier "mobspawnlightthreshold"; constants next to it are 50 and 0 — read as default 50, UNVERIFIED which arg is which) combined with `Mob.spawnLightThreshold` (public `ModifierValue<Integer>`, initialised to 0).
`checkStaticLightThreshold` is the same but with `getStaticLight(x,y).getLevel()`.
```java
float light = level.getStaticLightLevelFloat(tileX, tileY);   // 0..150 scale, ambient + static, works outside the screen for loaded regions
boolean hostilesCanSpawnHere = light <= 50f;                  // 50 == LightManager.oneThirdsLight; adjust for the player's modifier
```
Other spawn checks exist in the same class (`checkMobSpawnLocation, checkMaxHostilesAround, checkNotSolidTile, checkNotInLiquid, checkNotInsideOnFloor ...`), so darkness alone is a hint, not a guarantee.

## Not resolved
- Exact arg units of `TileEntityList/EntityList.streamInRegionsInTileRange / getInRegionByTileRange / getInRegionRange`.
- Whether client static light for off-screen (loaded) regions is always up to date (client computes light on its own threads).
- Whether a raid event reaches a client that is on the level but far from the settlement (events are region-tracked: `LevelEvent.getRegionPositions()`); the server-side level (`client.getLocalServer()`) always has it.
- Default value ordering of MOB_SPAWN_LIGHT_THRESHOLD constructor args (50 vs 0).
- `interactedWith` exists only on InventoryObjectEntity; equivalents on other OEInventory classes not checked.
- "log shows 'load level presets region'": `WorldEntity.printPresetRegionLoads` (public boolean) and `getWorldPresets(int,int)` exist but were not explored.
