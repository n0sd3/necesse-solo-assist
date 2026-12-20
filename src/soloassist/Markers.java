package soloassist;

import java.util.ArrayList;
import necesse.engine.localization.message.GameMessage;
import necesse.engine.localization.message.StaticMessage;
import necesse.engine.network.client.ClientLevelManager;
import necesse.engine.registries.MapIconRegistry;
import necesse.engine.util.LevelIdentifier;

/**
 * Markers on the game's own map. The game saves them with the world map (ClientLevelManager.saveMap writes every
 * marker with its icon, name, level and tile), so nothing is kept in Config: ours are told apart by the "[SA] " name
 * prefix. Client thread only.
 */
public final class Markers {
    private static final String PREFIX = "[SA] ";
    private static final String DEATH = PREFIX + "Morte";
    private static boolean wasDead, haveAlive;
    private static int aliveX, aliveY;
    private static LevelIdentifier aliveLevel;

    private Markers() {}

    /** Hotkey: marker at the player's tile. */
    public static void dropHere(Ctx c) {
        if (!Config.markers) { Hooks.chat(c, "Marcadores desligados (menu, aba Automacao)."); return; }
        ClientLevelManager lm = c.client.levelManager;
        int n = 1;
        for (ClientLevelManager.MapMarker m : lm.getMapMarkers()) {
            if (isOurs(m) && !isDeath(m)) n++;
        }
        add(lm, "poi", PREFIX + "Marcador " + n, c.level.getIdentifier(), c.me.getTileX(), c.me.getTileY());
        Hooks.chat(c, "Marcador " + n + " criado no mapa (" + c.me.getTileX() + ", " + c.me.getTileY() + ").");
    }

    /** 20 Hz: remembers where the player stands while alive and drops the death marker on the alive -> dead edge. */
    public static void tick(Ctx c) {
        boolean dead = c.client.isDead;
        if (!dead) {
            aliveX = c.me.getTileX();
            aliveY = c.me.getTileY();
            aliveLevel = c.level.getIdentifier();
            haveAlive = true;
        } else if (!wasDead && haveAlive && Config.markers && Config.deathMarker) {
            ClientLevelManager lm = c.client.levelManager;
            removeDeathMarkers(lm); // only the latest death is kept
            add(lm, "cross", DEATH, aliveLevel, aliveX, aliveY);
            Hooks.chat(c, "Local da morte marcado no mapa (" + aliveX + ", " + aliveY + ").");
        }
        wasDead = dead;
    }

    /** Menu button. @return how many markers were removed. */
    public static int removeAll(Ctx c) {
        ClientLevelManager lm = c.client.levelManager;
        ArrayList<ClientLevelManager.MapMarker> mine = new ArrayList<ClientLevelManager.MapMarker>();
        for (ClientLevelManager.MapMarker m : lm.getMapMarkers()) {
            if (isOurs(m)) mine.add(m);
        }
        for (int i = 0; i < mine.size(); i++) lm.deleteMapIcon(mine.get(i));
        return mine.size();
    }

    public static void onLeftWorld() {
        wasDead = false;
        haveAlive = false;
        aliveLevel = null;
    }

    private static void removeDeathMarkers(ClientLevelManager lm) {
        ArrayList<ClientLevelManager.MapMarker> old = new ArrayList<ClientLevelManager.MapMarker>();
        for (ClientLevelManager.MapMarker m : lm.getMapMarkers()) {
            if (isDeath(m)) old.add(m);
        }
        for (int i = 0; i < old.size(); i++) lm.deleteMapIcon(old.get(i));
    }

    private static void add(ClientLevelManager lm, String icon, String name, LevelIdentifier level, int tx, int ty) {
        GameMessage msg = new StaticMessage(name);
        try {
            lm.addMapMarker(icon, msg, level, tx, ty);
        } catch (IllegalArgumentException e) { // icon id unknown: fall back to the default icon
            lm.addMapMarker(MapIconRegistry.defaultIcon, msg, level, tx, ty);
        }
    }

    private static boolean isOurs(ClientLevelManager.MapMarker m) {
        return m != null && m.name != null && m.name.translate().startsWith(PREFIX);
    }

    private static boolean isDeath(ClientLevelManager.MapMarker m) {
        return isOurs(m) && m.name.translate().equals(DEATH);
    }
}
