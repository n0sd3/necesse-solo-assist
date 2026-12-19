# Necesse 1.4.1: triggering the LOCAL player's actions client-side (same paths as real input)

Adds only what is missing from `inventory_automation.md` and `combat_aim.md`. Marks: **[javap]** signature copied from
`javap -p`; **[bytecode]** behaviour read from `javap -c`; **[compiled]** snippet compiled with
`javac --release 8 -cp Necesse.jar` (all snippets in this file were compiled together as one class + two patch classes).
Nothing here was run in the game. LP = level pixels (32 per tile); tile centre = `tile * 32 + 16`.

Threading: everything below is CLIENT THREAD only (call from the `Client.tick()` exit hook or `MainGame.frameTick` exit hook).
No server class references `necesse.engine.input.Control` (0 hits in `engine/network/server`), so input patches never fire on "Server Thread".

---------------------------------------------------------------------------------------------------
## 0. Where real input enters (order inside one frame) [bytecode]

`MainGame.frameTick(TickManager, GameWindow)` -> `lambda$frameTick$8`:
```
if (isRunning() && !client.isDead) {
    if (!FormTypingComponent.isCurrentlyTyping()) { ESC handling; LOOT_ALL / SORT_INVENTORY / QUICK_STACK; journal/party/settlement/map keys }
    if (player != null && player.getLevel() != null && player.getLevel() == client.levelManager.getDrawnLevel()) {
        (re-send PacketSpawnPlayer if needed)
        "playerInput" = lambda$frameTick$7:
            player.tickControls(this, tickManager.isGameTick(), camera);          // hotkeys every FRAME, movement only on game ticks
            for each unused InputEvent: player.submitInputEvent(this, event, camera);   // MOUSE1 -> tryAttack, MOUSE2 -> runClientInteract
            if (!formManager.isMouseOver() || controller without cursor) {
                if (Control.MOUSE1.isDown() && player.constantAttack)   player.tryAttack(camera);            // HOLD = re-attack every frame
                if (Control.MOUSE2.isDown() && player.constantInteract) player.runClientInteract(false, camera);
            }
    }
}
```
`Client.tick()` (20 Hz, when `!isPaused()`, player != null, `!isDead`) [bytecode]: `getContainer().tick()`, every 2000 ms
`sendMovementPacket(false)`, also when the player moved > 50 px since the last packet, and
`if (player.shouldUpdateInventoryAction()) network.sendPacket(new PacketPlayerInventoryAction(getSlot(), player))`.

`necesse.engine.input.Control` state [javap + bytecode]:
```
public boolean isDown();      // false if !WindowManager.getWindow().isFocused(); false if activateEvent == null or used; else activateEvent.state (mouse wheel: isPressed)
public boolean isPressed();   // false if activateEvent null/used; else private isPressed (true only in the frame of the press)
public boolean isReleased();  public boolean isPressedIgnoreMouseOver();  public InputEvent getEvent();
public void activate(InputEvent);   // stores the event; state==true -> isPressed=true else isReleased=true
public void reset();                // isPressed = isReleased = false (activateEvent is KEPT -> isDown stays)
public static void tickControlInputs(Input, boolean, TickManager);   // per frame: activate(matching events), else reset()
public static Control MOUSE1, MOUSE2, MOVE_UP, MOVE_DOWN, MOVE_LEFT, MOVE_RIGHT, MOVE_TO_MOUSE, SMART_MINING, ...; public static Control[] HOTBAR_SLOTS, ITEM_SETS;
```

---------------------------------------------------------------------------------------------------
## (i) Gates every automation must respect [compiled]

```java
public static boolean canAct(MainGame game, Client c, PlayerMob me) {
    if (GlobalData.getCurrentState() != game || !game.isRunning()) return false;   // State.isRunning(): false while the pause menu is up
    if (c.isPaused() || c.isDead || c.hasDisconnected() || !c.loading.isDone()) return false;
    if (me == null || me.removed() || me.getLevel() == null) return false;
    if (me.getLevel() != c.levelManager.getDrawnLevel()) return false;             // same test the game makes before reading input
    return true;
}
public static boolean inMenu(MainGame game, Client c, PlayerMob me) {
    return c.hasOpenContainer() || c.hasFocusForm() || me.isInventoryExtended() || game.showMap()
            || FormTypingComponent.isCurrentlyTyping() || me.getDraggingItem() != null;
}
```
[javap] `Client`: `public boolean isDead; public long respawnTime; public boolean isPaused(); public boolean hasOpenContainer();`
`public boolean hasFocusForm(); public Container getContainer(); public Container getInventoryContainer(); public void closeContainer(boolean);`
`public boolean canRespawn(); public long getRespawnTimeLeft(); public WorldSettings worldSettings; public final ClientLevelManager levelManager;`
`MainGame`: `public boolean showMap(); public MainGameFormManager formManager;` (`isRunning()`/`setRunning(boolean)` from `State`).
`MainGameFormManager`: `public Form inventory, toolbar, equipment, crafting, travel, death, creative; public PauseMenuForm pauseMenu; public ChatBoxForm chat; hasFocusForm(); getFocusForm(); getFocusComp();`
- `runClientAttack` and `runClientInteract(int,int,boolean)` themselves return false when `!GlobalData.getCurrentState().isRunning()` [bytecode];
  they do NOT check open containers / mouse-over-UI (that is done by the callers) -> the automation must apply `inMenu` itself.
- Other blockers inside `runClientAttack` [bytecode]: `BuffModifiers.PARALYZED`, `BuffModifiers.INTIMIDATED`, `objectUser != null && !objectUser.canAttack(slot, player)` (sitting/bed), `onCooldown`, `isItemOnCooldown(item)`, `item.canAttack(...) != null`.
- Movement keys are ignored when `PARALYZED` or `BuffModifiers.GROUNDED` [bytecode: `canMove = !paralyzed && !grounded`].

### Death / respawn [bytecode]
- Death arrives as `PacketPlayerDie.processClient` -> `ClientClient.die(int)`; `Client.isDead` true until `Client.respawn(PacketPlayerRespawn)` sets it false.
  While dead the whole input lambda is skipped and `Client.tick()` skips the player block.
- `Client.canRespawn()` = `respawnTime <= worldEntity.getTime()`.
- The death form's button (`MainGameFormManager.lambda$setup$25`): if `client.worldSettings.deathPenalty == GameDeathPenalty.HARDCORE` -> `mainGame.disconnect("Quit")`,
  else `client.network.sendPacket(new PacketPlayerRespawnRequest())` (no-arg ctor; server: `ServerClient.respawn()`), then a button cooldown.
