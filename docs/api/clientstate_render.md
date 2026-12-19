# Necesse client state & rendering hooks (from javap of Necesse.jar, Dec 2026 build)

All signatures below copied from javap output. `lib/byte-buddy-1.12.8.jar` and `lib/byte-buddy-agent-1.12.8.jar` ship next to Necesse.jar
(ByteBuddy is NOT inside Necesse.jar). Official patch annotation: `necesse.engine.modLoader.annotations.ModMethodPatch`
with members `Class<?> target(); String name(); Class<?>[] arguments(); int priority();` (plus ModConstructorPatch, ModCustomPatch, ModCustomPatchMethod, ModEntry).

## (a) Static access to client state

| What | How (exact) |
|---|---|
| Current state | `public static necesse.engine.state.State necesse.engine.GlobalData.getCurrentState()` (field `static State currentState` is package-private) |
| Game loop / TickManager | `public static necesse.engine.gameLoop.GameLoop GlobalData.getCurrentGameLoop()`; `GameLoop extends necesse.engine.gameLoop.tickManager.TickManager`. Client impl: `necesse.engine.gameLoop.ClientGameLoop` |
| In-game? | `GlobalData.getCurrentState() instanceof necesse.engine.state.MainGame` (other state: `necesse.engine.state.MainMenu`) |
| Client | `public necesse.engine.network.client.Client MainGame.getClient()` (instance; field `private final Client client`). `State` itself has NO getClient. |
| Local player | `public necesse.entity.mobs.PlayerMob Client.getPlayer()` (also `getPlayer(int slot)`, `getSlot()`, `getSlots()`, `getPlayerByAuth(long)`) |
| Level | `public necesse.level.maps.Level Client.getLevel()`; also `public final ClientLevelManager Client.levelManager` with `getLevel()` / `getDrawnLevel()` |
| Camera | `public necesse.gfx.camera.MainGameCamera MainGame.getCamera()` (covariant; `State.getCamera()` returns `GameCamera`, abstract) |
| Window | `public static necesse.engine.window.GameWindow necesse.engine.window.WindowManager.getWindow()` (field `protected static GameWindow currentWindow`) |
| Misc | `Client.isSingleplayer()`, `Client.getLocalServer()`, `Client.tickManager()`, `Client.isPaused()`, `Client.hasDisconnected()`, `Client.isDisconnected()`, `public final ClientLoading Client.loading`, `GlobalData.isServer()`, `GlobalData.isDevMode()`, `GlobalData.debugCheatActive()` |

MainGame private helpers (what the game itself draws with; private, not callable): `private Level getDrawnLevel()` -> `client.levelManager.getDrawnLevel()` (or local server's copy when `Settings.serverPerspective`), `private PlayerMob getDrawnPlayer()` -> `client.getPlayer()` (or server's player when `Settings.serverPerspective`).

### GameWindow (abstract class necesse.engine.window.GameWindow) - all instance, public
```
int getWidth(); int getHeight();            // window size, real pixels
int getFrameWidth(); int getFrameHeight();  // framebuffer size
int getSceneWidth(); int getSceneHeight();  // scene (world) buffer size = camera viewport, affected by zoom
int getHudWidth(); int getHudHeight();      // HUD buffer size, affected by interface scale
necesse.engine.input.InputPosition mousePos();
necesse.engine.input.Input getInput();
boolean isKeyDown(int); boolean isFocused(); boolean wasResizedThisFrame();
void setSceneSize(float); void setHudSize(float); void updateHudSize(); void updateSceneSize();
```
- Scale fields `protected float hudSize; protected float sceneSize;` have NO public getter. Compute: `hudScale = (float)w.getWidth()/w.getHudWidth()`, `sceneScale = (float)w.getWidth()/w.getSceneWidth()`.
- User settings: `public static float necesse.engine.Settings.interfaceSize`, `public static float Settings.sceneSize` (multiplied by an auto-adjust factor when `Settings.adjustInterfaceOnHighResolution` / `Settings.adjustZoomOnHighResolution`). Also `public static boolean Settings.hideUI`, `Settings.serverPerspective`.
- Static: `public static float[] GameWindow.interfaceSizes; public static float minSceneSize, maxSceneSize;`

