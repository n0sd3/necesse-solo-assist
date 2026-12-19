# Solo Assist v2 - module spec

Project: `~/Documents/NecesseAssistant` (sources in `src/soloassist`). Core is done and `./build.sh` passes;
compiled core classes are in `/private/tmp/claude-501/s/054077421202/scratchpad/core2` (use as classpath for a
stand-alone `javac --release 8 -cp Necesse.jar:core2` check of your file).

## 0. Rules for every module agent

- Edit ONLY the files listed as yours. Core files are read-only: `Config`, `Keys`, `Hooks`, `Agent`, `Ctx`, `Draw`,
  `Automation`, `auto/Act`, `auto/InputFake`, `ui/Panels`, `patches/*`. If you need something from core that is missing, do
  it privately in your own file and say so in your report; do not add Config fields (use the ones below).
- Public signatures in the stubs are FINAL (other modules call them). You may add private members and extra public helpers.
- Java `--release 8`. No new patch classes (a patch not in `Agent.PATCHES` never runs). Nothing from the mod/registry APIs.
- Client thread only. Every entry point is already wrapped by its caller in `try/catch -> Hooks.report(slot, name, t)`;
  use your slot (below) for any inner try/catch.
- Player-facing text: Brazilian Portuguese WITHOUT accents. Code/comments English.
- Chat: `Hooks.chat(c, "...")` (rate-limit yourself). Settings changed at runtime: write the `Config` field, then
  `Config.save()` (after sliders: `Config.clampAll()` first).
- Automations only use the paths real input uses (see `auto/Act`, `auto/InputFake`); never write health, damage, items,
  positions or `moveX/moveY`.
- Verify any API not in the references with javap; do not run the game.

## 1. Core map (what exists, what calls you)

### Hooks (call order, gating done by core)
| Hook | When | Calls |
|---|---|---|
| `Hooks.frame` | every frame, in a world | `Menu.frame(c)`, `Keys.poll(c)`, `Panels.frame(c)` |
| `Hooks.clientTick` | 20 Hz | `if (Config.radar) Radar.tick(c)`, `Automation.tick(c)` (always), `Colony.tick(c)` |
| `Hooks.drawWorld` | scene coords, skipped with `Settings.hideUI` | `if (Config.esp) Esp.drawWorld(c)`, `AimAssist.drawWorld(c)` |
| `Hooks.drawHud` | HUD coords, skipped with hideUI or full map open | `if (Config.radar) Radar.drawHud(c)`, `if (Config.panel) InfoPanel.drawHud(c)`, `if (Config.colony) Colony.drawHud(c)`, `Autonomous.drawHud(c)` |
| leaving the world | once | `Automation.onLeftWorld()` (-> every `auto/*.onLeftWorld()`), `Colony.onLeftWorld()`, `AimAssist.onLeftWorld()`, `Menu.onLeftWorld()`, `Panels.onLeftWorld()` |

`Automation.tick(c)` order (master switch `Config.automation` on, alive, `Act.canAct(c)`):
`Fishing.tick` -> `Potions.tick` -> `InventoryAuto.tick` -> `Autonomous.tick`; then, only when no autonomous mode is
running, no menu is open (`Act.inMenu`) and the player is not paralyzed: `Gather.tick` -> `Combat.tick`.
When the switch is off / dead: running autonomous mode is stopped and `InputFake.releaseAll()` is called.
`Fishing.tick`, `Potions.tick`, `InventoryAuto.tick` run even with a menu/container open: gate inside as needed.

### Report slots (`Hooks.report(slot, "nome", t)`)
0 frame, 1 tick, 2 radar, 3 automation dispatcher, 4 colony, 5 esp, 6 info panel, 7 dps, 8 aim, 9 menu, 10 panels,
11 potions, 12 inventory, 13 fishing, 14 gather, 15 combat, 16 autonomous, 17 input fake, 18 keys, 19 status indicator.

### `soloassist.Keys`
- `Keys.BINDS` (`Keys.Bind{index, field, label, kind; int key(); String keyName()}`), kinds `TOGGLE/ACTION/HOLD`,
  indexes `MENU, ESP, RADAR, PANEL, AUTOMATION, COLONY, AIM_TOGGLE, AUTONOMOUS, BEST_WEAPON, QUICK_STACK, SORT_INV,
  AIM_HOLD, GATHER_HOLD`.
