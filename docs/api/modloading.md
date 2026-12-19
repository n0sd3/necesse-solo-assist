# Necesse mod loading & patching (build 1.4.1, verified with javap on Necesse.jar)

All names below copied from javap output of
`~/Library/Application Support/Steam/steamapps/common/Necesse/Necesse.app/Contents/Resources/Necesse.jar`.
Items marked **[tested]** were executed with jshell/javac against the jar (library classes only, game not run).
Items marked **[inferred]** are standard ByteBuddy behaviour, not read from game bytecode.

## 0. Versions / toolchain

- `necesse.engine.GameInfo`: `public static final String version = "1.4.1"`, `public static final int hotfix = 0`,
  `public static final necesse.engine.GameVersion gameVersion`, `public static final int appID = 1169040`.
  Static methods: `getFullVersionString()`, `getVersionStringAndBuild()`, `getFullVersionStringAndBuild()`.
  `latest-log.txt` confirms: "Started client on version 1.4.1 build 27470417".
- `necesse.engine.GameVersion`: `public GameVersion(String)`, `public final String versionString`,
  `isLaterThan(GameVersion|String)`, `isEarlierThan(GameVersion|String)`.
- Game classes are class-file major 52 (Java 8); bundled runtime `Resources/jre` is Temurin 17.0.21.1.
- JDK for compiling: `/opt/homebrew/opt/openjdk@17/bin/javac` (present, works).
- Byte Buddy: `Necesse.jar` MANIFEST `Class-Path` lists `lib/byte-buddy-1.12.8.jar` and `lib/byte-buddy-agent-1.12.8.jar`
  (plus lwjgl, steamworks4j, jna, oshi). Therefore **`javac -cp Necesse.jar` alone resolves `net.bytebuddy.*`** [tested];
  no need to add the byte-buddy jar explicitly (adding it also works). Do NOT bundle byte-buddy in the mod jar.
- Compile command that worked [tested] (entry + settings + 3 patch classes):
  ```
  R="~/Library/Application Support/Steam/steamapps/common/Necesse/Necesse.app/Contents/Resources"
  /opt/homebrew/opt/openjdk@17/bin/javac --release 8 -cp "$R/Necesse.jar" -d out $(find src -name '*.java')
  ```
  `--release 17` also compiles; `--release 8` recommended because Advice bodies are inlined into major-52 game classes
  (avoids Java 9+ indy string concat etc. being copied into them) [inferred].

## 1. Where mods are found (macOS)

- `necesse.engine.GlobalData.appDataPath()` (public static String). In `GlobalData.setup(String[])`, for the mac OS family:
  `System.getProperty("user.home") + "/Library/Application Support/Necesse/"`. Overridable by launch options
  `-datadir <path>` and `-localdir` (appDataPath = ""), `-rootdir`.
- `ModsFolderModProvider.modsPath()` (private) = `GlobalData.appDataPath() + "mods/"`
  => **`~/Library/Application Support/Necesse/mods/`**. This folder does NOT exist yet on this machine (only cache, cfg, saves,
  latest-log.txt); it must be created. `locateMods(boolean)` only does `new File(modsPath()).exists()` + `listFiles()`
  (non-recursive); every file whose path does not end with `modlist.data` becomes a `ModLoadLocation`.
- `ModProvider.loadMod(ModLoadLocation)`: file must exist and name must end with `.jar` (else warning
  "Invalid mod jar located at ..."), then `new JarFile(file)`, `new ModInfoFile(jarFile)`, `createLoadedMod(...)`.
  Missing mod.info => logs "<file> did not contain a mod.info file." and the mod is skipped (returns null).
- Mod list / enabled state: `ModLoader.modsListFile()` = `appDataPath() + "mods/modlist.data"`. A newly found mod not in the
  list is **enabled by default** (`ModListData(LoadedMod)` sets `enabled = true` when `mod.listData == null`).
  Launch option `-disablemods` sets `ModLoader.disableMods` (public static boolean) and disables everything.
- Providers on Steam (`SteamPlatform`): `SteamDevModProvider`, `ModsFolderModProvider`, `SteamModProvider`
  (via `necesse.engine.platforms.Platform.getModProviders()` -> `ArrayList<ModProvider>`).
