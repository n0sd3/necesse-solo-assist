package soloassist;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Properties;
import necesse.engine.GlobalData;
import necesse.engine.input.InputID;

/**
 * Settings, kept in the game's cfg folder as soloassist.properties (editable by hand while the game is closed).
 * Every public static non-final field below is saved and loaded by name (boolean / int / float only).
 * Anything that must NOT be persisted has to be non-public.
 */
public final class Config {
    /** Bumped when stored values need a one-time migration (see migrate). */
    public static volatile int cfgVersion = 0;

    // ------------------------------------------------------------------ feature toggles (hotkeys flip these)
    public static volatile boolean esp = true;
    public static volatile boolean radar = true;
    public static volatile boolean panel = true;
    public static volatile boolean aimAssist = true;   // still only active while the aim key is held
    public static volatile boolean automation = false; // MASTER switch for everything under "automations"
    public static volatile boolean colony = true;

    // ------------------------------------------------------------------ panels (ui/Panels)
    public static final int STYLE_GAME = 0, STYLE_DARK = 1, STYLE_NONE = 2;
    public static volatile int panelStyle = STYLE_DARK;   // background of every HUD panel
    public static volatile int panelOpacity = 85;         // percent
    public static volatile boolean panelsLocked = false;  // locked: no dragging, clicks pass through
    // top-left corner in HUD pixels; -1 = default spot chosen by the module. Scale in percent.
    public static volatile int infoX = -1, infoY = -1, infoScale = 100;
    public static volatile int radarX = -1, radarY = -1, radarScale = 100;
    public static volatile int colonyX = -1, colonyY = -1, colonyScale = 100;
    public static volatile int statusX = -1, statusY = -1, statusScale = 100;
    public static volatile int bossX = -1, bossY = -1, bossScale = 100;
    public static volatile int menuX = -1, menuY = -1;
    public static volatile int menuTab = 0;               // last tab of the menu
    public static volatile boolean statusPanel = true;    // autonomous-mode indicator panel
    public static volatile boolean panelSnap = true;      // dragging a panel snaps to screen edges, centre and other panels

    // ------------------------------------------------------------------ information (InfoPanel)
    // Spread over the game's own HUD: percentages next to the health / food bars, position under the minimap, a line
    // above the hotbar, plus one small panel that only lists the features that are on.
    public static volatile boolean infoVitals = true;   // "Vida 100%" / "Fome 82%" next to the game's bars
    public static volatile boolean infoCoords = true;   // X / Y and biome under the minimap
    public static volatile boolean infoWorld = true;    // day and time, in the line above the hotbar
    public static volatile boolean infoDps = true;      // ...your DPS
    public static volatile boolean infoDamageTaken = true; // ...damage you are taking and who hit you
    public static volatile boolean infoTarget = true;   // ...hovered / last hit mob
    public static volatile boolean infoKeys = true;     // panel that lists the active features and their hotkeys
    public static volatile boolean bossPanel = true;    // boss health, your DPS on it, time to kill; summary of the last fight
    public static volatile boolean fightSummary = true; // one chat line when a fight ends

