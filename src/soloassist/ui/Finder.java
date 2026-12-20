package soloassist.ui;

import java.awt.Color;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import necesse.entity.objectEntity.InventoryObjectEntity;
import necesse.entity.objectEntity.ObjectEntity;
import necesse.entity.objectEntity.interfaces.OEInventory;
import necesse.inventory.Inventory;
import necesse.inventory.InventoryItem;
import necesse.level.gameObject.container.IncineratorInventoryObject;
import necesse.level.maps.Level;
import soloassist.Ctx;
import soloassist.Draw;

/**
 * Item finder. Searches the backpack and every chest whose content the client already holds (the game asks the
 * server for each chest of a loaded region on its own; far chests are simply not here yet) and marks the chests that
 * match in the world for a while. Settlement storage is not read: Colony exposes no client-side data for it.
 * Client thread only.
 */
public final class Finder {
    private static final long MARK_MILLIS = 30000;
    private static final int MAX_LINES = 10;

    /** A chest the client knows the content of. */
    public static final class Chest {
        public final int tx, ty;
        public final Inventory inv;
        Chest(int tx, int ty, Inventory inv) { this.tx = tx; this.ty = ty; this.inv = inv; }
    }

    private static final class Hit {
        Chest chest; int count; String name; float distSq;
    }

    private static final class Mark {
        int tx, ty, count;
    }

    private static final ArrayList<Mark> marks = new ArrayList<Mark>();
    private static Level markLevel;
    private static long markUntil;

    private Finder() {}