- `Keys.capturing` (volatile boolean): set true while the menu waits for a key; all hotkeys are ignored meanwhile.
- `Keys.rebind(Bind, int key)` (Esc / -1 clears; removes the key from other TOGGLE/ACTION binds; saves).
- `Keys.vanillaConflict(int key)` -> vanilla control name using the key, or null (show as a warning, do not block).
- `Keys.held(int key)`, `Keys.held(Bind)`, `Keys.aimHeld()`, `Keys.gatherHeld()`, `Keys.name(int)`.
- `Keys.userMoving()`, `Keys.userClicking()`: PHYSICAL keys/buttons only (not affected by InputFake).
- Dispatch already wired: `Menu.toggle`, `Autonomous.toggle`, `Combat.selectBestWeapon(c, true)`,
  `InventoryAuto.quickStackNearby(c, true)`, `InventoryAuto.sortInventory(c, true)`.

### `soloassist.Draw` (HUD or scene coords)
`line, rectOutline, fill, circle, text (outlined), textPlain (no outline), textWidth, bar, slimBar(x,y,w,h,frac,color),
brackets(x,y,w,h,len,thick,color), background(style, x,y,w,h, alpha)` (game 9-slice; styles `Config.STYLE_GAME/DARK/NONE`).

### `soloassist.ui.Panels` (shared panel frame; background + drag + scale + persistence are done for you)
```java
public static final int INFO = 0, RADAR = 1, COLONY = 2, STATUS = 3;   public static final int PAD = 8;
public static float scale(int id);              // Config.<panel>Scale / 100
public static int   s(int id, int px);          // px * scale, >= 1  (use for font sizes, rows, bars BEFORE measuring)
public static Box   begin(Ctx c, int id, int w, int h, int defX, int defY);   // null => draw NOTHING this frame
public static Rectangle bounds(int id);         // last rect or null
public static void setScale(int id, int percent); reset(int id); resetAll();   // for the menu
public static final class Box { int id, x, y, w, h; float scale; int pad; boolean dark, hovered;
    Color text, dim, good, warn, bad, accent;   // palette matching the background style: ALWAYS use these
    int s(int px); void text(String s, int x, int y, int size, Color c); int textWidth(String s, int size); }
```
Contract: each HUD draw, measure your content (already scaled), call `begin` with the FULL panel size (padding included)
and the default top-left corner (used until the player drags the panel; pass what v1 computed). `begin` clamps to the
screen, paints the game-styled background (`Config.panelStyle`, `Config.panelOpacity`) and returns the rectangle; draw
inside `b.x + b.pad .. b.x + b.w - b.pad`. Do not draw your own background fill. Do not cache the Box.
Dragging (left mouse anywhere on the panel), Shift + wheel scaling, `Config.panelsLocked` and saving need no code in the
module. Size changes are free: just pass the new w/h (top-left stays put). Reference: forms_ui.md (a.3), (d), (e).

### `soloassist.auto.Act`
`canAct(c)`, `inMenu(c)` (container, focus form, inventory, map, chat, dragged item, our menu), `paralyzed(me)`,
`userInput()`, `quickAction(c, PacketPlayerAction.PlayerAction)`, `readyToAttack(me)`, `attackAt(me, levelX, levelY)`,
`stopAttack(me)`, `heldItem(me)`, `selectHotbar(me, slot)`, `nearestHostile(me, rangePx, needLos)`, `bossNearby(me)`.

### `soloassist.auto.InputFake` (the ONLY way to hold keys / force aim; patches `Control.isDown`, `runClientAttack`,
the two aim handlers and `PlaceItemAttackHandler.getNextClientLevelPos` are wired to it)
```java
public static final int NONE = 0, GATHER = 1, COMBAT = 2, AUTONOMOUS = 3;      // owners; first claim wins
public static boolean claim(int who);
public static boolean move(int who, int dx, int dy);                           // -1/0/1, call every tick
public static boolean moveTowards(int who, PlayerMob me, float levelX, float levelY, float slack);
public static boolean mouse1(int who, boolean down);                           // hold attack button (handlers)
public static boolean aim(int who, int levelX, int levelY);                    // forced aim for attacks + handlers
public static void clearAim(int who); release(int who); releaseAll();
public static int owner(); public static boolean isMoving();
```
Every request expires 300 ms after the last call: refresh it every tick while you need it, and call `release(owner)` as
soon as you stop. Real keys always win. While an aim is forced, AimAssist is bypassed (no lead): compute your own point.
Gather uses owner GATHER, Combat uses COMBAT, Autonomous (and helpers called on its behalf, which take `owner`) AUTONOMOUS.