### Mouse: necesse.engine.input.InputPosition (public final int fields)
```
windowX, windowY   // real window pixels
sceneX, sceneY     // scene-buffer coords (add camera x/y -> level coords)
hudX, hudY         // HUD-buffer coords (use for HUD-space drawing / forms)
static InputPosition fromWindowPos(GameWindow,int,int) / fromScenePos(GameWindow,int,int) / fromHudPos(GameWindow,int,int)  (also overloads taking Input)
```
Conversion (bytecode of fromWindowPos): `sceneX = (int)(windowX * getSceneWidth() / (float)getWidth())`, `hudX = (int)(windowX * getHudWidth() / (float)getWidth())`.
`necesse.engine.input.Input`: `public InputPosition mousePos()`, `public boolean isKeyDown(int)`, `public boolean isPressed(int)`, `public List<InputEvent> getEvents()`.

Level-space mouse (GameCamera, instance): `int getMouseLevelPosX()`, `int getMouseLevelPosY()`, `java.awt.Point getMouseLevelPos()`, `int getMouseLevelTilePosX()`, `int getMouseLevelTilePosY()`, `Point getMouseLevelTilePos()`; each also has `(InputPosition)` and `(InputEvent)` overloads. Bytecode: `getMouseLevelPosX(pos) = pos.sceneX + getX()`; tile variant = `GameMath.getTileCoordinate(levelX)`.

```java
import necesse.engine.GlobalData;
import necesse.engine.state.MainGame;
import necesse.engine.state.State;
import necesse.engine.network.client.Client;
import necesse.engine.window.GameWindow;
import necesse.engine.window.WindowManager;
import necesse.engine.input.InputPosition;
import necesse.entity.mobs.PlayerMob;
import necesse.gfx.camera.GameCamera;
import necesse.level.maps.Level;

public final class Ctx {
    public static MainGame mainGame() {
        State s = GlobalData.getCurrentState();
        return (s instanceof MainGame) ? (MainGame) s : null;
    }
    public static Client client()   { MainGame g = mainGame(); return g == null ? null : g.getClient(); }
    public static PlayerMob player(){ Client c = client(); return c == null ? null : c.getPlayer(); }
    public static Level level()     { Client c = client(); return c == null ? null : c.getLevel(); }
    public static GameCamera camera(){ MainGame g = mainGame(); return g == null ? null : g.getCamera(); }
    public static GameWindow window(){ return WindowManager.getWindow(); }
    public static float hudScale()  { GameWindow w = window(); return (float) w.getWidth() / w.getHudWidth(); }
    public static int mouseHudX()   { return window().mousePos().hudX; }
    public static int mouseHudY()   { return window().mousePos().hudY; }
    public static int mouseLevelX() { return camera().getMouseLevelPosX(); }
    public static int mouseLevelY() { return camera().getMouseLevelPosY(); }
}
```
Null-check everything: getPlayer()/getLevel() can be null while loading.

## (b) Frame pipeline and hook points

`ClientGameLoop.update()` per frame: ... `runGameLoopListenersFrameTick(window)` then `State.frameTick(TickManager, GameWindow)` ... `runGameLoopListenersDrawTick()` then `necesse.gfx.Renderer.drawTick(TickManager)`.

`public static void Renderer.drawTick(TickManager)` (bytecode order):
1. `State.prepareDrawScene(TickManager, boolean)` - if false, frame is skipped.
2. `window.startSceneDraw()` -> `State.drawScene(TickManager, boolean)` -> `endSceneDraw()`   [scene buffer; MainGame: `Level.draw(GameCamera, PlayerMob, TickManager, boolean)` -> `LevelDrawUtils.draw(...)`]
3. `window.startSceneOverlayDraw()` -> `State.drawSceneOverlay(TickManager)` -> `GameTooltipManager.drawControllerInputTooltips()` -> `endSceneOverlayDraw()`   [separate sceneOverlay buffer, scene coords, NOT affected by scene darkness/post-processing; MainGame: `Level.drawHud(GameCamera, PlayerMob, TickManager)` -> `LevelDrawUtils.drawLastHudDrawables(...)` = the level.hudManager drawables]
4. `window.renderScene(...)` post process.
5. `window.startHudDraw()` -> `Renderer.drawDebug` -> `State.drawHud(TickManager)` -> mouse dragging element -> `Renderer.hudManager.cleanUp()` -> if `!Settings.hideUI`: `GameTooltipManager.drawHudTooltips()`, `Renderer.hudManager.draw(TickManager)` -> `endHudDraw()`. NOTE: step 5 runs only when `!Settings.reduceUIFramerate || tickManager.isGameTick()` (HUD buffer is reused otherwise).
6. `window.renderHud(alpha)`, `window.update()`.

