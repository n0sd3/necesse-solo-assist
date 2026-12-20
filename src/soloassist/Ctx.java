package soloassist;

import necesse.engine.GlobalData;
import necesse.engine.network.client.Client;
import necesse.engine.network.client.ClientClient;
import necesse.engine.state.MainGame;
import necesse.engine.state.State;
import necesse.engine.window.GameWindow;
import necesse.engine.window.WindowManager;
import necesse.entity.mobs.PlayerMob;
import necesse.gfx.camera.GameCamera;
import necesse.level.maps.Level;

/** Snapshot of "the local player is in a world" for one hook call. Client thread only. */
public final class Ctx {
    public final MainGame game;
    public final Client client;
    public final PlayerMob me;
    public final Level level;
    public final GameCamera camera;
    public final GameWindow window;

    private Ctx(MainGame game, Client client) {
        this.game = game;
        this.client = client;
        this.me = client.getPlayer();
        this.level = client.getLevel();
        this.camera = game.getCamera();
        this.window = WindowManager.getWindow();
    }

    /**
     * @return null unless a singleplayer world is loaded and the local player has spawned. This is the single gate
     *         of every feature: on a multiplayer server nothing runs (the project is scoped to solo worlds), and
     *         leaving a solo world for a server goes through the normal "left world" cleanup.
     */
    public static Ctx current() {
        State s = GlobalData.getCurrentState();
        if (!(s instanceof MainGame)) return null;
        MainGame game = (MainGame) s;
        Client c = game.getClient();
        if (c == null || c.hasDisconnected() || !c.loading.isDone()) return null;
        if (!c.isSingleplayer()) return null;
        if (c.getLevel() == null || c.getPlayer() == null || game.getCamera() == null) return null;
        ClientClient me = c.getClient();
        if (me == null || !me.hasSpawned()) return null;
        return new Ctx(game, c);
    }
}