## 2. Config fields (all exist; names are final)

Toggles: `esp, radar, panel, aimAssist, automation (master), colony`.
Panels: `panelStyle (STYLE_GAME 0 / STYLE_DARK 1 / STYLE_NONE 2), panelOpacity 30..100, panelsLocked,
infoX/infoY/infoScale, radarX/radarY/radarScale, colonyX/colonyY/colonyScale, statusX/statusY/statusScale` (pos -1 = default;
scales 60..200, radar ..250), `menuX, menuY`.
Info panel: `infoWorld, infoDps, infoTarget, infoBuffs, infoHunger, infoKeys, infoMaxBuffs 0..30`.
ESP: `espDetail (ESP_MINIMAL 0 / ESP_NORMAL 1 / ESP_FULL 2), espLabels 0..30, espTracers (default false), espPickups,
espProjectiles, espBossAlways, espRange 200..4000`.
Radar: `radarRangeTiles 10..80, radarSize 100..400, radarOres, radarChests, radarMobs, radarLegend`.
Aim/combat: `aimRadius 20..400, aimLead, aimRing, aimAutoAttack, autoBestWeapon`.
Potions: `autoPotion, potionHealth, autoEat, eatHunger, autoMana, manaThreshold 0.05..0.9, autoBuffPotions, buffBossOnly`.
Inventory: `autoLootChest, autoStackChest, autoSortOnClose`.
Fishing/gather: `autoReel, autoRecast, fishNeedBait, gatherHold, gatherPin`.
Autonomous: `autoMode (MODE_GUARD 1, MODE_FISH 2, MODE_GATHER 3, MODE_ROAM 4), autoStopHealth 0.1..0.9, autoStopHostile,
autoHostileTiles 2..30, guardRange 0..1200 (0 = weapon reach), autoLeashTiles 3..40, autoOres, autoTrees, autoPickups,
autoSwapTool`.
Keys (InputID codes, -1 none): `keyMenu O, keyEsp H, keyRadar N, keyPanel I, keyAutomation U, keyColony K, keyAimToggle Y,
keyAutonomous L, keyBestWeapon P, keyQuickStack -1, keySortInv -1, keyAimHold LEFT_ALT, keyGatherHold LEFT_ALT`.
Helpers: `Config.getInt/setInt/getBool/setBool/getFloat/setFloat(String field[, value])`, `Config.clampAll()`, `Config.save()`,
`Config.isNumpad(int)`.

## 3. Modules

### M1 ui/Menu - owner: `ui/Menu.java` - slot 9 - refs: forms_ui.md (a), (b), (b.4), (c), (d), (f)
Final API (already working): `Menu.frame(c)`, `toggle(c)`, `close()`, `isOpen()`, `bounds()`, `onLeftWorld()`; nested
`Menu.MenuForm extends Form` (`W`, `H`, `TITLE_H`, `onOpened()`, Esc handling in `handleInputEvent`). The frame (title,
close button, dragging by the title bar with position saved in `menuX/menuY`, re-creation when the game swaps its form
manager) is done. Build the content in the `MenuForm` constructor; you may change `W/H`.
Required content (tabs with `FormSwitcher` + `FormContentBox` pages, `makeCurrent` explicitly):
1. **Geral**: the 6 feature toggles; button "Parar tudo" (`Automation.stopAll(c?, ...)` - no Ctx in the form: use
   `Ctx.current()`); hint that vanilla zoom keys sit on the numpad and can be rebound in the game's own controls menu.
2. **Interface**: `panelStyle` (dropdown: "Jogo", "Escuro", "Sem fundo"), `panelOpacity` slider, `panelsLocked`, per-panel
   scale sliders (call `Panels.setScale`), "Restaurar posicoes" (`Panels.resetAll()`), info sections (`info*`), ESP
   (`espDetail` dropdown "Minimo / Normal / Completo", `espLabels`, `espTracers`, `espPickups`, `espProjectiles`,
   `espBossAlways`, `espRange`), radar (`radarRangeTiles`, `radarSize`, `radarOres/Chests/Mobs/Legend`).