```java
public static boolean respawn(Client c) {                       // auto-respawn, same packet as the button
    if (!c.isDead || !c.canRespawn()) return false;
    if (c.worldSettings.deathPenalty == GameDeathPenalty.HARDCORE) return false;     // necesse.engine.GameDeathPenalty
    c.network.sendPacket(new PacketPlayerRespawnRequest());
    return true;                                                // rate-limit yourself (e.g. once per second)
}
```

---------------------------------------------------------------------------------------------------
## (a) Mana potion, buff potions, "in combat"

Quick-action path is already in inventory_automation (b) (`PacketPlayerAction` + `runPlayerAction`). Missing facts:

- Mana fatigue buff string id = `"manapotionfatigue"` [bytecode: `ManaPotionItem(Item.Rarity, int)` calls `super(250, "manapotionfatigue", 30)`], `obeysBuffPotionPolicy = false`.
- `ManaPotionItem.canPlace(...)` [bytecode]: `"fullmana"` when `player.getMana() >= player.getMaxMana()`, else `PotionConsumableItem.canPlace` (fatigue -> `"buffactive"`).
- `Mob`: `public float getMana(); public int getMaxMana(); public boolean usesMana(); public boolean isManaExhausted;` `PlayerMob.usesMana()/isManaBarVisible()` [javap].
- **What USE_BUFF_POTION drinks** [bytecode `PotionConsumableItem.useBuffPotion(Level, PlayerMob, int, InventoryItem)`]:
  `canPlace(level, 0, 0, player, null, item, null) == null ? new ItemUsed(true, onPlace(level, 0, 0, player, seed, item, null)) : new ItemUsed(false, onAttemptPlace(...))`.
  `runPlayerAction` does not stop after the first use -> EVERY `PotionConsumableItem` in `inv.main` whose buff is not active is drunk in one key press
  (no whitelist: battle, speed, fishing, mining, spelunker, invisibility... all of them). `HealthPotionItem.useBuffPotion` and `ManaPotionItem.useBuffPotion`
  are overridden to `new ItemUsed(false, item)` -> never consumed by this action.
- **Is this potion's buff already active?** `PotionConsumableItem.canPlace(Level, int, int, PlayerMob, Line2D, InventoryItem, GNDItemMap)` (public String) [bytecode]:
  `"buffactive"` if `player.buffManager.hasBuff(buffType)`; `"overrideactive"` if any id in `overrideThis` is active (a greater version is running); else `null`.
  `buffType`, `overrideBuffs`, `overrideThis`, `playerBuffDuration` are **protected with no getter** - use `canPlace` (above) instead of reading them; reflection only if the buff id itself is needed.
  `onPlace` adds `new ActiveBuff(buffType, player, (float) playerBuffDuration, null)` and removes `overrideBuffs`.
- **In combat** [bytecode]: `public boolean Mob.isInCombat()` = `getTimeSinceLastCombat() < 5000`; `getTimeSinceLastCombat()` = `getTime() - lastCombatTime`;
  `public long lastCombatTime, combatStartTime; public void forceInCombat(); public long getTimeSinceStartCombat();`
  `lastCombatTime` is written in `Mob.isHit` for the TARGET and (via `lambda$isHit$16`) for the attack owner chain, and synced in the mob spawn packet.
  `Mob.isHit` runs on the client from `PacketHitMob` (see _gaps 3.4) -> `client.getPlayer().isInCombat()` is valid client-side for both dealing and taking hits.
  DoT ticks do not go through `isHit`.
```java
public static boolean wantsMana(PlayerMob me, float below) {
    return me.usesMana() && me.getMaxMana() > 0 && me.getMana() / me.getMaxMana() < below
            && !me.buffManager.hasBuff(BuffRegistry.Debuffs.MANA_POT_FATIGUE);
}   // then quickAction(me, PacketPlayerAction.PlayerAction.USE_MANA_POTION)

/** Number of buff potions in the main inventory that USE_BUFF_POTION would drink right now. */
public static int pendingBuffPotions(PlayerMob me) {
    Level level = me.getLevel();
    PlayerInventory main = me.getInv().main;
    int n = 0;
    for (int i = 0; i < main.getSize(); i++) {
        InventoryItem ii = main.getItem(i);
        if (ii == null || !(ii.item instanceof PotionConsumableItem)) continue;
        if (ii.item instanceof HealthPotionItem || ii.item instanceof ManaPotionItem) continue;
        if (((PotionConsumableItem) ii.item).canPlace(level, 0, 0, me, null, ii, null) == null) n++;
    }
    return n;
}   // if (me.isInCombat() && pendingBuffPotions(me) > 0) quickAction(me, PacketPlayerAction.PlayerAction.USE_BUFF_POTION);
```
Caveat: potions inside a PotionPouch/PotionBag are not `PotionConsumableItem` slots of `main` -> `pendingBuffPotions` undercounts them (the action still uses them).
To drink only SOME buff potions there is no packet; it would need a normal item use of that slot (`tryAttack(new PlayerInventorySlot(main, slot), x, y)`, potions are `PlaceableItem`s).

---------------------------------------------------------------------------------------------------
## (b) Inventory: sort, quick-stack, loot-all, open container

Hotkey path + `Container` constants are in inventory_automation (d). Added:

- Which chests does the no-container quick-stack hit? [bytecode `Container.quickStackPlayerInventory()`]
  `getNearbyInventories(level, player.getX(), player.getY(), 192, OEInventory::canQuickStackInventory)` then `quickStackToInventories(list, inv.main)`.
  `getNearbyInventories(Level, int x, int y, int range, Predicate<OEInventory>)`: tiles in the square around the player whose CENTRE (`tile*32+16`) is within
  `range` px (192 = 6 tiles), `level.entityManager.getObjectEntity(tx, ty) instanceof OEInventory`, predicate true, inventory not already listed.
  Restock uses `OEInventory::canRestockInventory`. `OEInventory` defaults [javap]: `canQuickStackInventory(), canRestockInventory(), canSortInventory(), canSetInventoryName(), canUseForNearbyCrafting()`.
  It runs SERVER side for the server's copy of the container (`PacketContainerAction.processServer` -> `client.getContainer().applyContainerAction`); the client only sends the packet.
- `Client.getContainer()` returns the OPEN container if any, so `c.getContainer().sortInventoryControlPressed()` sorts the CHEST when one is open.
  To always act on the player's own inventory send the packet yourself (works with or without a container open, because slots -2/-3/-4 are handled in the base
  `Container.applyContainerAction` [bytecode]):