- Duplicate ids: second one is not added ("because another one with the same ID already exists").

## 2. Jar layout

```
soloassist-1.0.jar
├── mod.info                      <- entry name must equal exactly "mod.info" (jar root)
├── soloassist/SoloAssist.class   <- exactly one class annotated @ModEntry (required)
├── soloassist/patches/*.class    <- classes annotated @ModMethodPatch/@ModConstructorPatch/@ModCustomPatch
└── resources/preview.png         <- optional (LoadedMod.loadPreviewImage reads "resources/preview.png")
```
- `LoadedMod.loadClasses(ComputedValue<Instrumentation>)`: calls
  `Instrumentation.appendToSystemClassLoaderSearch(jarFile)` then `ClassLoader.getSystemClassLoader().loadClass(name)` for
  **every** `.class` entry in the jar. So mod classes live in the system class loader, same as game classes (this is why
  inlined advice can reference mod classes). Every class is loaded eagerly -> any class with an unresolvable
  superclass/interface breaks loading ("Linkage error for <id> mod").
- Package rules (warnings only, "will likely not be allowed in future versions"): do not use package `examplemod`,
  package `necesse`, or the default package (class name without a `.`). Use a unique package.
- A class already loaded by another mod with the same name => `ModLoadException` "Another mod (...) has already loaded a class".

## 3. mod.info (necesse.engine.modLoader.ModInfoFile + necesse.engine.save.LoadData)

`public static final String ModInfoFile.modInfoPath` (= "mod.info"). Constructors: `(JarFile)`, `(List<GameFileEntry>)`,
`(InputStream)`, `(String)`, `(LoadData)`. Parsing in `ModInfoFile(LoadData)`:

| key | read with | required | validation |
|---|---|---|---|
| `id` | getUnsafeString | yes, non-empty | length <= 40, regex `[a-z0-9.-]+` |
| `name` | getSafeString | yes, non-empty | length <= 80, regex `[ a-zA-Z0-9.!:-]+` |
| `version` | getUnsafeString | yes, non-empty | length <= 20, regex `\d+((\.[\d]+)+)?` |
| `gameVersion` | getUnsafeString | yes, non-empty | none |
| `author` | getSafeString | yes, non-empty | none |
| `description` | getSafeString | yes, non-empty | none ("mod.info missing description data" if absent [tested]) |
| `clientside` | `getBoolean("clientside", false, false)` | no, default false | |
| `dependencies` | optional array, default `[]` | no | `[a, b]`, split on `,`, trimmed |
| `optionalDependencies` | optional array, default `[]` | no | same |
| anything else | goes to `extra` map (`LoadedMod.modInfo`) | no | |

