package soloassist;

import java.awt.Point;
import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import necesse.engine.input.Control;
import necesse.engine.input.Input;
import necesse.engine.input.InputID;
import necesse.engine.network.client.Client;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.window.GameWindow;
import necesse.engine.window.WindowManager;
import necesse.entity.mobs.Attacker;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.MobWasHitEvent;
import necesse.entity.mobs.PlayerMob;
import necesse.entity.mobs.attackHandler.AttackHandler;
import necesse.gfx.camera.GameCamera;
import necesse.gfx.forms.components.FormTypingComponent;
import necesse.inventory.PlayerInventorySlot;
import necesse.engine.server.ServerTickThread;
import necesse.engine.state.MainGame;
import necesse.engine.state.MainMenu;

/**
 * Stable entry point of the hooks. Lives in the loader jar (system class path, never replaced); everything else
 * (the "core") lives in SoloAssistCore.jar, loaded by its own class loader that can be dropped (unload) and
 * created again from the jar on disk (load / reload) without restarting the game. While no core is loaded every
 * delegate returns the game's own value, so the woven hooks are inert.
 *
 * Load / unload: Ctrl+Shift+Delete in game, a command file (soloassist.cmd: load | unload | reload) or re-attaching
 * the agent with a command. Client thread, except the server-thread delegate.
 */
public final class Bridge {
    private static volatile boolean loaded;
    private static URLClassLoader loader;
    private static File tmpJar;
    private static String corePath;
    /**
     * Every core delegate, resolved together and published through one volatile field: the render, client and
     * in-process server threads see either the whole set or none of it, and unload() clears it before closing the
     * loader so no thread keeps calling into a dropped core.
     */
    private static final class Delegates {
        final Method frame, tick, world, hud, hit, attack, angle, pos, ctl, tool, server, menuHud;
        Delegates(Method frame, Method tick, Method world, Method hud, Method hit, Method attack, Method angle,
                  Method pos, Method ctl, Method tool, Method server, Method menuHud) {
            this.frame = frame; this.tick = tick; this.world = world; this.hud = hud; this.hit = hit;
            this.attack = attack; this.angle = angle; this.pos = pos; this.ctl = ctl; this.tool = tool;
            this.server = server; this.menuHud = menuHud;
        }
    }
    private static volatile Delegates d;
    private static final long[] lastCallError = new long[1];

    private static boolean keyWas;
    private static int frames;
    private static File cmdFile;
    private static int keyLoad = InputID.KEY_DELETE;

    private Bridge() {}

    // ------------------------------------------------------------------ lifecycle (called by Agent)

    public static void init(String corePathArg) {
        corePath = corePathArg;
        File dir = new File(System.getProperty("user.home"), "Library/Application Support/Necesse/cfg");
        cmdFile = new File(dir, "soloassist.cmd");
        cmdFile.delete();
    }

    /**
     * Agent attached with a command ("load", "unload", "reload"). The attach runs on the JVM's attach thread, while
     * loading and unloading touch the game's forms, chat and input state, so the command is only queued here and runs
     * on the game thread at the next frame (in a world or in the main menu).
     */
    public static void command(String cmd) {
        if (cmd != null) pending = cmd.trim();
    }

    private static volatile String pending;

    private static synchronized void run(String cmd) {
        if (cmd == null) return;
        if (cmd.equals("load")) load();
        else if (cmd.equals("unload")) unload();
        else if (cmd.equals("reload")) { unload(); load(); }
    }

    public static boolean isLoaded() { return loaded; }

    public static synchronized void load() {
        if (loaded) return;
        try {
            File src = new File(corePath);
            if (!src.isFile()) { log("core nao encontrado: " + corePath); return; }
            tmpJar = File.createTempFile("soloassist-core", ".jar");
            tmpJar.deleteOnExit();
            Files.copy(src.toPath(), tmpJar.toPath(), StandardCopyOption.REPLACE_EXISTING);
            ClassLoader parent = Client.class.getClassLoader();
            loader = new URLClassLoader(new URL[] { tmpJar.toURI().toURL() }, parent);
            Class<?> hooks = Class.forName("soloassist.Hooks", true, loader);
            Class<?> dps = Class.forName("soloassist.Dps", true, loader);
            Class<?> fake = Class.forName("soloassist.auto.InputFake", true, loader);
            Class<?> colony = Class.forName("soloassist.Colony", true, loader);
            Delegates nd = new Delegates(
                    hooks.getMethod("frame", MainGame.class, TickManager.class),
                    hooks.getMethod("clientTick", Client.class),
                    hooks.getMethod("drawWorld", MainGame.class, TickManager.class),
                    hooks.getMethod("drawHud", MainGame.class, TickManager.class),
                    dps.getMethod("onMobHit", Mob.class, MobWasHitEvent.class, Attacker.class),
                    fake.getMethod("attackPoint", PlayerMob.class, PlayerInventorySlot.class, int.class, int.class),
                    fake.getMethod("handlerAngle", AttackHandler.class, PlayerMob.class, GameCamera.class, int.class),
                    fake.getMethod("handlerPos", AttackHandler.class, PlayerMob.class, Point.class),
                    fake.getMethod("controlDown", Control.class, boolean.class),
                    fake.getMethod("toolPos", PlayerMob.class, Point.class),
                    colony.getMethod("onServerThreadRun", ServerTickThread.class),
                    hooks.getMethod("drawMenuHud", MainMenu.class, TickManager.class));
            Class<?> core = Class.forName("soloassist.Core", true, loader);
            keyLoad = (Integer) core.getMethod("loadKey").invoke(null);
            core.getMethod("start").invoke(null);
            d = nd; // publish only once Core.start() succeeded
            loaded = true;
            log("Solo Assist carregado");
        } catch (Throwable t) {
            log("falha ao carregar: " + t);
            t.printStackTrace();
            drop();
        }
    }