    // ------------------------------------------------------------------ ESP
    public static final int ESP_MINIMAL = 0, ESP_NORMAL = 1, ESP_FULL = 2;
    public static volatile int espDetail = ESP_MINIMAL;   // 0 slim bar, 1 corner brackets + bar, 2 full boxes + every label
    public static volatile int espLabels = 3;             // names shown for the N nearest (the hovered mob always)
    public static volatile boolean espTracers = false;
    public static volatile boolean espPickups = false;
    public static volatile boolean espProjectiles = true; // only the ones flying at the player
    public static volatile boolean espBossAlways = true;  // bosses ignore the range limit
    public static volatile int espRange = 1000;           // level pixels
    public static volatile boolean espEdgeArrows = true;  // arrows on the screen edge for hostile projectiles coming from off screen
    public static volatile boolean espGroundAreas = true; // outline of the ground attack areas hostile mobs are casting
    // what is revealed: mob categories (hostile + boss are the classic ESP, the rest is opt-in)
    public static volatile boolean espHostiles = true;
    public static volatile boolean espBosses = true;
    public static volatile boolean espPassive = false;    // critters and livestock
    public static volatile boolean espFriendly = false;   // settlers and other friendly humans
    public static volatile boolean espPlayers = false;    // other players
    public static volatile boolean espSummons = false;    // your own pets and summons
    public static volatile boolean espBossTracer = false; // line to bosses even with espTracers off
    public static volatile boolean espBossArrow = false;  // screen-edge arrow to bosses that are off screen
    public static volatile boolean espPlayerArrow = false;
    public static volatile boolean espShowHp = false;     // "name hp/max" on every label (bosses always)
    public static volatile boolean espShowDist = false;   // distance in tiles on every label
    public static volatile int espFontSize = 12;          // label size; bosses get +4
    public static volatile int espOpacity = 100;          // percent, everything the ESP draws
    // ground items
    public static volatile int espMinRarity = 0;          // 0 all .. 5 legendary and up (Item.Rarity ordinal)
    public static volatile boolean espRarityColors = false;
    // world objects, scanned around the player (chests are covered by the Finder and the radar)
    public static volatile boolean espOres = false;
    public static volatile boolean espLadders = false;
    public static volatile boolean espTraps = false;
    public static volatile boolean espSpecial = false;    // altars, pedestals, teleportation stones, settlement flags
    public static volatile boolean espCrates = false;     // breakable crates and vases
    public static volatile int espObjTiles = 20;          // scan radius in tiles
    public static volatile boolean espObjNames = true;    // names of the nearby objects (hovered ones always)

    // ------------------------------------------------------------------ radar
    public static volatile int radarRangeTiles = 40;
    public static volatile int radarSize = 180;           // hud pixels at 100 % scale
    public static volatile boolean radarOres = true;
    public static volatile boolean radarChests = true;
    public static volatile boolean radarMobs = true;
    public static volatile boolean radarLegend = true;    // text line under the radar

    // ------------------------------------------------------------------ aim assist / combat
    public static final int AIM_MODE_HOLD = 0, AIM_MODE_TOGGLE = 1;
    public static volatile int aimMode = AIM_MODE_HOLD;   // hold the aim key, or press it to switch aiming on / off
    public static volatile int weaponShortPx = 90;       // auto weapon: short range weapons up to this distance to the target's edge
    public static volatile int weaponMediumPx = 280;     // ...medium range up to this one, long range beyond
    public static volatile int aimRadius = 110;           // level pixels around the cursor
    public static volatile boolean aimLead = true;
    public static volatile boolean aimRing = true;        // faint circle around the cursor while the key is held
    public static final int REACT_INSTANT = 0, REACT_HUMAN = 1;
    public static volatile int reactionMode = REACT_HUMAN;  // attack / movement / dodge timing: instant or human reaction time
    public static volatile boolean aimAutoAttack = false; // attack the assist target while the aim key is held
    public static volatile boolean autoBestWeapon = false; // swap to the best hotbar weapon before auto attacks

    // --- etapa 1: mira ---
    public static volatile int aimPriority = 0;           // 0 nearest cursor, 1 nearest player, 2 lowest health, 3 boss, 4 last attacker
    public static volatile int aimStrength = 100;         // percent of the way from the cursor to the target
    public static volatile boolean summonFocus = false;   // summons focus the locked target
    public static volatile int keyTargetLock = InputID.KEY_COMMA;   // ',' (T and G are vanilla: expression wheel, eraser)
    public static volatile int keyTargetCycle = InputID.KEY_PERIOD; // '.'
    // --- fim etapa 1 ---

    // ------------------------------------------------------------------ automations: potions & food
    public static volatile float potionHealth = 0.35f;    // drink below this fraction
    public static volatile float eatHunger = 0.10f;       // eat at or below this hunger level
    public static volatile float manaThreshold = 0.25f;   // drink below this fraction
    public static volatile boolean autoPotion = true;
    public static volatile boolean autoEat = true;
    public static volatile boolean autoMana = true;
    public static volatile boolean autoBuffPotions = false; // re-drink buff potions when they run out, in combat only
    public static volatile boolean buffBossOnly = false;    // ...and only with a boss around