Failures throw `IllegalArgumentException` ("mod.info missing X data", "mod.info X cannot be empty", "Mod id includes illegal
characters", ...).

Exact valid file [tested: parsed by `new ModInfoFile(String)` -> id/name/version/gameVersion/clientside=true, 0 deps].
Format is the SaveData script: outer `{ }`, `key = value` separated by `,`; tab indentation as the game writes it.
In safe strings (name/author/description) the game escapes `,` `'` `"` with a backslash (`ESP\, radar`); simplest is to avoid them.

```
{
	id = example.soloassist,
	name = Solo Assistant,
	version = 1.0,
	gameVersion = 1.4.1,
	description = Client side helper overlay for single player,
	author = Edson,
	clientside = true,
	dependencies = [],
	optionalDependencies = []
}
```
The game ships a generator: top-level class `CreateModInfoFile` (main; launch options `-file`, plus the keys) which calls
`ModInfoFile.saveModInfoFile(File, HashMap<String,String>)`.

### Version mismatch
`gameVersion` is NOT checked at load time. It is only compared with the constant "1.4.1" in the UI
(`necesse.gfx.forms.components.lists.FormModListElement$3` -> locale key `ui.modwronggameversion` = "Wrong game version", and
`ModProvider.provideModInfoContent`). A mismatch shows a warning in the mods list but does **not** block loading.

## 4. @ModEntry lifecycle (necesse.engine.modLoader.classes.EntryClass)

`necesse.engine.modLoader.annotations.ModEntry`: marker annotation, no members, RUNTIME retention.
- Exactly one class per jar: zero => `ModLoadException` "Did not contain a @ModEntry annotation"; two => "@ModEntry annotation
  cannot be used multiple times."
- Instantiated with `modClass.getDeclaredConstructor().newInstance()` -> needs an accessible **no-arg constructor** (make the
  class and ctor public).
- Methods are looked up with `Class.getMethod(name)` (no parameters) => must be **public, zero-arg, instance** methods
  (invoked on the entry instance). All are optional (`ModMethod.invoke` returns null when the method was not found).

| method | signature | called from |
|---|---|---|
| `initSettings` | `public ModSettings initSettings()` — if present, return type must be assignable to `ModSettings` ("initSettings must return a ModSettings class") | `ModLoader.loadMods` right after all mods' classes are loaded, BEFORE patches are applied |
| `preInit` | `public void preInit()` | `GlobalData.loadAll`, before core registries |
| `init` | `public void init()` | after `registerCore()` of all registries + `CommandsManager.registerCoreCommands()`, before registries close |
| `initResources` | `public void initResources()` | client only; after textures/shaders loaded and `Settings.loadClientSettings()` |
| `postInit` | `public void postInit()` | after `Settings.loadBanned()`, end of loading |
| `dispose` | `public void dispose()` | `LoadedMod.dispose()` on game unload |

Exact order in `ModLoader.loadMods(boolean)` + `GlobalData.loadAll(boolean)`:
1. for each enabled mod: `LoadedMod.loadClasses` (class load + entry instantiation)
2. for each: `LoadedMod.initSettings()` (stores result in private `settings`)
3. for each: `LoadedMod.applyPatches` (ByteBuddy)
4. `Settings.loadModSettings(boolean)` (reads cfg, calls `applyLoadData`)
5. `preInit` -> core registration -> `init` -> (client) mod resources, `initResources` -> `postInit`.

During each call `LoadedMod.runningMod` is set: `public static LoadedMod LoadedMod.getRunningMod()` and
`public static boolean LoadedMod.isRunningModClientSide()` are only meaningful inside lifecycle methods (reset afterwards).
Exceptions in lifecycle methods become `ModRuntimeException`/`ModLoadException` ("Error during ModEntry.init", ...).

`LoadedMod` public fields: `id, name, version, gameVersion, author, description` (String), `clientside` (boolean),
`depends, optionalDepends` (String[]), `modInfo` (Map<String,String>), `jarFile` (JarFile), `loadLocation` (ModLoadLocation),
`preview` (GameTexture), `initError, runError` (boolean). Methods: `getSettings()`, `isEnabled()`, `hasLoaded()`,
`getModDebugString()`, `getModNameString()`.
`ModLoader` statics: `getEnabledMods()`, `getNotEnabledMods()`, `getAllMods()` (List<LoadedMod>), `getModsHash()`,
`hasLoadedMods()`, `getModName(String)`.

```java
package soloassist;

import necesse.engine.modLoader.LoadedMod;
import necesse.engine.modLoader.ModSettings;
import necesse.engine.modLoader.annotations.ModEntry;

@ModEntry
public class SoloAssist {
    public static AssistSettings settings;
    public SoloAssist() {}
    public ModSettings initSettings() { settings = new AssistSettings(); return settings; }
    public void preInit() {}
    public void init() {
        LoadedMod self = LoadedMod.getRunningMod();
        System.out.println("SoloAssist init, mod id=" + self.id + " clientside=" + self.clientside);
    }
    public void initResources() {}
    public void postInit() {}
    public void dispose() {}
}
```
[tested: compiles]

## 5. Patches (necesse.engine.modLoader.classes.ModPatchClasses)

Annotations (all `@Target(TYPE)`, RUNTIME; package `necesse.engine.modLoader.annotations`):
- `@ModMethodPatch`: `Class<?> target()`, `String name()`, `Class<?>[] arguments()`, `int priority()` (has default).
  **`arguments` has NO default -> must always be written**, use `arguments = {}` for no-arg methods.
- `@ModConstructorPatch`: `Class<?> target()`, `Class<?>[] arguments()` (no default), `int priority()` (default).
- `@ModCustomPatch`: `Class<?> target()`, `int priority()` (default); the class must declare a method annotated
  `@ModCustomPatchMethod` (`@Target(METHOD)`, no members) with exactly one parameter of type `net.bytebuddy.asm.Advice` and
  return type exactly `net.bytebuddy.asm.AsmVisitorWrapper`; invoked as `method.invoke(null, Advice.to(patchClass))` => must be
  **public static**. Otherwise: "@ModCustomPatch must have a static method annotated with @ModCustomPatchMethod taking an
  Advice.class parameter and returning an AsmVisitorWrapper object".

How they are applied (from bytecode of `applyPatches` and its lambdas):
- Method patch: `builder.visit(Advice.to(patchClass).on(isMethod().and(named(name)).and(takesArguments(arguments))))`
- Constructor patch: `builder.visit(Advice.to(patchClass).on(isConstructor().and(takesArguments(arguments))))`
- Installed with `new AgentBuilder.Default().disableClassFormatChanges().with(RedefinitionStrategy.RETRANSFORMATION)
  ... .type(ElementMatchers.is(targetClass)).transform(...).installOn(instrumentation)`;
  `Instrumentation` comes from `net.bytebuddy.agent.ByteBuddyAgent.install()` (self-attach).
- Patches sorted by `priority` (`GameUtils.insertSortedList` with `Comparator.comparingInt`).

Consequences / constraints:
- `Advice.on` is an `AsmVisitorWrapper.ForDeclaredMethods` and the type matcher is `is(targetClass)`: **`target` must be the
  class that DECLARES the method** (not a subclass inheriting it, not an interface/abstract declaration without a body). To
  affect an override, target the overriding class.
- If nothing matched, only a warning is logged: `<id> advice class "<name>" did not complete any patches. Are you sure you're
  targeting the right class and method?` (in `GameLog.warn`); success logs `<id> transformed <Class>.<name>(args)`.
- `disableClassFormatChanges()` + retransformation: no new fields/methods can be added to game classes; only method bodies change.
- Patch classes are found by scanning every class in the mod jar (any package). Patch class may be any class in the mod jar.
- Advice methods: `public static`, in a public class; with default `inline = true` the advice bytecode is copied into the game
  method, so it may only touch members accessible from the game class: public classes, **public static** fields/methods of the
  mod. No lambdas/private helpers inside advice methods (call a public static helper instead). [inferred]
- Works with the bundled Byte Buddy 1.12.8 `net.bytebuddy.asm.Advice` nested annotations present in the jar:
  `OnMethodEnter(skipOn, prependLineNumber, inline, suppress)`, `OnMethodExit(repeatOn, onThrowable, backupArguments, inline,
  suppress)`, `This(readOnly, typing, optional)`, `Argument(value, readOnly, typing, optional)`, `AllArguments`,
  `Return(readOnly, typing)`, `Enter`, `Exit`, `Local`, `Thrown`, `FieldValue(value, declaringType, readOnly, typing)`,
  `Origin`, `StubValue`, `Unused`; skip markers `Advice.OnNonDefaultValue`, `Advice.OnDefaultValue`.
  `FieldValue` reads/writes private fields of the target (handy, no reflection needed).
- Static target methods: just omit `@Advice.This`. Constructors: `@Advice.This` is only usable in `OnMethodExit`. [inferred]
- Illegal patch targets (`ModLoader.isIllegalModPatch(ModClassSignature)`, patch is skipped with
  "<id> tried to perform patch on illegal signature"): `WorldSettings.setupBeforeConnectedPacket(PacketWriter)`,
  `WorldSettings.applyBeforeConnectedPacket(PacketReader)`, `LoadedMod.isResponsibleForError(Throwable)`,
  `LoadedMod.hasEdited(StackTraceElement)`, `ModLoader.getResponsibleMods(Iterable)`, and everything in
  `PacketServerStatus`, `PacketServerStatusRequest`, `PacketPing`, `PacketConnectRequest`, `necesse.reports.ReportUtils`,
  `BasicsData`, `CrashReportData`, `necesse.engine.GameCrashLog`, `ModCrashJFrame`, `GeneralModdingCrashJFrame`, `CrashJFrame`,
  `necesse.gfx.forms.presets.FeedbackForm`.
- Patched signatures are recorded per mod (`editedSignatures`) and used to blame the mod in crash reports
  (`LoadedMod.isResponsibleForError`).

Examples [tested: compile against Necesse.jar]. Targets verified with javap: `necesse.entity.mobs.PlayerMob` declares
`public void clientTick()`; `necesse.entity.mobs.Mob` declares `public float getSpeed()`, `public int getMaxHealth()`.

```java
package soloassist.patches;

import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.entity.mobs.PlayerMob;
import net.bytebuddy.asm.Advice;

@ModMethodPatch(target = PlayerMob.class, name = "clientTick", arguments = {})
public class PlayerClientTickPatch {
    public static volatile long ticks;                 // public static: reachable from inlined code

    @Advice.OnMethodExit
    public static void onExit(@Advice.This PlayerMob player) {
        ticks++;
    }
}
```
```java
// skip original + replace return value
@ModMethodPatch(target = Mob.class, name = "getSpeed", arguments = {}, priority = 0)
public class MobSpeedPatch {
    @Advice.OnMethodEnter(skipOn = Advice.OnNonDefaultValue.class)
    public static boolean onEnter(@Advice.This Mob mob) {
        return false;                                  // true => original body skipped
    }
    @Advice.OnMethodExit
    public static void onExit(@Advice.This Mob mob, @Advice.Enter boolean skipped,
                              @Advice.Return(readOnly = false) float speed) {
        if (skipped) speed = 0f;
    }
}
```
```java
// custom matcher
@ModCustomPatch(target = Mob.class)
public class CustomPatch {
    @ModCustomPatchMethod
    public static AsmVisitorWrapper build(Advice advice) {
        return advice.on(ElementMatchers.isMethod().and(ElementMatchers.named("getMaxHealth"))
                .and(ElementMatchers.takesArguments(0)));
    }
    @Advice.OnMethodExit
    public static void onExit(@Advice.Return(readOnly = false) int value) { }
}
```
Method-with-arguments form: `@ModMethodPatch(target = X.class, name = "foo", arguments = {int.class, String.class})` and
`@Advice.Argument(0) int a` / `@Advice.Argument(value = 1, readOnly = false) String b`.

## 6. ModSettings

```java
public abstract class necesse.engine.modLoader.ModSettings {
  public ModSettings();
  public abstract void addSaveData(necesse.engine.save.SaveData);
  public abstract void applyLoadData(necesse.engine.save.LoadData);
}
```
- Returned from the entry's `initSettings()`; retrieve later via `LoadedMod.getSettings()` (or keep your own static reference).
- File: `necesse.engine.Settings.clientModDir(LoadedMod)` (public static String) = `GlobalData.cfgPath() + "/mods/" + mod.id +
  ".cfg"` => `~/Library/Application Support/Necesse/cfg/mods/<id>.cfg`.
- Content (`Settings.getModSaveData`, private): root SaveData containing `SETTINGS = { ...your addSaveData... }` plus
  `CONTROLS = { <controlId> = <key>, ... }` for `Control`s whose `mod` field is this mod and a `CONTROLLER` section. The
  `SaveData`/`LoadData` passed to your methods is the `SETTINGS` component. Nothing is written if everything is empty.
- Load: `Settings.loadModSettings(boolean)` (public static) after patches; if the file is missing it first saves defaults.
- Save: private `Settings.saveModSettings()` is called from **`Settings.saveClientSettings()`** (public static) and
  `saveServerSettings()`, `loadClientSettings()`, `loadServerSettings()`. So to persist a change made at runtime call
  `necesse.engine.Settings.saveClientSettings();`.
- Keybinds: `necesse.engine.input.Control.addModControl(T extends Control)` (public static), constructors
  `Control(int key, String id)` / `Control(int, String, GameMessage)` etc.; saved automatically in the same cfg.

```java
public class AssistSettings extends ModSettings {
    public boolean espEnabled = true;
    public int radarRange = 40;
    @Override public void addSaveData(SaveData save) {
        save.addBoolean("espEnabled", espEnabled);
        save.addInt("radarRange", radarRange);
    }
    @Override public void applyLoadData(LoadData save) {
        espEnabled = save.getBoolean("espEnabled", espEnabled, false);   // (name, default, printWarning)
        radarRange = save.getInt("radarRange", radarRange, false);
    }
}
```
[tested: compiles]. Resulting file looks like `{ SETTINGS = { espEnabled = true, radarRange = 40 } }` (tab-indented).
Useful SaveData adders: `addBoolean/addInt/addFloat/addLong/addDouble/addEnum/addSafeString/addUnsafeString/addColor/addPoint/
addStringList/addIntArray/addSaveData(SaveData)`; LoadData getters mirror them with `(String name, T default, boolean warn)`
overloads, plus `getFirstLoadDataByName(String)`, `hasLoadDataByName(String)`.

## 7. Achievements, save flags, clientside, singleplayer

- **Achievements are not disabled by mods.** The only gate is `necesse.engine.world.WorldSettings.achievementsEnabled()` =
  `!allowCheats && !creativeMode` (checked in `BoolAchievement.markCompleted(ServerClient)` / `IntAchievement`). No class under
  `necesse/engine/achievements` or `necesse/engine/playerStats` references `modLoader`. Do not call
  `WorldSettings.enableCheats()` / `enableCreativeMode(boolean)` from the mod: those permanently disable achievements for the world.
- **The world save records the mod list**: `necesse.engine.world.WorldEntity` writes a `MODS` section from
  `ModLoader.getEnabledMods()` (ALL enabled mods, clientside included; `ModSaveInfo` = id, name, version, type) and reads it into
  `public ArrayList<ModSaveInfo> WorldEntity.lastMods`. When loading a world, `MainMenu` calls
  `ModLoader.matchesCurrentMods(WorldSave)` (size + id + version, in order); on mismatch it shows `ModSaveListMismatchForm`
  (locale keys `modmismatchworld`, `modloadsaveanyway`, `useworldmods`, back) — a confirmation dialog, not a block. So the first
  time the existing solo world is opened with the new mod, and after every mod version bump, expect this prompt; choose
  load anyway. Removing the mod later triggers the same prompt once; clientside mods add no content so nothing breaks.
- **clientside = true** effects:
  - `ModLoader.generateModsHash()` skips clientside mods, so the hash sent in `PacketConnectRequest` / compared by servers
    (`PacketModsMismatch`) is unaffected -> mod can also join unmodded servers. UI text `ui.modclientside` =
    "Servers or connected clients do not need this mod".
  - Registration is forbidden while the clientside mod is the running mod: e.g. `BuffRegistry.registerBuff` throws
    "Client/server only mods cannot register buffs", `PacketRegistry.registerPacket` "…cannot register packets"; the same
    `LoadedMod.isRunningModClientSide()` check exists in Item/Mob/Object/Tile/Projectile/Container/LevelEvent/Pickup/
    Enchantment/Biome/Level/GND/Music/DamageType/LogicGate/Settler*/Incursion*/WorldEvent/JournalChallenge/
    SettlementNotificationRegistry/SettlementWorkZoneRegistry and `necesse.gfx.ThemeColorRegistry`.
    => a clientside mod must not register items/buffs/packets/containers/settlement notifications; it is limited to patches,
    controls (`Control.addModControl`), settings, and its own UI/draw code.
  - If the assistant needs custom packets or registry content, set `clientside = false` (fine for solo; only affects joining
    other servers).
- **Singleplayer**: client and integrated server run in the same JVM ("Started singleplayer server on world ..." in the log) and
  patches are applied to the system class loader's classes, so a patch on shared classes (e.g. `Mob`, `PlayerMob`) runs for both
  the client-side and server-side instances. Guard client-only logic (e.g. patch `clientTick`, or check the mob/level side).
  Patches work regardless of the `clientside` flag.

## 8. Not resolved / caveats

- Whether `ByteBuddyAgent.install()` self-attach succeeds on this macOS bundled JRE cannot be confirmed without running the
  game (jna jars are on the class path, which Byte Buddy uses as an attach fallback).
- Advice inlining/visibility rules and the `--release 8` recommendation are Byte Buddy general behaviour, not verified at runtime.
- `LoadData` script grammar was verified by round-trip (`SaveData.getScript()` output and `new ModInfoFile(String)` parse), not
  by reading the full `SaveComponent.compile` bytecode; stick to the exact layout shown in section 3.
- `ResourceEncoder.addModResources(LoadedMod)` (mod `resources/` folder handling) was not traced beyond `resources/preview.png`.
