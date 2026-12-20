package soloassist.auto;

import java.util.HashMap;
import necesse.engine.network.packet.PacketPlayerAction;
import necesse.engine.registries.BuffRegistry;
import necesse.entity.mobs.PlayerMob;
import necesse.inventory.Inventory;
import necesse.inventory.InventoryItem;
import necesse.inventory.item.Item;
import necesse.inventory.item.miscItem.PouchItem;
import necesse.inventory.item.placeableItem.consumableItem.food.FoodConsumableItem;
import necesse.inventory.item.placeableItem.consumableItem.potionConsumableItem.PotionConsumableItem;
import necesse.inventory.item.placeableItem.consumableItem.potionConsumableItem.resourcePotions.HealthPotionItem;
import necesse.inventory.item.placeableItem.consumableItem.potionConsumableItem.resourcePotions.ManaPotionItem;
import necesse.level.maps.Level;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;

/**
 * Health potion, food, mana potion and buff potions through the vanilla quick-use actions (the same packets the
 * hotkeys send). Client thread only, called by Automation.tick at 20 Hz with the gates already checked.
 */
public final class Potions {
    private static final int POTION_COOLDOWN = 20;      // ticks; the fatigue buff only arrives with the server sync
    private static final int EAT_COOLDOWN = 100;
    private static final int POTION_CHAT_COOLDOWN = 200;
    private static final int EAT_CHAT_COOLDOWN = 600;
    private static final int MISSING_CHAT_COOLDOWN = 1200;
    private static final int FAR_PAST = -100000;
    /** Attempts in a row with no visible effect before the action is treated as "nothing usable". */
    private static final int MAX_UNCONFIRMED = 3;
    private static final int UNCONFIRMED_COOLDOWN = 200;

    private static final int NO_MANA_CHAT_COOLDOWN = 6000;
    private static final float HEAL_PREDICT_SECONDS = 0.8f;
    private static final float BUFF_ENEMY_RANGE = 10 * 32f; // px, about 10 tiles
    private static final int BUFF_COOLDOWN = 60;         // ticks between two "drink buff potions" actions
    private static final int BUFF_SCAN_INTERVAL = 10;    // the inventory is only scanned this often
    private static final int BUFF_CHAT_COOLDOWN = 400;
    private static final int HEAL = 0, EAT = 1, MANA = 2;
    private static final String[] QUICK_USE_METHOD = {"useHealthPotion", "eatFood", "useManaPotion"};

    private static final Class<?>[] QUICK_USE_ARGS = {Level.class, PlayerMob.class, int.class, InventoryItem.class};
    private static final HashMap<Class<?>, Boolean> healOverride = new HashMap<Class<?>, Boolean>();
    private static final HashMap<Class<?>, Boolean> eatOverride = new HashMap<Class<?>, Boolean>();
    private static final HashMap<Class<?>, Boolean> manaOverride = new HashMap<Class<?>, Boolean>();

    private static int ticks;
    private static int lastPotion = FAR_PAST, lastPotionChat = FAR_PAST, lastNoPotionChat = FAR_PAST;
    private static int lastEat = FAR_PAST, lastEatChat = FAR_PAST, lastNoFoodChat = FAR_PAST;
    // An attempt is only announced once its effect shows up (fatigue debuff / hunger going up).
    private static boolean potionPending, eatPending;
    private static int potionFails, eatFails;
    private static float eatBefore;
    private static int lastMana = FAR_PAST, lastManaChat = FAR_PAST, lastNoManaChat = FAR_PAST;
    private static boolean manaPending;
    private static int manaFails;
    private static int lastBuff = FAR_PAST, lastBuffChat = FAR_PAST;
    private static int buffSentPending, buffFails;
    private static boolean buffExplained;

    private Potions() {}

    public static void tick(Ctx c) {
        ticks++;
        PlayerMob me = c.me;
        if (Act.paralyzed(me)) return;
        if (Config.autoPotion) tickPotion(c, me);
        if (Config.autoEat) tickEat(c, me);
        if (Config.autoMana) tickMana(c, me);
        if (Config.autoBuffPotions) tickBuffs(c, me);
    }