    // ------------------------------------------------------------------ automations: inventory
    public static volatile boolean autoLootChest = false;   // "loot all" when a chest opens
    public static volatile boolean autoStackChest = false;  // quick-stack into the chest that opens
    public static volatile boolean autoSortOnClose = false; // sort the backpack when a chest closes

    // ------------------------------------------------------------------ automations: fishing & gathering
    public static volatile boolean autoReel = true;
    public static volatile boolean autoRecast = false;      // cast again after each catch while holding a rod
    public static volatile boolean fishNeedBait = true;     // do not recast without bait
    public static volatile boolean gatherHold = true;       // keep hitting the pointed tile while the gather key is held
    public static volatile boolean gatherPin = true;        // stay on the first target even if the cursor drifts

    // ------------------------------------------------------------------ autonomous modes (auto/Autonomous)
    public static final int MODE_GUARD = 1, MODE_FISH = 2, MODE_GATHER = 3, MODE_ROAM = 4, MODE_PROTECT = 5, MODE_FARM = 6;
    public static volatile int autoMode = MODE_GUARD;       // the mode the autonomous hotkey starts; never auto-started
    public static volatile float autoStopHealth = 0.40f;    // every mode stops below this health fraction
    public static volatile boolean autoStopHostile = true;  // non-guard modes stop when a hostile gets close
    public static volatile int autoHostileTiles = 8;        // ..."close" in tiles
    public static volatile int guardRange = 0;              // level pixels; 0 = reach of the held weapon
    public static volatile boolean radarOnMinimap = true;   // radar drawn on the game's own minimap instead of a separate panel
    public static volatile boolean watermark = true;        // small "Solo Assist" tag in the corner while loaded and not in panic
    public static volatile boolean guardRetreat = true;     // Vigia ativo + arma a distancia: recua de inimigos que chegam perto
    public static volatile int guardRetreatTiles = 5;       // ...distancia (blocos) abaixo da qual recua
    public static volatile boolean autoEvade = false;       // sidestep hostile projectiles
    public static final int PROTECT_CLICK = 0, PROTECT_NEAREST_PLAYER = 1;
    public static volatile int protectWho = PROTECT_CLICK;  // Protecao: quem proteger (clicar em alguem / jogador mais proximo)
    public static volatile int protectFollowTiles = 4;      // Protecao: distancia que mantem do jogador protegido
    public static volatile int protectRangeTiles = 10;      // Protecao: ataca inimigos a ate esta distancia do jogador protegido
    public static volatile boolean guardAutoWeapon = true;  // Vigia: escolhe arma de curto / medio / longo alcance conforme a distancia (usa toda a barra)
    public static volatile boolean guardMove = false;       // Vigia ativo: persegue inimigos (corpo a corpo) / mantem distancia (a distancia)
    public static volatile int guardChaseTiles = 10;        // Vigia ativo: distancia maxima para notar inimigos
    public static volatile int autoLeashTiles = 12;         // roam: max distance from the starting point
    public static volatile boolean autoOres = true;         // gather / roam targets
    public static volatile boolean autoTrees = true;
    public static volatile boolean autoPickups = true;      // roam only
    public static volatile boolean autoSwapTool = true;     // pick pickaxe / axe from the hotbar as needed

    // ------------------------------------------------------------------ etapa 4: markers, torches, farm
    public static volatile boolean markers = true;          // map markers (hotkey)
    public static volatile boolean deathMarker = true;      // marker where the player died
    public static volatile boolean autoTorch = false;       // place a torch when it is dark (under the master switch)
    public static volatile int torchLight = 30;             // percent of full light below which a torch is placed
    public static volatile int torchSpacing = 6;            // tiles from the last torch before another one
    public static volatile boolean torchCaveOnly = true;    // only in caves
    public static volatile boolean farmReplant = true;      // farm mode: plant the matching seed again after harvesting

    // ------------------------------------------------------------------ defense (auto/Defense)
    public static volatile boolean defEmergency = false;    // below defEmergencyHealth: use the set / trinket ability (besides potions)
    public static volatile float defEmergencyHealth = 0.25f;
    public static volatile boolean defUseSet = true;        // emergency: the armor set bonus ability
    public static volatile boolean defUseTrinket = true;    // emergency: the trinket ability
    public static volatile boolean defResummon = false;     // use the summon item again when summons are missing, out of combat

