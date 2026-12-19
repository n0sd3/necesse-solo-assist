# Solo Assist — handoff

Last updated: 2026-12-19. The user speaks Brazilian Portuguese; reply in pt-BR.

## Goal

A single-player assistant ("hack") for the user's **own solo world** in Necesse 1.4.1 on macOS (Apple Silicon, game runs
under Rosetta as x86_64). The user wants an assistant, **not overpowered cheats**: information overlays, mild aim assist,
and automations. Nothing that edits health, damage or items.

Hard requirement from the user: it must **not look like a mod** (no entry in the game's mod list, no "mod list changed"
prompt on the world). It reads game state from inside the JVM.

## How it works

- `build/SoloAssist.jar` is a **Java agent** attached to the running game JVM (`injector/Inject.java`, attach API).
  `soloassist.Agent.agentmain` weaves ByteBuddy Advice into game classes using the ByteBuddy copy the game ships.
- Patch classes carry `@ModMethodPatch` only as metadata; **a patch runs only if it is listed in `Agent.PATCHES`**
  (11 today; `Colony.ServerThreadRunPatch` is a nested class).
- Every advice body is one line calling a `public static` method of a `public` class. Advice is inlined into game
  classes, so lambdas, private helpers or non-public access inside advice crash at call time, not at patch time.
- Settings: `soloassist.Config`, public static volatile fields saved by reflection to
  `~/Library/Application Support/Necesse/cfg/soloassist.properties`. Hotkeys are raw key polling in `Keys`
  (the game's `Control.addModControl` is unavailable outside the mod loader).
- Player-facing text is pt-BR **without accents** (bitmap font). Compile target is `--release 8`.

Commands:

```bash
~/Documents/NecesseAssistant/build.sh    # compiles agent jar + injector
~/Documents/NecesseAssistant/start.sh    # opens the game via Steam if needed, then injects
```

**Hot load/unload (2026-12-19):** the agent is split into a loader jar (`build/SoloAssist.jar`: Agent, Bridge, patches;
never replaced) and a core jar (`build/SoloAssistCore.jar`: everything else, in its own URLClassLoader). Patches call
`soloassist.Bridge`, which delegates by reflection to the core and is a no-op while unloaded. In game: Ctrl+Shift+Delete
loads/unloads; `./unload.sh`, `./reload.sh` (rebuild + reload core live; patch/Bridge changes still need a game restart);
a second attach with an argument (`Inject <jar> load|unload|reload`) or `cfg/soloassist.cmd` also work. Auto-load: Steam
launch option `~/Documents/NecesseAssistant/steam-launch.sh %command%`. Panic = Delete (`Panic`), watermark in `Hooks`.
Also added: Vigia ativo (`guardMove`), auto-evade (`auto/Evade`). The game that was already injected with the old
single-jar agent must be restarted once to adopt this layout. Smoke-tested only with a dummy JVM.
Injection of the *loader* only takes effect on a fresh game process, so after patch changes the user must
quit Necesse and run `start.sh` again. Game log: `~/Library/Application Support/Necesse/latest-log.txt`
(look for `[SoloAssist] injected, N/N hooks` and `[SoloAssist] <module> failed`).

Layout: `src/soloassist/` core (`Agent`, `Config`, `Keys`, `Hooks`, `Ctx`, `Draw`), features (`Esp`, `Radar`,
`InfoPanel`, `Dps`, `AimAssist`, `Colony`), `ui/` (`Menu`, `Panels`), `auto/` (`Potions`, `InventoryAuto`, `Fishing`,
`Gather`, `Combat`, `Autonomous`, `InputFake`, `Act`), `patches/`. About 6,400 lines.

References kept in the repo (javap-verified against this game build): `docs/api/*.md` — start with
`_gaps_and_corrections.md`; `docs/v2_spec.md` is the module contract for v2.

**Etapa 2 (docs/PLANO.md) implemented 2026-12-19, core jar only (no patch changes, `reload.sh` is enough):** 2.1 edge
arrows for off-screen incoming projectiles and 2.2 outline of every hostile `HitboxEffectEvent.getHitBox()` (both in
`Esp`), 2.3 `auto/Defense` emergency set/trinket ability (instant `BuffAbility` only, same calls as the SET/TRINKET
keys; default off) and 2.5 re-summon (borrows the hotbar slot, swaps back), 2.4 `guardRetreat` in Vigia ativo
(collision + leash check), 2.6 damage taken (`Dps.TAKEN`, info panel line). Compiled and class-verified only; none of
it was exercised in game. Open questions: do ground-area outlines cover every boss; does `tryAttack` on a summon item
really summon; are the equipped abilities defensive.

**Etapa 3 + HUD rework (2026-12-19, core jar only):** `InfoPanel` no longer is one big panel. It now draws on top of the
game's own HUD: "Vida/Fome %" next to the bars (rect from `MainGame.getStatusDrawBox`), X/Y + biome under the minimap
(`formManager.minimap`), a line above the hotbar (`formManager.toolbar`: day/time, DPS, damage taken, target) and a small
panel (`Panels.INFO`) listing only active features. New `CombatPanel` (`Panels.BOSS`): boss hp / your DPS on it / time to
kill, else last-fight summary; `Dps` tracks fights (start on first hit, end after 6 s) and prints one chat line.
Not done from plan stage 3: 3.4 checklist (no boss-summon item class found in the jar) and 3.5 equipment sets.
Buffs list removed (the game already shows them); old `infoBuffs/infoHunger/infoMaxBuffs` keys are gone from Config.
Untested in game: exact placement of the extras next to the bars / minimap / hotbar.

**Combat fixes (2026-12-19):** `Combat.clearShot` replaces the game's thin-line LOS for projectile weapons (adds a
20 px wide `LineHitbox` with `projectileCollision`, stops at the target's edge); used by auto-attack, Vigia and the aim
assist candidate filter. `Combat.autoWeapon` picks melee (<=90 px edge, back to ranged past 150 px) or ranged per target
with `autoBestWeapon`; Vigia ativo walks around obstacles via `TilePathfinding` (`Autonomous.walkTo`, replanned ~1 s).
Untested in game.

**More combat work (2026-12-19):** `Combat.canUse` (ammo via `canAttack`, mana) now gates every attack path, not only
the weapon choice; `Lead.predict` replaces the game's single-step predictor with an iterated one (smoothed velocity,
turn back-off, wall check, distance cap); Vigia uses `Config.guardAutoWeapon` (whole hotbar, 3 range tiers) and waits /
stops when out of ammo or mana; new `MODE_PROTECT` ("Protecao", `Autonomous.stepProtect`): follows the nearest other
player (`client.streamClients()`) and fights what comes near them, sharing `stepGuardMobile` with an anchor point.
Untested in game; Protecao needs a second player (LAN) to do anything.

