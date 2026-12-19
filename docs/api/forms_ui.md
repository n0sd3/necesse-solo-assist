# Necesse 1.4.1 UI toolkit (forms, components, input capture, styled drawing, default keys)

Source: `javap -p [-c] [-l]` on the installed `Necesse.jar`. Marks: **[javap]** signature copied from javap (parameter names come
from the LocalVariableTable, the jar has debug info); **[bytecode]** behaviour read from `javap -c`; **[compiled]** part of
`/private/tmp/claude-501/s/054077421202/scratchpad/chk2/soloassist/MenuForm.java`, which compiles with
`javac --release 8 -cp Necesse.jar` (0 errors; 1 deprecation warning, see (e)). Nothing here was run in the game.

Packages (omitted below): `necesse.gfx.forms.{Form,FormManager,MainGameFormManager,FormSwitcher,ComponentList,ComponentListContainer}`,
`necesse.gfx.forms.components.*`, `necesse.gfx.forms.components.localComponents.*`, `necesse.gfx.forms.events.*`,
`necesse.gfx.forms.position.*`, `necesse.gfx.forms.presets.*`, `necesse.gfx.ui.*`, `necesse.gfx.{GameBackground,GameColor}`,
`necesse.gfx.gameTooltips.*`, `necesse.engine.input.{Input,InputEvent,InputID,Control}`.

---------------------------------------------------------------------------------------------------
## 0. TL;DR design decisions that follow from the bytecode

1. **No new ByteBuddy patch is needed for a menu.** Create a `Form` subclass and `game.formManager.addComponent(form)` from the
   existing `MainGame.frameTick` exit delegate (client thread). The game then feeds it input and draws it.
2. **Make the HUD panels Forms too** (info panel, radar). A Form gets for free: built-in dragging (`setDraggingBox`), the game
   background with alpha (`drawBaseAlpha`), mouse-over detection that blocks attacks/interactions under it, z-order (click to
   front). Panels drawn from the `MainGame.drawHud` exit advice are painted AFTER all forms, so they would cover the menu and
   cannot stop a click from attacking.
3. The form manager is replaced in two cases (see (a)5) -> keep a `static MenuForm current` and re-create when
   `current == null || current.isDisposed() || current.getManager() != game.formManager`. A component can never be moved to
   another manager (`IllegalStateException("Cannot change component manager")` [bytecode]) -> always build a NEW instance.
4. Rebinding: override `Form.handleInputEvent`, bind on key RELEASE (exactly what the vanilla controls menu does), `event.use()`.
5. Never put lambdas in advice bodies; lambdas/anonymous classes inside our own `public` classes (MenuForm) are fine.

---------------------------------------------------------------------------------------------------
## (a) Form / FormManager / MainGame.formManager

### a.1 Class shape [javap]
```
public class Form extends FormComponent implements FormPositionContainer, ComponentListContainer<FormComponent>
  public final String name;
  public boolean shouldLimitDrawArea;      // ctor: true  -> children are clipped to the form rectangle (FormShader)
  public boolean drawBase;                 // ctor: true  -> draws GameBackground + defines the hit rectangle
  public boolean drawEdge;                 // ctor: true
  public boolean overrideUseBaseAsSize;
  public float   drawBaseAlpha;            // ctor: 1f; < 1 multiplies background alpha (alphaMult) [bytecode]
  public Form(String name, int width, int height);      public Form(int width, int height);
  public Form onDragged(FormEventListener<FormMoveEvent<Form>> l);
  public Form onResize(FormEventListener<FormResizeEvent<Form>> l);
  public Form setMinimumResize(int minWidth, int minHeight);  public Form setMaximumResize(int, int);
  public Form allowResize(FormEventListener<FormResizeEvent<Form>> l);
  public Form allowResize(boolean up, boolean down, boolean left, boolean right, FormEventListener<FormResizeEvent<Form>> l);
  public void setDraggingBox(java.awt.Rectangle box, boolean showDraggingCursor);   // null disables
  public void setDraggingBox(java.awt.Rectangle box);                              // = (box, true)
  public java.awt.Rectangle getDraggingBox();
  public void setPosMiddle(int x, int y);
  public int getWidth(); getHeight(); void setWidth(int); setHeight(int);
  public void setBackground(necesse.gfx.GameBackground);     // default GameBackground.form
  public boolean isHidden(); public void setHidden(boolean); public boolean shouldDraw();   // shouldDraw = !isHidden
  public boolean isMouseOver(InputEvent); public java.util.List<Rectangle> getHitboxes();
  public void drawBase(TickManager); drawEdge(TickManager); drawComponents(TickManager, PlayerMob, Rectangle);
  public void draw(TickManager, PlayerMob, Rectangle);
  public void handleInputEvent(InputEvent, TickManager, PlayerMob);
  public FormPosition getPosition(); public void setPosition(FormPosition);
  public void dispose();
  // from FormPositionContainer (default methods): int getX(); getY(); void setX(int); setY(int); setPosition(int,int); addPosition(int,int)
  // from ComponentListContainer<T> (default): <M extends T> M addComponent(M); addComponent(M, int zIndex); removeComponent(T);
  //        hasComponent(T); clearComponents(); removeComponentsIf(Predicate<T>); Collection<T> getComponents()
public class FormManager implements ComponentListContainer<FormComponent>
  public void submitInputEvent(InputEvent, TickManager, PlayerMob); public void frameTick(TickManager);
  public void draw(TickManager, PlayerMob);
  public boolean isMouseOver();               // cached, refreshed on every mouse MOVE event [bytecode]
  public boolean isMouseOver(InputEvent);  public boolean isMouseOver(InputPosition);   // computed now
  public final void updateMouseOver();  public void updateMouseOver(InputEvent);
  public void openFloatMenu(FloatMenu ...); public boolean hasFloatMenu();
  public FormManager$Timeout setTimeout(Runnable, long ms); public boolean clearTimeout(FormManager$Timeout);
  public void onWindowResized(GameWindow); public void dispose(); public boolean isDisposed();
necesse.engine.state.MainGame:  public necesse.gfx.forms.MainGameFormManager formManager;   // public, NOT final
                                public FormManager getFormManager();  public void setupFormManager();
                                public void reloadInterfaceFromSettings(boolean);
MainGameFormManager extends FormManager: public Form inventory, toolbar, equipment, crafting, ...; public ChatBoxForm chat;
  public PauseMenuForm pauseMenu; public MapForm minimap, fullMap; public FormBuffHud importantBuffs, unimportantBuffs;
  public boolean hasFocusForm(); public void addContinueForm(String, ContinueComponent); public int getSidebarWidth();
FormComponent (abstract base): public int zIndex; public boolean canBePutOnTopByClick; public boolean tryPutOnTop();
  public FormManager getManager(); public final boolean isDisposed(); public boolean isInitialized();
  public GameInterfaceStyle getInterfaceStyle(); public void overrideStyle(GameInterfaceStyle);
  public Rectangle getBoundingBox(); public void playTickSound(); public static void playStaticTickSound();
  abstract: handleInputEvent(InputEvent,TickManager,PlayerMob); draw(TickManager,PlayerMob,Rectangle); List<Rectangle> getHitboxes();
            addNextControllerFocus(List<ControllerFocus>,int,int,ControllerNavigationHandler,Rectangle,boolean)
```
Coordinates: everything is HUD-buffer pixels (`InputPosition.hudX/hudY`, `GameWindow.getHudWidth()/getHudHeight()`); child
positions are relative to the parent Form/ContentBox (the ComponentList offsets events and draw) [bytecode].