    // ------------------------------------------------------------------ combate avancado (categoria Combate do menu)
    // Aim
    public static volatile boolean aimSilent = true;      // ataque vai direto ao alvo (cursor nunca se move); desligado: suaviza com aimSmooth
    public static volatile int aimSmooth = 40;            // 0..95: quanto o ponto de mira "atrasa" por quadro ao seguir o alvo (so sem mira silenciosa)
    public static final int FOV_RADIUS = 0, FOV_ANGLE = 1;
    public static volatile int aimFovMode = FOV_RADIUS;   // raio em volta do cursor (aimRadius) ou cone a partir do jogador
    public static volatile int aimFovDeg = 35;            // meia-abertura do cone, graus
    public static final int TYPE_BOSS = 0, TYPE_RANGED = 1, TYPE_FAST = 2, TYPE_STRONG = 3;
    public static volatile int aimTypeFirst = TYPE_RANGED; // prioridade "tipo": qual tipo de inimigo vem primeiro
    // Attack
    public static volatile boolean fightTrigger = false;  // triggerbot: ataca quando o cursor esta sobre um inimigo ao alcance
    public static volatile boolean triggerNeedKey = false; // ...so com a tecla de mirar ativa
    public static volatile int triggerDelayMs = 0;        // atraso extra antes do primeiro golpe (alem do tempo de reacao)
    public static volatile boolean fightAura = false;     // kill aura: ataca o melhor inimigo ao alcance da arma
    public static volatile int auraRange = 0;             // px; 0 = alcance da arma na mao
    public static volatile int auraPriority = 1;          // mesmos modos de aimPriority
    public static volatile boolean auraNeedKey = false;   // ...so com a tecla de mirar ativa
    public static volatile boolean fightAuto = false;     // auto combat: anda, ataca e troca de alvo sozinho
    public static volatile int autoCombatTiles = 16;      // distancia para notar inimigos
    public static volatile int autoCombatLeash = 15;      // nao se afasta mais que isso do ponto em que ligou
    public static volatile boolean autoSwitchTarget = true; // troca para um alvo bem melhor no meio da luta
    public static volatile boolean fightWeaponContext = true;
    public static volatile boolean avoidNpcFire = true;   // ataques automaticos nao disparam com NPC / animal / jogador entre voce e o alvo
    public static volatile boolean showAutoRange = true;  // circulo do alcance efetivo do auto combate em volta do jogador
    public static volatile boolean showMoveIntent = true; // mostra no mundo para onde o movimento simulado esta indo e por que // auto weapon: com chefe, a arma de maior DPS
    // Movement
    public static volatile boolean fightKite = false;     // auto kite: mantem distancia com arma a distancia
    public static volatile int kiteMinTiles = 3;
    public static volatile int kiteMaxTiles = 7;
    public static volatile boolean kiteStrafe = true;     // dentro da faixa, anda de lado em volta do alvo
    public static volatile boolean dodgeAreas = true;     // auto dodge tambem sai de areas de dano e avisos de chefe
    public static volatile boolean dodgeMelee = true;     // ...e de inimigos avancando em voce
    public static volatile int dodgeLookMs = 700;         // quanto a frente olhar
    // Defense
    public static volatile boolean fightEscape = false;   // auto escape: foge de situacoes perigosas
    public static volatile float escapeHealth = 0.30f;
    public static volatile int escapeDanger = 70;         // perigo (0..100) que tambem dispara a fuga
    public static volatile int escapeTiles = 8;           // ate onde correr
    public static volatile boolean healPredict = true;    // bebe antes se o dano a caminho levaria a vida abaixo do limite
    public static volatile int buffMinEnemies = 1;        // pocoes de efeito so com pelo menos N inimigos perto
    // Visuals
    public static volatile boolean projTrajectory = true; // linha da trajetoria dos projeteis inimigos
    public static volatile boolean projImpact = true;     // marca onde vao passar mais perto de voce
    public static volatile boolean dangerTelegraphs = true; // avisos de ataques de chefe previstos
    public static volatile boolean combatEsp = false;     // painel de dados ao lado dos inimigos
    public static volatile boolean cespHp = true, cespDist = true, cespArmor = true, cespThreat = true;
    public static volatile int combatEspCount = 6;        // inimigos mais proximos com dados
    // Bosses
    public static volatile boolean bossAssist = false;    // reconhece fases e ataques de chefes
    public static volatile boolean bossAnnounce = true;   // fase nova e ataque anunciados no chat
    public static volatile boolean bossFocus = true;      // aura / auto combat preferem o chefe
    public static volatile boolean bossHud = true;        // fase e proximo ataque no painel de luta
    public static volatile int combatSub = 0;             // subaba da categoria Combate

