package soloassist;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import necesse.engine.Settings;
import necesse.engine.gameLoop.GameLoopListener;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.localization.message.GameMessage;
import necesse.engine.network.client.Client;
import necesse.engine.network.server.Server;
import necesse.engine.network.server.ServerClient;
import necesse.engine.server.ServerTickThread;
import necesse.engine.window.GameWindow;
import necesse.engine.world.worldData.SettlementsWorldData;
import necesse.entity.mobs.Mob;
import necesse.entity.mobs.friendly.human.HumanMob;
import necesse.gfx.forms.MainGameFormManager;
import necesse.gfx.forms.components.FormBuffHud;
import necesse.gfx.gameTexture.GameTexture;
import necesse.level.maps.levelData.settlementData.CachedSettlementData;
import necesse.level.maps.levelData.settlementData.LevelSettler;
import necesse.level.maps.levelData.settlementData.NetworkSettlementData;
import necesse.level.maps.levelData.settlementData.ServerSettlementData;
import necesse.level.maps.levelData.settlementData.notifications.LowFoodSettlementNotification;
import necesse.level.maps.levelData.settlementData.notifications.SettlementNotificationManager;
import necesse.level.maps.levelData.settlementData.notifications.SettlementNotificationSeverity;
import necesse.level.maps.levelData.settlementData.settler.SettlerMob;
import soloassist.ui.Panels;

/**
 * Read-only settlement alerts.
 * Path A (client thread): the settlement the player stands in, from the client's own network copy.
 * Path B (singleplayer): a listener on the in-process server's game loop snapshots every loaded settlement the
 * player owns and publishes it through a volatile field; the client thread never reads server structures.
 */
public final class Colony {
    private static final int EVAL_TICKS = 20;
    private static final long SNAP_MAX_AGE_NANOS = 5000000000L;
    private static final long PROBE_PERIOD_NANOS = 1000000000L;
    /** Evaluations an alert must stay absent before it may fire again (stops flapping around thresholds). */
    private static final int FORGET_AFTER = 30;
    private static final float HUNGRY_BELOW = 0.1f;
    private static final int MAX_LINES = 6;
    private static final int FONT = 14;
    private static final int LINE_H = 18;
    private static final int TITLE_FONT = 11;
    private static final int TITLE_H = 15;
    private static final int ICON = 14;
    private static final int MESSAGE_H = 30; // room left for the vanilla announcement line under the buff rows
    private static final int PROBE_MAX_FAILURES = 3;
    private static final String TITLE = "Alertas da colonia";

    private Colony() {}

    // ------------------------------------------------------------------------------------------------------------
    // Server-thread probe

    /** Immutable per-settlement record built on "Server Thread". */
    private static final class Snap {
        final int uid;
        final GameMessage name; // translated on the client thread only
        final int settlers, unhappy, strike, hungry;
        final boolean raidSoon, raidNow, lowFood;

        Snap(int uid, GameMessage name, int settlers, int unhappy, int strike, int hungry,
             boolean raidSoon, boolean raidNow, boolean lowFood) {
            this.uid = uid;
            this.name = name;
            this.settlers = settlers;
            this.unhappy = unhappy;
            this.strike = strike;
            this.hungry = hungry;
            this.raidSoon = raidSoon;
            this.raidNow = raidNow;
            this.lowFood = lowFood;
        }
    }

    private static final Snap[] NO_SNAPS = new Snap[0];

    private static final class Probe implements GameLoopListener {
        /** Weak: this probe stays reachable through a static after the world is closed. */
        final WeakReference<Server> server;
        volatile boolean disposed;
        volatile Snap[] latest;
        volatile long latestNanos;
        private long lastRun;  // server thread only
        private int failures;  // server thread only

        Probe(Server server) { this.server = new WeakReference<Server>(server); }