### a.2 Creating, adding, showing [bytecode + compiled]
- `ComponentList.addComponent(c, zIndex)`: throws `IllegalArgumentException("Cannot add the same component twice")`, sets
  `c.zIndex`, calls `c.setManager(manager, parent)` -> `c.init()` (only once the tree is attached to a manager; children added
  to a not-yet-attached Form are initialised when the Form itself is added) and `inheritStyle`.
- Vanilla does exactly this at runtime for its own draggable window: `MainGameFormManager` does
  `this.modifiersForm = addComponent(new CurrentModifiersForm(){...}); modifiersForm.setPosition(x, y);`.
- Show/hide: `form.setHidden(boolean)`. Hidden forms get no input (`handleInputEvent` returns first thing), are not drawn and
  do not count for mouse-over. Bring to front: `form.tryPutOnTop()` (also automatic on click, `canBePutOnTopByClick`).
- Remove for good: `game.formManager.removeComponent(form)` (removes + `dispose()`).
```java
private static MenuForm current;                       // client thread only
public static MenuForm ensure(MainGame game) {
    if (game == null || game.formManager == null) return null;
    if (current == null || current.isDisposed() || current.getManager() != game.formManager) {
        MenuForm f = new MenuForm();
        GameWindow w = WindowManager.getWindow();
        f.setPosMiddle(w.getHudWidth() / 2, w.getHudHeight() / 2);
        f.setHidden(true);
        game.formManager.addComponent(f);
        current = f;
    }
    return current;
}
public static void toggle(MainGame game) {
    MenuForm f = ensure(game);
    if (f != null) { f.setHidden(!f.isHidden()); if (!f.isHidden()) f.tryPutOnTop(); }
}
```
Call `ensure(game)` every frame from the `MainGame.frameTick` exit delegate (cheap) so panels exist right after a re-create.

### a.3 Dragging is built in [bytecode of Form.handleInputEvent]
- `setDraggingBox(Rectangle)` in FORM-LOCAL coordinates (compared against the offset event). Left mouse down (`getID() == -100`,
  `state == true`) inside the box and NOT already used by a child starts the drag (event is `use()`d); on every mouse-move the
  form builds `new FormMoveEvent<Form>(this, event, startPos.x + dx, startPos.y + dy)`, fires the `onDragged` listeners, and
  unless `preventDefault()` was called does `setPosition(e.x, e.y)`; left mouse up ends it.
- `FormMoveEvent` has mutable `public int x, y` -> clamp inside the listener (vanilla `CurrentModifiersForm` clamps with
  `GameMath.limit(e.x, -getWidth() + 40, window.getHudWidth() - 40)`), and re-clamps in `onWindowResized(GameWindow)`.
- No clamping by default: a form can be dragged off screen. Persist `form.getX()/getY()` to Config in the listener.
- Cursor: with `showDraggingCursor` the form sets `GameWindow.CURSOR.GRAB_OFF` (hover) / `GRAB_ON` (dragging) itself.
- Children get the event first; a child that `use()`s the click (button, checkbox, slider) prevents the drag, a FormLabel or
  FormCustomDraw does not (their handleInputEvent never uses clicks) -> a whole-panel dragging box works for HUD panels.
- Resizing is also built in (`allowResize(...)`, 4 px edge zones, `setMinimumResize`).
```java
setDraggingBox(new Rectangle(0, 0, W, TITLE_H));                       // title bar only; use (0,0,W,H) for HUD panels
onDragged(new FormEventListener<FormMoveEvent<Form>>() {               // lambda also fine: e -> {...}
    public void onEvent(FormMoveEvent<Form> e) {
        GameWindow w = WindowManager.getWindow();
        e.x = Math.max(0, Math.min(e.x, w.getHudWidth() - getWidth()));
        e.y = Math.max(0, Math.min(e.y, w.getHudHeight() - getHeight()));
    }
});
```

### a.4 Draw order inside a Form [bytecode of Form.draw lambda]
`if (drawBase) drawBase(tm)` (= `background.getDrawOptions(getX(), getY(), width, height)`, alpha-multiplied when
`drawBaseAlpha < 1`) -> children inside `GameResources.formShader.startState(new Point(x, y), clipRect)` (clip = form rect when
`shouldLimitDrawArea`) -> `if (drawBase && drawEdge) drawEdge(tm)`. `FormManager.draw` sorts by zIndex/priority and draws only
components with `shouldDraw()`. Custom look: override `drawBase`/`drawEdge` (vanilla CurrentModifiersForm draws
`GameBackground.itemTooltip` instead) or `draw` (call `super.draw`).