    private static void tickMana(Ctx c, PlayerMob me) {
        boolean fatigued = me.buffManager.hasBuff(BuffRegistry.Debuffs.MANA_POT_FATIGUE);
        if (manaPending && fatigued) {
            manaPending = false;
            manaFails = 0;
            if (ticks - lastManaChat >= POTION_CHAT_COOLDOWN) {
                lastManaChat = ticks;
                Hooks.chat(c, "Pocao de mana usada automaticamente.");
            }
        }
        if (ticks - lastMana < (manaFails >= MAX_UNCONFIRMED ? UNCONFIRMED_COOLDOWN : POTION_COOLDOWN)) return;
        if (manaPending) {
            manaPending = false;
            manaFails++;
        }
        int max = me.getMaxMana();
        if (!me.usesMana() || max <= 0 || me.getMana() / max >= Config.manaThreshold) {
            manaFails = 0;
            return;
        }
        if (fatigued) return;
        lastMana = ticks;
        if (!hasQuickUse(me, me.getInv().main, MANA, 0)) {
            if (ticks - lastNoManaChat >= NO_MANA_CHAT_COOLDOWN) {
                lastNoManaChat = ticks;
                Hooks.chat(c, "Mana baixa e nenhuma pocao de mana no inventario.");
            }
            return;
        }
        Act.quickAction(c, PacketPlayerAction.PlayerAction.USE_MANA_POTION);
        manaPending = true;
    }

    /**
     * Buff potion upkeep, only in combat (optionally only with a boss alive on the level). The vanilla action has
     * no whitelist: it drinks every buff potion whose buff is not running, so it is only sent when the scan finds one.
     */
    private static void tickBuffs(Ctx c, PlayerMob me) {
        if (ticks % BUFF_SCAN_INTERVAL != 0) return;
        if (ticks - lastBuff < (buffFails >= MAX_UNCONFIRMED ? BUFF_COOLDOWN * 10 : BUFF_COOLDOWN)) return;
        if (!me.isInCombat()) return;
        if (Config.buffBossOnly && Act.bossNearby(me) == null) return;
        if (Config.buffMinEnemies > 1 && FightTargets.hostilesNear(c, BUFF_ENEMY_RANGE) < Config.buffMinEnemies) return;
        int pending = pendingBuffPotions(me, me.getInv().main, 0);
        if (pending == 0) {
            buffSentPending = 0;
            buffFails = 0;
            return;
        }
        // Same amount still pending after the last attempt: the action is not consuming them, slow down.
        if (buffSentPending > 0 && pending >= buffSentPending) buffFails++;
        else buffFails = 0;
        buffSentPending = pending;
        lastBuff = ticks;
        if (!buffExplained) {
            buffExplained = true;
            lastBuffChat = ticks;
            Hooks.chat(c, "Pocoes de buff automaticas: o jogo bebe TODAS as pocoes de buff do inventario de uma vez, nao da para escolher.");
        } else if (buffFails == 0 && ticks - lastBuffChat >= BUFF_CHAT_COOLDOWN) {
            lastBuffChat = ticks;
            Hooks.chat(c, "Pocoes de buff usadas automaticamente.");
        }
        Act.quickAction(c, PacketPlayerAction.PlayerAction.USE_BUFF_POTION);
    }

    /** Buff potion stacks (pouches included) that USE_BUFF_POTION would drink right now. */
    private static int pendingBuffPotions(PlayerMob me, Inventory inv, int depth) {
        Level level = me.getLevel();
        int n = 0;
        int size = inv.getSize();
        for (int i = 0; i < size; i++) {
            if (inv.isSlotClear(i)) continue;
            InventoryItem ii = inv.getItem(i);
            if (ii == null || ii.item == null) continue;
            Item item = ii.item;
            if (item instanceof PouchItem) {
                if (depth >= 2 || !((PouchItem) item).canUseBuffPotionsFromPouch) continue;
                Inventory inner = ((PouchItem) item).getInternalInventory(ii);
                if (inner != null) n += pendingBuffPotions(me, inner, depth + 1);
                continue;
            }
            if (!(item instanceof PotionConsumableItem) || item instanceof HealthPotionItem || item instanceof ManaPotionItem) continue;
            if (((PotionConsumableItem) item).canPlace(level, 0, 0, me, null, ii, null) == null) n++;
        }
        return n;
    }