## Current progress

- **v1** (ESP, radar, info panel + DPS meter, hold-to-aim assist, auto potion/eat/reel, colony alerts) was injected
  into the real game and worked: hooks applied, toggles responded, no errors in the log.
- **v2** is built and was injected into the real game at 15:17: `injected, 11/11 hooks`, numpad-key migration ran,
  **no errors after ~2 minutes in the world**. v2 adds:
  - In-game menu (key O), per-feature hotkeys with no numpad: O menu, H ESP, N radar, I panel, U automation master,
    K colony, Y aim toggle, L autonomous start/stop, P best weapon, Left Alt hold (aim with weapon / keep
    mining-chopping with tool). Rebindable in the menu.
  - Draggable, scalable, styled HUD panels with persisted positions; discreet ESP by default (3 detail levels).
  - New automations, off by default except mana potion: buff potions in combat, loot-all / quick-stack on chest
    open, sort on chest close, fishing recast, auto-attack on the aim target, best-weapon swap.
  - Autonomous modes (never auto-start): Vigia (guard), Pesca, Coleta parada, Coleta andando. Stop on player
    movement/click, health < 40%, hostile within 8 tiles, death, menu open, level change.
- All 9 findings from the v2 reviews were fixed by hand (trees/settlement protection in autonomous gathering,
  quick-stack only in settlement chests, menu/panel forms hidden instead of orphaned on respawn, player click wins
  over forced aim and over mode stop, key-conflict warning, status panel placement, tooltips).

**Not verified:** nothing in v2 has been exercised by the user yet — menu look and behaviour, panel dragging, the new
automations and every autonomous mode (especially Coleta andando, which injects movement) are untested in game.

## What worked

- Mapping the API with `javap -p -c` on `Necesse.jar` before writing code; the jar is not obfuscated. JDK 17 is at
  `/opt/homebrew/opt/openjdk@17/bin` (not on PATH). `javac -cp Necesse.jar` alone resolves ByteBuddy.
- Java-agent injection with the same AgentBuilder chain the game's mod loader uses
  (`disableClassFormatChanges` + `RETRANSFORMATION`, `Advice.to(patch).on(...)`).
- Smoke-testing without the real game: start a dummy JVM with the game's bundled JRE and `Necesse.jar` on the
  classpath, attach the agent to that pid, expect `injected, N/N hooks`, then `Class.forName` the patched classes.
- Going through the same client paths real input uses for automations (`PacketPlayerAction`, container buttons'
  `runAndSend`, `runClientAttack`, faked `Control` state in `InputFake`).

## What didn't work

- **Shipping it as an official mod** (`mod.info` + `@ModEntry` in the mods folder). It worked technically but the user
  rejected it because it shows up as a mod. Do not go back to the mod loader. The game also rewrites
  `cfg/mods/<id>.cfg` on exit, so leftovers reappear once after removal.
- Hotkey defaults on the numpad (user has a Mac laptop keyboard) and on F7/F10 (hard-coded by the game).
- External memory reading and screen OCR were considered and dropped as fragile on macOS.
- Large Fable-model workflows: three runs cost roughly 5M subagent tokens and the last agent died on the 5-hour usage
  limit. The user then asked to **be careful with tokens and run every subagent on sonnet or haiku**. Prefer inline
  edits; fan out only when clearly needed.
- Never attach to, kill or restart the user's live game (the process started with `-jar Necesse.jar`) for testing.

## Next steps

1. Get the user's in-game feedback on v2 (ask for screenshots): menu, panel look/position, ESP, each automation,
   each autonomous mode. Read `latest-log.txt` for `[SoloAssist] ... failed` lines after they play.
2. Fix what they report; rebuild, rerun the dummy-JVM smoke test, then have them restart via `start.sh`.
3. Known open points, unverified in game: aim lead with ammo-dependent projectile speed; colony alerts for
   settlements the player is away from only work if the agent is injected before the world loads; behaviour of the
   forms after respawn and after leaving/re-entering a world; whether "Coleta andando" pathing behaves sensibly.
4. Possible follow-ups the user has not asked for yet: a launcher app or shortcut instead of running `start.sh` from
   a terminal.