```java
c.network.sendPacket(new PacketContainerAction(Container.SORT_INVENTORY_SLOT, ContainerAction.LEFT_CLICK, 1));   // sort backpack slots 10+
c.network.sendPacket(new PacketContainerAction(Container.QUICK_STACK_SLOT,   ContainerAction.LEFT_CLICK, 1));   // quick-stack to chests within 192 px
c.network.sendPacket(new PacketContainerAction(Container.RESTOCK_SLOT,       ContainerAction.LEFT_CLICK, 1));   // restock from chests within 192 px
```
- **Open chest** = `necesse.inventory.container.object.OEInventoryContainer` [javap]:
  `public EmptyCustomAction quickStackButton, transferAll, restockButton, lootButton, sortButton; public StringCustomAction renameButton;`
  `public final OEInventory oeInventory; public final ObjectEntity objectEntity; public int INVENTORY_START, INVENTORY_END; getOEInventory(); getOEInventoryRange();`
  Action bodies (anonymous `OEInventoryContainer$1..6`) [bytecode]:
  quickStack: `if (oeInventory.canQuickStackInventory()) quickStackToInventories([getOEInventoryRange()], player.getInv().main)`;
  transferAll: every unlocked player inventory slot -> `transferToSlots(slot, INVENTORY_START, INVENTORY_END, ...)` (dump everything into the chest);
  restock: `restockFromInventories([range], inv.main)`; loot: every unlocked chest slot -> `transferToSlots(slot, [hotbar range, inventory range], ...)`;
  sort: `if (canSortInventory()) inventory.sortItems(level, player, start, end)`.
  `EmptyCustomAction.runAndSend()` (public) runs locally and sends `new PacketContainerCustomAction(Container, int actionID, Packet content)` (fields `containerUniqueSeed, actionID, actionContent`).
  Custom action ids are private to `ContainerCustomAction` -> always go through the public button fields.
```java
public static boolean lootAllOpenChest(Client c) {
    if (!c.hasOpenContainer()) return false;
    Container open = c.getContainer();
    if (!(open instanceof OEInventoryContainer)) return false;      // also true for subclasses (fueled/processing containers)
    ((OEInventoryContainer) open).lootButton.runAndSend();
    return true;
}
public static boolean quickStackIntoOpenChest(Client c) {
    if (!c.hasOpenContainer()) return false;
    Container open = c.getContainer();
    if (!(open instanceof OEInventoryContainer)) return false;
    OEInventoryContainer oe = (OEInventoryContainer) open;
    if (!oe.oeInventory.canQuickStackInventory()) return false;
    oe.quickStackButton.runAndSend();
    return true;
}
```
- Detecting "a container just opened": poll `c.hasOpenContainer()` edge in the tick hook (the private `Client.openContainer(Container, boolean, boolean)` is the setter;
  `Container.form` (public `ContainerComponent<?>`) is its UI). Type test with `instanceof` (`OEInventoryContainer`, `container.item.ItemInventoryContainer`,
  `container.mob.*`, `SettlementContainer`, `AdventurePartyConfigContainer`, `AdventureJournalContainer`).
- Close: `c.closeContainer(true)` (sends `new PacketCloseContainer()`, calls `onClose()`, resets focus form) [bytecode].
- Opening a chest programmatically = object interact, see (h).
- Moving one stack between slots without UI: `PlayerMob.swapToItem(Item, boolean)` shows the pattern [bytecode]:
  `network.sendPacket(new PacketSwapInventorySlots(player, slotA, slotB)); player.getInv().main.swapItems(slotA, slotB);`
  ([javap] `PacketSwapInventorySlots(PlayerMob, int, int)`, `Inventory.swapItems(int, int)`; main inventory only).
  `public boolean PlayerMob.swapToItem(Item item, boolean)`: selects the hotbar slot holding `item`, or swaps it from the backpack into the selected/free hotbar slot
  (2nd arg true = allow creative spawn; pass false).

---------------------------------------------------------------------------------------------------
## (c) Starting / holding / stopping an attack

Full click chain is in combat_aim section 0. `public boolean PlayerMob.tryAttack(PlayerInventorySlot, int x, int y)` -> `runClientAttack(slot, x, y)`;
`public void tryAttack(int x, int y)` uses `getSelectedItemSlot()` (the DRAGGED item if the cursor holds one - prefer the explicit slot).
`runClientAttack` does everything: cooldown/handler checks, `attackSlot`, `attackDir`, `constantAttack = item.getConstantUse(item)`, `canAttack`, smart mining,
seed (`Item.getRandomAttackSeed(GameRandom.globalRandom)`), `setupAttackMapContent`, local `runItemAttack` and `PacketPlayerAttack`, plus hunger usage
(`useHunger(item.getHungerUsage(item, player) * attacksHungerModifier, false)` when `playerHunger()`). Returns true only when an attack really started.
```java
public static boolean readyToAttack(PlayerMob me) {
    return !me.isAttacking && !me.onCooldown && me.getAttackHandler() == null;      // Mob.isAttacking / onCooldown public fields; ItemAttackerMob.getAttackHandler()
}
public static boolean attackAt(PlayerMob me, int levelX, int levelY) {
    PlayerInventorySlot slot = new PlayerInventorySlot(me.getInv().main, me.getSelectedSlot());
    return me.tryAttack(slot, levelX, levelY);
}
```
- **Holding** (simple weapons: swords, spears, bows, guns, staffs, throwables): call `attackAt` every tick/frame; it returns false while `isAttacking`/`onCooldown`
  and true again as soon as the item is ready. This is exactly what the game does while MOUSE1 is down (`tryAttack(camera)` every frame). Multi-hit swing
  continuation (`canAnimAttackAgain(item) && getNextAnimAttackCooldown() <= 0`) is handled inside `runClientAttack` when it is called while `isAttacking`.
  **Stopping** = stop calling; set `me.constantAttack = false` so a real held mouse button does not continue it.
