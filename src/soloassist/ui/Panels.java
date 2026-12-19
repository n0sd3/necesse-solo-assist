package soloassist.ui;

import java.awt.Color;
import java.awt.Rectangle;
import java.util.List;
import necesse.engine.Settings;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.input.InputEvent;
import necesse.engine.input.InputID;
import necesse.engine.window.GameWindow;
import necesse.engine.window.WindowManager;
import necesse.entity.mobs.PlayerMob;
import necesse.gfx.forms.Form;
import necesse.gfx.forms.MainGameFormManager;
import necesse.gfx.forms.components.FormCustomDraw;
import necesse.gfx.forms.controller.ControllerFocus;
import necesse.gfx.forms.controller.ControllerNavigationHandler;
import necesse.gfx.forms.events.FormEventListener;
import necesse.gfx.forms.events.FormMoveEvent;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Draw;
import soloassist.Hooks;
import soloassist.Keys;

/**
 * Shared frame for every HUD panel: game-styled background, position and scale persisted in Config, dragging
 * with the mouse and Shift + wheel to scale.
 *
 * How it works: the panel itself (background + content) is painted from the MainGame.drawHud exit hook in
 * absolute HUD pixels, exactly like v1. Under each visible panel sits an invisible game Form (a "proxy") that
 * draws nothing: it exists so the game's own form code handles the drag, shows the grab cursor and marks clicks
 * over the panel as used (no accidental attack). A locked panel has no proxy and lets clicks through.
 *
 * Module usage, every HUD draw:
 *   float k = Panels.scale(Panels.INFO);                       // measure with the scale
 *   Panels.Box b = Panels.begin(c, Panels.INFO, w, h, defX, defY);
 *   if (b == null) return;                                     // hidden behind the menu: draw nothing
 *   b.text("12:30", b.x + b.pad, b.y + b.pad, b.s(16), b.text);
 * Client thread only.
 */
public final class Panels {
    public static final int INFO = 0, RADAR = 1, COLONY = 2, STATUS = 3, BOSS = 4, COUNT = 5;
    private static final int SLOT = 10;
    private static final long VISIBLE_NANOS = 300000000L; // a panel not drawn for this long loses its proxy
    private static final long SAVE_DELAY_NANOS = 800000000L;
    private static final int SCALE_STEP = 5; // percent per wheel notch
    private static final long WHEEL_GAP_NANOS = 400000000L;

    private static final Color LIGHT_TEXT = new Color(240, 240, 240), LIGHT_DIM = new Color(175, 175, 175);
    private static final Color GOOD = new Color(110, 220, 110), WARN = new Color(240, 200, 70), BAD = new Color(240, 90, 80);
    private static final Color ACCENT = new Color(120, 190, 255);

    /** Geometry and palette of one panel for the current draw. Reused between frames: do not keep it. */
    public static final class Box {
        public int id;
        /** Panel rectangle in HUD pixels (already clamped to the screen). */
        public int x, y, w, h;
        /** Config scale of this panel, 1.0 = 100 %. */
        public float scale;
        /** Inner padding to keep between the frame and the content, already scaled. */
        public int pad;
        /** False on the light game background: use text() so the outline matches. */
        public boolean dark;
        public Color text, dim, good, warn, bad, accent;
        /** The mouse is over this panel. */
        public boolean hovered;

        /** Scales a pixel size (fonts, row heights, bar widths) by this panel's scale; never below 1. */
        public int s(int px) { return Math.max(1, Math.round(px * scale)); }

        /** Text in the right style for the background (outlined on dark / none, plain on the light form). */
        public void text(String s, int tx, int ty, int size, Color c) {
            if (dark) Draw.text(s, tx, ty, size, c); else Draw.textPlain(s, tx, ty, size, c);
        }

        public int textWidth(String s, int size) { return Draw.textWidth(s, size); }
    }