    /** Lower case, no accents: the bitmap font has none and players type without them. */
    public static String norm(String s) {
        if (s == null) return "";
        String d = Normalizer.normalize(s, Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(d.length());
        for (int i = 0; i < d.length(); i++) {
            char ch = d.charAt(i);
            if (Character.getType(ch) != Character.NON_SPACING_MARK) sb.append(ch);
        }
        return sb.toString().toLowerCase().trim();
    }

    /** Storage objects on the level whose inventory arrived from the server (incinerators are not storage). */
    public static ArrayList<Chest> chests(Level level) {
        ArrayList<Chest> out = new ArrayList<Chest>();
        for (ObjectEntity oe : level.entityManager.objectEntities) {
            if (oe == null || oe.removed() || !(oe instanceof InventoryObjectEntity) || !(oe instanceof OEInventory)) continue;
            if (oe.getObject() instanceof IncineratorInventoryObject) continue;
            Inventory inv = ((OEInventory) oe).getInventory();
            if (inv != null) out.add(new Chest(oe.tileX, oe.tileY, inv));
        }
        return out;
    }

    private static boolean matches(InventoryItem ii, String q) {
        if (ii == null || ii.getAmount() <= 0) return false;
        return norm(ii.getItemDisplayName()).contains(q) || norm(ii.item.getStringID()).contains(q);
    }

    /** Runs the search and starts marking the chests. @return the lines to show. */
    public static String[] search(Ctx c, String query) {
        String q = norm(query);
        if (q.length() < 2) return new String[] {"Digite pelo menos 2 letras do nome do item."};
        ArrayList<Chest> chests = chests(c.level);
        ArrayList<Hit> hits = new ArrayList<Hit>();
        for (int i = 0; i < chests.size(); i++) {
            Chest ch = chests.get(i);
            Hit h = null;
            for (int s = 0; s < ch.inv.getSize(); s++) {
                InventoryItem ii = ch.inv.getItem(s);
                if (!matches(ii, q)) continue;
                if (h == null) { h = new Hit(); h.chest = ch; h.name = norm(ii.getItemDisplayName()); }
                else if (!h.name.equals(norm(ii.getItemDisplayName()))) h.name = "varios itens";
                h.count += ii.getAmount();
            }
            if (h != null) {
                float dx = ch.tx * 32 + 16 - c.me.x, dy = ch.ty * 32 + 16 - c.me.y;
                h.distSq = dx * dx + dy * dy;
                hits.add(h);
            }
        }
        Collections.sort(hits, new Comparator<Hit>() {
            public int compare(Hit a, Hit b) { return Float.compare(a.distSq, b.distSq); }
        });

        int bag = 0;
        for (int s = 0; s < c.me.getInv().main.getSize(); s++) {
            InventoryItem ii = c.me.getInv().main.getItem(s);
            if (matches(ii, q)) bag += ii.getAmount();
        }
        int total = bag;
        for (int i = 0; i < hits.size(); i++) total += hits.get(i).count;

        ArrayList<String> lines = new ArrayList<String>();
        lines.add("Busca \"" + q + "\": " + total + " no total (" + chests.size() + " baus lidos).");
        lines.add("Mochila: " + bag);
        markLevel = c.level;
        markUntil = System.currentTimeMillis() + MARK_MILLIS;
        marks.clear();
        for (int i = 0; i < hits.size(); i++) {
            Hit h = hits.get(i);
            Mark m = new Mark();
            m.tx = h.chest.tx; m.ty = h.chest.ty; m.count = h.count;
            marks.add(m);
            if (i < MAX_LINES) {
                lines.add("Bau em " + h.chest.tx + ", " + h.chest.ty + ": " + h.count + "x " + h.name + " ("
                        + direction(c, h.chest.tx, h.chest.ty) + ")");
            }
        }
        if (hits.size() > MAX_LINES) lines.add("... e mais " + (hits.size() - MAX_LINES) + " baus.");
        if (hits.isEmpty()) lines.add("Nenhum bau lido tem esse item. Baus longe ainda nao foram enviados pelo jogo.");
        else lines.add("Baus marcados no mundo por 30 s.");
        return lines.toArray(new String[0]);
    }

    private static String direction(Ctx c, int tx, int ty) {
        int dx = tx - c.me.getTileX(), dy = ty - c.me.getTileY();
        StringBuilder sb = new StringBuilder();
        if (dy != 0) sb.append(Math.abs(dy)).append(dy < 0 ? " ao norte" : " ao sul");
        if (dx != 0) sb.append(sb.length() > 0 ? ", " : "").append(Math.abs(dx)).append(dx < 0 ? " a oeste" : " a leste");
        return sb.length() == 0 ? "aqui" : sb.toString();
    }

    /** World overlay (scene coordinates): ring on each matching chest, a pointer for the ones off screen. */
    public static void drawWorld(Ctx c) {
        if (marks.isEmpty()) return;
        if (System.currentTimeMillis() > markUntil || c.level != markLevel) { marks.clear(); return; }
        float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 180.0);
        Color ring = new Color(255, 210, 40, 150 + (int) (90 * pulse));
        int px = c.camera.getDrawX(c.me.x), py = c.camera.getDrawY(c.me.y);
        int w = c.window.getSceneWidth(), h = c.window.getSceneHeight();
        for (int i = 0; i < marks.size(); i++) {
            Mark m = marks.get(i);
            int sx = c.camera.getDrawX(m.tx * 32 + 16), sy = c.camera.getDrawY(m.ty * 32 + 16);
            if (sx >= -20 && sx <= w + 20 && sy >= -20 && sy <= h + 20) {
                Draw.circle(sx, sy, 20 + (int) (4 * pulse), ring, false);
                Draw.circle(sx, sy, 21 + (int) (4 * pulse), ring, false);
                Draw.text(String.valueOf(m.count), sx - 6, sy - 38, 14, Color.WHITE);
            } else {
                float dx = sx - px, dy = sy - py, len = (float) Math.sqrt(dx * dx + dy * dy);
                if (len < 1f) continue;
                dx /= len; dy /= len;
                int ax = px + (int) (dx * 90), ay = py + (int) (dy * 90);
                Draw.line(px + (int) (dx * 60), py + (int) (dy * 60), ax, ay, 3f, ring);
                Draw.text(m.count + " (" + (int) (len / 32f) + ")", ax + 4, ay - 6, 12, Color.WHITE);
            }
        }
    }

    public static void onLeftWorld() {
        marks.clear();
        markLevel = null;
    }
}
