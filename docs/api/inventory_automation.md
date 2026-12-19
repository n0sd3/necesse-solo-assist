# Necesse API: inventory & light automation (client side)

All names/signatures below were copied from `javap -p [-c]` output of the installed Necesse.jar.
"(bytecode)" marks behaviour that was read from disassembly rather than from a signature.

Getting at things (seen in bytecode of PlayerMob.tickControls):
```java
Client client = player.getLevel().getClient();          // necesse.level.maps.Level#getClient()
PlayerMob me   = client.getPlayer();                    // necesse.engine.network.client.Client#getPlayer()
client.network.sendPacket(packet);                      // public ClientNetwork network; abstract void sendPacket(Packet)
```

---------------------------------------------------------------------------------------------------
## (a) Player inventory

### necesse.entity.mobs.PlayerMob (relevant members)
```
private PlayerInventoryManager inv;            public PlayerInventoryManager getInv();
private int selectedSlot;                      public int getSelectedSlot();   public void setSelectedSlot(int);   // throws IllegalArgumentException unless 0..9
public boolean hotbarLocked;
public PlayerInventorySlot attackSlot;         public boolean constantAttack;
public InventoryItem getSelectedHotbarItem();  // main.getItem(getSelectedSlot()) or null if slot clear (bytecode)
public InventoryItem getSelectedItem();        // dragging item if any, else getSelectedHotbarItem() (bytecode)
public PlayerInventorySlot getSelectedItemSlot(); // (drag,0) if dragging else (main, selectedSlot) (bytecode)
public InventoryItem getDraggingItem();
public boolean isInventoryExtended();  public void setInventoryExtended(boolean);
```
There is NO separate hotbar inventory: the hotbar is `getInv().main` slots 0..9 (setSelectedSlot range check `[0 - 9]`;
Container sort uses range 10..size-1, i.e. skips the hotbar).

### necesse.inventory.PlayerInventoryManager
```
public final PlayerInventory drag;      // 1 slot, the cursor item
public final PlayerInventory main;      // hotbar (0..9) + backpack (10..getSize()-1)
public final PlayerInventory trash;
public final PlayerEquipmentSetInventoryManager equipment;   // armor / cosmetic / trinkets / equipment(mount etc.)
public final PlayerInventory cloud;
public final PlayerInventory party;
public final PlayerMob player;
public static final int EQUIPMENT_MOUNT_SLOT;  public static final int EQUIPMENT_TRINKET_ABILITY_SLOT;
public PlayerInventory getInventoryByID(int);
public InventoryItem getItem(PlayerInventorySlot);
public int getAmount(Item, boolean, boolean, boolean, boolean, String);          // 4 include-flags + purpose string
public boolean hasAnyItem(boolean, boolean, boolean, boolean, String, Predicate<InventoryItem>);
public Stream<PlayerInventory> streamInventories(boolean, boolean, boolean);
public Stream<InventorySlot> streamInventorySlots(boolean, boolean, boolean, boolean);
public Stream<PlayerInventorySlot> streamPlayerSlots(boolean, boolean, boolean, boolean);
```
(The meaning of the boolean flags was not decoded; iterate `main` / equipment explicitly instead.)

### necesse.inventory.PlayerEquipmentSetInventoryManager  (inv.equipment)
```
public final ArrayList<PlayerEquipmentInventory> armor, cosmetic, trinkets, equipment;   // one per item set
public int getSelectedSet();  public int getTotalSets();  public int getTrinketSlotsSize();
public PlayerEquipmentInventory getSelectedArmorInventory();      // also Cosmetic / Trinkets / Equipment variants, and (int set) overloads
public InventorySlot getSelectedArmorSlot(int);  getSelectedTrinketsSlot(int);  getSelectedEquipmentSlot(int);  getSelectedCosmeticSlot(int);
public Iterable<InventorySlot> iterateSelectedArmorSlots();   iterateSelectedTrinketSlots();   iterateSelectedEquipmentSlots();   iterateSelectedCosmeticSlots();
public Stream<InventorySlot> streamSelectedArmorSlots();  streamSelectedTrinketSlots(); ... ; streamActiveSlots();
```
`PlayerEquipmentInventory extends PlayerInventory`: `getCurrentUsedItem(int)`, `getCurrentUsedSlot(int)`, `isCurrentlySelected()`.

