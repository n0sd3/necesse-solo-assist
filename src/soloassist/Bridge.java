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
    private static Method mFrame, mTick, mWorld, mHud, mHit, mAttack, mAngle, mPos, mCtl, mTool, mServer, mMenuHud;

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
            mFrame = hooks.getMethod("frame", MainGame.class, TickManager.class);
            mTick = hooks.getMethod("clientTick", Client.class);
            mWorld = hooks.getMethod("drawWorld", MainGame.class, TickManager.class);
            mHud = hooks.getMethod("drawHud", MainGame.class, TickManager.class);
            mHit = dps.getMethod("onMobHit", Mob.class, MobWasHitEvent.class, Attacker.class);
            mAttack = fake.getMethod("attackPoint", PlayerMob.class, PlayerInventorySlot.class, int.class, int.class);
            mAngle = fake.getMethod("handlerAngle", AttackHandler.class, PlayerMob.class, GameCamera.class, int.class);
            mPos = fake.getMethod("handlerPos", AttackHandler.class, PlayerMob.class, Point.class);
            mCtl = fake.getMethod("controlDown", Control.class, boolean.class);
            mTool = fake.getMethod("toolPos", PlayerMob.class, Point.class);
            mMenuHud = hooks.getMethod("drawMenuHud", MainMenu.class, TickManager.class);
            mServer = colony.getMethod("onServerThreadRun", ServerTickThread.class);
            Class<?> core = Class.forName("soloassist.Core", true, loader);
            keyLoad = (Integer) core.getMethod("loadKey").invoke(null);
            core.getMethod("start").invoke(null);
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
        mFrame = mTick = mWorld = mHud = mHit = mAttack = mAngle = mPos = mCtl = mTool = mServer = mMenuHud = null;
        try { if (loader != null) loader.close(); } catch (Throwable ignored) {}
        loader = null;
        if (tmpJar != null) { tmpJar.delete(); tmpJar = null; }
    }

    private static void log(String s) { System.out.println("[SoloAssist] " + s); }

    // ------------------------------------------------------------------ delegates

    public static void frame(MainGame game, TickManager tm) {
        try { poll(); } catch (Throwable t) { t.printStackTrace(); }
        Method m = mFrame;
        if (m != null) call(m, game, tm);
    }

    public static void clientTick(Client c) { Method m = mTick; if (m != null) call(m, c); }
    public static void drawWorld(MainGame g, TickManager tm) { Method m = mWorld; if (m != null) call(m, g, tm); }
    public static void drawHud(MainGame g, TickManager tm) { Method m = mHud; if (m != null) call(m, g, tm); }
    public static void drawMenuHud(MainMenu g, TickManager tm) {
        try { poll(); } catch (Throwable t) { t.printStackTrace(); }
        Method m = mMenuHud;
        if (m != null) call(m, g, tm);
    }
    public static void onMobHit(Mob mob, MobWasHitEvent e, Attacker a) { Method m = mHit; if (m != null) call(m, mob, e, a); }
    public static void onServerThreadRun(ServerTickThread t) { Method m = mServer; if (m != null) call(m, t); }

    public static long attackPoint(PlayerMob p, PlayerInventorySlot s, int x, int y) {
        Method m = mAttack;
        if (m != null) { Object r = call(m, p, s, x, y); if (r instanceof Long) return (Long) r; }
        return ((long) x << 32) | (y & 0xffffffffL);
    }

    public static int handlerAngle(AttackHandler h, PlayerMob p, GameCamera cam, int ret) {
        Method m = mAngle;
        if (m != null) { Object r = call(m, h, p, cam, ret); if (r instanceof Integer) return (Integer) r; }
        return ret;
    }

    public static Point handlerPos(AttackHandler h, PlayerMob p, Point ret) {
        Method m = mPos;
        if (m != null) { Object r = call(m, h, p, ret); if (r instanceof Point) return (Point) r; }
        return ret;
    }

    public static Point toolPos(PlayerMob p, Point ret) {
        Method m = mTool;
        if (m != null) { Object r = call(m, p, ret); if (r instanceof Point) return (Point) r; }
        return ret;
    }

    public static boolean controlDown(Control c, boolean ret) {
        Method m = mCtl;
        if (m != null) { Object r = call(m, c, ret); if (r instanceof Boolean) return (Boolean) r; }
        return ret;
    }

    private static Object call(Method m, Object... args) {
        try {
            return m.invoke(null, args);
        } catch (Throwable t) {
            // the core reports its own errors; this only fires for a broken load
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