- **Attack-handler items** (charged/continuous: greatbows, greatswords, beams, and ALL pickaxes/axes/shovels, see (e)) [bytecode `PlayerMob.tickMovement(float)`]:
  `if (attackHandler != null && isClient() && !(attackHandler.isFromInteract() ? Control.MOUSE2 : Control.MOUSE1).isDown()) attackHandler.clientEndAttack();`
  -> a handler started by automation is ended on the very next movement tick because the physical button is not down.
  `public final void AttackHandler.clientEndAttack()` = send `PacketPlayerAttackHandler.clientEnd()` + `attackerMob.endAttackHandler(true)`.
  The handler's aim is read through `getNextClientLevelPos` / `getNextClientAngle` (combat_aim (a)) - never from the x,y passed to the first attack.
  Options: (1) accept one action per call (tools: one hit per call, see (e); charged weapons: released immediately = weakest shot);
  (2) make the game believe MOUSE1 is held with the `Control.isDown()` exit patch of (g) (`c == Control.MOUSE1`) AND redirect the aim with the handler
  patches (`MousePositionAttackHandler.getNextClientLevelPos`, `MouseAngleAttackHandler.getNextClientAngle` already patched in this project;
  `PlaceItemAttackHandler.getNextClientLevelPos` for tools). With a faked MOUSE1 the game's own hold loop (`tryAttack(camera)`, real mouse position) also runs
  for `constantAttack` items unless the cursor is over a form -> keep the `runClientAttack` argument patch active to redirect it.
  Faking `isDown` does NOT fake `isPressed`, so it does not trigger UI clicks or the fishing reel.
```java
public static void stopAttack(PlayerMob me) {
    me.constantAttack = false;
    if (me.getAttackHandler() != null) me.getAttackHandler().clientEndAttack();
}
```
- Server-only: `PacketPlayerStopAttack(int slot)` / `doAndSendStopAttackAttacker(boolean)` go server -> client; the client never sends a "stop" for plain attacks.
- `ItemAttackerMob` extras [javap]: `public boolean isItemOnCooldown(Item); public ItemCooldown getItemCooldown(Item); public long getNextAnimAttackCooldown();`
  `public boolean canAnimAttackAgain(InventoryItem); public void forceEndAttack(); public void stopAttack(); public void endAttackHandler(boolean);`
  `Mob`: `public long getNextAttackCooldown(); public boolean canAttack(); public void forceStopAttack(); AttackAnimMob.getAttackAnimProgress()`.

---------------------------------------------------------------------------------------------------
## (d) Fishing: cast -> wait -> reel -> recast

`necesse.inventory.item.placeableItem.fishingRodItem.FishingRodItem extends PlaceableItem` [javap]:
`public final int poleWidth, poleHeight, fishingPower, hookSpeed, lineLength, reelWindow, precision, lineCount;`
- Cast = a normal attack with the rod: `PlaceableItem.canAttack` returns null for players ("" for non-players); `PlaceableItem.onAttack` -> `canPlace` -> `onPlace` [bytecode].
- `FishingRodItem.canPlace(...)` is `return null` - **no validation at all** (no water check, no bait check, no range check).
- `FishingRodItem.onPlace` [bytecode]: only `if (level.isServer())`: `BaitItem bait = (BaitItem) player.getInv().main.removeItem(level, player, Item.Type.BAIT, "fishingbait");`
  (null when no bait - fishing still starts), `level.entityManager.events.add(new FishingEvent(player, x, y, this, bait, 1f))`. The client only plays the swing sound;
  the `FishingEvent` reaches the client as a level event (then `isMine()` becomes true in `init()`).
- `FishingEvent(FishingMob, int x, int y, FishingRodItem, BaitItem, float)` clamps the target to `rod.lineLength` px from the mob [bytecode]. Hook positions are spread
  around it (`precision`, seeded). Catch roll: `new FishingSpot(level.getLevelTile(hookTileX, hookTileY), rod, bait)` -> `fishingMob.getFishingLootTable(spot).getRandomItem(spot, random)`;
  where the "must be water" rule lives was NOT found (not in `FishingEvent`, the phases, or `Biome.getFishingLootTable`) -> always aim at a liquid tile yourself:
  `public boolean Level.isLiquidTile(int tileX, int tileY)` (also `inLiquid(int x, int y)` in LP, `isShore(int, int)`).
- Bait count (same call the rod uses, `getAvailableBait` is protected): `inv.main.getAmount(level, player, Item.Type.BAIT, "fishingbait")` [javap `Inventory.getAmount(Level, PlayerMob, Item.Type, String)`].
- `getConstantUse` = false; controller aim = player pos + dir * `lineLength`.
- While fishing the player is in an attack animation: `PlayerMob.isFishingSwingDone()` = `!isAttacking` after refreshing anim progress; `stopFishing()` = `stopAttack()`;
  every phase end calls `fishingMob.stopFishing()` and the reel phase `giveBaitBack()` if nothing was caught [bytecode]. The event ends by itself after 4800 wait ticks.
```java
public static FishingEvent myFishingEvent(Level level) {
    for (LevelEvent le : level.entityManager.events)
        if (le instanceof FishingEvent && ((FishingEvent) le).isMine() && !le.isOver()) return (FishingEvent) le;
    return null;
}
public static boolean hasBait(PlayerMob me) {
    return me.getInv().main.getAmount(me.getLevel(), me, Item.Type.BAIT, "fishingbait") > 0;
}
public static Point findWater(PlayerMob me, FishingRodItem rod) {          // nearest liquid tile centre within the line length
    Level level = me.getLevel();
    int r = rod.lineLength / 32;
    Point best = null; double bestD = Double.MAX_VALUE;
    for (int ty = me.getTileY() - r; ty <= me.getTileY() + r; ty++)
        for (int tx = me.getTileX() - r; tx <= me.getTileX() + r; tx++) {
            if (!level.isLiquidTile(tx, ty)) continue;
            int px = tx * 32 + 16, py = ty * 32 + 16;
            double d = me.getDistance(px, py);
            if (d < 48 || d > rod.lineLength) continue;
            if (d < bestD) { bestD = d; best = new Point(px, py); }
        }
    return best;
}
public static boolean castRod(PlayerMob me) {
    InventoryItem held = me.getSelectedHotbarItem();
    if (held == null || !(held.item instanceof FishingRodItem)) return false;
    if (myFishingEvent(me.getLevel()) != null || !readyToAttack(me) || !me.isFishingSwingDone()) return false;
    Point w = findWater(me, (FishingRodItem) held.item);
    return w != null && attackAt(me, w.x, w.y);
}
```
Loop: `myFishingEvent == null` -> `castRod` (then wait >= ~1 s before trying again: the event arrives from the server a few ticks later, otherwise a second cast
would consume another bait) -> existing auto-reel (`getTicksToNextCatch() < 0` -> `PacketFishingStatus.getReelPacket` + `reel()`) -> event over -> recast.
A better aim than "nearest water" (all `lineCount` hooks in water) is a tile whose neighbours are liquid too. Stop when the inventory is full
(`inv.main.canAddItem(level, player, item, "itempickup")`-style checks) or when the player moves/gets hit (`isInCombat()`).

---------------------------------------------------------------------------------------------------
## (e) Mining / chopping