3. **Combate**: `aimAssist`, `aimRadius`, `aimLead`, `aimRing`, `aimAutoAttack`, `autoBestWeapon`.
4. **Automacao**: `automation` (master, clearly first), potions block, inventory block (+ buttons "Guardar nos baus"
   -> `InventoryAuto.quickStackNearby(Ctx.current(), true)`, "Organizar" -> `sortInventory`), fishing/gather block.
5. **Autonomo**: `autoMode` dropdown (names from `Autonomous.modeName`), start/stop button (`Autonomous.start/stop`, label
   from `Autonomous.isActive()`; starting must `Menu.close()` first because an open menu is a stop condition),
   `autoStopHealth`, `autoStopHostile`, `autoHostileTiles`, `guardRange`, `autoLeashTiles`, `autoOres/Trees/Pickups`,
   `autoSwapTool`; mark "Coleta andando" as experimental.
6. **Atalhos**: one row per `Keys.BINDS` entry: label + button with `keyName()`. Click -> `Keys.capturing = true`, button
   shows "..."; in `handleInputEvent` while capturing: bind on key RELEASE (`event.isKeyboardEvent() && !event.state`) via
   `Keys.rebind(bind, event.getID())` (Esc clears), also accept mouse buttons other than left click; `event.use()` every
   keyboard/character event while capturing; then `Keys.capturing = false`. Show `Keys.vanillaConflict(key)` and numpad
   keys (`Config.isNumpad`) as a warning line. After a rebind refresh ALL rows (rebind may clear another bind).
Floats: int sliders 0..100 (`drawValueInPercent`). Save on slider release (`onGrab` grabbed == false) and on close.
Controls must re-sync from Config in `onOpened()` and when hotkeys flip toggles while open (override `draw`, compare).
Tooltips for anything non-obvious (`GameTooltipManager.addTooltip(new StringTooltips(..), TooltipLocation.FORM_FOCUS)`).
The existing Esc block must stay first in `handleInputEvent` (it skips itself while capturing).

### M2 InfoPanel - owner: `InfoPanel.java` (may read `Dps`) - slot 6 - refs: forms_ui.md (e), _gaps 3.5, entities.md
Entry: `public static void drawHud(Ctx c)` (unchanged). Restyle onto `Panels.INFO`: default corner = v1 spot
(`x = 8`, `y = 35 %` of HUD height, clear of the bottom 110 px). Font sizes/rows through `Panels.s(Panels.INFO, ..)`.
Sections toggled by `infoWorld, infoDps, infoTarget, infoBuffs, infoHunger, infoKeys`; at most `infoMaxBuffs` buffs
(16 px icons via `ab.buff.getDrawIcon(ab).initDraw().size(n, n).draw(x, y)` are welcome). The keys line must list the v2
binds through `Keys.BINDS[..].keyName()` and include the menu key. Colours from the Box palette only. Empty panel
(all sections off) -> do not call `begin`.

### M3 Radar - owner: `Radar.java` - slot 2 - refs: level_world.md, _gaps 3.2
Entries: `tick(Ctx)`, `drawHud(Ctx)` (unchanged). Panel `Panels.RADAR`: side = `Panels.s(RADAR, Config.radarSize)`,
plus the legend line when `radarLegend`; default corner = v1 placement (under the vanilla minimap / top-right).
Honour `radarOres, radarChests, radarMobs, radarRangeTiles`. Blips must be clipped to the inner square. No own
background fill (a subtle inner `Draw.rectOutline`/axes in `b.dim` is fine).

### M4 Colony alerts - owner: `Colony.java` - slot 4 - refs: settlement.md, _gaps 3.7
Entries unchanged (`tick`, `drawHud`, `onLeftWorld`, `onServerThreadRun`, nested `ServerThreadRunPatch` - keep its name,
it is in `Agent.PATCHES`). Only the drawing changes: panel `Panels.COLONY`, default corner = v1 (`topY`, centred),
sizes through `Panels.s(COLONY, ..)`, urgent lines in `b.bad`, others in `b.warn`. No lines -> no `begin`.

### M5 ESP - owner: `Esp.java` - slot 5 - refs: entities.md, clientstate_render.md, _gaps 3.1
Entry: `public static void drawWorld(Ctx c)` (scene coords). Detail levels (`Config.espDetail`):
- `ESP_MINIMAL` (default): no boxes. A slim HP bar (`Draw.slimBar`, ~3 px high, width ~ select box, capped) over hostiles
  that are damaged, hovered by the cursor, or among the `espLabels` nearest; name only for hovered + nearest `espLabels`.