    private static final Box[] boxes = new Box[COUNT];
    private static final long[] lastDraw = new long[COUNT];
    private static final boolean[] drawn = new boolean[COUNT];
    private static final Proxy[] proxies = new Proxy[COUNT];
    private static boolean dirty;
    private static long dirtyAt;

    static {
        for (int i = 0; i < COUNT; i++) boxes[i] = new Box();
    }

    private Panels() {}

    // ------------------------------------------------------------------ module API

    /** Scale factor of a panel (1.0 = 100 %). */
    public static float scale(int id) {
        switch (id) {
            case INFO: return Config.infoScale / 100f;
            case RADAR: return Config.radarScale / 100f;
            case COLONY: return Config.colonyScale / 100f;
            case STATUS: return Config.statusScale / 100f;
            case BOSS: return Config.bossScale / 100f;
            default: return 1f;
        }
    }

    /** {@code px} scaled by the panel's scale, never below 1. */
    public static int s(int id, int px) {
        return Math.max(1, Math.round(px * scale(id)));
    }

    /** Unscaled inner padding every panel uses; Box.pad is this value scaled. */
    public static final int PAD = 8;

    /**
     * Places the panel, paints its background and returns where to draw. (w, h) is the full panel size in HUD
     * pixels, padding included, already scaled by the caller. (defX, defY) is the top-left corner used until the
     * player drags the panel somewhere. Returns null when nothing may be drawn this frame.
     */
    public static Box begin(Ctx c, int id, int w, int h, int defX, int defY) {
        if (c == null || id < 0 || id >= COUNT || w <= 0 || h <= 0) return null;
        int hudW = c.window.getHudWidth(), hudH = c.window.getHudHeight();
        int x = posX(id), y = posY(id);
        if (x < 0 || y < 0) { x = defX; y = defY; }
        x = Math.max(0, Math.min(x, hudW - w));
        y = Math.max(0, Math.min(y, hudH - h));

        Box b = boxes[id];
        b.id = id; b.x = x; b.y = y; b.w = w; b.h = h;
        b.scale = scale(id);
        b.pad = Math.max(2, Math.round(PAD * b.scale));
        drawn[id] = true;
        lastDraw[id] = System.nanoTime();

        // The menu is a real form painted before this hook: never paint a panel over it.
        Rectangle menu = Menu.bounds();
        if (menu != null && menu.intersects(x, y, w, h)) return null;

        int style = Config.panelStyle;
        b.dark = style != Config.STYLE_GAME;
        if (b.dark) {
            b.text = LIGHT_TEXT; b.dim = LIGHT_DIM; b.good = GOOD; b.warn = WARN; b.bad = BAD; b.accent = ACCENT;
        } else {
            b.text = Settings.UI.activeTextColor; b.dim = Settings.UI.inactiveTextColor;
            b.good = Settings.UI.successTextColor; b.warn = Settings.UI.warningTextColor;
            b.bad = Settings.UI.errorTextColor; b.accent = Settings.UI.highlightTextColor;
        }
        try {
            necesse.engine.input.InputPosition m = c.window.mousePos();
            b.hovered = m != null && m.hudX >= x && m.hudX < x + w && m.hudY >= y && m.hudY < y + h;
        } catch (Throwable t) { b.hovered = false; }
        Draw.background(style, x, y, w, h, Config.panelOpacity / 100f);
        return b;
    }

    /** Last rectangle of a panel in HUD pixels, or null when it was not drawn recently. */
    public static Rectangle bounds(int id) {
        if (id < 0 || id >= COUNT || !drawn[id] || System.nanoTime() - lastDraw[id] > VISIBLE_NANOS) return null;
        Box b = boxes[id];
        return new Rectangle(b.x, b.y, b.w, b.h);
    }

    /** Sets a panel's scale in percent (clamped) and schedules a save. Used by the menu and Shift + wheel. */
    public static void setScale(int id, int percent) {
        switch (id) {
            case INFO: Config.infoScale = percent; break;
            case RADAR: Config.radarScale = percent; break;
            case COLONY: Config.colonyScale = percent; break;
            case STATUS: Config.statusScale = percent; break;
            case BOSS: Config.bossScale = percent; break;
            default: return;
        }
        Config.clampAll();
        markDirty();
    }

