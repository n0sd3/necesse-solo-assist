# Necesse API: input, keybinds, chat, client commands, tick hooks, typing focus

Source: javap on Necesse.jar (build present on disk 2026-12-19). Everything below is copied from javap
signatures / bytecode. "(bytecode)" = behaviour verified by reading `javap -c`.
ByteBuddy 1.12.8 ships in `Resources/lib/` (byte-buddy-1.12.8.jar, byte-buddy-agent-1.12.8.jar), NOT inside Necesse.jar.

---------------------------------------------------------------------------------------------------
## 0. Mod lifecycle (needed to know WHERE to register things)

`necesse.engine.modLoader.annotations.ModEntry` (marker annotation, no members).
`necesse.engine.modLoader.classes.EntryClass` instantiates the entry class with its no-arg constructor
and looks up methods BY NAME: `preInit`, `init`, `initResources`, `postInit`, `initSettings`
(must return `necesse.engine.modLoader.ModSettings`), `dispose`.

Order inside `public static void necesse.engine.GlobalData.loadAll(boolean) throws ModLoadException` (bytecode):
1. `ModLoader.loadMods(Z)` -> `Localization.loadModsLanguage()` -> `Settings.loadModSettings(Z)`
2. every mod `preInit()`
3. `GameRegistry.registerCore()` ..., `CommandsManager.registerCoreCommands()`
4. every mod `init()`
5. game registries `closeRegistry()`
6. (client only) `Settings.loadClientSettings()`  -> calls `Control.loadControls()` if not loaded, then
   `Settings.loadModSettings(Z)` again, which restores saved mod keybinds (see 1.3)
7. every mod `initResources()`
8. every mod `postInit()`
9. `Recipes.closeModRecipeRegistry()`, `WorldGenerator.closeRegistry()`, **`CommandsManager.closeRegistry()`**

=> Register Controls in `init()` (before step 6 so the saved rebind is applied).
=> Register chat commands in `init()` or `postInit()` (before step 9).

`necesse.engine.modLoader.LoadedMod`: `public static LoadedMod getRunningMod()` (non-null only while a mod
lifecycle method is running), `public final String id, name, version; public final boolean clientside;`

---------------------------------------------------------------------------------------------------
## 1. Input

### 1.1 necesse.engine.input.Control  (public class)
Constructors (all public):
```
Control(int key, String id)                                   // text = new LocalMessage("controls", id), overlap group "default"
Control(int key, String id, String overlapGroup)              // text = new LocalMessage("controls", id)
Control(int key, String id, GameMessage text)
Control(int key, String id, GameMessage text, String overlapGroup)
```
The ctor stores `mod = LoadedMod.getRunningMod()` (bytecode).
Public fields: `final int defaultKey; final GameMessage text; GameMessage tooltip; final String id; final LoadedMod mod; ControllerButtonState controllerState;`
Private: `int key; boolean isPressed; boolean isReleased; InputEvent activateEvent;`
Instance methods (public):
```
Control setTooltip(GameMessage)
void changeKey(int)      void restoreDefaultKey()     boolean isDefaultBind()
void activate(InputEvent)   void reset()
boolean isDown()                    // window focused && activateEvent!=null && !activateEvent.isUsed() && activateEvent.state
boolean isPressed()                 // activateEvent!=null && !activateEvent.isUsed() && isPressed   (edge, one FRAME)
boolean isPressedIgnoreMouseOver()  // as isPressed but tolerates events only "used by mouse over"
boolean isReleased()                // edge, one frame
InputEvent getEvent()   boolean isMouseWheel()   int getKey()   String getKeyName()   String getDefaultKeyName()
boolean overlaps(Control)
```
Static methods (public):
```
static <T extends Control> T addModControl(T)      // THE mod registration entry point
static Control getControl(String id)               // null if unknown
static Iterable<Control> getControls()             static Stream<Control> streamControls()
static Iterable<Control.ControlGroup> getGroups()  static Stream<Control.ControlGroup> streamGroups()
static void loadControls()                         static boolean isControlsLoaded()
static void tickControlInputs(Input, boolean isTyping, TickManager)
static void resetControls()
```
`private static <T extends Control> T addControl(T, Control.ControlGroup)` is private (do not call).