- `ESP_NORMAL`: thin corner brackets (`Draw.brackets`) + slim bar on every hostile in range; names as above.
- `ESP_FULL`: the v1 look (full boxes, every label).
Bosses: always labelled, ignore range when `espBossAlways`. Tracers only when `espTracers`; pickup labels only when
`espPickups`; incoming-projectile markers only when `espProjectiles`. Keep the per-frame allocation discipline of v1.

### M6 Potions + Inventory - owner: `auto/Potions.java`, `auto/InventoryAuto.java` - slots 11, 12
refs: actions.md (a), (b), (i); inventory_automation.md
- `Potions.tick(Ctx)`: health potion and food are already there (v1 code, keep behaviour). Implement `tickMana`
  (`autoMana`, `manaThreshold`, `USE_MANA_POTION`, fatigue `BuffRegistry.Debuffs.MANA_POT_FATIGUE`, only when
  `me.usesMana()`), `tickBuffs` (`autoBuffPotions`: only while `me.isInCombat()`, and with `buffBossOnly` only when
  `Act.bossNearby(me) != null`; use `pendingBuffPotions`-style check so the packet is sent only when something would be
  drunk; rate-limit >= 2 s). `USE_BUFF_POTION` drinks EVERY buff potion in the inventory: say so in the first chat line.
- `InventoryAuto.tick(Ctx)`: edge-detect `client.hasOpenContainer()`; on open of an `OEInventoryContainer`:
  `autoStackChest` -> quickStackButton, `autoLootChest` -> lootButton (wait a few ticks after the open; tick only runs with the master switch on); on close: `autoSortOnClose` ->
  `sortInventory(c, false)`. `quickStackNearby` / `sortInventory` send `PacketContainerAction(Container.QUICK_STACK_SLOT /
  SORT_INVENTORY_SLOT, ContainerAction.LEFT_CLICK, 1)` and work with the master switch OFF (explicit key / button);
  they must check `Act.canAct(c)`. `lootOpenChest(c)` as in actions.md (b).

### M7 Fishing + Gather - owner: `auto/Fishing.java`, `auto/Gather.java` - slots 13, 14
refs: actions.md (c), (d), (e); inventory_automation.md
- `Fishing.tick(Ctx)`: reel exists (runs when `autoReel` or autonomous MODE_FISH). Implement `recast(Ctx)` (rod in the
  selected slot, no live `myEvent`, `Act.readyToAttack`, `isFishingSwingDone`, >= 30 ticks since the last cast, not
  `Act.inMenu`, bait when `fishNeedBait`, water tile within `rod.lineLength` preferring tiles surrounded by water;
  cast = `Act.attackAt`) and `blocker(Ctx)` (pt-BR reason: "sem vara na mao", "sem isca", "sem agua ao alcance",
  "inventario cheio", else null). `tick` calls `recast` itself only when `autoRecast` and no autonomous mode runs.
- `Gather.tick(Ctx)`: when `gatherHold && Keys.gatherHeld()` and the selected item is a `ToolDamageItem`: target = tile
  under the cursor (`c.camera.getMouseLevelPosX()/Y()`), pinned until it breaks / key released when `gatherPin`;
  `hitTile(c, InputFake.GATHER, tx, ty)`. Otherwise `InputFake.release(InputFake.GATHER)`. With a weapon in hand do
  nothing (the same key is the aim key).
- `hitTile(c, owner, tx, ty)`: `InputFake.aim(owner, centre)`, `InputFake.mouse1(owner, true)` and, when
  `Act.readyToAttack`, `Act.attackAt(centre)`; tool swap by `toolType` when `autoSwapTool` (`Act.selectHotbar`).
  Mind `Settings.smartMining` (actions.md (e)). `canHit`, `findTarget` (ores: `GameObject.isOre`, trees: `isTree`;
  scan <= radius tiles, nearest first) are used by Autonomous.

### M8 Combat + AimAssist - owner: `auto/Combat.java`, `AimAssist.java` - slots 15, 8
refs: actions.md (c), (f); combat_aim.md; _gaps 3.3
- `AimAssist`: keep the three delegate signatures (`attack`, `handlerPos`, `handlerAngle` - called by `InputFake`) and
  `drawWorld`, `onLeftWorld`, public `targetUniqueID/targetX/targetY/aimX/aimY/targetTime`. Honour `Config.aimRing`
  (ring off, reticle stays). Skip when the cursor is over a form (`c.game.formManager.isMouseOver()`).