    public static synchronized void unload() {
        if (!loaded && loader == null) return;
        d = null; // stop every thread from entering the core before it is torn down
        try {
            Class<?> core = Class.forName("soloassist.Core", true, loader);
            core.getMethod("stop").invoke(null);
        } catch (Throwable t) {
            log("falha ao descarregar: " + t);
            t.printStackTrace();
        }
        drop();
        log("Solo Assist descarregado");
    }

    private static void drop() {
        loaded = false;
        d = null;
        try { if (loader != null) loader.close(); } catch (Throwable ignored) {}
        loader = null;
        if (tmpJar != null) { tmpJar.delete(); tmpJar = null; }
    }

    private static void log(String s) { System.out.println("[SoloAssist] " + s); }

    // ------------------------------------------------------------------ delegates

    public static void frame(MainGame game, TickManager tm) {
        try { poll(); } catch (Throwable t) { t.printStackTrace(); }
        Delegates x = d;
        if (x != null) call(x.frame, game, tm);
    }

    public static void clientTick(Client c) { Delegates x = d; if (x != null) call(x.tick, c); }
    public static void drawWorld(MainGame g, TickManager tm) { Delegates x = d; if (x != null) call(x.world, g, tm); }
    public static void drawHud(MainGame g, TickManager tm) { Delegates x = d; if (x != null) call(x.hud, g, tm); }
    public static void drawMenuHud(MainMenu g, TickManager tm) {
        try { poll(); } catch (Throwable t) { t.printStackTrace(); }
        Delegates x = d;
        if (x != null) call(x.menuHud, g, tm);
    }
    public static void onMobHit(Mob mob, MobWasHitEvent e, Attacker a) { Delegates x = d; if (x != null) call(x.hit, mob, e, a); }
    public static void onServerThreadRun(ServerTickThread t) { Delegates x = d; if (x != null) call(x.server, t); }

    public static long attackPoint(PlayerMob p, PlayerInventorySlot s, int x, int y) {
        Delegates dl = d;
        if (dl != null) { Object r = call(dl.attack, p, s, x, y); if (r instanceof Long) return (Long) r; }
        return ((long) x << 32) | (y & 0xffffffffL);
    }

    public static int handlerAngle(AttackHandler h, PlayerMob p, GameCamera cam, int ret) {
        Delegates x = d;
        if (x != null) { Object r = call(x.angle, h, p, cam, ret); if (r instanceof Integer) return (Integer) r; }
        return ret;
    }

    public static Point handlerPos(AttackHandler h, PlayerMob p, Point ret) {
        Delegates x = d;
        if (x != null) { Object r = call(x.pos, h, p, ret); if (r instanceof Point) return (Point) r; }
        return ret;
    }

    public static Point toolPos(PlayerMob p, Point ret) {
        Delegates x = d;
        if (x != null) { Object r = call(x.tool, p, ret); if (r instanceof Point) return (Point) r; }
        return ret;
    }

    public static boolean controlDown(Control c, boolean ret) {
        Delegates x = d;
        if (x != null) { Object r = call(x.ctl, c, ret); if (r instanceof Boolean) return (Boolean) r; }
        return ret;
    }

    private static Object call(Method m, Object... args) {
        try {
            return m.invoke(null, args);
        } catch (Throwable t) {
            // the core reports its own errors; this only fires for a broken load (linkage, signature mismatch):
            // log the real cause, at most once every 10 s, so it is visible without flooding the log
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            long now = System.currentTimeMillis();
            boolean print;
            synchronized (lastCallError) {
                print = now - lastCallError[0] >= 10000;
                if (print) lastCallError[0] = now;
            }
            if (print) { log("delegate " + m.getName() + " failed: " + cause); cause.printStackTrace(); }
            return null;
        }
    }

    // ------------------------------------------------------------------ in-game trigger

    /** Ctrl+Shift+Delete toggles load / unload; the command file does the same from scripts. */
    private static void poll() {
        String queued = pending;
        if (queued != null) { pending = null; run(queued); }
        GameWindow w = WindowManager.getWindow();
        Input in = w == null ? null : w.getInput();
        if (in != null) {
            boolean combo = in.isKeyDown(keyLoad)
                    && (in.isKeyDown(InputID.KEY_LEFT_CONTROL) || in.isKeyDown(InputID.KEY_RIGHT_CONTROL))
                    && (in.isKeyDown(InputID.KEY_LEFT_SHIFT) || in.isKeyDown(InputID.KEY_RIGHT_SHIFT));
            if (combo && !keyWas && !FormTypingComponent.isCurrentlyTyping()) {
                if (loaded) unload(); else load();
            }
            keyWas = combo;
        }
        if (++frames % 30 == 0 && cmdFile != null && cmdFile.isFile()) {
            String cmd = "";
            try { cmd = new String(Files.readAllBytes(cmdFile.toPath())).trim(); } catch (Throwable ignored) {}
            cmdFile.delete();
            run(cmd);
        }
    }
}