    private static void tickPotion(Ctx c, PlayerMob me) {
        boolean fatigued = me.buffManager.hasBuff(BuffRegistry.Debuffs.HEALTH_POT_FATIGUE);
        if (potionPending && fatigued) {
            potionPending = false;
            potionFails = 0;
            if (ticks - lastPotionChat >= POTION_CHAT_COOLDOWN) {
                lastPotionChat = ticks;
                Hooks.chat(c, "Pocao de vida usada automaticamente.");
            }
        }
        if (ticks - lastPotion < (potionFails >= MAX_UNCONFIRMED ? UNCONFIRMED_COOLDOWN : POTION_COOLDOWN)) return;
        if (potionPending) { // the last attempt never produced the fatigue debuff
            potionPending = false;
            potionFails++;
        }
        int hp = me.getHealth();
        int maxHp = me.getMaxHealth();
        boolean low = me.getHealthPercent() < Config.potionHealth;
        if (!low && Config.healPredict && maxHp > 0) {
            // Predictive: the hits already on their way would drop us below the threshold.
            low = (hp - FightThreats.incomingDamage(HEAL_PREDICT_SECONDS)) / (float) maxHp < Config.potionHealth;
        }
        if (hp <= 0 || hp >= maxHp || !low) {
            potionFails = 0;
            return;
        }
        if (fatigued) return;
        lastPotion = ticks;
        boolean has = hasQuickUse(me, me.getInv().main, HEAL, 0);
        if (!has || potionFails >= MAX_UNCONFIRMED) {
            if (ticks - lastNoPotionChat >= MISSING_CHAT_COOLDOWN) {
                lastNoPotionChat = ticks;
                Hooks.chat(c, "Vida baixa e nenhuma pocao de vida utilizavel no inventario!");
            }
            if (!has) return; // otherwise keep trying, at the slower rate
        }
        Act.quickAction(c, PacketPlayerAction.PlayerAction.USE_HEALTH_POTION);
        potionPending = true;
    }

    private static void tickEat(Ctx c, PlayerMob me) {
        if (eatPending && me.hungerLevel > eatBefore) {
            eatPending = false;
            eatFails = 0;
            if (ticks - lastEatChat >= EAT_CHAT_COOLDOWN) {
                lastEatChat = ticks;
                Hooks.chat(c, "Comida consumida automaticamente.");
            }
        }
        if (ticks - lastEat < (eatFails >= MAX_UNCONFIRMED ? EAT_COOLDOWN * 4 : EAT_COOLDOWN)) return;
        if (eatPending) {
            eatPending = false;
            eatFails++;
        }
        if (me.hungerLevel > Config.eatHunger || !c.level.getWorldSettings().playerHunger()) {
            eatFails = 0;
            return;
        }
        lastEat = ticks;
        boolean has = hasQuickUse(me, me.getInv().main, EAT, 0);
        if (!has || eatFails >= MAX_UNCONFIRMED) {
            if (ticks - lastNoFoodChat >= MISSING_CHAT_COOLDOWN) {
                lastNoFoodChat = ticks;
                Hooks.chat(c, "Com fome e sem comida que possa ser consumida agora!");
            }
            if (!has) return;
        }
        eatBefore = me.hungerLevel;
        Act.quickAction(c, PacketPlayerAction.PlayerAction.EAT_FOOD);
        eatPending = true;
    }

    /**
     * True when some item in the inventory can answer the quick action. runPlayerAction only scans the main
     * inventory; potions and food are recognised by overriding Item.useHealthPotion / eatFood / useManaPotion.
     * PouchItem overrides all of them for every pouch and merely forwards to its contents, so pouches are judged
     * by their flag and contents.
     */
    private static boolean hasQuickUse(PlayerMob me, Inventory inv, int kind, int depth) {
        int size = inv.getSize();
        for (int i = 0; i < size; i++) {
            if (inv.isSlotClear(i)) continue;
            Item item = inv.getItemSlot(i);
            if (item == null) continue;
            if (item instanceof PouchItem) {
                PouchItem pouch = (PouchItem) item;
                boolean allowed = kind == HEAL ? pouch.canUseHealthPotionsFromPouch
                        : kind == EAT ? pouch.canEatFoodFromPouch : pouch.canUseManaPotionsFromPouch;
                if (depth >= 2 || !allowed) continue;
                Inventory inner = pouch.getInternalInventory(inv.getItem(i));
                if (inner != null && hasQuickUse(me, inner, kind, depth + 1)) return true;
                continue;
            }
            if (!overrides(item.getClass(), kind)) continue;
            if (kind == EAT && item instanceof FoodConsumableItem && !FoodConsumableItem.canEatFood(me, (FoodConsumableItem) item)) continue;
            return true;
        }
        return false;
    }

    private static boolean overrides(Class<?> cls, int kind) {
        HashMap<Class<?>, Boolean> cache = kind == HEAL ? healOverride : kind == EAT ? eatOverride : manaOverride;
        Boolean known = cache.get(cls);
        if (known == null) {
            boolean result;
            try {
                result = cls.getMethod(QUICK_USE_METHOD[kind], QUICK_USE_ARGS).getDeclaringClass() != Item.class;
            } catch (Throwable t) {
                result = true; // unknown: let the vanilla action decide
            }
            known = Boolean.valueOf(result);
            cache.put(cls, known);
        }
        return known.booleanValue();
    }
}