`necesse.inventory.item.toolItem.ToolDamageItem extends ToolItem` (pickaxes, axes, shovels) [javap]:
```
public ToolType getToolType();  public ToolType getToolType(InventoryItem);          // enum ToolType { UNBREAKABLE, NONE, ALL, AXE, PICKAXE, SHOVEL }
public float getToolTier(InventoryItem, Mob);   public int getToolDps(InventoryItem, Mob);   public int getFlatToolDps(InventoryItem);
public float getToolDamagePerHit(InventoryItem, ItemAttackerMob);   public int getToolHitDamage(InventoryItem, int, ItemAttackerMob);
public int getMiningRange(InventoryItem, ItemAttackerMob);  public int getAddedRange(InventoryItem);  public float getMiningSpeedModifier(InventoryItem, Mob);
public boolean isTileInRange(Level, int tileX, int tileY, ItemAttackerMob, Line2D, InventoryItem);
public boolean canDamageTile(Level, int layerID, int tileX, int tileY, ItemAttackerMob, InventoryItem);   // base: return true
public boolean canSmartMineTile(Level, int tileX, int tileY, PlayerMob, InventoryItem);
public TileDamageOption getTileDamageOption(Level, int levelX, int levelY, PlayerMob, Line2D, InventoryItem, boolean);   // null = nothing hittable there
public Mob getMobHitOption(Level, int, int, PlayerMob, Line2D, InventoryItem);
public ToolDamageItem.SmartMineTarget getFirstSmartHitTile(Level, PlayerMob, InventoryItem, int levelX, int levelY);
public int getAttackHandlerDamageCooldown(InventoryItem, ItemAttackerMob);         // ToolItem.getAttackAnimTime / getAnimAttacks = ms between hits while held
```
`ToolDamageItem.SmartMineTarget extends java.awt.Point` (x,y = TILE coords): `public Level level; public boolean isObject; public int priorityObjectLayerID; public TileDamageOption tileDamageOption;`
`TileDamageOption`: `public final int layerID, tileX, tileY;`  `GameObject`: `public ToolType toolType; public int objectHealth; public float toolTier; public boolean isOre, isRock, isTree, isGrass, isWall, isSolid; boolean shouldSnapSmartMining(Level, int, int)`.

Rules [bytecode]:
- **Type**: `ToolType.canDealDamageTo(ToolType objType)` = `objType != UNBREAKABLE && (this == objType || this == ALL || objType == ALL)`.
- **Tier** (`DamagedObjectEntity.doObjectDamage`): damage is forced to 0 when `(!object.canPlaceOnProtectedLevels && level.isProtected(tileX, tileY))` or
  `(toolTier != -1f && object.toolTier > toolTier)`. So: can damage <=> `tool.getToolTier(item, player) >= object.toolTier` (or tier -1). Objects with
  `toolType == UNBREAKABLE` or id 0 take nothing. Current damage: `level.entityManager.getDamagedObjectEntity(tx, ty)` -> `getObjectDamage(layerID)` vs `object.objectHealth`.
- **Reach**: `getMiningRange` = `(int) ((3.5f + getAddedRange(item) + buffManager.getModifier(BuffModifiers.MINING_RANGE)) * 32)` px;
  `isTileInRange` = distance from the player's position point (or closest point on the movement line) to the tile CENTRE <= that range (+32 px tolerance on the server).
- **How a click mines**: `ToolDamageItem.onAttack` for a player with `animAttack == 0` does NOT hit directly: it calls
  `attacker.startAttackHandler(new ToolDamageItemAttackHandler(player, slot, x, y, seed, this, mapContent))`; the handler's constructor runs `runInitialPlace(mapContent)`
  = the FIRST hit, at the tile chosen by `runClientAttack` (x,y, or the smart-mining tile). While the handler lives, `PlaceItemAttackHandler.onUpdate()` re-reads
  `public Point PlaceItemAttackHandler.getNextClientLevelPos(PlayerMob, GameCamera)` (mouse LP, or controller aim) and hits again every `getPlaceCooldown()` ms
  (= `getAttackHandlerDamageCooldown`), sending `sendClientUpdatePacket`. It is ended by `tickMovement` when MOUSE1 is not down (see (c)).
  => **One `attackAt(tileCentre)` = exactly one tool hit on that tile**, then the handler is closed by the game. Repeat whenever `readyToAttack(me)`.
  Faster "held" mining needs the MOUSE1 fake of (g) + an exit patch on `PlaceItemAttackHandler.getNextClientLevelPos` returning the target tile centre [compiled below].
- **Smart mining exists**: `necesse.engine.Settings.smartMining` (public static boolean, toggled by `Control.SMART_MINING`, saved with `Settings.saveClientSettings()`).
  When on (or controller without cursor), `runClientAttack` and `ToolDamageItemAttackHandler.placeItem` replace the aim with
  `getFirstSmartHitTile(level, player, item, x, y)` (first hittable tile from the player towards x,y; `canSmartMineTile` requires SHOVEL/ALL or `object.shouldSnapSmartMining`).
  For automation that names an exact tile, smart mining may pick a NEARER tile on the line - either turn it off while automating or aim so the target is the first hit.
```java
public static boolean canToolDamage(PlayerMob me, InventoryItem held, int tileX, int tileY) {
    if (held == null || !(held.item instanceof ToolDamageItem)) return false;
    ToolDamageItem tool = (ToolDamageItem) held.item;
    Level level = me.getLevel();
    GameObject obj = level.getObject(tileX, tileY);
    if (obj == null || obj.getID() == 0) return false;
    if (!tool.getToolType().canDealDamageTo(obj.toolType)) return false;
    float tier = tool.getToolTier(held, me);
    if (tier != -1f && obj.toolTier > tier) return false;
    if (level.isProtected(tileX, tileY)) return false;
    return tool.isTileInRange(level, tileX, tileY, me, null, held);
}
public static boolean hitTile(PlayerMob me, int tileX, int tileY) {
    return readyToAttack(me) && attackAt(me, tileX * 32 + 16, tileY * 32 + 16);
}

@ModMethodPatch(target = PlaceItemAttackHandler.class, name = "getNextClientLevelPos", arguments = {PlayerMob.class, GameCamera.class})
public class ToolPosPatch {                                   // also used by placeable-item handlers (torches, blocks): only force while auto-mining
    @Advice.OnMethodExit
    public static void onExit(@Advice.Argument(0) PlayerMob player, @Advice.Return(readOnly = false) Point ret) {
        ret = soloassist.Automation.toolTarget(player, ret);   // public static Point toolTarget(PlayerMob, Point): forced LP point or ret
    }
}
```
Tile damage (shovel/ground) goes through the same handler with `TileDamageOption.layerID` = tile layer; trees are objects with `toolType == AXE` (`isTree`).

