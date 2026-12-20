package soloassist.ui;

import java.util.ArrayList;
import java.util.List;
import necesse.inventory.Inventory;
import necesse.inventory.InventoryItem;
import necesse.inventory.recipe.Ingredient;
import necesse.inventory.recipe.Recipe;
import necesse.inventory.recipe.Recipes;
import soloassist.Ctx;

/**
 * Crafting helper: the recipes of an item typed in the menu, with what the backpack and the chests the client
 * already knows hold for each ingredient. Read only; crafting itself stays in the game's own window.
 */
public final class Crafting {
    private static final int MAX_RECIPES = 4;
    private static final int MAX_OTHERS = 6;

    private Crafting() {}

    public static String[] describe(Ctx c, String query) {
        String q = Finder.norm(query);
        if (q.length() < 2) return new String[] {"Digite pelo menos 2 letras do nome do item."};
        // distinct craftable results whose name matches; the exact (else shortest) name is the one detailed
        ArrayList<Integer> ids = new ArrayList<Integer>();
        ArrayList<String> names = new ArrayList<String>();
        int best = -1;
        for (Recipe r : Recipes.getRecipes()) {
            if (r == null || r.resultItem == null) continue;
            String name = Finder.norm(r.resultItem.getItemDisplayName());
            if (!name.contains(q) && !Finder.norm(r.resultStringID).contains(q)) continue;
            Integer id = Integer.valueOf(r.resultID);
            if (ids.contains(id)) continue;
            ids.add(id);
            names.add(name);
            if (best == -1 || name.equals(q) || (!names.get(best).equals(q) && name.length() < names.get(best).length())) {
                best = ids.size() - 1;
            }
        }
        if (best == -1) return new String[] {"Nenhuma receita para \"" + q + "\"."};

        ArrayList<Finder.Chest> chests = Finder.chests(c.level);
        ArrayList<String> lines = new ArrayList<String>();
        lines.add("Receitas de " + names.get(best) + ":");
        List<Recipe> recipes = Recipes.getRecipesFromResult(ids.get(best).intValue());
        int shown = 0;
        for (int i = 0; i < recipes.size() && shown < MAX_RECIPES; i++) {
            Recipe r = recipes.get(i);
            shown++;
            String station = r.tech == null || r.tech.getDisplayName() == null ? "?" : Finder.norm(r.tech.getDisplayName().translate());
            lines.add("[" + shown + "] faz " + r.resultAmount + "x - estacao: " + station);
            boolean all = true;
            for (int k = 0; k < r.ingredients.length; k++) {
                Ingredient ing = r.ingredients[k];
                int need = ing.getIngredientAmount();
                int bag = count(c.me.getInv().main, ing);
                int stored = 0;
                for (int j = 0; j < chests.size(); j++) stored += count(chests.get(j).inv, ing);
                int missing = Math.max(0, need - bag - stored);
                String state;
                if (bag >= need) state = "ok";
                else if (missing == 0) state = "pegar " + (need - bag) + " nos baus";
                else { state = "falta " + missing; all = false; }
                lines.add("   " + need + "x " + Finder.norm(ing.getDisplayName()) + ": mochila " + bag + ", baus " + stored
                        + " (" + state + ")");
            }
            lines.add(all ? "   => da para fabricar (juntando mochila e baus)" : "   => faltam ingredientes");
        }
        if (recipes.size() > shown) lines.add("... e mais " + (recipes.size() - shown) + " receita(s).");
        if (names.size() > 1) {
            StringBuilder sb = new StringBuilder("Outros resultados: ");
            int n = 0;
            for (int i = 0; i < names.size() && n < MAX_OTHERS; i++) {
                if (i == best) continue;
                sb.append(n++ > 0 ? ", " : "").append(names.get(i));
            }
            lines.add(sb.toString());
        }
        lines.add(chests.size() + " baus lidos (baus longe nao entram na conta).");
        return lines.toArray(new String[0]);
    }

    private static int count(Inventory inv, Ingredient ing) {
        int n = 0;
        for (int s = 0; s < inv.getSize(); s++) {
            InventoryItem ii = inv.getItem(s);
            if (ii != null && ii.getAmount() > 0 && ing.matchesItem(ii.item)) n += ii.getAmount();
        }
        return n;
    }
}