    /** Puts one panel back at its default spot and 100 % scale. */
    public static void reset(int id) {
        setPos(id, -1, -1);
        setScale(id, 100);
    }

    public static void resetAll() {
        for (int i = 0; i < COUNT; i++) reset(i);
    }

    // ------------------------------------------------------------------ core hooks

    /** Every frame, from Hooks.frame: keeps one proxy form under each visible, unlocked panel. */
    public static void frame(Ctx c) {
        long now = System.nanoTime();
        MainGameFormManager fm = c.game.formManager;
        boolean usable = fm != null && !fm.isDisposed() && !Settings.hideUI && !Config.panelsLocked;
        Rectangle menu = usable ? Menu.bounds() : null;
        for (int id = 0; id < COUNT; id++) {
            try {
                boolean visible = usable && drawn[id] && now - lastDraw[id] < VISIBLE_NANOS;
                Proxy p = proxies[id];
                if (p != null && (p.isDisposed() || p.getManager() != fm)) { proxies[id] = null; p = null; }
                if (!visible) {
                    if (p != null && !p.isHidden()) p.hide();
                    continue;
                }
                if (p == null) {
                    p = new Proxy(id);
                    fm.addComponent(p);
                    proxies[id] = p;
                }
                Box b = boxes[id];
                boolean covered = menu != null && menu.intersects(b.x, b.y, b.w, b.h);
                if (covered) {
                    if (!p.isHidden()) p.hide();
                } else if (p.isHidden()) {
                    p.setHidden(false);
                }
                p.fit(b);
            } catch (Throwable t) { Hooks.report(SLOT, "panels", t); }
        }
        if (dirty && now - dirtyAt > SAVE_DELAY_NANOS) {
            dirty = false;
            Config.save();
        }
    }

    /** Client thread, when the world is left: the game disposes the forms with their manager. */
    /** Unload: remove every panel form from the game for good. */
    public static void dispose() {
        for (int i = 0; i < COUNT; i++) {
            Proxy p = proxies[i];
            proxies[i] = null;
            drawn[i] = false;
            if (p != null && !p.isDisposed()) p.dispose();
        }
    }

    public static void onLeftWorld() {
        // Also runs on a respawn, where the manager and its forms survive: hide, frame() drops disposed ones.
        for (int i = 0; i < COUNT; i++) {
            Proxy p = proxies[i];
            if (p != null && !p.isDisposed()) p.hide();
            drawn[i] = false;
        }
        if (dirty) { dirty = false; Config.save(); }
    }

    // ------------------------------------------------------------------ internals

    private static int posX(int id) {
        switch (id) {
            case INFO: return Config.infoX;
            case RADAR: return Config.radarX;
            case COLONY: return Config.colonyX;
            case STATUS: return Config.statusX;
            case BOSS: return Config.bossX;
            default: return -1;
        }
    }

    private static int posY(int id) {
        switch (id) {
            case INFO: return Config.infoY;
            case RADAR: return Config.radarY;
            case COLONY: return Config.colonyY;
            case STATUS: return Config.statusY;
            case BOSS: return Config.bossY;
            default: return -1;
        }
    }

    private static void setPos(int id, int x, int y) {
        switch (id) {
            case INFO: Config.infoX = x; Config.infoY = y; break;
            case RADAR: Config.radarX = x; Config.radarY = y; break;
            case COLONY: Config.colonyX = x; Config.colonyY = y; break;
            case STATUS: Config.statusX = x; Config.statusY = y; break;
            case BOSS: Config.bossX = x; Config.bossY = y; break;
            default: return;
        }
        markDirty();
    }

    private static void markDirty() {
        dirty = true;
        dirtyAt = System.nanoTime();
    }