### a.5 Lifetime [bytecode]
| Event | What happens |
|---|---|
| Level change (cave, portal, travel) | `MainGame` and `formManager` are kept; forms survive. Nothing to do. |
| Interface settings applied (style / size) | `MainGame.reloadInterfaceFromSettings(boolean)` assigns a NEW `MainGameFormManager` WITHOUT disposing the old one -> our form silently stops being drawn; `getManager() != game.formManager` detects it. |
| Enter world | `MainGame.init()` -> `setupFormManager()` = dispose old (if any) + `new MainGameFormManager(this, client)` + `setup()`. New `MainGame` instance per world. |
| World exit / disconnect | `MainGame.dispose()` -> `formManager.dispose()` -> `ComponentList.disposeComponents()` -> our form `isDisposed()` = true. Must re-create on next world. |
| Window resized | `MainGame.onWindowResized` -> `formManager.onWindowResized(window)` -> every component's `onWindowResized(GameWindow)`; override it to re-clamp. |
| `Settings.hideUI` (F4) | `MainGame.drawHud` returns at once and form input is not dispatched at all (`if (!Settings.hideUI)` around the formInput step). |

---------------------------------------------------------------------------------------------------
## (b) Components [javap; parameter names from debug info]

All listeners are `FormEventListener<E>` = single method `void onEvent(E)` (lambda-friendly). Events: `FormEvent<T>{ public final T from;
preventDefault(); hasPreventedDefault() }`, `FormInputEvent<T> extends FormEvent<T>{ public final InputEvent event }`,
`FormValueEvent<T,V>{ public final V value }`, `FormIndexEvent{ index }`, `FormGrabbedEvent{ boolean grabbed }`,
`FormMoveEvent{ int x, y }`, `FormScrollEvent{ int scroll }`, `FormStringEvent{ String str }`, `FormResizeEvent{ x, y, width, height }`.

| Need | Class + constructor | Events / members |
|---|---|---|
| Label | `FormLabel(String text, FontOptions fontOptions, int align, int x, int y[, int maxWidth])`; `ALIGN_LEFT=-1, ALIGN_MID=0, ALIGN_RIGHT=1` (x is the anchor) | `setText(String[, maxWidth])`, `setColor(Color)`, `addLine(String)`, `getHeight()`. Never consumes input. |
| Rich label | `FormFairTypeLabel(String text, int x, int y)` | `setFontOptions`, `setMaxWidth(int)`, `setColor(Color)`, `setText(String)`, `isHovering()` |
| Checkbox | `FormCheckBox(String text, int x, int y[, int maxWidth][, boolean checked])` | `public boolean checked;` `onClicked(FormEventListener<FormInputEvent<FormCheckBox>>)`; `checked` is already flipped when the listener runs, `e.preventDefault()` reverts it [bytecode]; `setActive(boolean)`, `setText`, `isHovering()`, `useButtonTexture()`. Hit height 18 px/line (24 with button texture) [bytecode] |
| On/off switch | `FormHorizontalToggle(int x, int y)` (extends FormButtonToggle) | `onToggled(...)`, `isToggled()`, `setToggled(boolean)`; textures `Settings.UI.toggle_on/toggle_off` |
| Toggle text button | `FormTextButtonToggle(String text, int x, int y, int width[, FormInputSize size, ButtonColor color])` | `onToggled(FormEventListener<FormInputEvent<FormTextButtonToggle>>)`, `isToggled()`, `setToggled(boolean)`; a click flips `toggled` then fires [bytecode] |
| Int slider | `FormSlider(String text, int x, int y, int startValue, int minValue, int maxValue, int width[, FontOptions fontOptions])` | `onChanged(FormEventListener<FormInputEvent<FormSlider>>)` (fires while dragging), `onGrab(FormEventListener<FormGrabbedEvent<FormSlider>>)` (grabbed=false -> save), `getValue()`, `setValue(int)`, `setRange(int,int)`, `getPercentage()`, `public boolean drawValue, drawValueInPercent, allowScroll;`, `getTotalHeight()` = text height (font size + 4) + slider texture height |
| Float slider | none. Use an int slider with a scale (0..100 -> value/100f) and `drawValueInPercent = true`, or override `public String getValueText()` | |
| Int stepper `< 35 >` | `FormHorizontalIntScroll(int x, int y, int width, FormHorizontalScroll.DrawOption drawOption, String text, int value, int minValue, int maxValue)`; `DrawOption.{string, value, valueOnHover}` | `onChanged(FormEventListener<FormInputEvent<FormHorizontalScroll<Integer>>>)`, `getValue()`, `setValue(Integer)` |
| Text button | `FormTextButton(String text[, String tooltip], int x, int y, int width[, FormInputSize size, ButtonColor color])` | `onClicked(FormEventListener<FormInputEvent<FormButton>>)` (returns FormButton), `setText`, `setTooltip(String)`, `setActive(boolean)`, `setCooldown(int)`, `public boolean acceptRightClicks;` |
| Icon button | `FormContentIconButton(int x, int y, FormInputSize size, ButtonColor color, ButtonTexture icon, GameMessage... tooltips)` with icons from `Settings.UI` (`button_escaped_20`, `button_checked_20`, `button_reset_20`, `button_help_20`, `button_plus_20`, `button_minus_20`, `config_button_32`, `button_collapsed_16/expanded_16`, ... all `ButtonIcon`) | `onClicked`, `setTooltips(GameMessage...)` |
| Dropdown | `FormDropdownSelectionButton<T>(int x, int y, FormInputSize size, ButtonColor color, int width[, GameMessage startMessage])` | `public final OptionsList<T> options` -> `options.add(T value, GameMessage text)`, `options.clear()`; `setSelected(T value, GameMessage text)`, `getSelected()`, `onSelected(FormEventListener<FormValueEvent<FormDropdownSelectionButton<?>, T>>)` (`e.value`). Opens a `SelectionFloatMenu` through the manager. |
| Sections | `FormSwitcher` (`FormSwitcherTyped<FormComponent>`): `addComponent(c)`, `makeCurrent(c)`, `isCurrent(c)`, `getCurrent()`, `clearCurrent()`; only the current child is drawn / hit / gets input. Children that implement `FormSwitchedComponent.onSwitched(boolean)` are notified. | |
| Ready-made tabs | `TabbedFormPreset(int tabSpacing, TabbedFormPreset.TabStyle tabStyle, int defaultWidth, int defaultHeight)` (`TabStyle.{Left, Right, Center, Fill}`); a `FormComponentList` holding `public final Form form` + tab buttons drawn above it. `Form addTab(String text, String tooltip[, int width, int height])` returns the content Form of that tab; `selectTab(int)`, `getCurrentTabIndex()`, `onTabChanged(FormEventListener<FormEvent<TabbedFormPreset>>)`. Position/drag through `preset.form` (`setPosMiddle`, `setDraggingBox`); add the PRESET to the manager. Used by vanilla `CreativeMenuForm`. | |
| Scroll area | `FormContentBox(int x, int y, int width, int height[, GameBackground background[, Rectangle contentBox]])` implements ComponentListContainer | `addComponent(...)`, `setContentBox(Rectangle)` / `fitContentBoxToComponents([padding])`; scrollbars appear when the content box exceeds the size; mouse wheel + scrollbar drag handled internally; `setScrollY(int)`, `getScrollY()`, `scrollToFit(Rectangle)`, `onScrollYChanged(...)`, `setHidden(boolean)`, `public boolean alwaysShowVerticalScrollBar;` `getScrollBarWidth()` |
| Line | `FormBreakLine(int align, int x, int y, int length, boolean horizontal)`; `ALIGN_BEGINNING=-1, ALIGN_MID=0, ALIGN_END=1` (static non-final ints); `public Color color;` | |
| Text field | `FormTextInput(int x, int y, FormInputSize size, int width, int maxLength)` | `getText()`, `setText(String)`, `setRegexMatchFull(String)`, `onSubmit(...)`, `onChange(...)`; while focused `FormTypingComponent.isCurrentlyTyping()` is true (our hotkeys already skip then) |
| Free drawing | `abstract FormCustomDraw(int x, int y, int width, int height)`: implement `draw(TickManager, PlayerMob, Rectangle)` AND `addNextControllerFocus(...)` (empty body); `public int width, height;` `protected boolean isHovering()` | hitbox = its rect; marks mouse-move as used when hovered, never uses clicks |
| Hover zone | `FormMouseHover(int x, int y, int width, int height[, boolean useMoveEvents])` (a FormButton): override `GameTooltips getTooltips(PlayerMob)` | |
| Group | `FormComponentList` (no position, `setHidden(boolean)`) | |
| Progress bar | `FormProgressBar` / `FormProgressBarText` (not traced) | |
`localComponents.FormLocal*` variants take `(String category, String key, ...)` / `GameMessage` and need Localization keys -> an
injected agent has none; use the plain String classes above. `GameMessage` for API that demands one:
`new necesse.engine.localization.message.StaticMessage("texto")`.