### Patch targets (ByteBuddy Advice, OnMethodExit)
World space (scene coords, camera-relative, drawn above the world, unlit):
```
necesse.engine.state.MainGame
  public void drawSceneOverlay(necesse.engine.gameLoop.tickManager.TickManager)
```
  Args: `@Advice.This MainGame`, `@Advice.Argument(0) TickManager`. Get camera via `mainGame.getCamera()`, player via `mainGame.getClient().getPlayer()`.
  Alternative with everything as parameters:
```
necesse.level.maps.Level
  public void drawHud(necesse.gfx.camera.GameCamera, necesse.entity.mobs.PlayerMob, necesse.engine.gameLoop.tickManager.TickManager)
necesse.level.maps.Level
  public void draw(necesse.gfx.camera.GameCamera, necesse.entity.mobs.PlayerMob, necesse.engine.gameLoop.tickManager.TickManager, boolean)   // inside scene buffer: gets darkness/post-processing applied
```
HUD space (hud coords, after forms):
```
necesse.engine.state.MainGame
  public void drawHud(necesse.engine.gameLoop.tickManager.TickManager)
```
  (draws loading msg, status bars, `formManager.draw(TickManager, PlayerMob)`, StoryObjectiveManager.drawOverForms, Debug.draw; exit = after all forms. Runs even when Settings.hideUI is true for parts - check `Settings.hideUI` yourself.)
  Even later (above tooltips): `necesse.engine.screenHudManager.ScreenHudManager public void draw(TickManager)` exit.