    // ------------------------------------------------------------------ hotkeys (InputID key codes, -1 = none)
    // Letters only: free in vanilla (H I K L N O P U Y) and present on a laptop keyboard. F7/F10/F11 are hard-coded.
    public static volatile int keyMenu = InputID.KEY_O;
    public static volatile int keyEsp = InputID.KEY_H;
    public static volatile int keyRadar = InputID.KEY_N;
    public static volatile int keyPanel = InputID.KEY_I;
    public static volatile int keyAutomation = InputID.KEY_U;
    public static volatile int keyColony = InputID.KEY_K;
    public static volatile int keyAimToggle = InputID.KEY_Y;
    public static volatile int keyAutonomous = InputID.KEY_L;
    public static volatile int keyBestWeapon = InputID.KEY_P;
    public static volatile int keyQuickStack = -1;
    public static volatile int keySortInv = -1;
    public static volatile int keyPanic = InputID.KEY_DELETE;
    public static volatile int keyAimHold = InputID.KEY_LEFT_ALT;    // held
    public static volatile int keyGatherHold = InputID.KEY_LEFT_ALT; // held; shares the key, the held item decides
    public static volatile int keyMarker = InputID.KEY_SEMICOLON;    // ';' (every free letter is taken)
    // combate avancado: sem tecla por padrao (todas as letras livres ja estao em uso)
    public static volatile int keySilentAim = -1;
    public static volatile int keyTrigger = -1;
    public static volatile int keyAura = -1;
    public static volatile int keyAutoCombat = -1;
    public static volatile int keyDodge = -1;
    public static volatile int keyKite = -1;
    public static volatile int keyEscape = -1;
    public static volatile int keyAutoHeal = -1;
    public static volatile int keyAutoBuff = -1;
    public static volatile int keyAutoWeapon = -1;
    public static volatile int keyBossAssist = -1;
    public static volatile int keyProjEsp = -1;
    public static volatile int keyDangerEsp = -1;
    public static volatile int keyCombatEsp = -1;
    public static volatile int keyPriorityCycle = -1;

    private static final int VERSION = 2;
    /** Set by load() when stored hotkeys were replaced; Hooks announces it once in chat. Not persisted. */
    static volatile boolean keysMigrated;

    private Config() {}

    private static File file() {
        return new File(GlobalData.cfgPath() + "soloassist.properties");
    }

    public static synchronized void load() {
        File f = file();
        boolean existed = f.isFile();
        boolean dirty = !existed;
        if (existed) {
            Properties p = new Properties();
            try (FileInputStream in = new FileInputStream(f)) {
                p.load(in);
            } catch (Exception e) {
                // keep the unreadable file aside: the next save() would otherwise overwrite it with defaults
                System.err.println("[SoloAssist] could not read " + f + ": " + e);
                File bad = new File(f.getPath() + ".corrupt-" + System.currentTimeMillis());
                try {
                    java.nio.file.Files.copy(f.toPath(), bad.toPath());
                    System.err.println("[SoloAssist] copy kept as " + bad);
                } catch (Exception copy) {
                    System.err.println("[SoloAssist] could not keep a copy: " + copy);
                }
            }
            for (Field fld : Config.class.getDeclaredFields()) {
                if (!isSetting(fld)) continue;
                String v = p.getProperty(fld.getName());
                if (v == null) continue;
                try {
                    v = v.trim();
                    if (fld.getType() == boolean.class) fld.setBoolean(null, Boolean.parseBoolean(v));
                    else if (fld.getType() == int.class) fld.setInt(null, Integer.parseInt(v));
                    else if (fld.getType() == float.class) fld.setFloat(null, Float.parseFloat(v));
                } catch (Exception e) {
                    System.err.println("[SoloAssist] bad value for " + fld.getName() + ": " + v);
                }
            }
            if (migrate(p)) dirty = true;
        }
        if (cfgVersion != VERSION) { cfgVersion = VERSION; dirty = true; }
        clampAll();
        if (dirty) save();
    }