        @Override
        public void frameTick(TickManager tm, GameWindow window) {
            if (disposed) return;
            try {
                Server s = server.get();
                if (s == null || s.isStopped() || s.hasClosed()) { dispose(); return; }
                long now = System.nanoTime();
                if (now - lastRun < PROBE_PERIOD_NANOS) return;
                lastRun = now;
                if (!Config.colony) { latest = null; return; }
                latest = build(s);
                latestNanos = now;
                failures = 0;
            } catch (Throwable t) {
                latest = null;
                // The listener is only ever added on the server thread before its loop starts, so a probe that
                // gives up is not re-installed; tolerate transient failures before doing that.
                if (++failures >= PROBE_MAX_FAILURES) {
                    dispose();
                    Hooks.report(4, "colony probe (desativado)", t);
                } else {
                    Hooks.report(4, "colony probe", t);
                }
            }
        }

        @Override
        public void drawTick(TickManager tm) {}

        @Override
        public boolean isDisposed() { return disposed; }

        void dispose() {
            disposed = true;
            latest = null;
            if (probe == this) probe = null;
        }
    }

    private static volatile Probe probe;

    /** Called at the top of ServerTickThread.run(), i.e. on the server thread before its loop starts iterating. */
    public static void onServerThreadRun(ServerTickThread thread) {
        try {
            if (thread == null || thread.server == null || thread.gameLoop == null) return;
            install(thread.server);
        } catch (Throwable t) { Hooks.report(4, "colony install", t); }
    }

    private static synchronized void install(Server server) {
        Probe old = probe;
        if (old != null) {
            if (old.server.get() == server && !old.disposed) return;
            old.disposed = true;
            old.latest = null;
        }
        Probe p = new Probe(server);
        server.serverThread.gameLoop.addGameLoopListener(p);
        probe = p;
    }