---------------------------------------------------------------------------------------------------
## (f) Hotbar slot + ranking weapons

- `public void PlayerMob.setSelectedSlot(int)` [bytecode]: throws `IllegalArgumentException("Slot must be in range [0 - 9]")`; if the value changes sets the private
  `inventoryActionUpdate = true`; `Client.tick()` then sends `new PacketPlayerInventoryAction(client.getSlot(), player)` (fields `slot, selectedSlot, inventoryExtended,
  creativeMenuExtended`) on the next game tick. **So `me.setSelectedSlot(n)` alone is the complete path** (it is what `Control.HOTBAR_SLOTS[i]`, NEXT/PREV_HOTBAR do).
  The same flag/packet covers `setInventoryExtended(boolean)`.
- `public boolean hotbarLocked` is a UI preference (sent in the movement packet); `setSelectedSlot` does not check it [bytecode] - respect it yourself.
- Do not switch while `isAttacking` or with an active attack handler: `AttackHandler.tickUpdate` ends the handler when `slot.isStillValid(mob, item)` fails, and
  `runClientAttack` keeps using `attackSlot` for multi-hit continuation.
- Item sets: `inv.equipment.setSelectedSet(i)` + `client.sendMovementPacket(false)` (what `Control.ITEM_SETS[i]` does).
```java
public static void selectHotbar(PlayerMob me, int slot) {
    if (slot < 0 || slot > 9 || me.hotbarLocked || me.isAttacking || me.getAttackHandler() != null) return;
    me.setSelectedSlot(slot);
}
```
- Weapon stats are in inventory_automation (e) and combat_aim (c). Added [javap]: `ToolItem.getDamageType(InventoryItem)` returns
  `necesse.entity.mobs.gameDamageType.DamageType`; compare by identity with `necesse.engine.registries.DamageTypeRegistry.NORMAL / TRUE / MELEE / RANGED / MAGIC / SUMMON`
  (public static fields). Class tests: `ProjectileToolItem` (bows/guns/magic/throw), `SwordToolItem`, `SpearToolItem`, `GlaiveToolItem`, `SummonToolItem`,
  `ToolDamageItem` (tools - exclude from weapon ranking).
```java
public static double weaponDps(PlayerMob me, InventoryItem ii) {
    if (ii == null || !(ii.item instanceof ToolItem) || ii.item instanceof ToolDamageItem) return 0;
    ToolItem t = (ToolItem) ii.item;
    int dmg = t.getAttackDamageValue(ii, me);
    int ms = Math.max(t.getAttackAnimTime(ii, me), t.getAttackCooldownTime(ii, me));
    return ms <= 0 ? 0 : dmg * 1000.0 / ms * (1.0 + t.getCritChance(ii, me));      // crit counted as +100 % (real multiplier not looked up)
}
public static int bestWeaponSlot(PlayerMob me) {
    PlayerInventory main = me.getInv().main;
    int best = -1; double bestDps = 0;
    for (int i = 0; i <= 9; i++) { double d = weaponDps(me, main.getItem(i)); if (d > bestDps) { bestDps = d; best = i; } }
    return best;
}
```
Range for "which weapon reaches this target": `ToolItem.getAttackRange(ii)` (LP); mana weapons: `getManaCost(ii)` vs `me.getMana()`; ammo:
`PlayerMob.getAvailableArrows(String) / getAvailableBullets(String)` [javap] (purpose string not traced). Summon weapons report damage per minion, and
multi-projectile weapons are under-ranked by this formula.

---------------------------------------------------------------------------------------------------
## (g) Moving the player

### How movement input is read [bytecode `PlayerMob.tickControls(MainGame, boolean isGameTick, GameCamera)`, tail]
Only when `isGameTick` (20 Hz):
```
if (ai != defaultAI) { no MOVE input -> return;  any MOVE input -> ai = defaultAI }      // dev-only "AI drives the player" switch
canMove = !PARALYZED && !GROUNDED
oldX = moveX; oldY = moveY; oldDir = getDir();
moveX = 0; moveY = 0;                                   // public float Mob.moveX, moveY
if (canMove) { controller stick (>= 0.7 -> moveX/moveY = stick, snapMovementAngle()) }
if (canMove && Control.MOVE_TO_MOUSE.isDown()) { moveX/moveY towards the mouse if |delta| > 4 px; snapMovementAngle() }
if (canMove && Control.MOVE_LEFT.isDown())  moveX = -1   (RIGHT -> +1, UP -> moveY = -1, DOWN -> +1)
     // with the private firstPress flag: when standing still and pressing a direction the player is not facing, the first tick may only turn (setDir)
if (BuffModifiers.CONFUSED) { moveX = -moveX; moveY = -moveY }
if (isRiding() && mount != null) { mount.setDir / setPos(x, y, true); mount.moveX = moveX; mount.moveY = moveY }
if (oldX != moveX || oldY != moveY || oldDir != getDir()) getLevel().getClient().sendMovementPacket(false);
```
`Mob.tickMovement` then accelerates from `moveX/moveY`. Several hotkey branches earlier in the method `return` before this block (potion/food/torch/ability keys),
so on those frames movement is simply left unchanged.

### Authority [bytecode]
- `public void Client.sendMovementPacket(boolean isDirect)` -> `new PacketPlayerMovement(client, clientClient, isDirect)`: carries `x, y, dx, dy` and
  (`setupPlayerMovementPacket`) dir, selected item set, `moveX`, `moveY`, `autoOpenDoors`, `hotbarLocked`, active abilities.
- Server `PacketPlayerMovement.processServer`: `d = playerMob.allowServerMovement(server, client, x, y, dx, dy)`; `d <= 0` -> `applyPlayerMovementPacket` and relay;
  else logs "moved wrongly, snapping back" and sends the server position back.
  `allowServerMovement` returns a large negative number (= always accept) when `worldSettings.creativeMode`, when admin with cheats, or when
  `!Settings.strictServerAuthority`; otherwise it compares against `Server.clientMoveTolerance`.
  => **the client is authoritative for its own position** unless strict server authority is on (`Client.hasStrictServerAuthority()`). Still: only feed
  `moveX/moveY` - never write `x/y` directly (teleport buffer checks, collision, door opening all hang off real movement).
- `PlayerMob.tickCurrentMovement(float)` is a no-op for players except `GlobalData.isDevMode() && ai != defaultAI` -> `Mob.setMovement(MobMovement)` /
  `MobMovementLevelPos` etc. do NOT move the local player in a normal game. Do not use them.