### necesse.inventory.Inventory  (PlayerInventory extends it; PlayerInventory adds `public final PlayerMob player; public int getInventoryID();`)
```
public int getSize();  public int getUsedSlots();
public boolean isSlotClear(int);
public InventoryItem getItem(int);          // null when empty
public Item getItemSlot(int);               // the Item (definition) in that slot
public String getItemStringID(int);  public int getItemID(int);  public int getAmount(int);
public boolean isItemLocked(int);
public Stream<InventorySlot> streamSlots();  public IntStream streamSlotIndexes();
public ArrayList<SlotPriority> getPriorityList(Level, PlayerMob, int startSlot, int endSlot, String purpose);
public void sortItems(Level, PlayerMob, int, int);  public void sortItems(Level, PlayerMob);
```
`necesse.inventory.InventorySlot`: `public final Inventory inventory; public final int slot; getItem(); isSlotClear(); getItemStringID(); getAmount(); getItemSlot(); isItemLocked();`
`necesse.inventory.PlayerInventorySlot`: `public final int inventoryID; public final int slot;` ctors `(int,int)`, `(PlayerInventory,int)`; `getItem(PlayerInventoryManager)`, `getInv(PlayerInventoryManager)`.
`necesse.inventory.SlotPriority`: `public final int slot; public final ComparableSequence<Integer> comparable;`

### necesse.inventory.InventoryItem
```
public final necesse.inventory.item.Item item;
public int getAmount();   public int itemStackSize();
public boolean isLocked();  public boolean isNew();
public String getItemDisplayName();                 // localized display name incl. enchant prefix
public GameMessage getItemLocalization();
public GNDItemMap getGndData();
public float getBrokerValue();
public ListGameTooltips getTooltip(PlayerMob, GameBlackboard);   // also (boolean, PlayerMob, GameBlackboard)
```
### necesse.inventory.item.Item (identity bits)
```
public final Item.Type type;       // enum: MAT TOOL ARMOR TRINKET MOUNT ARROW BULLET SEED BAIT FOOD QUEST MISC
public final int getID();   public String getStringID();
public final String getDisplayName(InventoryItem);
public int getStackSize();
public boolean isToolItem(); isArmorItem(); isMountItem(); isTrinketItem(); isFoodItem(); isPotion();
public Item.Rarity getRarity(InventoryItem);
```
Registry statics: `necesse.engine.registries.ItemRegistry.getItem(String)`, `getItem(int)`, `getItemStringID(int)`, `getDisplayName(int)`.

Iteration snippet:
```java
PlayerInventory main = player.getInv().main;
for (int i = 0; i < main.getSize(); i++) {
    InventoryItem ii = main.getItem(i);
    if (ii == null) continue;
    String id = ii.item.getStringID(); String name = ii.getItemDisplayName(); int n = ii.getAmount();
    boolean hotbar = i <= 9; boolean selected = i == player.getSelectedSlot();
}
for (InventorySlot s : player.getInv().equipment.iterateSelectedTrinketSlots()) { InventoryItem t = s.getItem(); }
```

---------------------------------------------------------------------------------------------------
## (b) Quick-use hotkeys (health potion / mana potion / eat food / buff potions)

Controls (all `public static necesse.engine.input.Control` fields of `necesse.engine.input.Control`):
`HEALTH_POT, MANA_POT, EAT_FOOD, BUFF_POTS` (also `LOOT_ALL, SORT_INVENTORY, QUICK_STACK, PLACE_TORCH, HOTBAR_SLOT_0..9, NEXT_HOTBAR, PREV_HOTBAR`).