Sizes/colours [javap]: `FormInputSize.SIZE_16, SIZE_20, SIZE_24, SIZE_32, SIZE_32_TO_40` (`public final int height`);
`ButtonColor.{BASE, GREEN, YELLOW, RED}`; `ButtonState.{ACTIVE, HIGHLIGHTED, INACTIVE}`.

### b.1 Layout helper `FormFlow` [bytecode]
`new FormFlow(int startY)`; `int next(int add)` returns the CURRENT y then advances by `add`; `int next()` = current y;
`T nextY(T component[, int extra])` = `component.setY(next(component.getBoundingBox().height + extra))`; `nextX` same on x;
`FormFlow split([int add])` forks a second column cursor; `sameY(T)`, `prev(int)`, `prevY(T)`.
`FormPositionContainer` defaults: `setX/setY/setPosition(int,int)/addPosition(int,int)`. Position objects:
`FormFixedPosition(int x, int y)`, `FormRelativePosition(FormPositionContainer parent, int x, int y)` (or two
`Supplier<Integer>`), `FormPositionDynamic(Supplier<Integer> xOffset, Supplier<Integer> yOffset)`.

### b.2 Tooltips [javap]
`GameTooltipManager.addTooltip(GameTooltips tooltips, TooltipLocation location)` (+ overload with a `GameBackground`), called
from a `draw` method each frame while hovered; `TooltipLocation.{FORM_FOCUS, INTERACT_FOCUS, PLAYER, BOTTOM_LEFT}` (forms use
FORM_FOCUS = at the cursor). `new StringTooltips(String)` / `(String, int maxWidth)` / `(String, GameColor)` / `(String...)`,
`.add(String[, Color|GameColor][, int maxWidth])`. Shortcut: `FormTextButton.setTooltip(String)`. For a checkbox: in the
Form's `draw` do `if (box.isHovering()) GameTooltipManager.addTooltip(new StringTooltips("..."), TooltipLocation.FORM_FOCUS);`.
Tooltips are drawn by `GameTooltipManager.drawHudTooltips()` after `State.drawHud` (skipped when `Settings.hideUI`).

### b.3 Fonts / colours the game uses
- Only font handle: `FontManager.bit`. Sizes found in `SettingsForm` bytecode: `new FontOptions(20)` (headers, 14x),
  `new FontOptions(16)` (labels, 5x), `new FontOptions(12)` (hints, 16x). Tab text uses `FormInputSize.SIZE_20`.
  `Settings.tooltipTextSize` (int) is the user's tooltip size; `Settings.pixelFont` (boolean).
- Current style: `public static GameInterfaceStyle necesse.engine.Settings.UI` (styles `GameInterfaceStyle.primal, ghost, legacy`;
  `GameInterfaceStyle.styles`). Colours (public `java.awt.Color` fields): `activeTextColor`, `highlightTextColor`,
  `inactiveTextColor`, `activeButtonTextColor`, `highlightButtonTextColor`, `inactiveButtonTextColor`, `successTextColor`,
  `warningTextColor`, `errorTextColor`, `activeElementColor`, `highlightElementColor`, `inactiveElementColor`,
  `progressBarOutline`, `progressBarFill`; ints `formSpacing`, `formTabOffset`, `formTabEdgeSize`. Constructor defaults
  [bytecode]: activeTextColor (20,20,20), highlightTextColor (60,30,x), inactiveTextColor (100,100,100) -> form text is DARK on
  a light panel by default; always take `Settings.UI.activeTextColor` for text on `GameBackground.form` and keep
  white+outline only for text drawn directly over the world. (Per-style overrides are loaded from the style, not traced.)
- Chat colour codes: `GameColor.RED.getColorCode()` etc.; `GameColor.DEFAULT_COLOR` (`Supplier<Color>`).