- `Combat.tick(Ctx)`: `aimAutoAttack && aimAssist && Keys.aimHeld() && holdingWeapon(c)` and AimAssist has a target
  (`AimAssist.targetUniqueID != -1`, fresh `targetTime`): attack it. Simplest correct path for simple weapons:
  `Act.attackAt(me, AimAssist.targetX, AimAssist.targetY)` when `Act.readyToAttack` (the runClientAttack patch then applies
  the assist + lead); charged weapons: `InputFake.mouse1(InputFake.COMBAT, true)` while held. Release COMBAT otherwise.
  `autoBestWeapon`: before the first attack of a hold, `Act.selectHotbar(me, bestWeaponSlot(c))`.
- `selectBestWeapon`, `bestWeaponSlot` (actions.md (f) `weaponDps`; skip tools, respect `hotbarLocked`), `holdingWeapon`,
  `weaponReach`, `attack(c, owner, mob)` (used by the autonomous guard: `InputFake.aim(owner, hit box centre [+ lead])`,
  click when ready, `mouse1` for handler weapons, false when out of reach / no line of sight / mob gone). Never moves.

### M9 Autonomous - owner: `auto/Autonomous.java` - slots 16, 19 - refs: actions.md (g), (h), (i) + M6..M8 stubs
The envelope is final and working: `toggle/start/stop/tick/drawHud/onLeftWorld/isActive/mode/modeName/startX/startY/
setStatus`. Stop conditions already enforced every tick: level change, any menu (`Act.inMenu`, includes our menu),
physical movement key, physical mouse button, health below `autoStopHealth`, hidden UI, hostile within
`autoHostileTiles` (non-guard modes, `autoStopHostile`); master switch off / death / world exit via `Automation`.
The indicator panel (`Panels.STATUS`, blinking title + status line, then the stop reason for 6 s) is done.
Implement `cannotStart(c, mode)` and the four `step*` methods (return null to continue, pt-BR reason to stop), calling
`setStatus(..)` with a short description:
- `stepGuard`: target = `Act.nearestHostile(me, guardRange > 0 ? guardRange : Combat.weaponReach(c), true)`;
  `Combat.attack(c, InputFake.AUTONOMOUS, target)`; no target -> `InputFake.release` and wait. NEVER `InputFake.move`.
  `autoBestWeapon` -> `Combat.bestWeaponSlot`. cannotStart: no weapon in hand.
- `stepFish`: `Fishing.blocker(c)` != null -> stop with it; else `Fishing.recast(c)` (reel is done by `Fishing.tick`).
- `stepGather`: `Gather.findTarget(c, reachTiles, autoOres, autoTrees, true)` -> `Gather.hitTile(c, AUTONOMOUS, ..)`;
  nothing in reach for ~3 s -> stop "nada ao alcance".
- `stepRoam` (EXPERIMENTAL, movement path untested in game): targets within `autoLeashTiles` of `startX/startY`: ores /
  trees (`Gather.findTarget(.., false)`), then `ItemPickupEntity` when `autoPickups` (skip `droppedByPlayer`, skip when
  `canAddItem == 0`). Path with `TilePathfinding.findPath(c.client.tickManager(), me, tx, ty, new PathOptions(),
  explicit BiPredicate, 2000)` + `reducePathPoints`, recomputed only on arrival / stuck ~1 s / new target; follow with
  `InputFake.moveTowards(AUTONOMOUS, me, wpX, wpY, 6)`; never leave the leash; stop when stuck twice, nothing left,
  inventory full, or `c.client.hasStrictServerAuthority()`-style snap-backs are seen.
Do not weaken or bypass the envelope's stop conditions.

## 4. Decisions already taken (do not revisit)
- Panels are painted from the drawHud hook; an invisible proxy Form per panel gives drag / click blocking (avoids the
  unverified "raw draw inside FormCustomDraw" question in forms_ui.md).
- Hold keys `keyAimHold` and `keyGatherHold` share Left Alt by default: weapon in hand = aim, tool in hand = gather.
- New acting automations default to OFF (`aimAutoAttack, autoBestWeapon, autoBuffPotions, autoLootChest, autoStackChest,
  autoSortOnClose, autoRecast`); `autoMana` and `gatherHold` default ON; everything is under the master switch except the
  explicit action keys/buttons (best weapon, quick-stack, sort).
- Autonomous modes are never started on load; the mode choice persists, the running state does not.