### Cleanest injection: make the game see held movement keys [compiled]
Exit advice on `necesse.engine.input.Control#isDown()` (declared in `Control`, no args, public boolean). The game's own block above then does everything
(direction, facing, CONFUSED, mount, exactly one movement packet per change). Costs a few reference compares per call.
```java
@ModMethodPatch(target = Control.class, name = "isDown", arguments = {})
public class ControlDownPatch {
    @Advice.OnMethodExit
    public static void onExit(@Advice.This Control control, @Advice.Return(readOnly = false) boolean ret) {
        ret = soloassist.Automation.controlDown(control, ret);
    }
}
// in soloassist.Automation (public final class):
public static volatile int wantX, wantY;          // -1 / 0 / 1, set by the walking automation each tick, zeroed when it stops
public static boolean controlDown(Control c, boolean real) {
    try {
        if (real) return true;                    // real keys always win
        int x = wantX, y = wantY;
        if (x == 0 && y == 0) return false;
        if (c == Control.MOVE_LEFT) return x < 0;
        if (c == Control.MOVE_RIGHT) return x > 0;
        if (c == Control.MOVE_UP) return y < 0;
        if (c == Control.MOVE_DOWN) return y > 0;
    } catch (Throwable t) { wantX = 0; wantY = 0; }
    return real;
}
public static void steerTowards(PlayerMob me, int levelX, int levelY) {
    float dx = levelX - me.x, dy = levelY - me.y;
    wantX = Math.abs(dx) <= 6 ? 0 : (dx < 0 ? -1 : 1);
    wantY = Math.abs(dy) <= 6 ? 0 : (dy < 0 ? -1 : 1);
}
```
Notes: (1) ALWAYS zero `wantX/wantY` when the automation is off, the gates of (i) fail, a menu opens or a real MOVE key is down - otherwise the player keeps
walking (the real `isDown` also returns false when the window is unfocused; the patched one would not). (2) Only 8 directions. (3) The same hook can hold
`Control.MOUSE1` for attack handlers (c)/(e) - guard that branch separately. (4) `Control.isDown` is also used by UI code; only the listed controls are overridden.
Alternative without a new patch on `Control`: exit advice on `PlayerMob.tickControls` writing `player.moveX/moveY` + `client.sendMovementPacket(false)` when it differs
from what the method left - works, but the method itself resets them to 0 and sends a "stopped" packet first every game tick (two packets per tick, wrong facing).

### Pathfinding helpers (usable on the client level, synchronous, caller's thread) [javap]
`necesse.entity.mobs.ai.path.TilePathfinding extends necesse.engine.util.pathfinding.Pathfinding<java.awt.Point>` (A* over tiles):
```
public static PathResult<Point, TilePathfinding> findPath(TickManager, Mob, int targetTileX, int targetTileY, PathOptions, BiPredicate<Point, Point> isAtTarget, int maxIterations);
public static PathResult<Point, TilePathfinding> findPath(TickManager, Level, Mob, int, int, PathOptions, BiPredicate<Point, Point>, int);
public TilePathfinding(TickManager, Level, Mob, BiPredicate<Point, Point>, PathOptions[, PathDoorOption]);     // 5-arg uses mob.getPathDoorOption()
public PathResult<Point, TilePathfinding> findPath(int targetTileX, int targetTileY, int maxIterations);       // start = findClosestTile() of the mob
public static BiPredicate<Point, Point> isAtOrAdjacentObject(Level, int tileX, int tileY);                     // "stand next to this chest/ore"
public static ArrayList<FinalPathPoint> reducePathPoints(TilePathfinding, LinkedList<Pathfinding<Point>.Node>); // straight-line reduced waypoints (tile coords)
public boolean canMoveLine(CollisionFilter, int, int, int, int);   public static boolean isResultWithin(PathResult<Point, TilePathfinding>, int, int, int);
```
`PathOptions`: `public PathOptions(); public PathOptions(TilePathfinding.NodePriority);` (enum `HEURISTIC_TILE_COST, HEURISTIC_COST, PATH_TILE_COST, PATH_COST, TOTAL_COST`),
overridable `canPassTile(...)`, `getTileCost(Level, Mob, PathDoorOption, int, int)`, `canMoveLine(...)`.
`necesse.engine.util.pathfinding.PathResult<T, C>`: `public final C finder; public final T start, target; public final LinkedList<Pathfinding<T>.Node> path;`
`public final boolean foundTarget; public final int iterations, maxIterations; public final long nsTaken; T getLastPathResult();`
`Pathfinding.Node`: `public final T item; public Node cameFrom; public double heuristicCost, nodeCost, pathCost;`
`FinalPathPoint extends Point` (tile coords) `{ Supplier<Boolean> checkValid; boolean checkValid(); }`  `FinalPath(ArrayList<FinalPathPoint>)`: `getFirst(), removeFirst(), size(), getFullLength()`.
`PlayerMob.getPathDoorOption()` exists (door handling for the player; with `autoOpenDoors` the player opens doors by walking into them).
Cost: bounded by `maxIterations` (the result reports `iterations` and `nsTaken`); it reads level collision data -> run it on the client thread, not every tick
(recompute on arrival at a waypoint, when stuck for ~1 s, or when the target changes). Tick manager: `client.tickManager()`.
Also `public boolean Mob.estimateCanMoveTo(int, int, boolean)` and `PathDoorOption.canMoveToTile(int, int, int, int, boolean)` (region-level reachability, cached).
```java
public static ArrayList<FinalPathPoint> pathTo(Client c, PlayerMob me, int tileX, int tileY, boolean adjacentIsEnough) {
    BiPredicate<Point, Point> at = adjacentIsEnough ? TilePathfinding.isAtOrAdjacentObject(me.getLevel(), tileX, tileY) : null;
    PathResult<Point, TilePathfinding> res = TilePathfinding.findPath(c.tickManager(), me, tileX, tileY, new PathOptions(), at, 2000);
    if (res == null || !res.foundTarget) return null;
    return TilePathfinding.reducePathPoints(res.finder, res.path);
}   // follow: steerTowards(me, wp.x * 32 + 16, wp.y * 32 + 16); drop the waypoint when within ~10 px; wantX = wantY = 0 at the end
```
(`null` for `isAtTarget` was compiled but its runtime handling was not traced - pass an explicit `(a, b) -> a.equals(b)`-style predicate from a non-advice class to be safe.)

---------------------------------------------------------------------------------------------------
## (h) Picking up items, interacting with objects