### b.4 Compiling menu skeleton [compiled] (full file: scratchpad/chk2/soloassist/MenuForm.java)
```java
public class MenuForm extends Form {
    public static final int W = 420, H = 380, TITLE_H = 32;
    private final FormSwitcher pages;
    private FormTextButton capturing;                    // button waiting for a key
    private FormCheckBox espBox;

    public MenuForm() {
        super("soloassist_menu", W, H);
        setDraggingBox(new Rectangle(0, 0, W, TITLE_H));
        Color text = Settings.UI.activeTextColor;
        addComponent(new FormLabel("Solo Assist", new FontOptions(20).color(text), FormLabel.ALIGN_MID, W / 2, 6));
        FormTextButton close = addComponent(new FormTextButton("X", W - 28, 4, 24, FormInputSize.SIZE_24, ButtonColor.RED));
        close.onClicked(e -> setHidden(true));
        addComponent(new FormBreakLine(FormBreakLine.ALIGN_BEGINNING, 4, TITLE_H, W - 8, true));

        pages = addComponent(new FormSwitcher());
        final FormContentBox general = pages.addComponent(new FormContentBox(0, 64, W, H - 64));
        final FormContentBox keys = pages.addComponent(new FormContentBox(0, 64, W, H - 64));
        final FormTextButtonToggle tabA = addComponent(new FormTextButtonToggle("Geral", 4, 36, 100, FormInputSize.SIZE_24, ButtonColor.BASE));
        final FormTextButtonToggle tabB = addComponent(new FormTextButtonToggle("Atalhos", 108, 36, 100, FormInputSize.SIZE_24, ButtonColor.BASE));
        tabA.onToggled(e -> { pages.makeCurrent(general); tabA.setToggled(true); tabB.setToggled(false); });
        tabB.onToggled(e -> { pages.makeCurrent(keys); tabB.setToggled(true); tabA.setToggled(false); });
        tabA.setToggled(true);
        pages.makeCurrent(general);

        FormFlow flow = new FormFlow(6);
        espBox = general.addComponent(new FormCheckBox("ESP (caixas e vida)", 8, flow.next(22), W - 40, Config.esp));
        espBox.onClicked(e -> { Config.esp = e.from.checked; Config.save(); });
        FormSlider s = general.addComponent(new FormSlider("Raio do radar", 8, flow.next(), 40, 10, 120, W - 40, new FontOptions(16).color(text)));
        s.onChanged(e -> { /* live value: e.from.getValue() */ });
        flow.next(s.getTotalHeight() + 8);
        FormHorizontalIntScroll sc = general.addComponent(new FormHorizontalIntScroll(8, flow.next(26), 200,
                FormHorizontalScroll.DrawOption.value, "Vida minima %", 35, 5, 95));
        sc.onChanged(e -> { int v = e.from.getValue(); });
        FormDropdownSelectionButton<String> dd = general.addComponent(
                new FormDropdownSelectionButton<String>(8, flow.next(28), FormInputSize.SIZE_24, ButtonColor.BASE, 200));
        dd.options.add("near", new StaticMessage("Mais proximo do cursor"));
        dd.options.add("low", new StaticMessage("Menor vida"));
        dd.setSelected("near", new StaticMessage("Mais proximo do cursor"));
        dd.onSelected(new FormEventListener<FormValueEvent<FormDropdownSelectionButton<?>, String>>() {
            public void onEvent(FormValueEvent<FormDropdownSelectionButton<?>, String> e) { String v = e.value; }
        });
        general.setContentBox(new Rectangle(0, 0, W - 16, flow.next()));   // taller than the box -> scrollbar

        final FormTextButton bind = keys.addComponent(new FormTextButton("ESP: " + Input.getName(Config.keyEsp),
                "Clique e aperte uma tecla (Esc limpa)", 8, 8, 220, FormInputSize.SIZE_24, ButtonColor.BASE));
        bind.onClicked(e -> { capturing = bind; bind.setText("ESP: ..."); });
    }
    @Override public void draw(TickManager tm, PlayerMob perspective, Rectangle renderBox) {
        if (espBox.checked != Config.esp) espBox.checked = Config.esp;      // stay in sync with hotkeys
        super.draw(tm, perspective, renderBox);
    }
}
```
Notes: generic type of the dropdown listener is awkward (`FormDropdownSelectionButton<?>`), the anonymous class above is the
form that compiles. `FormSwitcher` children are positioned relative to the enclosing Form. Call `makeCurrent` explicitly.

---------------------------------------------------------------------------------------------------
## (c) "Press any key" capture

Vanilla [bytecode]: `SettingsForm.handleInputEvent` forwards every event to
`necesse.engine.platforms.sharedOnPC.forms.FormKeyboardAndMouseControlListPopulator.handleInputEvent(InputEvent, Form, Runnable)`;
while a control is selected: `if (event.getID() == 256 && !event.state) control.changeKey(-1)` (Esc released = unbind);
`else if ((!event.state && (event.isMouseClickEvent() || event.isKeyboardEvent())) || event.isMouseWheelEvent())
control.changeKey(event.getID())`; then `event.use()` for EVERY event while selected. I.e. it binds on RELEASE, so the new key
is not "down" in the same frame. Key display name: `public static String Input.getName(int)` ("MOUSE1.." for -100..-2,
"SPACE", "NOT SET" for -1, else the platform key name) / `Input.getName(InputEvent)`.

Ours (inside MenuForm, [compiled]); `Keys.poll` must also be skipped while `capturing != null`:
```java
@Override
public void handleInputEvent(InputEvent event, TickManager tickManager, PlayerMob perspective) {
    if (capturing != null && !isHidden()) {
        if (event.isKeyboardEvent() && !event.state) {             // bind on key release
            int id = event.getID();
            Config.keyEsp = id == 256 ? -1 : id;                   // Esc = no key
            capturing.setText("ESP: " + (Config.keyEsp < 0 ? "-" : Input.getName(Config.keyEsp)));
            capturing = null; Config.save();
        }
        if (event.isKeyboardEvent() || event.isCharacterEvent()) { event.use(); return; }
    }
    if (!isHidden() && event.state && event.getID() == 256) {      // Esc closes the menu, not the pause menu
        setHidden(true); event.use(); return;
    }
    super.handleInputEvent(event, tickManager, perspective);
}
```
`InputEvent` [javap]: `public final boolean state` (true = press, false = release), `public final InputPosition pos`,
`int getID()` (InputID key code, mouse -100/-99/-98, wheel -103 up / -102 down, move -101, char -1; becomes -1000 once used),
`int getLastID()`, `isKeyboardEvent()`, `isMouseClickEvent()`, `isMouseMoveEvent()`, `isMouseWheelEvent()`,
`isCharacterEvent()`, `String getChar()`, `double getMouseWheelY()`, `void use()`, `void useByMouseOver()`, `boolean isUsed()`,
`boolean isOnlyUsedByMouseOver()`, `void useMove()`, `boolean isMoveUsed()`.
Conflict warning for the UI [compiled]: `for (Control c : Control.getControls()) if (c.getKey() == key) ...`
(`c.text.translate()` gives the vanilla action name; `GameMessage.translate()` [javap on StaticMessage]).
Why Esc must be consumed [bytecode of MainGame.frameTick]: form input is dispatched BEFORE the Escape chain
(map -> hideUI -> hideCursor -> camera -> focus form -> inventory -> `setRunning(false)` = pause), and that chain tests
`!event.isUsed()`.