```java
import net.bytebuddy.asm.Advice;
import necesse.engine.modLoader.annotations.ModMethodPatch;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.state.MainGame;

@ModMethodPatch(target = MainGame.class, name = "drawSceneOverlay", arguments = {TickManager.class})
public class WorldOverlayPatch {
    @Advice.OnMethodExit
    static void onExit(@Advice.This MainGame game, @Advice.Argument(0) TickManager tm) {
        // world-space drawing: x = game.getCamera().getDrawX(levelX)
    }
}
@ModMethodPatch(target = MainGame.class, name = "drawHud", arguments = {TickManager.class})
class HudOverlayPatch {
    @Advice.OnMethodExit
    static void onExit(@Advice.This MainGame game, @Advice.Argument(0) TickManager tm) { /* HUD-space drawing */ }
}
```
(ModMethodPatch semantics come from the annotation's members only; how the loader wires Advice was not traced here.)

### Official, no-patch route 1: screen HUD elements (HUD space)
```
necesse.gfx.Renderer:  public static necesse.engine.screenHudManager.ScreenHudManager hudManager;
necesse.engine.screenHudManager.ScreenHudManager:
  public <T extends ScreenHudElement> T addElement(T);   // calls element.addThis(list)
  public void draw(TickManager);   // sorts by getDrawPriority() DESCENDING (Comparator.comparingInt(...).reversed()), skips removed
  public void cleanUp(); public void preGameTick(TickManager); public void fadeHUD(); public float getHudAlpha();
necesse.engine.screenHudManager.ScreenHudElement (abstract):
  public abstract void draw(TickManager);
  public int getDrawPriority(); public final void remove(); public final boolean isRemoved(); protected void onRemove(); public final long getTime();
  public void addThis(java.util.ArrayList<ScreenHudElement>);
```
Global (not per level), persists across level changes and main menu; NOT drawn when `Settings.hideUI`; only refreshed on HUD frames.
```java
Renderer.hudManager.addElement(new ScreenHudElement() {
    @Override public void draw(TickManager tm) {
        if (!(GlobalData.getCurrentState() instanceof MainGame)) return;
        FontManager.bit.drawString(10, 10, "hello", new FontOptions(16).outline().color(java.awt.Color.WHITE));
    }
});
```

### Official, no-patch route 2: level HUD draw elements (world space, with camera + perspective)
```
necesse.level.maps.Level:  public final necesse.level.maps.hudManager.HudManager hudManager;
necesse.level.maps.hudManager.HudManager:
  public <T extends HudDrawElement> T addElement(T);   // returns null if element==null or level.isServer()
  public Iterable<HudDrawElement> getElements(); public Stream<HudDrawElement> streamElements();
  public boolean removeOneElements(Predicate<HudDrawElement>); public int removeElements(Predicate<HudDrawElement>); public int removeElements(Predicate<HudDrawElement>, int);
  public void addDrawables(List<SortedDrawable>, GameCamera, PlayerMob); public void tick(); public Iterable<HudDrawOnMap> getMapDraws();
necesse.level.maps.hudManager.HudDrawElement (abstract):
  public abstract void addDrawables(java.util.List<necesse.gfx.drawables.SortedDrawable>, necesse.gfx.camera.GameCamera, necesse.entity.mobs.PlayerMob);
  public void init(HudManager); public final void remove(); public boolean isRemoved(); protected void onRemove();
  protected final Level getLevel(); protected void setLevel(Level); public final long getTime();
necesse.gfx.drawables.SortedDrawable (abstract, implements Drawable, Comparable<SortedDrawable>):
  public abstract int getPriority();   + from Drawable: public abstract void draw(TickManager);
necesse.level.maps.hudManager.HudDrawOnMap (interface, implement on the element to also draw on the map):
  default boolean shouldDrawOnMap(Client, ClientDiscoveredMap); Rectangle getMapLevelDrawBounds(); Point getMapLevelPos();
  void drawOnMap(TickManager, Client, int, int, double, Rectangle, boolean, int, int);
```
addDrawables is called during draw preparation (LevelDrawUtils.addHudDrawProcesses, may be off the GL thread - only build the list there, do GL in `draw`); the drawables are executed in `MainGame.drawSceneOverlay`. HudManager is PER LEVEL: re-add on every level change. The game does exactly this in `MainGame.setupHudDraw()` (called from `MainGame.onClientDrawnLevelChanged()`): removes old element, `client.getLevel().hudManager.addElement(new HudDrawElement(){...})`. A good re-add hook is exit of `MainGame public void setupHudDraw()` or `public void onClientDrawnLevelChanged()`.
```java
HudDrawElement el = new HudDrawElement() {
    @Override
    public void addDrawables(java.util.List<SortedDrawable> list, GameCamera camera, PlayerMob perspective) {
        list.add(new SortedDrawable() {
            @Override public int getPriority() { return 0; }
            @Override public void draw(TickManager tm) {
                int sx = camera.getDrawX(perspective.x), sy = camera.getDrawY(perspective.y);
                Renderer.drawCircle(sx, sy, 40, 32, java.awt.Color.RED, false);
            }
        });
    }
};
Level lvl = Ctx.level();
if (lvl != null) lvl.hudManager.addElement(el);
```

### GameLoopListener (frame logic, not drawing)
```
necesse.engine.gameLoop.GameLoop: public void addGameLoopListener(necesse.engine.gameLoop.GameLoopListener);
interface GameLoopListener { void frameTick(TickManager, GameWindow); void drawTick(TickManager); boolean isDisposed(); }
```
`drawTick` runs BEFORE `Renderer.drawTick` (before buffers are bound/cleared) so it is not usable for drawing; use frameTick for per-frame logic: `GlobalData.getCurrentGameLoop().addGameLoopListener(...)`.
TickManager useful: `float getDelta()`, `boolean isGameTick()`, `long getTotalTicks()`, `long getTotalFrames()`, `int getFPS()`, `int getTick()`, `int getFrame()`.

## (c) Drawing primitives

There is NO `necesse.gfx.Screen` class in this build; primitives are static on `necesse.gfx.Renderer` (immediate-mode GL11, each binds `GameResources.empty` and calls glLoadIdentity). Coordinates are in whatever buffer is bound (scene coords in drawSceneOverlay, hud coords in drawHud).
```
public static void drawLine(int x1, int y1, int x2, int y2, java.awt.Color);                       // 1px GL_LINES
public static void drawLineRGBA(int, int, int, int, float r, float g, float b, float a);           // 1px
public static void drawLine(int x1, int y1, int x2, int y2, float width, java.awt.Color);          // thick (triangle strip quad)
public static void drawLineRGBA(int, int, int, int, float width, float r, float g, float b, float a);
public static void drawLineAdv(int, int, int, int, float[]);
public static void drawCircle(int x, int y, int radius, int segments, java.awt.Color, boolean filled);   // filled ? GL_POLYGON : GL_LINE_LOOP
public static void drawCircle(int x, int y, int radius, int segments, float r, float g, float b, float a, boolean filled);
public static void drawRectangleLines(java.awt.Rectangle, float r, float g, float b, float a);     // outline, GL_LINE_LOOP, 1px
public static void drawRectangleLines(java.awt.Rectangle, float offsetX, float offsetY, float r, float g, float b, float a);  // offsets are ADDED to rect.x/y
public static void drawRectangleLines(java.awt.Rectangle, necesse.gfx.camera.GameCamera, float r, float g, float b, float a); // level-space rect; verify sign on screen (delegates with camera.getX()/getY())
public static void drawShape(java.awt.Shape, boolean filled, float r, float g, float b, float a);
public static void drawShape(java.awt.Shape, float offX, float offY, boolean filled, float, float, float, float);
public static void drawShape(java.awt.Shape, necesse.gfx.camera.GameCamera, boolean, float, float, float, float);
public static void drawShapeLines(java.awt.Shape, float, float, float, float, float, float);
public static necesse.gfx.gameTexture.GameTexture getQuadTexture();                                // returns GameResources.empty
public static necesse.gfx.drawOptions.texture.TextureDrawOptionsEnd initQuadDraw(int width, int height);  // filled rect builder
```
`necesse.gfx.GameResources`: `public static necesse.gfx.gameTexture.GameTexture empty;` (white/blank quad texture).

Textures: `necesse.gfx.gameTexture.GameTexture`: `public static GameTexture fromFile(String)` (+ `(String, boolean)`, `(String, GameTexture)`), `fromFileRaw(String) throws FileNotFoundException`, `public int getWidth()`, `public int getHeight()`, `public TextureDrawOptionsStart initDraw()`.
`TextureDrawOptionsStart extends TextureDrawOptionsEnd`: `section(int,int,int,int)`, `sprite(int,int,int)`, `sprite(int,int,int,int)`.
`TextureDrawOptionsEnd` (chainable, returns TextureDrawOptionsEnd): `size(int,int)`, `size(int)`, `color(java.awt.Color)`, `color(float,float,float,float)`, `color(float,float,float)`, `alpha(float)`, `rotate(float)`, `rotate(float,int,int)`, `mirrorX()`, `mirrorY()`, `light(GameLight)`, `pos(int,int)`, `posMiddle(int,int)`, and terminal `public void draw(int x, int y)`.

Text: `necesse.gfx.gameFont.FontManager`: `public static necesse.gfx.gameFont.GameFontHandler bit;` (the only public font handle), `public static boolean isLoaded()`.
`GameFontHandler` (instance):
```
public float drawString(float x, float y, String, FontOptions);   // also drawStringNoShadow, drawStringShadow, drawChar(float,float,char,FontOptions)
public float getWidth(String, FontOptions);  public int getWidthCeil(String, FontOptions);
public float getHeight(String, FontOptions); public int getHeightCeil(String, FontOptions);
```
`necesse.gfx.gameFont.FontOptions extends FontBasicOptions`: ctor `FontOptions(int size)`, `FontOptions(FontOptions)`; chainable (return FontOptions): `size(int)`, `color(java.awt.Color)`, `color(int,int,int)`, `color(int,int,int,int)`, `colorf(float,float,float[,float])`, `alpha(int)`, `alphaf(float)`, `outline()`, `outline(boolean)`, `outline(java.awt.Color)`, `outline(int,int,int[,int])`, `clearOutline()`, `shadow(java.awt.Color,int,int)`, `shadow(float,float,float,float,int,int)`, `forcePixelFont()`, `forceNonPixelFont()`, `copy()`; getters `getSize()`, `getOutline()`, `getColor()`.
`necesse.gfx.drawOptions.StringDrawOptions`: ctor `(FontOptions, String)`; `void draw(int,int)`, `void drawCenterX(int,int)`, `void drawCenter(int,int)`, `DrawOptions pos(int,int)`, `posCenterX(int,int)`, `posCenter(int,int)`. `necesse.gfx.drawOptions.DrawOptions` = interface with `void draw()`. Also `DrawOptionsList`, `DrawOptionsBox` (`getBoundingBox()`), `ProgressBarDrawOptions`.
Game's own usage (MainGame$1): `new FontOptions(16).outline().color(200, 200, 200)`.

```java
import java.awt.Color;
import java.awt.Rectangle;
import necesse.gfx.Renderer;
import necesse.gfx.gameFont.FontManager;
import necesse.gfx.gameFont.FontOptions;

public final class Draw {
    public static void line(int x1, int y1, int x2, int y2, Color c, float width) {
        Renderer.drawLine(x1, y1, x2, y2, width, c);
    }
    public static void rectOutline(int x, int y, int w, int h, Color c) {
        Renderer.drawRectangleLines(new Rectangle(x, y, w, h),
            c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f, c.getAlpha() / 255f);
    }
    public static void rectOutlineThick(int x, int y, int w, int h, Color c, float t) {
        Renderer.drawLine(x, y, x + w, y, t, c); Renderer.drawLine(x + w, y, x + w, y + h, t, c);
        Renderer.drawLine(x + w, y + h, x, y + h, t, c); Renderer.drawLine(x, y + h, x, y, t, c);
    }
    public static void rectFilled(int x, int y, int w, int h, Color c) {
        Renderer.initQuadDraw(w, h).color(c).draw(x, y);
    }
    public static void circle(int x, int y, int r, Color c, boolean filled) {
        Renderer.drawCircle(x, y, r, 32, c, filled);
    }
    public static void text(String s, int x, int y, int size, Color c, boolean outline) {
        FontOptions fo = new FontOptions(size).color(c);
        if (outline) fo.outline();          // or fo.outline(Color.BLACK)
        FontManager.bit.drawString(x, y, s, fo);
    }
    public static int textWidth(String s, int size) {
        return FontManager.bit.getWidthCeil(s, new FontOptions(size));
    }
}
```
Texture: `tex.initDraw().size(32, 32).color(Color.WHITE).alpha(0.8f).draw(x, y);`
Caveat: `color(Color)` on TextureDrawOptionsEnd also has `color(Color, boolean)`; whether the 1-arg form applies the Color's alpha was not traced - use `color(r,g,b,a)` floats if alpha matters.

## (d) World -> screen

`necesse.gfx.camera.GameCamera` (fields `protected int x, y, width, height`; x,y = level-pixel of top-left of view):
```
public int getDrawX(int levelX);   public int getDrawY(int levelY);     // = levelX - getX()
public int getDrawX(float levelX); public int getDrawY(float levelY);   // (int) cast then same
public int getTileDrawX(int tileX); public int getTileDrawY(int tileY); // = getDrawX(tile * 32)
public int getX(); getY(); getWidth(); getHeight(); public java.awt.Rectangle getBounds();
public int getStartTileX(); getStartTileY(); getEndTileX(); getEndTileY();   // visible tile range
public void setPosition(int,int); centerCamera(int,int); centerCamera(Point); centerCamera(necesse.entity.Entity); updateToSceneDimensions(); limitToLevel(Level);
```
Result is in SCENE coordinates (0..window.getSceneWidth()). Tile size is the literal 32 (bytecode `bipush 32` in getTileDrawX; no named constant found here). Helpers: `necesse.engine.util.GameMath.getTileCoordinate(int|float|double)` (level px -> tile), `GameMath.getLevelCoordinate(int)` (tile -> level px).
Entity position: `necesse.entity.Entity`: `public float x; public float y;`, `getX()`, `getY()` (int), `getTileX()`, `getDrawX()`, `getDrawY()`, `getLevel()`. Level dims: `public final int Level.tileWidth, tileHeight`.

Scene -> HUD conversion (to draw world-anchored things from HUD space):
```java
GameWindow w = WindowManager.getWindow();
InputPosition p = InputPosition.fromScenePos(w, camera.getDrawX(mob.x), camera.getDrawY(mob.y));
int hx = p.hudX, hy = p.hudY;   // game does this in MainGame.drawSceneOverlay for the player tooltip
```
`MainGame.setCamera(MainGameCamera)` / `resetCamera()` exist; `MainGameCamera` is abstract with `tickCamera(TickManager, MainGame, Client)`; impls: MainGameFollowCamera, MainGamePanningCamera, MainGameMousePanningCamera.

## Not resolved / caveats
- No public getter for GameWindow.hudSize/sceneSize (derive from widths). No `Screen` class.
- How the mod loader applies ModMethodPatch (Advice annotations expected, static-method requirements) not traced.
- HUD-pass (MainGame.drawHud, ScreenHudManager.draw) is skipped on non-game-tick frames when `Settings.reduceUIFramerate` is on; `Renderer.hudManager.draw` also skipped when `Settings.hideUI`.
- Sign convention of `drawRectangleLines(Rectangle, GameCamera, ...)` offset not fully read (the 7-float overload ADDS offsets); safest is to pre-convert with camera.getDrawX/Y and use the 5-arg overload.
- Thread on which HudDrawElement.addDrawables runs not confirmed (prepare stage uses a thread pool) - keep GL calls inside SortedDrawable.draw.