Handler: `public void PlayerMob.tickControls(necesse.engine.state.MainGame, boolean, necesse.gfx.camera.GameCamera)`.
Bytecode for each of the four keys is identical apart from the enum constant:
```java
// guard: !buffManager.getModifier(BuffModifiers.PARALYZED) && Control.HEALTH_POT.isPressed()
int seed = Item.getRandomAttackSeed(GameRandom.globalRandom);                       // public static int Item.getRandomAttackSeed(GameRandom)
this.getLevel().getClient().network.sendPacket(
        new PacketPlayerAction(PacketPlayerAction.PlayerAction.USE_HEALTH_POTION, seed));
this.runPlayerAction(PacketPlayerAction.PlayerAction.USE_HEALTH_POTION, seed);      // local prediction
```
### necesse.engine.network.packet.PacketPlayerAction
```
public final PacketPlayerAction.PlayerAction action;   public final int attackSeed;
public PacketPlayerAction(PacketPlayerAction.PlayerAction, int);       // (action, attackSeed)
public PacketPlayerAction(byte[]);
public void processServer(NetworkPacket, Server, ServerClient);   // (bytecode) if client requested self && !dead: client.playerMob.runPlayerAction(action, attackSeed)
enum PacketPlayerAction.PlayerAction { USE_HEALTH_POTION, USE_MANA_POTION, EAT_FOOD, USE_BUFF_POTION }
```
### PlayerMob.runPlayerAction
`public void runPlayerAction(PacketPlayerAction.PlayerAction, int)` (bytecode):
for each `SlotPriority p : getInv().main.getPriorityList(getLevel(), this, 0, main.getSize()-1, PURPOSE)` with a non-empty slot:
`ItemUsed u = main.getItemSlot(p.slot).useHealthPotion(level, this, seed, main.getItem(p.slot)); main.setItem(p.slot, u.item); if (u.used) break;`
- purposes: `"usehealthpotion"`, `"usemanapotion"`, `"eatfood"`, `"usebuffpotion"`
- Item methods called: `public ItemUsed Item.useHealthPotion / useManaPotion / eatFood / useBuffPotion (Level, PlayerMob, int, InventoryItem)`
- `necesse.inventory.item.ItemUsed { public final boolean used; public final InventoryItem item; }`
- USE_BUFF_POTION does not stop at the first used item (uses every eligible buff potion); only the `main` inventory is scanned (items like PotionPouch/PotionBag take part through their own getInventoryPriority/use* overrides).
- "Best" health potion is chosen by the game: `HealthPotionItem.getInventoryPriority` orders by `-getHealthRestored(player)` for purpose "usehealthpotion".

**Mod call (same path as the hotkey):**
```java
static void quickAction(PlayerMob p, PacketPlayerAction.PlayerAction a) {
    int seed = Item.getRandomAttackSeed(GameRandom.globalRandom);
    p.getLevel().getClient().network.sendPacket(new PacketPlayerAction(a, seed));
    p.runPlayerAction(a, seed);
}
```

### Potion cooldown = a debuff ("potion fatigue")
- `necesse.inventory.item.placeableItem.consumableItem.potionConsumableItem.PotionConsumableItem`:
  `protected String buffType; protected int playerBuffDuration; protected int settlerBuffDuration;`
  ctor `(int stackSize, String buffType, int playerBuffDuration[, int settlerBuffDuration])`.
  `canPlace(...)` returns error string `"buffactive"` when `player.buffManager.hasBuff(buffType)` (also `"overrideactive"`).
- `...resourcePotions.HealthPotionItem`: `public int restoreHealthFlat; public float restoreHealthPercent; public int getHealthRestored(Mob);`
  ctor calls super(250, `"healthpotionfatigue"`, 30) -> fatigue buff string id `healthpotionfatigue`, duration 30 (seconds; passed as float to `ActiveBuff(String, Mob, float, Attacker)`).
  `canPlace` additionally returns `"fullhealth"` when `getHealth() >= getMaxHealth()` (unless spare healing converts to resilience and resilience is not full).
- `...resourcePotions.ManaPotionItem`: `public int restoreMana;` (mana analogue; fatigue buff = `BuffRegistry.Debuffs.MANA_POT_FATIGUE`, string id not read).
- Buff handles: `necesse.engine.registries.BuffRegistry.Debuffs.HEALTH_POT_FATIGUE`, `.MANA_POT_FATIGUE` (`public static Buff`).
- `necesse.entity.mobs.buffs.BuffManager` (public field `Mob.buffManager`): `hasBuff(Buff|int|String)`, `getBuff(Buff|int|String)` -> ActiveBuff,
  `getBuffDurationLeft(Buff|int|String)` (int ms), `getBuffDurationLeftSeconds(...)` (float). `ActiveBuff.getDurationLeft()`.
```java
boolean canDrink = !p.buffManager.hasBuff(BuffRegistry.Debuffs.HEALTH_POT_FATIGUE) && p.getHealth() < p.getMaxHealth();
if (canDrink && p.getHealthPercent() < 0.35f) quickAction(p, PacketPlayerAction.PlayerAction.USE_HEALTH_POTION);
```
Mob stats: `int getHealth(); int getMaxHealth(); float getHealthPercent(); float getMana(); int getMaxMana(); float getResilience(); int getMaxResilience();`