---------------------------------------------------------------------------------------------------
## (d) Input blocking, mouse-over, consuming clicks [bytecode]

Per-frame order in `MainGame.frameTick` (Performance sections): (1) "controls": screenshot/zoom/F-key debug hotkeys, Esc lookup,
then "formInput": `if (!Settings.hideUI) for (InputEvent e : window.getInput().getEvents()) formManager.submitInputEvent(e, tm, player)`;
(2) "controls": Esc chain, vanilla Control hotkeys, then "playerInput" (`player.tickControls`, unused events to
`player.submitInputEvent`, held attack/interact); (3) `formManager.frameTick`; (4) game tick. Our frameTick EXIT delegate runs
after all of it.

`FormManager.submitInputEvent`: mouse-move -> `updateMouseOver(event)` (sets the cached flag when the cursor is over any
component with `shouldDraw()`); float menus first; then `components.submitInputEvent` (top-most first, stops when the event is
used); then **`if ((event.isMouseWheelEvent() || event.isMouseClickEvent()) && isMouseOver(event)) event.useByMouseOver();`**.

Consequences:
- A click or wheel over ANY visible form is marked used -> `Control.MOUSE1.isPressed()` / `isDown()` are false (both require
  `!activateEvent.isUsed()`), wheel hotbar scrolling and zoom are skipped, and held attack/interact is additionally gated by
  `!formManager.isMouseOver()`. So an open form blocks attacks/interactions under its rectangle only; the rest of the screen
  stays playable (the menu is non-modal, the game is not paused).
- Keyboard is NOT blocked by a form: WASD and hotkeys keep working. `Control.tickControlInputs(Input, boolean, TickManager)`
  skips keyboard controls only while the boolean (typing) is set. Our raw `Input.isKeyDown(int)` polling ignores event usage
  entirely (reads `downEvents`) -> keep the `FormTypingComponent.isCurrentlyTyping()` guard and add `capturing` guard.
- Form hit test: with `drawBase == true` the rectangle is `(x-2, y-2, width+4, height+4)`; with `drawBase == false` only the
  children's hitboxes count -> a panel with `drawBase = false` needs a full-size `FormCustomDraw` child to be draggable/blocking.
- Query: `game.formManager.isMouseOver()` (cached), `game.formManager.isMouseOver(WindowManager.getWindow().mousePos())`,
  `form.isMouseOver(InputEvent.MouseMoveEvent(window.mousePos(), tickManager))`; in HUD coords by hand:
  `new Rectangle(form.getX(), form.getY(), form.getWidth(), form.getHeight()).contains(mouse.hudX, mouse.hudY)`.
- Consume inside a component: `event.use()` (hard) -> nothing after it sees it; `useByMouseOver()` (soft) is still visible to
  `Control.isPressedIgnoreMouseOver()` (vanilla uses that for loot-all / sort / quick-stack keys).
- Mouse buttons/ids: `InputID.LEFT_CLICK=-100, RIGHT_CLICK=-99, MOUSE_WHEEL_CLICK=-98, MOUSE_MOVE=-101, MOUSE_SCROLL_UP=-103,
  MOUSE_SCROLL_DOWN=-102`; raw state `Input.isKeyDown(-100)` works for mouse buttons too (same downEvents map; vanilla calls
  it with -100/-99). `Input.isPressed(int)` = an unused press event of that id exists THIS frame; `Input.getEvent(int)`.
- Dragging panels WITHOUT Forms is possible but not recommended: by the time our frameTick-exit code sees the click the player
  has already attacked; it would need an `@Advice.OnMethodEnter` on `MainGame.frameTick` that walks
  `window.getInput().getEvents()` and `use()`s left-clicks inside our rectangles. Forms avoid the extra hook.
- Aim assist already checks `client.hasFocusForm()`; additionally skip when `game.formManager.isMouseOver()`.

HUD panel as a Form [compiled pieces]:
```java
public class PanelForm extends Form {
    public PanelForm(int w, int h) {
        super("soloassist_panel", w, h);
        drawBaseAlpha = 0.85f;                                  // game background, slightly transparent
        setDraggingBox(new Rectangle(0, 0, w, h));              // drag anywhere
        addComponent(new FormCustomDraw(0, 0, w, h) {
            public void draw(TickManager tm, PlayerMob perspective, Rectangle renderBox) {
                // getX()/getY() are already offset for drawing (child coordinates inside the form shader state)
                FontManager.bit.drawString(getX() + 8, getY() + 6, "12:30  x=10 y=20", new FontOptions(16).color(Settings.UI.activeTextColor));
            }
            public void addNextControllerFocus(java.util.List<necesse.gfx.forms.controller.ControllerFocus> l, int x, int y,
                    necesse.gfx.forms.controller.ControllerNavigationHandler h, Rectangle area, boolean draw) {}
        });
    }
}
```
(Children draw at form-local coordinates; the offset is applied by `FormShader.startState(new Point(formX, formY), clip)`
[bytecode] - NOT VERIFIED IN GAME that raw `FontManager.bit.drawString` / `Renderer.*` calls inside a FormCustomDraw pick up
that offset the same way textures do; vanilla custom draws use texture/font draw options. Test once; if primitives ignore it,
add `getParentComponent()` position manually or use `getScreenPosition(boolean)` [javap: `public Point getScreenPosition(boolean)`].)
Resize dynamic panels with `setWidth/setHeight` + `setDraggingBox(new Rectangle(getWidth(), getHeight()))` each update (vanilla
`CurrentModifiersForm.update` does exactly that).