### Pickup is automatic and SERVER driven [bytecode `PickupEntity.serverTick`, `ItemPickupEntity`]
- No client action/packet picks an item up. The server pickup entity looks for a target client: `!isOnPickupCooldown()` (`pickupCooldown` = 500 ms after spawn,
  per-auth cooldowns in `authPickupCooldown`), same level, squared distance < `getTargetRange(client)`^2, `isValidTarget(client)`; then it flies to the player and
  `collidesWith(client)` (`getCollision()` 16x16 box vs `playerMob.getCollision()`) -> `collidedWith` -> `onPickup(ServerClient)`.
- Range: `public float PickupEntity.targetRange` = 60 px; `ItemPickupEntity.getTargetRange` adds `buffManager.getModifier(BuffModifiers.ITEM_PICKUP_RANGE) * 32`.
- `ItemPickupEntity.isValidTarget`: own death drop whose original slot is free -> true; else `player.getInv().canAddItem(item, false, "itempickup") > 0`
  -> **a full inventory means the item is never attracted**. `public int PlayerInventoryManager.canAddItem(InventoryItem, boolean, String)` works on the client copy too.
- So "auto loot" = walk within ~60 px of the drop: iterate `level.entityManager.pickups` (`PickupEntity`: `x, y, removed(), getTarget(), spawnTime`;
  `ItemPickupEntity`: `public InventoryItem item; public boolean droppedByPlayer; public long playerDeathAuth; getAvailableAmount()`), then (g).
```java
public static ItemPickupEntity nearestLoot(PlayerMob me, float maxDist) {
    ItemPickupEntity best = null; float bestD = maxDist;
    for (PickupEntity p : me.getLevel().entityManager.pickups) {
        if (!(p instanceof ItemPickupEntity) || p.removed()) continue;
        float d = me.getDistance(p.x, p.y);
        if (d < bestD) { bestD = d; best = (ItemPickupEntity) p; }
    }
    return best;
}
```
Skip `droppedByPlayer` items (the player just threw them away) unless wanted.

### Interact with an object at a tile [bytecode `PlayerMob.runClientInteract(int x, int y, boolean)`]
Order inside the right-click path: active non-interact attack handler -> `onMouseInteracted`; `onCooldown` -> false; held `ItemInteractAction` item vs mobs under the
point; **mob interact** (`mob.getSelectBox().contains(x, y) && mob.inInteractRange(player) && mob.canInteract(player)` -> `new PacketPlayerMobInteract(client.getSlot(), mob.getUniqueID())`;
`Mob.inInteractRange` = within 75 px of `getInteractPos()`); held item that overrides object interact; then **object interact**:
```
LevelObject lo = GameUtils.getInteractObjectHit(level, x, y, 0, o -> o.isInInteractRange(player) && (isRepairableFurniture(o) || o.canInteract(player)), null);
ObjectInteractEvent e = new ObjectInteractEvent(lo.level, lo.tileX, lo.tileY, player); GameEvents.triggerEvent(e);
if (!e.isPrevented()) { lo.interact(player); network.sendPacket(new PacketObjectInteract(level, client.getSlot(), lo.tileX, lo.tileY)); constantInteract = false; return true; }
```
[javap] `PacketObjectInteract(Level, int slot, int tileX, int tileY)`; `LevelObject`: `public final GameObject object; public final Level level; public final int layerID, tileX, tileY;`
`boolean canInteract(PlayerMob); boolean isInInteractRange(PlayerMob); void interact(PlayerMob); String getInteractTip(PlayerMob, boolean);` `Level.getLevelObject(int, int)`.
`GameObject.getInteractRange(Level, int, int)` base = 100 px (distance to the object's multi-tile area); base `canInteract` = false (chests, doors, stations override).
Server `PacketObjectInteract.processServer` checks slot, level hash and `levelObject.canInteract(playerMob)` (no range check seen), fires the event, calls `interact`;
a chest then answers with `PacketOpenContainer` -> `Client.hasOpenContainer()` becomes true a few ticks later.
```java
public static boolean interactObject(PlayerMob me, int tileX, int tileY) {          // same path as the right click (a mob standing on the tile wins)
    LevelObject lo = me.getLevel().getLevelObject(tileX, tileY);
    if (lo == null || !lo.canInteract(me) || !lo.isInInteractRange(me)) return false;
    return me.runClientInteract(tileX * 32 + 16, tileY * 32 + 16, false);
}
public static void interactObjectDirect(Client c, PlayerMob me, LevelObject lo) {   // object only, skips mobs/items/handlers (and the ObjectInteractEvent)
    lo.interact(me);
    c.network.sendPacket(new PacketObjectInteract(me.getLevel(), c.getSlot(), lo.tileX, lo.tileY));
}
```
Doors do not need interaction while walking: `public boolean PlayerMob.autoOpenDoors` (sent in the movement packet).

---------------------------------------------------------------------------------------------------
## New patch targets introduced here (each must be added to `Agent.PATCHES`)
| Purpose | Target (declaring class) | Advice |
|---|---|---|
| walk / hold MOUSE1 for handlers | `necesse.engine.input.Control#isDown()` | exit, `@Advice.Return(readOnly=false) boolean` |
| aim of held tools (fast mining) | `necesse.entity.mobs.attackHandler.PlaceItemAttackHandler#getNextClientLevelPos(PlayerMob, GameCamera)` | exit, `@Advice.Return(readOnly=false) Point` |
Everything else (potions, sort/stack/loot, single attacks, single tool hits, fishing cast, hotbar, interact, respawn) needs NO new patch: call it from the existing
`Client.tick()` exit hook.

## Not resolved
- Where "the hook must be in water" is enforced for fishing loot (not in `FishingRodItem`, `FishingEvent`, phases, `Biome.getFishingLootTable`); `FishingLootTable.getRandomItem` not read.
- Whether a second cast while a `FishingEvent` is still alive is rejected server-side (rod `canPlace` is always null) - guard client-side.
- `TilePathfinding.findPath` with a null `isAtTarget`, typical `maxIterations` used by the game's AI, and real cost per call: not traced / not measured.
- Exact semantics of the private `firstPress` flag in the keyboard movement block (possible one-tick turn before moving).
- Server-side range validation for `PacketObjectInteract` (none seen in `processServer`; `interact` implementations may check).
- Ammo purpose strings for `getAvailableArrows/Bullets`, crit damage multiplier, per-weapon projectile counts (DPS ranking is approximate).
- `Item.getConstantUse` per weapon class and behaviour of charged weapons when started without MOUSE1 held were read from the generic path only.
- Nothing was executed in the game: the `Control.isDown` patch and the tool-handler patch compile but are untested on live classes.