### Hunger
- `public float PlayerMob.hungerLevel;` (field) and `public float getHungerLevel();` (HungerMob interface). Range 0..1: `addHunger(f)` = `min(hungerLevel+f, 1)`.
- `public static int PlayerMob.distanceToRunAtFullHunger; secondsToPassAtFullHunger; public static float attacksHungerModifier;`
- Only active when `getLevel().getWorldSettings().playerHunger()` is true (`necesse.engine.world.WorldSettings`: `public boolean playerHunger; public boolean playerHunger(); public boolean survivalMode;`).
- Thresholds (bytecode of `PlayerMob.tickHunger()`):
  - `hungerLevel <= 0`    -> `BuffRegistry.STARVING_BUFF` (and, server + survivalMode, TRUE damage every 5000 ms)
  - `hungerLevel <= 0.1f` -> `BuffRegistry.HUNGRY_BUFF`
  - otherwise both removed. (Settlers' "hungry" notification uses 0.15f in HungerMob.isNoFoodNotificationStillValid.)
  So client can test either the field or `p.buffManager.hasBuff(BuffRegistry.HUNGRY_BUFF)` / `STARVING_BUFF` (both `public static Buff` on BuffRegistry).
- Server syncs via `PacketPlayerHunger(int slot, float hunger)` (server->client; nothing to send from the client).
- `necesse.inventory.item.placeableItem.consumableItem.food.FoodConsumableItem`: `public int nutrition; public int duration; public boolean isDebuff; public FoodQuality quality; public ModifierValue<?>[] modifiers;`
  eating adds `nutrition / 100f` to hunger (HungerMob.useFoodItem). `eatFood(...)` refuses (used=false) when hunger is on and `hungerLevel >= 1` (bytecode; one more flag is involved), or when no empty food-buff slot / same food buff already active
  (`public static boolean canEatFood(HungerMob, FoodConsumableItem)`, `doesMobHaveEmptyFoodSlot(Mob)`, `doesMobHaveAnyFoodBuff(Mob)`, `doesMobHaveFoodBuff(Mob, FoodConsumableItem)`).
```java
if (p.getLevel().getWorldSettings().playerHunger() && p.hungerLevel <= 0.25f)
    quickAction(p, PacketPlayerAction.PlayerAction.EAT_FOOD);
```

---------------------------------------------------------------------------------------------------
## (c) Fishing  (package necesse.entity.levelEvent.fishingEvent)

### FishingEvent extends necesse.entity.levelEvent.LevelEvent
```
public static final int MAX_TICKS, MAX_CATCH_TICKS, MIN_CATCH_TICKS, MAX_POWER;
private FishingPhase currentPhase;     // NO public getter -> reflection needed to inspect the phase
private boolean isMine;                public boolean isMine();   // set in init(): client && mob == client.getPlayer()
public FishingRodItem fishingRod;  public BaitItem bait;  public boolean isReeled;
public Mob getMob();  public FishingMob getFishingMob();  public int getLines();  public Point getTarget();
public void addCatch(int lineIndex, int ticks, InventoryItem);   // delegates to currentPhase.addNewCatch
public void reel();                                              // currentPhase.reel(); isReeled = true
public int getTicksToNextCatch();                                // currentPhase.getTicksToNextCatch(), 500 if no phase
```
Phases: `SwingFishingPhase` -> `HookFishingPhase` -> `WaitFishingPhase` -> `ReelFishingPhase` (all extend abstract `FishingPhase { public final FishingEvent event; reel(); getTicksToNextCatch(); addNewCatch(int,int,InventoryItem); }`).

### How the client learns about a bite
Server sends `PacketFishingStatus.getUpcomingCatchPacket(FishingEvent, int lineIndex, int ticks, InventoryItem)`; client `processClient` calls
`event.addCatch(lineIndex, ticks, item)` -> `WaitFishingPhase.addNewCatch` -> `lures.get(lineIndex).addCatch(item, ticks)` which sets
`FishingLure.caught = item; catchTick = phase.tickCounter + ticks`.
`WaitFishingPhase`: `private final ArrayList<WaitFishingPhase.FishingLure> lures; private int tickCounter;`
`WaitFishingPhase$FishingLure`: `public final int lineIndex; public final Point hookPosition; private InventoryItem caught; public int catchTick; public InventoryItem getCatch(); public int getTicksToNextCatch();`
(bytecode) with `d = catchTick - tickCounter`:
- `getCatch()` returns `caught` only when `d < 0` (bite already happened), else null.
- lure `getTicksToNextCatch()`: `d >= 0 -> d`; `d < 0 && caught != null -> d` (negative); else `500`.
- lure `clientTick()` clears `caught` once `tickCounter - catchTick > event.fishingRod.reelWindow` (`public final int FishingRodItem.reelWindow`).
- `WaitFishingPhase.getTicksToNextCatch()` = min over lures (500 default); the wait phase ends itself after tickCounter > 4800.

=> **Public, reflection-free test:** `event.getTicksToNextCatch() < 0` means a fish is on a hook right now and still inside the reel window.

### What a click does (the normal reel path)
`WaitFishingPhase.tickMovement(float)` (bytecode):
```java
if (event.isMine() && Control.MOUSE1.isPressed()) {
    event.level.getClient().network.sendPacket(PacketFishingStatus.getReelPacket(event));
    event.reel();
}
```
`necesse.engine.network.packet.PacketFishingStatus`: `public final int secondType; public final int eventUniqueID; public final Packet extraContent;`
`public static PacketFishingStatus getReelPacket(FishingEvent);` (3-arg ctor is private). Server `processServer`: if event.getMob()==client.playerMob and type is reel -> `event.reel()` and rebroadcast.
Catch is awarded in ReelFishingPhase from `lure.getCatch()` (server side), so reeling outside the window yields nothing.

**Auto-reel snippet (same path):**
```java
for (LevelEvent le : level.entityManager.events) {          // public final LevelEventsManager events; implements Iterable<LevelEvent>
    if (le instanceof FishingEvent) {
        FishingEvent fe = (FishingEvent) le;
        if (fe.isMine() && !fe.isReeled && fe.getTicksToNextCatch() < 0) {
            level.getClient().network.sendPacket(PacketFishingStatus.getReelPacket(fe));
            fe.reel();
        }
    }
}
```
(`LevelEventsManager`: `get(int uniqueID, boolean)`, `iterator()`, `stream()`. PacketFishingStatus.processClient holds `level.entityManager.lock` (public Object) while touching events - synchronize on it if iterating off the game thread.)
Re-casting is just a normal item use with the rod (`FishingRodItem extends PlaceableItem`, `onPlace`/`canPlace`); `PlayerMob implements FishingMob` (`stopFishing()`, `isFishingSwingDone()`).

---------------------------------------------------------------------------------------------------
## (d) Sort / quick stack / loot all

Hotkeys are handled in `necesse.engine.state.MainGame` (bytecode):
```java
if (Control.LOOT_ALL.isPressedIgnoreMouseOver())       client.getContainer().lootAllControlPressed();
if (Control.SORT_INVENTORY.isPressedIgnoreMouseOver()) client.getContainer().sortInventoryControlPressed();
if (Control.QUICK_STACK.isPressedIgnoreMouseOver())    client.getContainer().quickStackControlPressed();
```
`necesse.engine.network.client.Client`: `public Container getContainer()` returns `openContainer` if non-null **else `inventoryContainer`**
(so it works with no container open); also `public Container getInventoryContainer(); public boolean hasOpenContainer(); public void closeContainer(boolean);`

### necesse.inventory.container.Container
```
public static final int DROP_ITEM_SLOT = -1, SORT_INVENTORY_SLOT = -2, QUICK_STACK_SLOT = -3, RESTOCK_SLOT = -4;
public final NetworkClient client;
public void lootAllControlPressed();          // base impl is EMPTY (only chest-like containers override)
public void sortInventoryControlPressed();    // base: sends new PacketContainerAction(-2, ContainerAction.LEFT_CLICK, 1) if local client
public void quickStackControlPressed();       // base: sends new PacketContainerAction(-3, ContainerAction.LEFT_CLICK, 1) if local client
public ContainerActionResult applyContainerAction(int slot, ContainerAction);
public void quickStackPlayerInventory();      // nearby inventories within 192 px of player -> from inv.main
public void restockPlayerInventory();         // same range, reverse direction (slot -4, no hotkey/Control exists for it)
public PlayerInventoryManager getClientInventory();
```
`applyContainerAction` (bytecode): slot -4 -> restockPlayerInventory(); -3 -> quickStackPlayerInventory(); -2 -> `getClientInventory().main.sortItems(level, player, 10, main.getSize()-1)`; each returns `new ContainerActionResult(1)`.
`necesse.engine.network.packet.PacketContainerAction`: `public PacketContainerAction(int containerSlot, ContainerAction action, int actionResult)`; fields `public final short containerSlot; public final ContainerAction action; public final int actionResult;`.
Server `processServer`: `client.getContainer().applyContainerAction(slot, action)`; if result.value != actionResult it logs and `markFullDirty()` (hence the literal `1`).
`enum necesse.inventory.container.ContainerAction { LEFT_CLICK, RIGHT_CLICK, QUICK_MOVE, QUICK_TRASH, QUICK_TRASH_ONE, QUICK_DROP, QUICK_DROP_ONE, TOGGLE_LOCKED, TAKE_ONE, QUICK_MOVE_ONE, QUICK_GET_ONE, RIGHT_CLICK_ACTION }`

**Invoke for own inventory, no container open:**
```java
Client c = player.getLevel().getClient();
c.getContainer().sortInventoryControlPressed();   // sort backpack (slots 10+), server does it and syncs back
c.getContainer().quickStackControlPressed();      // quick-stack to chests within 192 px
// restock from nearby chests (no control method exists):
c.network.sendPacket(new PacketContainerAction(Container.RESTOCK_SLOT, ContainerAction.LEFT_CLICK, 1));
```
With a chest open the container is `necesse.inventory.container.object.OEInventoryContainer`, which overrides the three methods to
`lootButton.runAndSend()`, `sortButton.runAndSend()` (sorts the CHEST), `quickStackButton.runAndSend()`.
Its public fields: `EmptyCustomAction quickStackButton, transferAll, restockButton, lootButton, sortButton; StringCustomAction renameButton; int INVENTORY_START, INVENTORY_END;`
(`necesse.inventory.container.customAction.EmptyCustomAction#runAndSend()` is public). Other overriders of lootAllControlPressed:
`container.item.ItemInventoryContainer`, `container.item.CloudItemContainer`, `container.mob.PawnbrokerContainer`, `container.mob.TraderHumanContainer`.
Loot-all without an open container is not possible (base method is empty).

---------------------------------------------------------------------------------------------------
## (e) Item info for a panel

### necesse.inventory.item.toolItem.ToolItem (extends Item, implements Enchantable<ItemEnchantment>, UpgradableItem, ...)
```
public DamageType getDamageType(InventoryItem);
public GameDamage getFlatAttackDamage(InventoryItem);          // base (upgrade tier applied)
public GameDamage getAttackDamage(InventoryItem);              // + enchantment + GND "damageMod"/"finalDamageMod"
public int   getAttackDamageValue(InventoryItem, Attacker);    // round(getAttackDamage(item).getBuffedDamage(attacker))  <- number shown in tooltip
public float getCritChance(InventoryItem, Attacker);           // 0..1
public int   getAttackRange(InventoryItem);  getFlatAttackRange(InventoryItem);
public int   getKnockback(InventoryItem, Attacker);  getFlatKnockback(InventoryItem);
public float getManaCost(InventoryItem);  getFlatManaCost(InventoryItem);
public int   getLifeSteal(InventoryItem);  getFlatLifeCost(InventoryItem);
public float getResilienceGain(InventoryItem);
public float getAttackSpeedModifier(InventoryItem, ItemAttackerMob);
public ToolItemEnchantment getEnchantment(InventoryItem);   public int getEnchantmentID(InventoryItem);   public boolean isEnchantable(InventoryItem);
public GameTooltips getEnchantmentTooltips(InventoryItem);
public final void addStatTooltips(ListGameTooltips, InventoryItem, InventoryItem, boolean, boolean, ItemAttackerMob);
```
From Item (attack timing, ms):
```
public int getAttackAnimTime(InventoryItem, ItemAttackerMob);      // round(flat * (1 / getAttackSpeedModifier))
public int getAttackCooldownTime(InventoryItem, ItemAttackerMob);
public int getFlatAttackAnimTime(InventoryItem);  getFlatAttackCooldownTime(InventoryItem);
public int getItemCooldownTime(InventoryItem, ItemAttackerMob);  public float getItemCooldownPercent(InventoryItem, PlayerMob);
public double toAttacksPerSecond(int ms);                          // 1 / (ms/1000.0), 1 decimal
public float getUpgradeTier(InventoryItem);  public int getUpgradeLevel(InventoryItem);
```
Tooltip attack speed (ToolItem.addAttackSpeedTip, bytecode) = `toAttacksPerSecond(Math.max(getAttackAnimTime(item, mob), getAttackCooldownTime(item, mob)))`.

`necesse.entity.mobs.GameDamage`: `public final DamageType type; public final float damage, armorPen, baseCritChance, playerDamageMultiplier, finalDamageMultiplier;`
`public float getBuffedDamage(Attacker); public float getBuffedCritChance(Attacker); public int getTotalDamage(Mob target, Attacker, float critModifier);`

**No weapon DPS exists in the game tooltips.** The only "dps" members are for mining tools:
`necesse.inventory.item.toolItem.ToolDamageItem`: `public int getToolDps(InventoryItem, Mob); public int getFlatToolDps(InventoryItem); public float getToolTier(InventoryItem, Mob);`.
Compute weapon DPS yourself (PlayerMob is an ItemAttackerMob and an Attacker):
```java
InventoryItem ii = player.getSelectedItem();
if (ii != null && ii.item instanceof ToolItem) {
    ToolItem t = (ToolItem) ii.item;
    int dmg = t.getAttackDamageValue(ii, player);
    float crit = t.getCritChance(ii, player);
    int ms = Math.max(t.getAttackAnimTime(ii, player), t.getAttackCooldownTime(ii, player));
    double aps = t.toAttacksPerSecond(ms);
    double dps = dmg * aps;                       // crit multiplier not looked up; ignore or add separately
    ToolItemEnchantment e = t.getEnchantment(ii); // ToolItemEnchantment.noEnchant when none
    String enchName = e.getDisplayName();         // ItemEnchantment#getDisplayName()
}
```
`necesse.inventory.enchants.ItemEnchantment`: `getDisplayName(); getLocalization(); getTooltips(); getEnchantCostMod(); public final IDData idData;`
`ToolItemEnchantment.noEnchant` is `public static final`. `Enchantable<T>`: `int getEnchantmentID(InventoryItem); T getEnchantment(InventoryItem);`

### Armor
`necesse.inventory.item.armorItem.ArmorItem`: `public ArmorItem.ArmorType armorType; public int getFlatArmorValue(InventoryItem); public int getTotalArmorValue(InventoryItem, Mob);`
`public EquipmentItemEnchant getEnchantment(InventoryItem); public ArmorModifiers getArmorModifiers(InventoryItem, Mob); public SetBonusBuff getSetBuff(InventoryItem, Mob, boolean);`
Total armor of the player (already includes everything): `Mob#getArmor()` (float), `getArmorFlat()` (int), `getArmorModifier()`, `getArmorAfterPen(float)`.
```java
int sum = 0;
for (InventorySlot s : player.getInv().equipment.iterateSelectedArmorSlots()) {
    InventoryItem a = s.getItem();
    if (a != null && a.item instanceof ArmorItem) sum += ((ArmorItem) a.item).getTotalArmorValue(a, player);
}
float total = player.getArmor();
```

---------------------------------------------------------------------------------------------------
## Not resolved / caveats
- Meaning of the boolean flags on PlayerInventoryManager.getAmount / streamInventorySlots / streamPlayerSlots not decoded.
- FishingEvent.currentPhase and WaitFishingPhase.lures / FishingLure.caught are private (reflection needed to show WHAT was hooked); `getTicksToNextCatch() < 0` is enough for auto-reel.
- FoodConsumableItem.eatFood / canEatFood exact boolean conditions only partly decoded (hunger full / food-buff-slot checks confirmed).
- String id of the mana fatigue buff and ManaPotionItem.canPlace conditions not read; use BuffRegistry.Debuffs.MANA_POT_FATIGUE.
- Crit damage multiplier for DPS not looked up.
- Predicate used by quickStackPlayerInventory to select nearby inventories (which chests qualify) not decoded; range constant is 192 px.
- Sort/quick-stack hotkey paths only send the packet (no local prediction); result arrives via server inventory sync.