---------------------------------------------------------------------------------------------------
## (e) Game-styled drawing outside forms

### e.1 Panel background (9-slice) [javap + bytecode + compiled]
`necesse.gfx.GameBackground` (abstract) statics: `form`, `itemTooltip`, `textBox`, `indent`, `indentBorderless`; each delegates
to the CURRENT style (`Settings.UI.form` etc., type `GameBackgroundTextures`), so they follow the user's interface style.
```
public abstract SharedTextureDrawOptions getDrawOptions(int x, int y, int width, int height);       // outline + centre
public abstract SharedTextureDrawOptions getEdgeDrawOptions(int x, int y, int width, int height);   // overlay edge, draw last
public abstract SharedTextureDrawOptions getCenterDrawOptions(int,int,int,int); getOutlineDrawOptions(int,int,int,int);
public abstract java.awt.Color getCenterColor(); public abstract int getContentPadding();
```
`GameBackgroundTextures.getDrawOptions` = `HUD.getBackgroundDrawOptions(backgroundTexture, edgeResolution, x - edgeMargin,
y - edgeMargin, width + 2*edgeMargin, height + 2*edgeMargin)` -> the frame extends `edgeMargin` px outside the rectangle.
`necesse.gfx.drawOptions.texture.SharedTextureDrawOptions`: `void draw()`, `forEachDraw(Consumer<SharedTextureDrawOptions.Wrapper>)`;
`Wrapper`: `alphaMult(float)`, `alpha(float)`, `color(Color)`, `color(float,float,float,float)`, `brightness(float)`.
```java
public static void panel(int x, int y, int w, int h, final float alpha) {          // HUD coords, GL thread
    SharedTextureDrawOptions o = GameBackground.form.getDrawOptions(x, y, w, h);
    if (alpha < 1f) o.forEachDraw(new java.util.function.Consumer<SharedTextureDrawOptions.Wrapper>() {
        public void accept(SharedTextureDrawOptions.Wrapper d) { d.alphaMult(alpha); }
    });
    o.draw();
    GameBackground.form.getEdgeDrawOptions(x, y, w, h).draw();
}
```
Tooltip-style dark box: `GameBackground.itemTooltip` (what `CurrentModifiersForm` uses; pad content by `getContentPadding()`).
Other helpers: `necesse.gfx.ui.HUD.selectBoundOptions(Color color, boolean outline, int startX, int startY, int endX, int endY)`
-> `DrawOptions` (`.draw()`), `HUD.getBackgroundDrawOptions(GameTexture texture, int edgeResolution, int drawX, int drawY, int width, int height)`.
Style textures usable directly (`GameTexture`, draw with `initDraw()`): `Settings.UI.heart_fill/heart_outline`,
`food_fill/food_outline`, `warning_icon`, `settlement_warning_icon`, `settlement_error_icon`, `star_icon`, `arrow`;
`ProgressBarTextures Settings.UI.healthbar_small / healthbar_big / progressbar` (class not traced).

### e.2 Icons [javap]
- Buff: `public void ActiveBuff.drawIcon(int x, int y)` -> `Buff.drawIcon(x, y, activeBuff)`: 32x32 icon
  (`getDrawIcon(ab).initDraw().size(32, 32).draw(x, y)`) plus stack count and duration text drawn below/over it [bytecode].
  Raw texture for other sizes: `public GameTexture Buff.getDrawIcon(ActiveBuff)` -> `.initDraw().size(16, 16).draw(x, y)`.
- Item: `public void InventoryItem.drawIcon(PlayerMob perspective, int x, int y, int size, java.awt.Color color)` (the 4-arg
  overload without colour is `@Deprecated` - the one compile warning), `InventoryItem.draw(PlayerMob player, int x, int y[, boolean inInventory])`
  (icon + amount, slot style), `Item.drawIcon(InventoryItem item, PlayerMob perspective, int x, int y, int size[, Color])`.
- Mob: `public GameTexture Mob.getMobIcon()`, `public static GameTexture MobRegistry.getMobIcon(String stringID)` / `(int id)`
  (may be null / a default for mobs without an icon - not traced), `Mob.isVisibleOnMap(Client, ClientDiscoveredMap)`.
- Key glyphs: `Control.drawControlIcon(FontOptions, int x, int y, String, int key, String, FairTypeDrawOptions)` exists
  (argument meaning not traced) - plain `Input.getName(key)` text is enough.

### e.3 HUD scale
Forms and `MainGame.drawHud` both work in the HUD buffer: size `window.getHudWidth()/getHudHeight()`, mouse
`window.mousePos().hudX/hudY`; the user's interface scale is applied when the buffer is blitted, so draw at 1:1 and never
multiply by a scale. Clamp/restore saved panel positions against `getHudWidth()/getHudHeight()` (they change with the
interface size and window size -> `onWindowResized`). World-anchored things: `InputPosition.fromScenePos(window, sx, sy).hudX`.

---------------------------------------------------------------------------------------------------
## (f) Default key bindings [bytecode of Control.<clinit>/loadControls and MainGame.frameTick]

`InputID` values used below: letters/digits = ASCII (A=65 .. Z=90, 0=48 .. 9=57), SPACE 32, APOSTROPHE 39, COMMA 44, MINUS 45,
PERIOD 46, SLASH 47, SEMICOLON 59, EQUAL 61, LEFT_BRACKET 91, BACKSLASH 92, RIGHT_BRACKET 93, GRAVE_ACCENT 96, ESCAPE 256,
ENTER 257, TAB 258, BACKSPACE 259, RIGHT/LEFT/DOWN/UP 262..265, CAPS_LOCK 280, F1..F12 290..301, KP_0..KP_9 320..329,
KP_SUBTRACT 333, KP_ADD 334, LEFT_SHIFT 340, LEFT_CONTROL 341, LEFT_ALT 342, LEFT_SUPER 343, RIGHT_SHIFT 344, RIGHT_CONTROL 345,
RIGHT_ALT 346, RIGHT_SUPER 347.