    private static Snap[] build(Server server) {
        if (!server.isSingleplayer() || server.world == null) return NO_SNAPS;
        ServerClient me = server.getLocalServerClient();
        if (me == null) return NO_SNAPS;
        SettlementsWorldData swd = SettlementsWorldData.getSettlementsData(server);
        if (swd == null) return NO_SNAPS;
        ArrayList<Snap> out = new ArrayList<Snap>();
        Iterator<CachedSettlementData> it = swd.streamSettlements().iterator();
        while (it.hasNext()) {
            CachedSettlementData cd = it.next();
            if (cd == null || !(cd.getOwnerAuth() == me.authentication || cd.hasAccess(me))) continue;
            ServerSettlementData sd = swd.getServerData(cd.uniqueID); // null while unloaded; never force a load
            if (sd == null) continue;
            NetworkSettlementData nd = sd.networkData;
            if (nd == null || !nd.hasOwner() || nd.isDisbanded()) continue;

            int settlers = 0, unhappy = 0, strike = 0, hungry = 0;
            for (LevelSettler ls : sd.getSettlers()) {
                settlers++;
                SettlerMob sm = ls.getMob();
                if (sm == null) continue;
                Mob mob = sm.getMob();
                boolean onStrike = false;
                if (mob instanceof HumanMob) {
                    HumanMob h = (HumanMob) mob;
                    onStrike = h.isOnStrike();
                    if (h.getHungerLevel() < HUNGRY_BELOW) hungry++;
                }
                if (onStrike) {
                    strike++;
                    unhappy++;
                } else if (!sm.shouldIgnoreQualityOfLifeAndHappiness()
                        && sm.getSettlerHappiness() < HumanMob.HAPPINESS_QOL_DECREASE_THRESHOLD) {
                    unhappy++;
                }
            }
            boolean raidNow = nd.isRaidActive();
            boolean raidSoon = !raidNow && (nd.isRaidApproaching() || sd.isRaidOngoing());
            // The food index is empty until the first job tick; the game's own rule would misfire before that.
            boolean lowFood = sd.hasTickedFirstJobs
                    && LowFoodSettlementNotification.getTotalNutrition(sd) < LowFoodSettlementNotification.getExpectedFood(sd);
            out.add(new Snap(cd.uniqueID, cd.getName(), settlers, unhappy, strike, hungry, raidSoon, raidNow, lowFood));
        }
        return out.toArray(new Snap[0]);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Client thread

    private static final class Rec {
        final int uid;
        String name;
        boolean raidSoon, raidNow, lowFood, fromServer;
        int unhappy, strike, hungry;
        ArrayList<String> noteIds;      // remaining vanilla notifications (not folded into the flags above)
        ArrayList<Boolean> noteUrgent;

        Rec(int uid) { this.uid = uid; }
    }

    private static final class Line {
        final String text;
        final boolean urgent;
        int width;          // measured lazily in drawHud for the font size below
        int widthFont = -1;

        Line(String text, boolean urgent) {
            this.text = text;
            this.urgent = urgent;
        }
    }

    private static int tickCount;
    private static WeakReference<Client> lastClient;
    private static ArrayList<Line> lines = new ArrayList<Line>();
    /** settlement uid -> alert key -> evaluations since the alert was last active. */
    private static final HashMap<Integer, HashMap<String, Integer>> seen = new HashMap<Integer, HashMap<String, Integer>>();

    public static void tick(Ctx c) {
        if (!Config.colony) {
            if (!lines.isEmpty()) lines = new ArrayList<Line>();
            return;
        }
        if (lastClient == null || lastClient.get() != c.client) { // new world: forget the previous one
            lastClient = new WeakReference<Client>(c.client);
            seen.clear();
            lines = new ArrayList<Line>();
            tickCount = 0;
        }
        if (++tickCount < EVAL_TICKS) return;
        tickCount = 0;
        evaluate(c);
    }

    private static void evaluate(Ctx c) {
        LinkedHashMap<Integer, Rec> recs = new LinkedHashMap<Integer, Rec>();
        try { readServerSnapshot(c, recs); } catch (Throwable t) { Hooks.report(4, "colony snapshot", t); }
        try { readClientSettlement(c, recs); } catch (Throwable t) { Hooks.report(4, "colony client", t); }

        ArrayList<Line> urgent = new ArrayList<Line>();
        ArrayList<Line> warn = new ArrayList<Line>();
        for (Rec r : recs.values()) {
            HashMap<String, Integer> mem = seen.get(r.uid);
            if (mem == null) {
                if (seen.size() > 64) seen.clear();
                mem = new HashMap<String, Integer>();
                seen.put(r.uid, mem);
            }
            for (Map.Entry<String, Integer> e : mem.entrySet()) e.setValue(e.getValue() + 1);

            String n = r.name;
            if (r.raidNow) alert(c, mem, urgent, "raid_now", true, n + ": raid em andamento!", "Raid em andamento em " + n + "!");
            else if (r.raidSoon) alert(c, mem, urgent, "raid_soon", true, n + ": raid a caminho!", "Raid a caminho em " + n + "!");
            if (r.strike > 0) {
                String s = r.strike + (r.strike == 1 ? " colono em greve" : " colonos em greve");
                alert(c, mem, urgent, "strike", true, n + ": " + s, s + " em " + n);
            }
            if (r.lowFood) alert(c, mem, warn, "lowfood", false, n + ": comida baixa", "Comida baixa em " + n);
            int sad = r.unhappy - r.strike;
            if (sad > 0) {
                String s = sad + (sad == 1 ? " colono insatisfeito" : " colonos insatisfeitos");
                alert(c, mem, warn, "unhappy", false, n + ": " + s, s + " em " + n);
            }
            if (r.hungry > 0) {
                String s = r.hungry + (r.hungry == 1 ? " colono com fome" : " colonos com fome");
                alert(c, mem, warn, "hungry", false, n + ": " + s, s + " em " + n);
            }
            if (r.noteIds != null) {
                for (int i = 0; i < r.noteIds.size(); i++) {
                    String id = r.noteIds.get(i);
                    boolean u = r.noteUrgent.get(i).booleanValue();
                    String label = label(id);
                    alert(c, mem, u ? urgent : warn, "n:" + id, u, n + ": " + label, label + " em " + n);
                }
            }

            Iterator<Map.Entry<String, Integer>> mi = mem.entrySet().iterator();
            while (mi.hasNext()) if (mi.next().getValue() >= FORGET_AFTER) mi.remove();
        }

        urgent.addAll(warn);
        if (urgent.size() > MAX_LINES) {
            int extra = urgent.size() - (MAX_LINES - 1);
            boolean anyUrgent = urgent.get(MAX_LINES - 1).urgent;
            ArrayList<Line> cut = new ArrayList<Line>(urgent.subList(0, MAX_LINES - 1));
            cut.add(new Line("+" + extra + " alertas", anyUrgent));
            urgent = cut;
        }
        lines = urgent;
    }

    /** Adds the HUD line and, when the alert was not active recently, announces it once in chat. */
    private static void alert(Ctx c, HashMap<String, Integer> mem, ArrayList<Line> out, String key, boolean urgent,
                              String hud, String chat) {
        out.add(new Line(hud, urgent));
        if (mem.put(key, Integer.valueOf(0)) == null) Hooks.chat(c, chat);
    }

    private static void readServerSnapshot(Ctx c, LinkedHashMap<Integer, Rec> recs) {
        Server local = c.client.getLocalServer();
        Probe p = probe;
        Server ps = p == null ? null : p.server.get();
        if (p != null && (p.disposed || ps == null || ps.isStopped() || ps.hasClosed())) {
            p.dispose();
            p = null;
        }
        if (local == null || !c.client.isSingleplayer()) return;
        // No probe for this server (patch not applied, or it gave up): only the client path below is used. The
        // server loop's listener list is not thread-safe, so a probe is never installed from this thread.
        if (p == null || ps != local) return;
        Snap[] snaps = p.latest;
        if (snaps == null || System.nanoTime() - p.latestNanos > SNAP_MAX_AGE_NANOS) return;
        for (int i = 0; i < snaps.length; i++) {
            Snap s = snaps[i];
            Rec r = new Rec(s.uid);
            r.fromServer = true;
            r.name = name(s.name);
            r.raidSoon = s.raidSoon;
            r.raidNow = s.raidNow;
            r.lowFood = s.lowFood;
            r.unhappy = s.unhappy;
            r.strike = s.strike;
            r.hungry = s.hungry;
            recs.put(Integer.valueOf(s.uid), r);
        }
    }

    private static void readClientSettlement(Ctx c, LinkedHashMap<Integer, Rec> recs) {
        SettlementsWorldData swd = SettlementsWorldData.getSettlementsData(c.client);
        if (swd == null) return;
        NetworkSettlementData nd = swd.getNetworkDataAtTile(c.level.getIdentifier(), c.me.getTileX(), c.me.getTileY());
        if (nd == null || !nd.hasOwner() || nd.isDisbanded() || !nd.doIHaveAccess(c.client)) return;
        Rec r = recs.get(Integer.valueOf(nd.uniqueID));
        if (r == null) {
            r = new Rec(nd.uniqueID);
            r.name = name(nd.getSettlementName());
            recs.put(Integer.valueOf(nd.uniqueID), r);
        }
        if (nd.isRaidActive()) { r.raidNow = true; r.raidSoon = false; }
        else if (nd.isRaidApproaching() && !r.raidNow) r.raidSoon = true;

        if (nd.notifications == null) return;
        for (SettlementNotificationManager.ActiveNotification n : nd.notifications.getNotifications()) {
            if (n == null || n.notification == null) continue;
            String id = n.notification.getStringID();
            if (id == null) continue;
            if (id.equals("lowfood")) { r.lowFood = true; continue; }
            if (id.equals("hungry")) {
                if (!r.fromServer) r.hungry = Math.max(1, n.getSettlerSubmissions().size());
                continue;
            }
            // The server path already counts unhappy settlers; do not say the same thing twice.
            if (id.equals("lowqol") && r.fromServer && r.unhappy > 0) continue;
            if (r.noteIds == null) {
                r.noteIds = new ArrayList<String>();
                r.noteUrgent = new ArrayList<Boolean>();
            }
            r.noteIds.add(id);
            r.noteUrgent.add(Boolean.valueOf(n.getHighestSeverity() == SettlementNotificationSeverity.URGENT));
        }
    }

    private static String name(GameMessage m) {
        try {
            String s = m == null ? null : m.translate();
            if (s != null && !s.isEmpty()) return s;
        } catch (Throwable ignored) {}
        return "colonia";
    }

    private static String label(String id) {
        if (id.equals("nobed")) return "Colono sem cama";
        if (id.equals("lowqol")) return "Qualidade de vida baixa";
        if (id.equals("fullinventory")) return "Inventario cheio";
        if (id.equals("noflag")) return "Sem bandeira";
        if (id.equals("lifepartnersapart")) return "Casal separado";
        if (id.equals("exlifepartnerssharingroom")) return "Ex-casal no mesmo quarto";
        if (id.equals("lowfood")) return "Comida baixa";
        if (id.equals("hungry")) return "Colonos com fome";
        return id;
    }

    /**
     * Client thread, whenever Ctx.current() stops being available. That also happens while changing level or
     * respawning, so a live probe and the alert memory are kept; only a probe of a closed server is dropped.
     */
    /**
     * Core unload: the probe is old-core code on the server loop and would keep running (and pin the old class
     * loader) after a reload. A disposed listener is removed by the game loop itself on its next frame.
     */
    public static void dispose() {
        Probe p = probe;
        if (p != null) p.dispose();
    }

    public static void onLeftWorld() {
        Probe p = probe;
        if (p == null) return;
        Server s = p.server.get();
        if (s == null || s.isStopped() || s.hasClosed()) p.dispose();
    }

    /**
     * Vanilla centres the important-buff rows under the status bars and prints its announcement line 10 px below
     * them; both move with the bars and the number of buff rows, so the block is placed under them every frame.
     */
    private static int topY(Ctx c, int blockH) {
        int top;
        MainGameFormManager fm = c.game.formManager;
        FormBuffHud ib = fm == null ? null : fm.importantBuffs;
        if (ib != null) top = ib.getY() + ib.getHeight() + 10;
        else top = c.game.getStatusBarHeight() + 10;
        if (c.client.messageShown()) top += MESSAGE_H;
        return Math.max(8, Math.min(top, c.window.getHudHeight() - blockH - 8));
    }

    private static int titleW, titleWFont = -1;

    public static void drawHud(Ctx c) {
        ArrayList<Line> ls = lines;
        int n = ls.size();
        if (n == 0) return;
        int id = Panels.COLONY;
        int font = Panels.s(id, FONT), lineH = Panels.s(id, LINE_H);
        int titleFont = Panels.s(id, TITLE_FONT), titleH = Panels.s(id, TITLE_H);
        int icon = Panels.s(id, ICON), iconGap = Panels.s(id, 5);
        if (titleWFont != titleFont) {
            titleWFont = titleFont;
            titleW = Draw.textWidth(TITLE, titleFont);
        }
        int maxW = titleW;
        for (int i = 0; i < n; i++) {
            Line l = ls.get(i);
            if (l.widthFont != font) {
                l.widthFont = font;
                l.width = Draw.textWidth(l.text, font);
            }
            maxW = Math.max(maxW, icon + iconGap + l.width);
        }
        int pad = Math.max(2, Math.round(Panels.PAD * Panels.scale(id)));
        int w = maxW + pad * 2, h = pad * 2 + titleH + n * lineH;

        Panels.Box b = Panels.begin(c, id, w, h, c.window.getHudWidth() / 2 - w / 2, topY(c, h));
        if (b == null) return;

        int x = b.x + b.pad, y = b.y + b.pad;
        b.text(TITLE, x, y, titleFont, b.dim);
        y += titleH;
        GameTexture warnIcon = null, urgentIcon = null;
        if (Settings.UI != null) {
            warnIcon = Settings.UI.settlement_warning_icon;
            urgentIcon = Settings.UI.settlement_error_icon;
        }
        int textDy = Math.max(0, (lineH - font) / 2 - 1);
        for (int i = 0; i < n; i++) {
            Line l = ls.get(i);
            GameTexture t = l.urgent ? urgentIcon : warnIcon;
            if (t != null) t.initDraw().size(icon, icon).draw(x, y + (lineH - icon) / 2);
            b.text(l.text, x + icon + iconGap, y + textDy, font, l.urgent ? b.bad : b.warn);
            y += lineH;
        }
    }
}