`addModControl` (bytecode): throws `IllegalStateException("Cannot add controls when outside mod loading")`
if `LoadedMod.getRunningMod()==null`; puts the control in a per-mod `ControlGroup(Integer.MAX_VALUE, new StaticMessage(...))`
(so it shows up in the controls settings list under the mod's group and is rebindable);
`addControl` throws `NullPointerException("ERROR: Conflicted control name: Could not add ...")` on duplicate id.
There is NO vanilla caller of `addModControl` in the jar (it exists purely for mods).

Vanilla static Control fields (all `public static Control`): MOUSE1, MOUSE2, MOVE_UP, MOVE_DOWN, MOVE_LEFT,
MOVE_RIGHT, MOVE_TO_MOUSE, INVENTORY, HEALTH_POT, MANA_POT, BUFF_POTS, EAT_FOOD, USE_MOUNT, SET_ABILITY,
TRINKET_ABILITY, PLACE_TORCH, EXPRESSION_WHEEL, OPEN_ADVENTURE_PARTY, OPEN_ADVENTURE_JOURNAL, OPEN_SETTLEMENT,
SMART_MINING, LOOT_ALL, SORT_INVENTORY, QUICK_STACK, NEXT_HOTBAR, PREV_HOTBAR, HOTBAR_SLOT_0..9, ITEM_SET_0..3,
SHOW_MAP, SCOREBOARD, HIDE_CURSOR, HIDE_UI, SCREENSHOT, ZOOM_IN, ZOOM_OUT, PIPETTE, ERASER, DEBUG_INFO, DEBUG_HUD,
INV_LOCK, INV_QUICK_MOVE, INV_QUICK_TRASH, INV_QUICK_DROP, CRAFT_10, CRAFT_ALL;
`public static Control[] HOTBAR_SLOTS, ITEM_SETS`.

### 1.2 How controls are updated (bytecode)
`ClientGameLoop.update()` -> every FRAME: `Platform.getInputManager().tick(TickManager)` ->
```
boolean typing = formManager != null && (FormTypingComponent.isCurrentlyTyping() || formManager.isControllerKeyboardOpen());
Input input = WindowManager.getWindow().getInput();
input.tick(typing, tickManager);
Control.tickControlInputs(input, typing, tickManager);
```
`tickControlInputs`: for each control, if key != -1 and NOT (key is a keyboard key && typing): for each
`input.getEvents()` whose `getID()==control.getKey()` -> `control.activate(event)`; if nothing matched -> `control.reset()`.
Consequences:
* `isPressed()` / `isReleased()` are true for exactly ONE FRAME, not one game tick. Game ticks are 20/s
  (`TickManager.ticksPerSec = 20`, `msPerTick = 50`). Polling `isPressed()` only inside a game-tick hook
  (`Client.tick`) WILL MISS presses at high FPS. Poll edges in a per-frame hook (see section 4).
* Keyboard-bound controls are automatically suppressed (reset) while a text field is being typed in.
  Mouse-bound controls are not.
* `isDown()` stays true while the key is held (the down event stays as `activateEvent` until a release event arrives).

### 1.3 Persistence of mod keybinds (bytecode, necesse.engine.Settings)
`private static SaveData getModSaveData(LoadedMod, ModSettings)` writes a `CONTROLS` section containing
`control.id -> control.getKey()` for every control whose `control.mod == mod`;
`private static void loadModSettings(LoadedMod, ModSettings, LoadData)` reads it back with
`control.changeKey(load.getInt(control.id, control.getKey()))`. Works even if the mod has no `initSettings`
(ModSettings null is handled). Saved via `public static void Settings.saveClientSettings()`.

### 1.4 necesse.engine.input.InputID  (public class, `public static final int`)
Keyboard codes ARE the GLFW key codes (verified values): KEY_SPACE=32, KEY_0=48..KEY_9=57, KEY_A=65..KEY_Z=90,
KEY_GRAVE_ACCENT=96, KEY_ESCAPE=256, KEY_ENTER=257, KEY_TAB=258, KEY_INSERT=260, KEY_UP=265, KEY_PAGE_UP=266,
KEY_HOME=268, KEY_END=269, KEY_SCROLL_LOCK=281, KEY_F1=290..KEY_F12=301..KEY_F25=314, KEY_KP_0=320,
KEY_LEFT_SHIFT=340, KEY_LEFT_CONTROL=341, KEY_LEFT_ALT=342, KEY_MENU=348, KEY_UNKNOWN=-1.
Also present: KEY_APOSTROPHE, KEY_COMMA, KEY_MINUS, KEY_PERIOD, KEY_SLASH, KEY_SEMICOLON, KEY_EQUAL,
KEY_LEFT_BRACKET, KEY_BACKSLASH, KEY_RIGHT_BRACKET, KEY_WORLD_1/2, KEY_BACKSPACE, KEY_DELETE, KEY_RIGHT, KEY_LEFT,
KEY_DOWN, KEY_PAGE_DOWN, KEY_CAPS_LOCK, KEY_NUM_LOCK, KEY_PRINT_SCREEN, KEY_PAUSE, KEY_KP_1..9, KEY_KP_DECIMAL,
KEY_KP_DIVIDE, KEY_KP_MULTIPLY, KEY_KP_SUBTRACT, KEY_KP_ADD, KEY_KP_ENTER, KEY_KP_EQUAL, KEY_LEFT_SUPER,
KEY_RIGHT_SHIFT, KEY_RIGHT_CONTROL, KEY_RIGHT_ALT, KEY_RIGHT_SUPER, GAMEPAD_*.
Non-keyboard (Necesse-specific negatives): LEFT_CLICK=-100, RIGHT_CLICK=-99, MOUSE_WHEEL_CLICK=-98,
MOUSE_MOVE=-101, MOUSE_SCROLL_DOWN=-102, MOUSE_SCROLL_UP=-103, CONTROLLER_BUTTON=-104, REPEAT_EVENT=-105,
CHARACTER_EVENT=-1, INVALID_EVENT=-1000.
A Control with key `-1` is "unbound" (vanilla CRAFT_ALL uses -1 as its default).

### 1.5 necesse.engine.input.Input  (raw polling, bypasses Control)
Get it: `necesse.engine.window.WindowManager.getWindow()` (public static, returns `GameWindow`) `.getInput()`.
```
public List<InputEvent> getEvents()        public InputEvent getEvent(int id)
public boolean isPressed(int id)           public boolean isReleased(int id)
public boolean hasChanged(int id)          public boolean isKeyDown(int id)
public InputPosition mousePos()            public void clearInput()
public static boolean isTyping;            public static InputPosition mousePos;
public static String getName(int id)       public static int getSystemControlKey()
```
`GameWindow`: `public abstract boolean isFocused()`, `public Input getInput()`, `public InputPosition mousePos()`,
`public int getHudWidth()`, `getHudHeight()`, `getSceneWidth()`.
NOTE: raw `Input.isKeyDown/isPressed` are NOT gated on typing - check section 5 yourself.

### 1.6 necesse.engine.input.InputEvent (public class)
`public final boolean state` (true = down), `public final InputPosition pos`, `public final long tick, frame`.
`int getID()`, `boolean isKeyboardEvent()`, `isMouseClickEvent()`, `isMouseWheelEvent()`, `isMouseMoveEvent()`,
`isCharacterEvent()`, `isControllerEvent()`, `void use()`, `boolean isUsed()`, `void useMove()`, `boolean isMoveUsed()`,
`String getChar()`, `double getMouseWheelX()/getMouseWheelY()`;
statics `isKeyboardEvent(int)`, `isMouseClickEvent(int)`, ...
Call `control.getEvent().use()` after handling a hotkey to stop vanilla code from also reacting to it.

### 1.7 Snippet
```java
import necesse.engine.input.Control;
import necesse.engine.input.InputID;
import necesse.engine.localization.message.StaticMessage;
import necesse.engine.modLoader.annotations.ModEntry;

@ModEntry
public class AssistantMod {
    public static Control TOGGLE_ESP;
    public static Control HOLD_AIM;

    public void init() {   // must be init(): before Settings.loadClientSettings restores rebinds
        TOGGLE_ESP = Control.addModControl(new Control(InputID.KEY_F6, "assistant_toggleesp", new StaticMessage("Toggle ESP")));
        HOLD_AIM   = Control.addModControl(new Control(InputID.KEY_LEFT_ALT, "assistant_holdaim", new StaticMessage("Aim assist (hold)")));
    }
}
// per FRAME:
if (AssistantMod.TOGGLE_ESP.isPressed()) { espOn = !espOn; }
boolean aiming = AssistantMod.HOLD_AIM.isDown();
```
(The 2-arg ctor `new Control(key, id)` uses `new LocalMessage("controls", id)`, i.e. needs a locale entry
`controls.<id>`; the GameMessage ctor with StaticMessage avoids needing a locale file.)

---------------------------------------------------------------------------------------------------
## 2. Chat / floating text

### 2.1 Local chat message
`necesse.engine.network.client.Client`: `public final necesse.gfx.forms.components.chat.ChatMessageList chat;`
`necesse.gfx.forms.components.chat.ChatMessageList` (public):
```
ChatMessage addMessage(String)                       // builds FairType with ChatMessage.fontOptions, applies ChatMessage.getParsers, also prints "Chat > ..." to stdout
ChatMessage addMessage(necesse.gfx.fairType.FairType)
<T extends ChatMessage> T addMessage(T)
ChatMessage addOrModifyMessage(String identifier, String text)     // update-in-place message (good for a status line)
ChatMessage addOrModifyMessage(String identifier, FairType)
void removeMessage(ChatMessage)       boolean removeMessagesIf(Predicate<? super ChatMessage>)
void addListener(ChatMessageListener) void removeListener(ChatMessageListener)
public static final int maxSavedMessages
```
Purely local (nothing is sent to the server; vanilla sends `PacketChatMessage` separately in `ChatBoxForm.submitMessage`).
Colour: `necesse.gfx.GameColor` enum (WHITE, BLACK, LIGHT_GRAY, DARK_GRAY, GRAY, RED, GREEN, BLUE, YELLOW, CYAN,
PURPLE, ITEM_*, RAINBOW, ...) `public String getColorCode()`; vanilla prefixes strings with it
(`GameColor.RED.getColorCode() + "Error executing command ..."`). Also `public static String getCustomColorCode(java.awt.Color)`.
```java
client.chat.addMessage(GameColor.YELLOW.getColorCode() + "[Assistant] raid incoming");
client.chat.addOrModifyMessage("assistant_status", "ESP: on");
```
Inside a command use the supplied `CommandLog` instead: `log.add(String)` / `log.add(GameMessage)` / `log.add(FairType)`;
static `CommandLog.print(Client, ServerClient, String)` also exists.

### 2.2 Centre-screen transient message
`Client`: `public void setMessage(String, java.awt.Color)` (5 s), `setMessage(String, Color, float seconds)`,
`setMessage(GameMessage, Color)`, `setMessage(GameMessage, Color, float)`.

### 2.3 World-space floating text (level HUD)
`necesse.level.maps.Level`: `public final necesse.level.maps.hudManager.HudManager hudManager;`
`HudManager`: `public <T extends HudDrawElement> T addElement(T)`, `int removeElements(Predicate<HudDrawElement>)`,
`Iterable<HudDrawElement> getElements()`.
`necesse.level.maps.hudManager.floatText.FloatTextFade extends FloatText extends HudDrawElement`:
```
public FloatTextFade(int x, int y, necesse.gfx.gameFont.FontOptions)
public FloatTextFade(int x, int y, String text, FontOptions)        // x,y = level pixel coords
public int riseTime, hoverTime, fadeOutTime, fadeInTime, heightIncrease, expandTime, typeWriterExpandTime;
public boolean avoidOtherText, typeWriterExpandFromCenter;
public void setText(String)  public String getText()  public void setPos(int,int)  public int getAnchorX()/getAnchorY()
```
`UniqueFloatText extends FloatTextFade`: `public UniqueFloatText(int x, int y, String text, FontOptions, String uniqueType)`
and `(int, int, String, FontOptions)`; `public final String uniqueType` (replaces previous text of same type).
Other subclasses: `ChatBubbleText(Mob, String)` (constructor seen in ChatBoxForm bytecode), `DamageText`, `ItemPickupText`.
`FontOptions`: `public FontOptions(int size)`, `color(java.awt.Color)`, `color(int,int,int)`, `outline()`, `size(int)` (fluent).
Vanilla idiom (Client.tick bytecode): `new UniqueFloatText(player.getX(), player.getY(), text, new FontOptions(16).outline(), "thought")`
then `hoverTime = 6000`, then `getLevel().hudManager.addElement(...)`.
```java
PlayerMob p = client.getPlayer();
UniqueFloatText t = new UniqueFloatText(p.getX(), p.getY() - 40, "Low HP!", new FontOptions(16).outline().color(java.awt.Color.RED), "assistant_warn");
t.hoverTime = 2000;
client.getLevel().hudManager.addElement(t);
```

### 2.4 Screen-space floating text
`necesse.gfx.Renderer`: `public static necesse.engine.screenHudManager.ScreenHudManager hudManager;`
`ScreenHudManager`: `public <T extends ScreenHudElement> T addElement(T)`.
`necesse.engine.screenHudManager.ScreenFloatTextFade`: `public ScreenFloatTextFade(int x, int y, String, FontOptions)`,
fields `riseTime, hoverTime, fadeTime, expandTime, avoidOtherText`; also `UniqueScreenFloatText`.

---------------------------------------------------------------------------------------------------
## 3. Commands

### 3.1 necesse.engine.commands.CommandsManager
```
public static <T extends ChatCommand> T registerClientCommand(T)   // throws IllegalStateException("Command registration is closed") after closeRegistry()
public static <T extends ChatCommand> T registerServerCommand(T)
public static void registerCoreCommands()      public static void closeRegistry()
public boolean runClientCommand(ParsedCommand) public boolean runServerCommand(ParsedCommand, ServerClient)
public List<ChatCommand> getClientCommands() / getServerCommands() / getCommands()
public final Server server;  public final Client client;
```
Instance reachable as `client.commandsManager` (`public final CommandsManager` on Client).
Dispatch (bytecode `ChatBoxForm.submitMessage(String)`): text starting with "/" ->
`client.commandsManager.runClientCommand(new ParsedCommand(text.substring(1)))`; only if that returns false is
the text sent to the server as `PacketChatMessage`. `runClientCommand` matches `ChatCommand.name` with
`equalsIgnoreCase`, skips `onlyForHelp()` commands, checks `havePermissions(client, server, null)`, calls
`run(client, server, null, args, log)` and `log.printLog()`. Exceptions are caught and reported
("Error executing command ..."). Client commands therefore work as `/name args` in chat; a client command
shadows a server command with the same name.

### 3.2 Base classes
`public abstract class necesse.engine.commands.ChatCommand implements Comparable<ChatCommand>`
```
public final String name;  public final PermissionLevel permissionLevel;
public ChatCommand(String name, PermissionLevel)
public abstract String getUsage();   public abstract String getAction();
public abstract boolean run(Client, Server, ServerClient, ArrayList<String> args, CommandLog);
public abstract List<AutoComplete> autocomplete(Client, Server, ServerClient, String[]);
public abstract String getCurrentUsage(Client, Server, ServerClient, String[]);
public boolean isCheat(); bypassPermissions(); shouldBeListed(); onlyForHelp(); autocompleteOnServer();
public boolean havePermissions(Client, Server, ServerClient);
```
`public abstract class necesse.engine.commands.ModularChatCommand extends ChatCommand`  <- extend this one
```
public ModularChatCommand(String name, String action, PermissionLevel, boolean isCheat, CmdParameter... parameters)
public abstract void runModular(Client client, Server server, ServerClient serverClient, Object[] args, String[] errors, CommandLog logs);
public final boolean run(...)   // parses parameters then calls runModular
```
`necesse.engine.commands.PermissionLevel` enum: USER, CREATIVESETTINGS, MODERATOR, ADMIN, OWNER, SERVER.
`necesse.engine.commands.CmdParameter` ctors:
```
CmdParameter(String name, ParameterHandler<?> param)
CmdParameter(String name, ParameterHandler<?> param, CmdParameter... extraParams)
CmdParameter(String name, ParameterHandler<?> param, boolean optional, CmdParameter... extraParams)
CmdParameter(String name, ParameterHandler<?> param, boolean optional, boolean partOfUsage, CmdParameter... extraParams)
```
Handlers in `necesse.engine.commands.parameterHandlers`: `IntParameterHandler()` / `(Integer default)`,
`FloatParameterHandler()` / `(Float)`, `BoolParameterHandler()` / `(Boolean)`, `StringParameterHandler()` /
`(String default, String... autoCompletes)`, `PresetStringParameterHandler(String... presets)` /
`(boolean, String...)`, `RestStringParameterHandler()`, `EnumParameterHandler`, `ItemParameterHandler`,
`BuffParameterHandler`, `TileParameterHandler`, `MultiParameterHandler`, ... (base `ParameterHandler<T>` is abstract with
`autocomplete`, `parse`, `tryParse`, `getDefault`).
`necesse.engine.commands.CommandLog`: `void add(String)`, `add(GameMessage)`, `add(FairType)`, `addConsole(String)`.
`necesse.engine.commands.ParsedCommand`: `public ParsedCommand(String)`, fields `fullCommand, commandName, String[] args`.

### 3.3 Vanilla example structure (ZoomClientCommand, bytecode)
```java
public class ZoomClientCommand extends ModularChatCommand {
    public ZoomClientCommand() {
        super("zoom", "Sets zoom level", PermissionLevel.USER, false,
              new CmdParameter("percent", new IntParameterHandler(), false /*optional*/));
    }
    public void runModular(Client client, Server server, ServerClient serverClient, Object[] args, String[] errors, CommandLog logs) {
        int percent = (Integer) args[0];
        ... logs.add("Changed zoom level to " + percent + "%");
    }
}
```
Ready-made helpers in `necesse.engine.commands.clientCommands`:
* `VoidClientCommand(String name, String action, PermissionLevel, BiConsumer<Client, CommandLog> logic)` - no-arg command from a lambda.
* `BoolClientCommand(String name, String action, PermissionLevel, [String,] BoolClientCommand.BoolCommandLogic)` and
  `static BoolClientCommand create(String name, String action, PermissionLevel, Class owner, String staticFieldName, Object instance)` -
  toggles a boolean field by reflection (vanilla: `create("alwayslight","Toggles always light",..., Settings.class,"alwaysLight", ...)`).
Other vanilla client commands: HelpClientCommand, MaxFPSClientCommand, ObjectHitboxesClientCommand,
PanningCameraClientCommand, ReloadClientCommand, WalkDirectionClientCommand, DebugClientClientCommand, ...

### 3.4 Snippet
```java
public void init() {
    CommandsManager.registerClientCommand(new VoidClientCommand("esp", "Toggles assistant ESP", PermissionLevel.USER,
        (client, log) -> { Assistant.esp = !Assistant.esp; log.add("ESP " + (Assistant.esp ? "on" : "off")); }));
    CommandsManager.registerClientCommand(new ModularChatCommand("radar", "Sets radar range", PermissionLevel.USER, false,
            new CmdParameter("tiles", new IntParameterHandler(30), true)) {
        public void runModular(Client client, Server server, ServerClient sc, Object[] args, String[] errors, CommandLog logs) {
            Assistant.radarRange = (Integer) args[0];
            logs.add("Radar range " + Assistant.radarRange);
        }
    });
}
```

---------------------------------------------------------------------------------------------------
## 4. Client tick / frame hooks

### 4.1 Call chain (bytecode)
`necesse.engine.gameLoop.ClientGameLoop.update()` (every frame):
`InputManager.tick(TickManager)` (controls) -> `runGameLoopListenersFrameTick(GameWindow)` ->
`GlobalData.getCurrentState().frameTick(TickManager, GameWindow)` -> ... draw.
`necesse.engine.state.MainGame.frameTick(TickManager, GameWindow)` (only while the in-world state is current):
* every frame: input handling lambdas (where vanilla polls `Control.X.isPressed()`), `formManager.frameTick(tm)`,
  `client.frameTick(tm)`
* `if (tickManager.isGameTick()) client.tick();`  (method ref `Client::tick`, 20 times/s)

### 4.2 Hook candidates (exact signatures)
| Target | Signature | Runs |
|---|---|---|
| `necesse.engine.network.client.Client` | `public void tick()` | once per game tick (20/s) while MainGame is the state. Runs during loading too and returns early (see below) - guard yourself in an exit-advice. Skips world ticking when `isPaused()`. |
| `necesse.engine.network.client.Client` | `public void frameTick(necesse.engine.gameLoop.tickManager.TickManager)` | every frame; returns early if disconnected |
| `necesse.engine.state.MainGame` | `public void frameTick(necesse.engine.gameLoop.tickManager.TickManager, necesse.engine.window.GameWindow)` | every frame while in a world; best place for hotkey edge polling. `tickManager.isGameTick()` inside tells you if this frame is also a game tick |
| `necesse.engine.state.MainGame` | `public void drawHud(TickManager)`, `public void drawSceneOverlay(TickManager)`, `public void drawScene(TickManager, boolean)` | draw hooks for overlays |

`Client.tick()` early exits (bytecode): `hasDisconnected` -> return; `disconnectCalled` -> privateDisconnect, return;
then `loading.tick()`, `levelManager.tick()`; local server not started -> return; `!loading.isDone()` -> return;
then autosave, `worldEntity.clientTick()`, `levelManager.clientTick(player)`, per-ClientClient tick, etc. (the latter only if `!isPaused()`).
An `@Advice.OnMethodExit` runs for all of those return paths, so always apply the guard in 4.4.

No-patch alternative: `necesse.engine.gameLoop.GameLoopListener` (interface: `void frameTick(TickManager, GameWindow)`,
`void drawTick(TickManager)`, `boolean isDisposed()`), registered with
`GlobalData.getCurrentGameLoop().addGameLoopListener(GameLoopListener)` (`GameLoop.addGameLoopListener` is public;
`GlobalData.getCurrentGameLoop()` is public static). Runs every frame in every state (main menu too) BEFORE `State.frameTick`,
i.e. after controls were ticked. Used by vanilla DebugResourceWatcher/PresetPreviewForm. Not verified: whether the game
loop is already set when mod `init()`/`postInit()` runs (check `GlobalData.getCurrentGameLoop() != null`, else register lazily).

### 4.3 Patch mechanism (ByteBuddy Advice)
Annotations in `necesse.engine.modLoader.annotations`:
```
@interface ModMethodPatch      { Class<?> target(); String name(); Class<?>[] arguments(); int priority(); }
@interface ModConstructorPatch { Class<?> target(); Class<?>[] arguments(); int priority(); }
@interface ModCustomPatch, ModCustomPatchMethod   // custom: static method taking Advice.class param, returning AsmVisitorWrapper
```
`ModPatchClasses` uses `net.bytebuddy.asm.Advice.to(patchClass).on(isMethod().and(named(name)).and(takesArguments...))`
with retransformation, so the patch class holds static `@Advice.OnMethodEnter` / `@Advice.OnMethodExit` methods.
Illegal patch targets (ModLoader static init): `WorldSettings.setupBeforeConnectedPacket/applyBeforeConnectedPacket`,
`LoadedMod.isResponsibleForError/hasEdited`, `ModLoader.getResponsibleMods`, everything in `PacketServerStatus`,
`PacketServerStatusRequest`, `PacketPing`, `PacketConnectRequest`, `necesse.reports.ReportUtils`. Client/MainGame are allowed.
```java
@ModMethodPatch(target = MainGame.class, name = "frameTick", arguments = {TickManager.class, GameWindow.class})
public class MainGameFrameTickPatch {
    @Advice.OnMethodExit
    static void onExit(@Advice.This MainGame mainGame, @Advice.Argument(0) TickManager tickManager) {
        Assistant.onFrame(mainGame.getClient(), tickManager.isGameTick());
    }
}
@ModMethodPatch(target = Client.class, name = "tick", arguments = {})
public class ClientTickPatch {
    @Advice.OnMethodExit
    static void onExit(@Advice.This Client client) { Assistant.onGameTick(client); }
}
```

### 4.4 "In a world and player loaded" test
Vanilla's own condition (MainGame.frameTick bytecode, before touching level music):
`isRunning() && client.loading.isDone() && client.getLevel() != null && client.getClient() != null && client.getClient().hasSpawned()`
Members used (all real):
* `necesse.engine.GlobalData`: `public static State getCurrentState()`; `MainGame` has `public Client getClient()`,
  `public MainGameFormManager formManager` (public field), `public MainGameCamera getCamera()`.
* `Client`: `public final ClientLoading loading` -> `public boolean isDone()`; `public Level getLevel()` (= `levelManager.getLevel()`);
  `public PlayerMob getPlayer()` (null if `getSlot()==-1`); `public ClientClient getClient()` (null if slot -1; 
  no-arg overload seen in bytecode); `public int getSlot()`; `public boolean isSingleplayer()`; `public Server getLocalServer()`;
  `public boolean isPaused()`; `public boolean isDead` (field); `public boolean hasDisconnected()`, `isDisconnected()`;
  `public WorldEntity worldEntity` (field); `public TickManager tickManager()`; `public boolean hasFocusForm()`.
* `necesse.engine.network.NetworkClient` (super of ClientClient): `public PlayerMob playerMob` (field),
  `public boolean hasSpawned()`, `public boolean isDead()`, `public final int slot`. `ClientClient.loadedPlayer` (public boolean field).
* `State`: `public boolean isRunning()`.
```java
static Client activeClient() {
    State s = GlobalData.getCurrentState();
    if (!(s instanceof MainGame)) return null;
    Client c = ((MainGame) s).getClient();
    if (c == null || c.hasDisconnected() || !c.loading.isDone()) return null;
    if (c.getLevel() == null || c.getPlayer() == null) return null;
    ClientClient me = c.getClient();
    if (me == null || !me.hasSpawned()) return null;
    return c;      // additionally check c.isSingleplayer(), !c.isPaused(), !c.isDead as needed
}
```

### 4.5 GameEvents (listener system) - mostly server/world side
`necesse.engine.GameEvents`:
```
public static <T extends GameEvent, R extends GameEventInterface<T>> R addListener(Class<T>, R)
public static <T extends GameEvent> void triggerEvent(T)
public static <T extends PreventableGameEvent> void triggerEvent(T, Consumer<T>)
public static <T extends GameEvent> int getListenerCount(Class<T>)
```
`necesse.engine.GameEventListener<T>` (abstract, implements `GameEventInterface<T>`): implement `public void onEvent(T)`;
has `init(Runnable)`, `isDisposed()`, `dispose()`.
`necesse.engine.events.GameEvent` (base), `PreventableGameEvent` (`preventDefault()`, `isPrevented()`).
ALL event classes in the jar:
* `necesse.engine.events`: ServerStartEvent, ServerStopEvent, ServerClientConnectedEvent, ServerClientDisconnectEvent
* `necesse.engine.events.loot`: MobLootTableDropsEvent, MobPrivateLootTableDropsEvent, ObjectLootTableDropsEvent, TileLootTableDropsEvent
* `necesse.engine.events.players`: ItemPlaceEvent, MobInteractEvent, ObjectDamageEvent, ObjectInteractEvent, TileDamageEvent
* `necesse.engine.events.worldGeneration`: Generate*/Generated* for CaveLayout, CaveMiniBiomes, CaveOres, CaveStructures,
  IslandAnimals, IslandFeature, IslandFlora, IslandLayout, IslandStructures
There is NO client tick / frame / draw / key / chat event. `triggerEvent` call sites are in Server, Mob, PlayerMob, Level,
packets, placeable items and world gen. In single-player the integrated Server lives in the same JVM, so
`ServerStartEvent` / `ServerClientConnectedEvent` do fire there (on the server thread - not the client thread).
```java
GameEvents.addListener(ServerStartEvent.class, new GameEventListener<ServerStartEvent>() {
    public void onEvent(ServerStartEvent e) { /* server thread */ }
});
```

---------------------------------------------------------------------------------------------------
## 5. Typing focus detection

`necesse.gfx.forms.components.FormTypingComponent` (abstract, base of FormTextInput / FormChatInput):
```
public static boolean isCurrentlyTyping()                       // THE check: any text component has typing focus
public static FormTypingComponent getCurrentTypingComponent()
public final boolean isTyping()        public final void setTyping(boolean)
```
Vanilla uses exactly this: `MainGame.frameTick` skips its hotkey block when `FormTypingComponent.isCurrentlyTyping()`,
and `InputManager.tick` uses `isCurrentlyTyping() || formManager.isControllerKeyboardOpen()` to suppress keyboard Controls.
Related:
* `necesse.engine.input.Input.isTyping` - `public static boolean` field (not verified who writes it; prefer the method above).
* Chat box specifically: `MainGame.formManager` (public field, type `necesse.gfx.forms.MainGameFormManager`) `.chat`
  (public field, `necesse.gfx.forms.presets.ChatBoxForm`) -> `public boolean isTyping()`, `public void setTyping(boolean)`,
  `public void submitMessage(String)`.
* Open container/menu: `client.hasFocusForm()` / `MainGameFormManager.hasFocusForm()`; mouse over UI:
  `FormManager.isMouseOver()` / `isMouseOver(InputEvent)`; `State.getFormManager()` is public abstract.
* `FormManager.isControllerKeyboardOpen()`, `isControllerTyping()` for controller text entry.
```java
static boolean hotkeysAllowed(Client c) {
    if (FormTypingComponent.isCurrentlyTyping()) return false;
    State s = GlobalData.getCurrentState();
    return s.getFormManager() == null || !s.getFormManager().isControllerKeyboardOpen();
}
```
With `Control`-based keyboard binds this check is redundant (already applied by `tickControlInputs`); it IS needed for
mouse-bound controls and for raw `Input.isKeyDown(...)` polling.

---------------------------------------------------------------------------------------------------
## 6. Things expected but absent / unresolved
* No `client.chat.addMessage` variant taking a colour - colour is embedded via `GameColor.getColorCode()` prefix.
* No client-side tick/frame GameEvent - must patch (4.3) or use `GameLoopListener` (4.2).
* `Control.isDown()` is not an "is physically held" query in all cases: it returns false once the activating event was `use()`d
  and when the window is unfocused.
* Not verified: exact parameter meaning of `ModMethod` lookup (entry methods assumed public no-arg, as named above);
  whether `GlobalData.getCurrentGameLoop()` is non-null during mod init; who writes `Input.isTyping`;
  the format of colour codes parsed by `ChatMessage.getParsers` (only the vanilla prefix idiom was confirmed).