    /**
     * v1 files carry numpad and F-key defaults. Numpad codes are always replaced (this keyboard has none); the old
     * F-key defaults only when the file predates v2 and still holds exactly the v1 default for that action.
     */
    private static boolean migrate(Properties p) {
        boolean old = cfgVersion < VERSION;
        boolean changed = false;
        changed |= migrateKey("keyEsp", old ? InputID.KEY_F6 : Integer.MIN_VALUE, InputID.KEY_H);
        changed |= migrateKey("keyRadar", Integer.MIN_VALUE, InputID.KEY_N);
        changed |= migrateKey("keyPanel", old ? InputID.KEY_F8 : Integer.MIN_VALUE, InputID.KEY_I);
        changed |= migrateKey("keyAutomation", old ? InputID.KEY_F9 : Integer.MIN_VALUE, InputID.KEY_U);
        changed |= migrateKey("keyColony", Integer.MIN_VALUE, InputID.KEY_K);
        changed |= migrateKey("keyAimToggle", Integer.MIN_VALUE, InputID.KEY_Y);
        changed |= migrateKey("keyAimHold", Integer.MIN_VALUE, InputID.KEY_LEFT_ALT);
        changed |= migrateKey("keyMenu", Integer.MIN_VALUE, InputID.KEY_O);
        changed |= migrateKey("keyAutonomous", Integer.MIN_VALUE, InputID.KEY_L);
        changed |= migrateKey("keyBestWeapon", Integer.MIN_VALUE, InputID.KEY_P);
        changed |= migrateKey("keyGatherHold", Integer.MIN_VALUE, InputID.KEY_LEFT_ALT);
        changed |= migrateKey("keyQuickStack", Integer.MIN_VALUE, -1);
        changed |= migrateKey("keySortInv", Integer.MIN_VALUE, -1);
        if (changed) keysMigrated = true;
        // v1 drew tracers by default; the v2 default look is the discreet one
        if (old && p.getProperty("espDetail") == null && espTracers) { espTracers = false; changed = true; }
        return changed;
    }