### f.1 `necesse.engine.input.Control` defaults (field <- default key, id)
| Key | Control (id) | | Key | Control (id) |
|---|---|---|---|---|
| Mouse L (-100) | MOUSE1 (mouse1) | | Mouse R (-99) | MOUSE2 (mouse2) |
| W / A / S / D | MOVE_UP / MOVE_LEFT / MOVE_DOWN / MOVE_RIGHT | | Mouse middle (-98) | PIPETTE |
| E | INVENTORY | | Q | HEALTH_POT |
| Z | MANA_POT | | B | BUFF_POTS |
| R | PLACE_TORCH | | T | EXPRESSION_WHEEL |
| F | USE_MOUNT | | V | SET_ABILITY |
| Space | TRINKET_ABILITY | | X | OPEN_ADVENTURE_PARTY |
| J | OPEN_ADVENTURE_JOURNAL | | C | OPEN_SETTLEMENT |
| G | ERASER | | M | SHOW_MAP |
| Tab | SCOREBOARD | | Left Ctrl | SMART_MINING, INV_QUICK_TRASH (mod) |
| Left Shift | INV_QUICK_MOVE (mod), CRAFT_10 (mod) | | Left Alt | INV_LOCK (mod, only with inventory clicks) |
| 1..9, 0 | HOTBAR_SLOT_0..9 | | Wheel down / up | NEXT_HOTBAR (-102) / PREV_HOTBAR (-103) |
| F1 | DEBUG_INFO | | F2 | DEBUG_HUD |
| F3 | HIDE_CURSOR | | F4 | HIDE_UI |
| F5 | SCREENSHOT | | Numpad + / - | ZOOM_IN (334) / ZOOM_OUT (333) |
Unbound by default (-1): MOVE_TO_MOUSE, EAT_FOOD, LOOT_ALL, SORT_INVENTORY, QUICK_STACK, ITEM_SET_0..3, INV_QUICK_DROP, CRAFT_ALL.
(The user may have rebound any of these; check at runtime with `Control.getControls()` / `getKey()`.)

### f.2 Hard-coded keys (not rebindable)
| Key | Where | Effect |
|---|---|---|
| Esc (256) | MainGame.frameTick | close map / un-hide UI / close container / close inventory / pause menu; closes float menus (FormManager) |
| F7 (296) | MainGame.frameTick | permission >= ADMIN: mouse-panning camera if cheats allowed, else prints the "allowcheats" chat line. In singleplayer the player is owner -> F7 is NOT free |
| F8 (297), F9 (298) | MainGame.frameTick | time modifier, ONLY when `GlobalData.isDevMode()` -> free in a normal game (current panel/automation keys) |
| F10 (299) | MainGame.frameTick | permission >= OWNER: toggle debug form if cheats allowed, else "allowcheats" chat line -> NOT free |
| F11 (300) | WindowManager | display mode toggle (Borderless/Fullscreen/Windowed) |
| P (80) held | MainGame.frameTick | only together with SCREENSHOT press (scene+HUD shot); P alone does nothing |
| Left/Right Shift (340/344), Left Ctrl (341) | many forms | modifiers for inventory, map, crafting, tooltips |
| Enter | chat | opens chat (handled inside ChatBoxForm / typing component; exact code path not traced) |
F6 (295) and F12 (301) are not referenced anywhere in the scanned client classes.

### f.3 Proposal for a Mac laptop keyboard (no numpad, F-keys need fn unless "use F1, F2 as standard function keys" is on)
Letters are the only keys that are the same physical position on US and ABNT2 Mac layouts and need no fn. Free letters in
vanilla: **H I K L N O P U Y** (P only as a screenshot modifier). All hotkeys are already ignored while typing in chat.
| Function | Proposed default | InputID | Old default | Why |
|---|---|---|---|---|
| Open menu | O | KEY_O 79 | (new) | "Opcoes"; free |
| Toggle ESP | H | KEY_H 72 | F6 | free, near WASD-right hand rest |
| Toggle radar | N | KEY_N 78 | Numpad 1 | next to M (map) |
| Toggle info panel | I | KEY_I 73 | F8 | "Info" |
| Automation master | U | KEY_U 85 | F9 | free |
| Colony alerts | K | KEY_K 75 | Numpad 2 | free |
| Aim-assist toggle | Y | KEY_Y 89 | Numpad 0 | free |
| Aim hold | Left Alt (Option) | KEY_LEFT_ALT 342 | Left Alt | keep: only vanilla use is INV_LOCK while clicking inventory slots. Avoid Cmd (343/347): Cmd+Q/H/W/M are macOS shortcuts. Alternative: Caps Lock (280) is a poor hold key (latching) -> not recommended |
| Autonomous mode | L | KEY_L 76 | (new) | free |
Spare: P, arrow keys (262..265), `;` `'` `,` `.` `/` `[` `]` `\` `-` `=` and grave (free in vanilla, but their physical position /
label differs on ABNT2, and `/` may be typed to start a command once chat is open). Zoom: vanilla ZOOM_IN/OUT sit on the numpad,
which this keyboard lacks - the user can rebind them in the vanilla controls menu (e.g. `=` and `-`); not our concern but worth
a hint in the menu. Migration: when loading cfg, replace any stored KP_* (320..336) default with the new letter once.

---------------------------------------------------------------------------------------------------
## Not resolved / to verify in game
- Whether immediate-mode calls (`FontManager.bit.drawString`, `Renderer.drawLine/initQuadDraw`) inside a `FormCustomDraw` are
  offset/clipped by the form shader state exactly like texture draw options (see (d)); first in-game test should check it.
- Per-style overrides of text colours (primal/ghost/legacy) - only constructor defaults read; always read `Settings.UI.*` live.
- `FormSwitcher.addComponent` making the first child current automatically (call `makeCurrent` explicitly).
- `FormProgressBar`, `ProgressBarTextures`, `FormHorizontalToggle` drawing size, `Control.drawControlIcon` arguments: signatures
  exist, usage not traced.
- `MobRegistry.getMobIcon` result for mobs without a dedicated icon.
- Which key opens chat (Enter assumed) and whether `/` opens it directly: not found as a constant in ChatBoxForm.
- Hard-coded key scan covered `necesse.gfx.*`, `necesse.engine.{state,input,window}`, `platforms.sharedOnPC`, `PlayerMob`,
  `Client`, `ClientGameLoop`; item/container classes outside those packages were not scanned.
- Controller navigation (`addNextControllerFocus`, focus handlers) deliberately ignored (keyboard+mouse only).
- Nothing executed in the game: draw order, z-order of our forms vs vanilla forms, and drag feel remain to be checked.