    /** Invisible form under a panel: hit area, drag handling, click blocking. Draws nothing. */
    private static final class Proxy extends Form {
        private final int id;
        private final Hit hit;
        private final Rectangle dragBox = new Rectangle(0, 0, 16, 16); // the form keeps this instance: resized in place
        private double wheelSum;
        private long wheelAt;

        Proxy(final int id) {
            super("soloassist_panel_" + id, 16, 16);
            this.id = id;
            drawBase = false;
            drawEdge = false;
            shouldLimitDrawArea = false;
            canBePutOnTopByClick = false;
            hit = addComponent(new Hit(16, 16));
            setDraggingBox(dragBox);
            onDragged(new FormEventListener<FormMoveEvent<Form>>() {
                public void onEvent(FormMoveEvent<Form> e) {
                    try {
                        GameWindow w = WindowManager.getWindow();
                        if (w != null) {
                            e.x = Math.max(0, Math.min(e.x, w.getHudWidth() - getWidth()));
                            e.y = Math.max(0, Math.min(e.y, w.getHudHeight() - getHeight()));
                        }
                        setPos(id, e.x, e.y);
                    } catch (Throwable t) { Hooks.report(SLOT, "panel drag", t); }
                }
            });
        }

        /** Follows the rectangle the module drew last. */
        void fit(Box b) {
            if (getWidth() != b.w || getHeight() != b.h) {
                setWidth(b.w);
                setHeight(b.h);
                hit.width = b.w;
                hit.height = b.h;
                dragBox.setSize(b.w, b.h);
            }
            if (getX() != b.x || getY() != b.y) setPosition(b.x, b.y);
        }

        /**
         * Hides the proxy and drops a drag in progress: a hidden form never sees the button release, so the
         * stale drag would otherwise resume (and make the panel jump) when it is shown again.
         */
        void hide() {
            setDraggingBox(null);
            setDraggingBox(dragBox);
            setHidden(true);
        }

        @Override
        public void handleInputEvent(InputEvent event, TickManager tickManager, PlayerMob perspective) {
            try {
                if (!isHidden() && event.isMouseWheelEvent() && !event.isUsed()
                        && (Keys.held(InputID.KEY_LEFT_SHIFT) || Keys.held(InputID.KEY_RIGHT_SHIFT)) && isMouseOver(event)) {
                    // Trackpads send many fractional wheel events: add them up and step once per whole notch.
                    long now = System.nanoTime();
                    double wheel = event.getMouseWheelY();
                    // macOS turns Shift + wheel of a mouse into a horizontal scroll: the amount arrives on X.
                    if (wheel == 0) wheel = event.getMouseWheelX();
                    if (now - wheelAt > WHEEL_GAP_NANOS || wheel * wheelSum < 0) wheelSum = 0;
                    wheelAt = now;
                    wheelSum += Math.max(-1.0, Math.min(1.0, wheel));
                    int steps = (int) wheelSum;
                    if (steps != 0) {
                        wheelSum -= steps;
                        setScale(id, Math.round(scale(id) * 100f) + steps * SCALE_STEP);
                    }
                    event.use();
                    return;
                }
            } catch (Throwable t) { Hooks.report(SLOT, "panel wheel", t); }
            super.handleInputEvent(event, tickManager, perspective);
        }
    }

    /** Full-size child: with drawBase off a form is only "there" where a child has a hitbox. */
    private static final class Hit extends FormCustomDraw {
        Hit(int w, int h) { super(0, 0, w, h); }

        @Override
        public void draw(TickManager tickManager, PlayerMob perspective, Rectangle renderBox) {}

        // Leave mouse-move events unused inside the proxy: Form only shows the grab cursor over its dragging
        // box while the move is still unused. The proxy itself marks the move as used for whatever is below.
        @Override
        public void handleInputEvent(InputEvent event, TickManager tickManager, PlayerMob perspective) {}

        @Override
        public boolean shouldUseMouseEvents() { return false; }

        @Override
        public void addNextControllerFocus(List<ControllerFocus> list, int x, int y, ControllerNavigationHandler handler,
                                           Rectangle area, boolean draw) {}
    }
}