    private static boolean migrateKey(String field, int oldDefault, int newDefault) {
        try {
            Field f = Config.class.getDeclaredField(field);
            int v = f.getInt(null);
            if (!isNumpad(v) && v != oldDefault) return false;
            if (v == newDefault) return false;
            f.setInt(null, newDefault);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** GLFW keypad block: KP_0 (320) .. KP_EQUAL (336). */
    public static boolean isNumpad(int key) {
        return key >= InputID.KEY_KP_0 && key <= InputID.KEY_KP_EQUAL;
    }

    /** Quick ESP presets: 0 minimal, 1 normal, 2 everything. Leaves the master switch, font size and opacity alone. */
    public static void espPreset(int level) {
        boolean min = level <= 0, all = level >= 2;
        esp = true;
        espHostiles = true;
        espBosses = true;
        espDetail = min ? ESP_MINIMAL : (all ? ESP_FULL : ESP_NORMAL);
        espLabels = min ? 1 : (all ? 30 : 5);
        espRange = all ? 2000 : 1000;
        espBossAlways = true;
        espTracers = all;
        espBossTracer = all;
        espBossArrow = !min;
        espPlayerArrow = all;
        espPickups = !min;
        espMinRarity = all ? 0 : 1;
        espRarityColors = !min;
        espProjectiles = !min;
        espEdgeArrows = !min;
        espGroundAreas = !min;
        espPassive = all;
        espFriendly = all;
        espPlayers = !min;
        espSummons = all;
        espShowHp = all;
        espShowDist = all;
        espOres = all;
        espLadders = !min;
        espTraps = !min;
        espSpecial = all;
        espCrates = all;
        espObjTiles = all ? 30 : 20;
        espObjNames = true;
    }

    /** Keeps every tunable inside a sane range. Call after changing values from the menu. */
    public static void clampAll() {
        panelStyle = clamp(panelStyle, STYLE_GAME, STYLE_NONE);
        panelOpacity = clamp(panelOpacity, 30, 100);
        menuTab = clamp(menuTab, 0, 7);
        combatSub = clamp(combatSub, 0, 5);
        infoScale = clamp(infoScale, 60, 200);
        radarScale = clamp(radarScale, 60, 250);
        colonyScale = clamp(colonyScale, 60, 200);
        statusScale = clamp(statusScale, 60, 200);
        bossScale = clamp(bossScale, 60, 200);
        espDetail = clamp(espDetail, ESP_MINIMAL, ESP_FULL);
        espLabels = clamp(espLabels, 0, 30);
        espRange = clamp(espRange, 200, 4000);
        espFontSize = clamp(espFontSize, 9, 20);
        espOpacity = clamp(espOpacity, 30, 100);
        espMinRarity = clamp(espMinRarity, 0, 5);
        espObjTiles = clamp(espObjTiles, 5, 40);
        radarRangeTiles = clamp(radarRangeTiles, 10, 80);
        radarSize = clamp(radarSize, 100, 400);
        aimRadius = clamp(aimRadius, 20, 400);
        aimMode = clamp(aimMode, AIM_MODE_HOLD, AIM_MODE_TOGGLE);
        weaponShortPx = clamp(weaponShortPx, 30, 300);
        weaponMediumPx = clamp(weaponMediumPx, weaponShortPx + 40, 700);
        aimPriority = clamp(aimPriority, 0, 6);
        aimStrength = clamp(aimStrength, 0, 100);
        potionHealth = clamp(potionHealth, 0.05f, 0.9f);
        eatHunger = clamp(eatHunger, 0f, 0.9f);
        manaThreshold = clamp(manaThreshold, 0.05f, 0.9f);
        autoMode = clamp(autoMode, MODE_GUARD, MODE_FARM);
        torchLight = clamp(torchLight, 5, 90);
        torchSpacing = clamp(torchSpacing, 3, 20);
        reactionMode = clamp(reactionMode, REACT_INSTANT, REACT_HUMAN);
        protectWho = clamp(protectWho, PROTECT_CLICK, PROTECT_NEAREST_PLAYER);
        protectFollowTiles = clamp(protectFollowTiles, 2, 15);
        protectRangeTiles = clamp(protectRangeTiles, 4, 25);
        autoStopHealth = clamp(autoStopHealth, 0.1f, 0.9f);
        autoHostileTiles = clamp(autoHostileTiles, 2, 30);
        guardRange = clamp(guardRange, 0, 1200);
        guardChaseTiles = clamp(guardChaseTiles, 3, 25);
        guardRetreatTiles = clamp(guardRetreatTiles, 2, 12);
        defEmergencyHealth = clamp(defEmergencyHealth, 0.05f, 0.8f);
        autoLeashTiles = clamp(autoLeashTiles, 3, 40);
        aimSmooth = clamp(aimSmooth, 0, 95);
        aimFovMode = clamp(aimFovMode, FOV_RADIUS, FOV_ANGLE);
        aimFovDeg = clamp(aimFovDeg, 5, 180);
        aimTypeFirst = clamp(aimTypeFirst, TYPE_BOSS, TYPE_STRONG);
        triggerDelayMs = clamp(triggerDelayMs, 0, 500);
        auraRange = clamp(auraRange, 0, 800);
        auraPriority = clamp(auraPriority, 0, 6);
        autoCombatTiles = clamp(autoCombatTiles, 3, 40);
        autoCombatLeash = clamp(autoCombatLeash, 5, 40);
        kiteMinTiles = clamp(kiteMinTiles, 1, 10);
        kiteMaxTiles = clamp(kiteMaxTiles, kiteMinTiles + 1, 16);
        dodgeLookMs = clamp(dodgeLookMs, 200, 1500);
        escapeHealth = clamp(escapeHealth, 0.05f, 0.8f);
        escapeDanger = clamp(escapeDanger, 10, 100);
        escapeTiles = clamp(escapeTiles, 3, 20);
        buffMinEnemies = clamp(buffMinEnemies, 1, 10);
        combatEspCount = clamp(combatEspCount, 1, 20);
    }

    public static synchronized void save() {
        Properties p = new Properties();
        try {
            for (Field fld : Config.class.getDeclaredFields()) {
                if (isSetting(fld)) p.setProperty(fld.getName(), String.valueOf(fld.get(null)));
            }
            File f = file();
            File dir = f.getParentFile();
            if (dir != null) dir.mkdirs();
            // write a temp file and move it over the real one: a crash mid-write never leaves a truncated file
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                p.store(out, "Solo Assist");
                out.getFD().sync();
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            System.err.println("[SoloAssist] could not save settings: " + e);
        }
    }

    // ------------------------------------------------------------------ access by name (menu, key binds, panels)

    // Field lookups by name are cached: Keys.poll and the aim hooks read these every frame (getDeclaredField copies
    // the Field and scans the class each time). Misses are not cached, so unknown names stay cheap to ignore.
    private static final java.util.concurrent.ConcurrentHashMap<String, Field> FIELDS =
            new java.util.concurrent.ConcurrentHashMap<String, Field>();

    private static Field field(String name) throws NoSuchFieldException {
        Field f = FIELDS.get(name);
        if (f == null) {
            f = Config.class.getDeclaredField(name);
            FIELDS.put(name, f);
        }
        return f;
    }

    public static int getInt(String field) {
        try { return field(field).getInt(null); } catch (Throwable t) { return -1; }
    }

    public static void setInt(String field, int value) {
        try { field(field).setInt(null, value); } catch (Throwable t) { /* unknown field */ }
    }

    public static boolean getBool(String field) {
        try { return field(field).getBoolean(null); } catch (Throwable t) { return false; }
    }

    public static void setBool(String field, boolean value) {
        try { field(field).setBoolean(null, value); } catch (Throwable t) { /* unknown field */ }
    }

    public static float getFloat(String field) {
        try { return field(field).getFloat(null); } catch (Throwable t) { return 0f; }
    }

    public static void setFloat(String field, float value) {
        try { field(field).setFloat(null, value); } catch (Throwable t) { /* unknown field */ }
    }

    private static boolean isSetting(Field f) {
        int m = f.getModifiers();
        return Modifier.isPublic(m) && Modifier.isStatic(m) && !Modifier.isFinal(m);
    }

    private static int clamp(int v, int lo, int hi) { return soloassist.util.Num.clamp(v, lo, hi); }

    private static float clamp(float v, float lo, float hi) { return soloassist.util.Num.clamp(v, lo, hi); }

    // ------------------------------------------------------------------ defaults (for the menu's "restaurar padroes")

    private static final java.util.HashMap<String, Object> DEFAULTS = new java.util.HashMap<String, Object>();

    // Must stay the LAST member: it runs after every initializer above and before load() overwrites anything.
    static {
        try {
            for (Field fld : Config.class.getDeclaredFields()) {
                if (isSetting(fld)) DEFAULTS.put(fld.getName(), fld.get(null));
            }
        } catch (Throwable t) { /* no defaults: reset becomes a no-op */ }
    }

    /** Puts the named settings back to their built-in values (not saved: the caller clamps and saves). */
    public static void resetToDefaults(java.util.Collection<String> names) {
        for (String n : names) {
            Object v = DEFAULTS.get(n);
            if (v == null) continue;
            try {
                Field fld = Config.class.getDeclaredField(n);
                if (fld.getType() == boolean.class) fld.setBoolean(null, ((Boolean) v).booleanValue());
                else if (fld.getType() == int.class) fld.setInt(null, ((Integer) v).intValue());
                else if (fld.getType() == float.class) fld.setFloat(null, ((Float) v).floatValue());
            } catch (Throwable t) { /* unknown field */ }
        }
    }
}
