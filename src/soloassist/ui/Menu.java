package soloassist.ui;

import java.awt.Color;
import java.awt.Rectangle;
import java.lang.reflect.Field;
import java.util.ArrayList;
import necesse.engine.Settings;
import necesse.engine.gameLoop.tickManager.TickManager;
import necesse.engine.input.InputEvent;
import necesse.engine.input.InputID;
import necesse.engine.localization.message.StaticMessage;
import necesse.engine.window.GameWindow;
import necesse.entity.mobs.PlayerMob;
import necesse.gfx.forms.Form;
import necesse.gfx.forms.FormSwitcher;
import necesse.gfx.forms.MainGameFormManager;
import necesse.gfx.forms.components.FormBreakLine;
import necesse.gfx.forms.components.FormButton;
import necesse.gfx.forms.components.FormCheckBox;
import necesse.gfx.forms.components.FormContentBox;
import necesse.gfx.forms.components.FormDropdownSelectionButton;
import necesse.gfx.forms.components.FormInputSize;
import necesse.gfx.forms.components.FormLabel;
import necesse.gfx.forms.components.FormSlider;
import necesse.gfx.forms.components.FormTextInput;
import necesse.gfx.forms.components.FormTextButton;
import necesse.gfx.forms.components.FormTextButtonToggle;
import necesse.gfx.forms.events.FormEventListener;
import necesse.gfx.forms.events.FormGrabbedEvent;
import necesse.gfx.forms.events.FormInputEvent;
import necesse.gfx.forms.events.FormMoveEvent;
import necesse.gfx.forms.events.FormValueEvent;
import necesse.gfx.gameFont.FontOptions;
import necesse.gfx.gameTooltips.GameTooltipManager;
import necesse.gfx.gameTooltips.StringTooltips;
import necesse.gfx.gameTooltips.TooltipLocation;
import necesse.gfx.ui.ButtonColor;
import soloassist.Automation;
import soloassist.Config;
import soloassist.Ctx;
import soloassist.Hooks;
import soloassist.Keys;
import soloassist.auto.Autonomous;
import soloassist.auto.InventoryAuto;

/**
 * The in-game settings window (a real game Form, opened with Config.keyMenu): one tab per feature group, every
 * Config toggle and tuning value, and key rebinding. Client thread only.
 */
public final class Menu {
    private static final int SLOT = 9;
    private static MenuForm current;
    private static volatile boolean open;

    /** Tab shown the last time, kept across re-creations of the form. */
    private static int lastTab = -1;
    /** A slider moved and the value is not on disk yet. */
    private static boolean dirty;
    private static long dirtyAt;
    /**
     * Mode to start once the mouse button that clicked "Iniciar" is up again: a held button is a stop condition
     * of every autonomous mode, so starting inside the click would stop it at once.
     */
    private static int pendingStart;
    private static long pendingUntil;

    private Menu() {}

    /** Every frame, from Hooks.frame: (re)creates the form after the game replaced its form manager. */
    public static void frame(Ctx c) {
        MenuForm f = current;
        if (f != null && (f.isDisposed() || f.getManager() != c.game.formManager)) {
            current = null;
            open = false;
            Keys.capturing = false;
        }
        if (current != null) open = !current.isHidden();
        if (dirty && !open) flush();
        if (pendingStart != 0) {
            if (System.currentTimeMillis() > pendingUntil) {
                pendingStart = 0;
            } else if (!open && !Keys.userClicking()) {
                int mode = pendingStart;
                pendingStart = 0;
                Autonomous.start(c, mode);
            }
        }
    }

    /** Hotkey: show / hide. */
    public static void toggle(Ctx c) {
        try {
            MenuForm f = ensure(c);
            if (f == null) return;
            if (Panels.isEditMode()) Panels.setEditMode(false);
            boolean show = f.isHidden();
            f.setHidden(!show);
            open = show;
            if (show) { f.onOpened(); f.tryPutOnTop(); } else { Keys.capturing = false; flush(); }
        } catch (Throwable t) { Hooks.report(SLOT, "menu", t); }
    }

    public static void close() {
        MenuForm f = current;
        if (f != null && !f.isDisposed()) f.setHidden(true);
        open = false;
        Keys.capturing = false;
        flush();
    }

    /** True while the menu is on screen (autonomous modes stop, panels keep clear of it). */
    public static boolean isOpen() {
        return open;
    }

    /** Menu rectangle in HUD pixels, or null while closed. */
    public static Rectangle bounds() {
        MenuForm f = current;
        if (!open || f == null || f.isDisposed() || f.isHidden()) return null;
        BOUNDS.setBounds(f.getX() - 4, f.getY() - 4, f.getWidth() + 8, f.getHeight() + 8);
        return BOUNDS; // shared instance: callers (Panels) only read it within the same call
    }

    private static final Rectangle BOUNDS = new Rectangle();

    /** Unload: remove the form from the game for good. */
    public static void dispose() {
        MenuForm f = current;
        current = null;
        open = false;
        Keys.capturing = false;
        if (f != null && !f.isDisposed()) f.dispose();
    }

    public static void onLeftWorld() {
        // Also runs on a respawn, where the form manager survives: hide instead of orphaning an open window.
        MenuForm f = current;
        if (f != null && !f.isDisposed()) f.setHidden(true);
        open = false;
        Keys.capturing = false;
        pendingStart = 0;
        flush();
    }

    private static void markDirty() {
        dirty = true;
        dirtyAt = System.currentTimeMillis();
    }

    private static void flush() {
        if (!dirty) return;
        dirty = false;
        try {
            Config.clampAll();
            Config.save();
        } catch (Throwable t) { Hooks.report(SLOT, "menu salvar", t); }
    }

    private static MenuForm ensure(Ctx c) {
        MainGameFormManager fm = c.game.formManager;
        if (fm == null || fm.isDisposed() || Settings.hideUI) return null;
        MenuForm f = current;
        GameWindow w = c.window;
        int fw = Math.min(720, Math.max(480, w.getHudWidth() - 40)), fh = Math.min(560, Math.max(360, w.getHudHeight() - 40));
        // the window was resized while the menu was closed: rebuild it to fit
        if (f != null && !f.isDisposed() && f.getManager() == fm && f.isHidden() && (f.fw != fw || f.fh != fh)) {
            f.dispose();
            current = f = null;
        }
        if (f == null || f.isDisposed() || f.getManager() != fm) {
            f = new MenuForm(fw, fh);
            int x = Config.menuX, y = Config.menuY;
            if (x < 0 || y < 0) { x = (w.getHudWidth() - fw) / 2; y = (w.getHudHeight() - fh) / 2; }
            f.setPosition(clamp(x, w.getHudWidth() - fw), clamp(y, w.getHudHeight() - fh));
            f.setHidden(true);
            fm.addComponent(f);
            current = f;
        }
        return f;
    }

    private static int clamp(int v, int max) { return Math.max(0, Math.min(v, Math.max(0, max))); }

    private static Field field(String name) {
        try {
            return Config.class.getDeclaredField(name);
        } catch (Throwable t) {
            Hooks.report(SLOT, "menu campo " + name, t);
            return null;
        }
    }

    /** A checkbox bound to a boolean Config field. */
    private static final class Bool {
        Field f; FormCheckBox box; String tip; int page;
    }

    /** A slider bound to an int Config field, or to a float one shown as a percentage (value / 100). */
    private static final class Num {
        Field f; FormSlider s; boolean fraction; int panel = -1;

        int read() throws IllegalAccessException {
            return fraction ? Math.round(f.getFloat(null) * 100f) : f.getInt(null);
        }
    }

    /** A dropdown bound to an int Config field; option i stands for the value base + i. */
    private static final class Pick {
        Field f; FormDropdownSelectionButton<Integer> dd; String[] names; int base; String tip; int page;
    }

    private static final String RESET_LABEL = "Restaurar padroes desta aba";

    /** A "restore defaults" button waiting for its confirming second click. */
    private static final class Reset {
        FormTextButton b; long until;
    }

    /** A plain button with a hover text. */
    private static final class Tip {
        FormButton b; String tip; int page;
    }

    /** Slider that prints its value with a unit (the stock percent mode shows the position inside the range). */
    private static final class UnitSlider extends FormSlider {
        private final String unit;

        UnitSlider(String text, int x, int y, int value, int min, int max, int width, String unit) {
            super(text, x, y, value, min, max, width);
            this.unit = unit;
        }

        @Override
        public String getValueText() {
            return getValue() + unit;
        }
    }

    /** The window itself. Public because the game's form code reaches it; build it only through Menu. */
    public static final class MenuForm extends Form {
        private static final int TITLE_H = 32, CHIP_Y = TITLE_H + 2, TAB_Y = CHIP_Y + 24, TOP = TAB_Y + 28;
        private static final int TIP_W = 320;
        private static final String[] TABS = {"Geral", "Paineis", "ESP", "Combate", "Automacao", "Autonomo", "Itens", "Atalhos"};
        /** Sub-tabs of "Combate" (tab 3); their pages live in boxes[SUB0 + i]. */
        private static final String[] SUBS = {"Aim", "Attack", "Movement", "Defense", "Visuals", "Bosses"};
        private static final int COMBAT_TAB = 3, SUB0 = 8;
        private static final String[] CHIP_FIELDS = {"esp", "radar", "aimAssist", "panel", "automation"};
        private static final String[] CHIP_NAMES = {"ESP", "Radar", "Mira", "Info", "Automacao"};

        /** Menu size (HUD pixels) this form was built for. */
        final int fw, fh;
        private final int inner;
        private final ArrayList<Bool> bools = new ArrayList<Bool>();
        private final ArrayList<Num> nums = new ArrayList<Num>();
        private final ArrayList<Pick> picks = new ArrayList<Pick>();
        private final ArrayList<Tip> tips = new ArrayList<Tip>();
        private final ArrayList<ArrayList<String>> pageFields = new ArrayList<ArrayList<String>>();
        private final ArrayList<Reset> resets = new ArrayList<Reset>();
        private final FormSwitcher pages;
        private final FormContentBox[] boxes = new FormContentBox[TABS.length + SUBS.length];
        private final FormTextButtonToggle[] tabButtons = new FormTextButtonToggle[TABS.length];
        private final FormTextButtonToggle[] chips = new FormTextButtonToggle[CHIP_FIELDS.length];
        private final Field[] chipFields = new Field[CHIP_FIELDS.length];
        private final int[] chipShown = new int[CHIP_FIELDS.length];
        private final FormTextButton[] keyButtons = new FormTextButton[Keys.BINDS.length];
        private final FormLabel[] keyWarnings = new FormLabel[Keys.BINDS.length];
        private final Color textColor = Settings.UI.activeTextColor;
        private final Color headColor = Settings.UI.highlightTextColor;
        private final Color dimColor = Settings.UI.inactiveTextColor;
        private FormTextButton startButton;
        private FormTextInput itemQuery;
        private FormLabel itemResult;
        private FormContentBox itemBox;
        private int itemResultY;
        private boolean startShownActive;
        private Keys.Bind capture;
        private int tab;
        /** Index into boxes of the page on screen (differs from tab inside Combate). */
        private int shown;
        private final FormTextButtonToggle[][] subButtons = new FormTextButtonToggle[SUBS.length][SUBS.length];
        private final FormLabel[] subStatus = new FormLabel[SUBS.length];
        private long statusAt;

        // layout cursor, only meaningful while the constructor runs
        private FormContentBox pg;
        private int pgIndex;
        private int y;

        MenuForm(final int fw, final int fh) {
            super("soloassist_menu", fw, fh);
            this.fw = fw;
            this.fh = fh;
            this.inner = fw - 40;
            setDraggingBox(new Rectangle(0, 0, fw - 32, TITLE_H));
            onDragged(new FormEventListener<FormMoveEvent<Form>>() {
                public void onEvent(FormMoveEvent<Form> e) {
                    GameWindow w = necesse.engine.window.WindowManager.getWindow();
                    if (w != null) {
                        e.x = clamp(e.x, w.getHudWidth() - fw);
                        e.y = clamp(e.y, w.getHudHeight() - fh);
                    }
                    Config.menuX = e.x;
                    Config.menuY = e.y;
                    markDirty();
                }
            });
            addComponent(new FormLabel("Solo Assist", new FontOptions(20).color(textColor), FormLabel.ALIGN_MID, fw / 2, 6));
            FormTextButton x = addComponent(new FormTextButton("X", fw - 28, 4, 24, FormInputSize.SIZE_24, ButtonColor.RED));
            x.onClicked(new FormEventListener<FormInputEvent<FormButton>>() {
                public void onEvent(FormInputEvent<FormButton> e) { Menu.close(); Config.save(); }
            });

            // master switches, always visible: click to flip, the label says the state
            int stopW = 110, gap = 4;
            int chipW = (fw - 8 - stopW - gap * CHIP_FIELDS.length) / CHIP_FIELDS.length;
            for (int i = 0; i < CHIP_FIELDS.length; i++) {
                final int ci = i;
                chipFields[i] = field(CHIP_FIELDS[i]);
                chips[i] = addComponent(new FormTextButtonToggle(CHIP_NAMES[i], 4 + i * (chipW + gap), CHIP_Y, chipW,
                        FormInputSize.SIZE_20, ButtonColor.BASE));
                chips[i].onToggled(new FormEventListener<FormInputEvent<FormTextButtonToggle>>() {
                    public void onEvent(FormInputEvent<FormTextButtonToggle> e) { flipChip(ci); }
                });
            }
            FormTextButton stop = addComponent(new FormTextButton("Parar tudo", fw - 4 - stopW, CHIP_Y, stopW,
                    FormInputSize.SIZE_20, ButtonColor.RED));
            stop.onClicked(new FormEventListener<FormInputEvent<FormButton>>() {
                public void onEvent(FormInputEvent<FormButton> e) {
                    try {
                        Config.automation = false;
                        Automation.stopAll(Ctx.current(), "parado pelo menu");
                        Config.save();
                    } catch (Throwable t) { Hooks.report(SLOT, "menu parar", t); }
                }
            });

            pages = addComponent(new FormSwitcher());
            int tabW = (fw - 8 - (TABS.length - 1) * 2) / TABS.length;
            for (int i = 0; i < TABS.length; i++) {
                final int index = i;
                pageFields.add(new ArrayList<String>());
                boxes[i] = pages.addComponent(new FormContentBox(0, TOP, fw, fh - TOP - 6));
                tabButtons[i] = addComponent(new FormTextButtonToggle(TABS[i], 4 + i * (tabW + 2), TAB_Y, tabW,
                        FormInputSize.SIZE_20, ButtonColor.BASE));
                tabButtons[i].onToggled(new FormEventListener<FormInputEvent<FormTextButtonToggle>>() {
                    public void onEvent(FormInputEvent<FormTextButtonToggle> e) { selectTab(index); }
                });
            }
            for (int i = 0; i < SUBS.length; i++) {
                pageFields.add(new ArrayList<String>());
                boxes[SUB0 + i] = pages.addComponent(new FormContentBox(0, TOP, fw, fh - TOP - 6));
            }
            buildGeneral();
            buildPanels();
            buildEsp();
            buildCombat();
            buildCombatAim();
            buildCombatAttack();
            buildCombatMovement();
            buildCombatDefense();
            buildCombatVisuals();
            buildCombatBosses();
            buildAutomation();
            buildAutonomous();
            buildItems();
            buildKeys();
            pg = null;
            selectTab(lastTab >= 0 ? lastTab : Config.menuTab);
            refreshKeys();
            syncChips();
        }

        private void flipChip(int i) {
            try {
                Field f = chipFields[i];
                if (f == null) return;
                boolean on = chips[i].isToggled();
                f.setBoolean(null, on);
                if (f.getName().equals("automation") && !on) Automation.stopAll(Ctx.current(), "automacao desligada");
                Config.save();
                syncChips();
            } catch (Throwable t) { Hooks.report(SLOT, "menu chave", t); }
        }

        private void syncChips() {
            for (int i = 0; i < chips.length; i++) {
                try {
                    if (chipFields[i] == null) continue;
                    boolean v = chipFields[i].getBoolean(null);
                    if (chips[i].isToggled() != v) chips[i].setToggled(v);
                    if (chipShown[i] != (v ? 1 : 2)) {
                        chipShown[i] = v ? 1 : 2;
                        chips[i].setText(CHIP_NAMES[i] + (v ? " ON" : " OFF"));
                    }
                } catch (Throwable t) { Hooks.report(SLOT, "menu chave", t); }
            }
        }

        // ------------------------------------------------------------------ pages

        private void buildGeneral() {
            page(0);
            header("Recursos");
            check("esp", "ESP (vida e nomes dos inimigos)", null);
            check("radar", "Radar (minerios, baus e criaturas)", null);
            check("panel", "Painel de informacoes", null);
            check("aimAssist", "Aim assist", "So age com a mira ativa (tecla segurada ou ligada, conforme o modo), com uma arma na mao.");
            check("colony", "Alertas da colonia", null);
            check("automation", "Automacao (chave geral)",
                    "Liga ou desliga todas as automacoes de uma vez. As opcoes ficam na aba Automacao.");
            header("Interface");
            check("watermark", "Marca d'agua no canto da tela", "Mostra que o Solo Assist esta carregado. Some no panico e ao descarregar.");
            gap(4);
            header("Dicas");
            hint("As chaves no alto da janela ligam e desligam o essencial de qualquer aba. Parar tudo desliga a automacao e solta as teclas simuladas.");
            hint("Os atalhos ficam na aba Atalhos. Clique em um deles e aperte a nova tecla.");
            hint("Os paineis da tela podem ser movidos e redimensionados: aba Paineis, botao Editar paineis.");
            hint("O zoom do jogo vem configurado no teclado numerico (+ e -). Sem esse teclado, troque as teclas de zoom "
                    + "no menu de controles do proprio jogo.");
            endPage();
        }

        private void buildPanels() {
            page(1);
            header("Posicao e tamanho");
            hint("Editar paineis fecha o menu e mostra todos os paineis com nome, mesmo os vazios: arraste para mover e use "
                    + "Shift + roda do mouse para mudar o tamanho. A tecla do menu volta aqui.");
            int rowY = y;
            buttonAt(8, rowY, "Editar paineis", 180, ButtonColor.GREEN,
                    "Mostra o contorno e o nome de cada painel para mover e redimensionar.",
                    new Runnable() {
                        public void run() {
                            Panels.setEditMode(true);
                            Menu.close();
                            Config.save();
                        }
                    });
            buttonAt(196, rowY, "Resetar posicoes", 180, ButtonColor.BASE,
                    "Devolve todos os paineis ao lugar e ao tamanho originais.",
                    new Runnable() {
                        public void run() {
                            Panels.resetAll();
                            Config.save();
                        }
                    });
            y = rowY + 34;
            check("panelsLocked", "Travar paineis",
                    "Travados, os paineis nao podem ser arrastados e os cliques passam por eles.");
            check("panelSnap", "Alinhar as bordas ao arrastar",
                    "Ao arrastar, o painel gruda nas bordas e no centro da tela e nas bordas dos outros paineis.");
            header("Aparencia");
            pick("panelStyle", "Fundo dos paineis", new String[] {"Jogo", "Escuro", "Sem fundo"}, Config.STYLE_GAME, null);
            slider("panelOpacity", "Opacidade do fundo", 30, 100, "%");

            header("Quais paineis mostrar");
            hint("Paineis sem nada para mostrar ficam escondidos sozinhos.");
            check("infoKeys", "Funcoes ativas (lista com atalhos)", "Lista apenas o que esta ligado. Precisa de Mostrar informacoes (abaixo) ligado.");
            panelScale("infoScale", "Tamanho", 200, Panels.INFO);
            check("bossPanel", "Chefe e resumo da ultima luta",
                    "Vida do chefe, seu DPS nele e o tempo estimado para derrota-lo. Sem chefe, mostra o resumo da luta que acabou.");
            panelScale("bossScale", "Tamanho", 200, Panels.BOSS);
            check("radar", "Radar", "Painel separado so aparece com o radar fora do minimapa do jogo (secao Radar, abaixo).");
            panelScale("radarScale", "Tamanho", 250, Panels.RADAR);
            check("colony", "Alertas da colonia", null);
            panelScale("colonyScale", "Tamanho", 200, Panels.COLONY);
            check("statusPanel", "Indicador do modo autonomo", "Mostra o modo em andamento e o motivo da ultima parada.");
            panelScale("statusScale", "Tamanho", 200, Panels.STATUS);

            header("Informacoes na tela");
            check("panel", "Mostrar informacoes (chave geral)", "Liga e desliga tudo desta secao e a lista de funcoes ativas.");
            check("infoVitals", "Porcentagem de vida e fome ao lado das barras do jogo", null);
            check("infoCoords", "Posicao e bioma embaixo do minimapa", null);
            check("infoWorld", "Dia e hora acima da barra de itens", null);
            check("infoDps", "... seu DPS", null);
            check("infoDamageTaken", "... dano recebido e quem te acertou", "DPS que voce esta levando e a ultima fonte de dano.");
            check("infoTarget", "... alvo (criatura sob o cursor ou a ultima atingida)", null);
            check("fightSummary", "Resumo da luta no chat", "Uma linha no fim de cada luta: duracao, dano causado e recebido, maior golpe, pocoes.");


            header("Radar");
            check("radarOnMinimap", "Desenhar no minimapa do jogo (em vez do painel)", "Os pontos aparecem direto no minimapa original. Desligue para usar o painel separado.");
            slider("radarRangeTiles", "Alcance", 10, 80, " blocos");
            slider("radarSize", "Tamanho base", 100, 400, " px");
            check("radarOres", "Minerios", null);
            check("radarChests", "Baus", null);
            check("radarMobs", "Criaturas", null);
            check("radarLegend", "Legenda embaixo do radar", null);
            resetButton();
            endPage();
        }

        private void buildEsp() {
            page(2);
            header("Presets");
            buttonAt(8, y, "Minimo", 100, ButtonColor.BASE, "So inimigos e chefes, barra fina, sem extras.",
                    espPreset(0));
            buttonAt(116, y, "Normal", 100, ButtonColor.BASE,
                    "Cantos nos inimigos, jogadores, itens bons no chao, escadas e armadilhas.", espPreset(1));
            buttonAt(224, y, "Tudo", 100, ButtonColor.BASE,
                    "Liga todas as categorias, caixas, linhas, vida e distancia nos nomes.", espPreset(2));
            gap(30);
            pick("espDetail", "Nivel de detalhe", new String[] {"Minimo", "Normal", "Completo"}, Config.ESP_MINIMAL,
                    "Minimo: so uma barra de vida fina. Normal: cantos em volta de cada inimigo. Completo: caixas e todos os nomes.");
            slider("espLabels", "Nomes de inimigos (os mais proximos)", 0, 30, "");
            slider("espRange", "Alcance (32 px = 1 bloco)", 200, 4000, " px");
            slider("espFontSize", "Tamanho do texto", 9, 20, "");
            slider("espOpacity", "Opacidade", 30, 100, "%");

            header("ESP: criaturas");
            check("espHostiles", "Inimigos", null);
            check("espBosses", "Chefes", null);
            check("espBossAlways", "Chefes sempre visiveis", "Chefes ignoram o limite de alcance.");
            check("espPassive", "Animais passivos", "Bichos e criaturas inofensivas, inclusive o gado.");
            check("espFriendly", "Moradores e NPCs", "Moradores da sua colonia e outros humanos amigos.");
            check("espPlayers", "Outros jogadores", null);
            check("espSummons", "Seus aliados e montarias", "Seus pets e invocacoes.");
            check("espShowHp", "Vida (numeros) nos nomes", "Chefes sempre mostram os numeros.");
            check("espShowDist", "Distancia (em blocos) nos nomes", null);
            check("espTracers", "Linhas ate os inimigos", null);
            check("espBossTracer", "Linha ate os chefes", "Funciona mesmo com as linhas dos inimigos desligadas.");
            check("espBossArrow", "Seta na borda da tela para chefes fora da tela", null);
            check("espPlayerArrow", "Seta na borda da tela para jogadores fora da tela", null);

            header("ESP: itens e perigos");
            check("espPickups", "Nomes dos itens no chao", null);
            pick("espMinRarity", "Raridade minima", new String[] {"Todas", "Comum", "Incomum", "Raro", "Epico", "Lendario"},
                    0, "Itens abaixo dessa raridade nao sao marcados.");
            check("espRarityColors", "Cor do item pela raridade", null);
            check("espProjectiles", "Marcar projeteis vindo na sua direcao", null);
            check("espEdgeArrows", "Setas na borda para projeteis fora da tela",
                    "Aponta, na borda da tela, de onde vem um projetil inimigo que esta vindo na sua direcao.");
            check("espGroundAreas", "Contorno das areas de ataque no chao",
                    "Desenha a area que ataques de inimigos e chefes (ondas, tremores) vao atingir, quando o jogo usa esse tipo de evento.");

            header("ESP: objetos do mundo");
            hint("Baus ja aparecem no Localizador e no radar.");
            check("espOres", "Minerios", null);
            check("espLadders", "Escadas (subir e descer)", null);
            check("espTraps", "Armadilhas", "Armadilhas de espinhos, flechas, chamas e glifos.");
            check("espSpecial", "Altares, pedestais e pontos especiais", "Altares, pedestais de chefe, pedras de teletransporte e bandeiras de colonia.");
            check("espCrates", "Caixas e vasos", null);
            slider("espObjTiles", "Alcance dos objetos", 5, 40, " blocos");
            check("espObjNames", "Nomes dos objetos proximos", "Desligado: so o objeto sob o cursor mostra o nome.");

            resetButton();
            endPage();
        }

        /** Tab 3 itself has no page of its own: selectTab shows the current Combate sub-page instead. */
        private void buildCombat() {
            page(COMBAT_TAB);
            hint("Escolha uma subaba.");
            endPage();
        }

        private void buildAutomation() {
            page(4);
            check("automation", "Automacao ligada (chave geral)",
                    "Tudo nesta aba e na aba Autonomo so funciona com esta chave ligada. Os botoes Guardar e Organizar funcionam sempre.");
            header("Pocoes e comida");
            check("autoPotion", "Beber pocao de vida", null);
            percent("potionHealth", "Vida abaixo de", 5, 90);
            check("autoEat", "Comer quando a fome estiver baixa", null);
            percent("eatHunger", "Fome em ou abaixo de", 0, 90);
            check("autoMana", "Beber pocao de mana", null);
            percent("manaThreshold", "Mana abaixo de", 5, 90);
            check("autoBuffPotions", "Beber pocoes de efeito em combate",
                    "Usa a acao do jogo que bebe TODAS as pocoes de efeito do inventario de uma vez; nao da para escolher quais.");
            check("buffBossOnly", "... so com um chefe por perto", null);
            header("Defesa");
            check("defEmergency", "Reacao de emergencia",
                    "Com a vida abaixo do limite, usa tambem a habilidade do conjunto e/ou do acessorio (alem da pocao). "
                            + "O jogo nao diz se a habilidade e defensiva: use so se a sua for.");
            percent("defEmergencyHealth", "Vida abaixo de", 5, 80);
            check("defUseSet", "... habilidade do conjunto de armadura", "So habilidades instantaneas. Ignora as que ficam ativas ate serem soltas.");
            check("defUseTrinket", "... habilidade do acessorio", "So habilidades instantaneas.");
            check("defResummon", "Invocar de novo ajudantes que sumiram",
                    "Fora de combate, com um item de invocacao na barra e menos invocacoes que o maximo, usa o item de novo.");
            header("Inventario");
            check("autoStackChest", "Guardar itens repetidos ao abrir um bau",
                    "So nos baus de um assentamento. Itens da barra de atalhos tambem sao guardados; trave o slot para manter.");
            check("autoLootChest", "Pegar tudo ao abrir um bau",
                    "So em baus fora de assentamentos. Baus seus numa base sem bandeira de assentamento TAMBEM sao esvaziados.");
            check("autoSortOnClose", "Organizar a mochila ao fechar um bau", null);
            int rowY = y;
            buttonAt(8, rowY, "Guardar nos baus", 180, ButtonColor.BASE,
                    "Guarda nos baus proximos os itens que eles ja tem. Funciona mesmo com a automacao desligada.",
                    new Runnable() {
                        public void run() {
                            Ctx c = Ctx.current();
                            if (c != null) InventoryAuto.quickStackNearby(c, true);
                        }
                    });
            buttonAt(196, rowY, "Organizar", 140, ButtonColor.BASE,
                    "Organiza a mochila. Funciona mesmo com a automacao desligada.",
                    new Runnable() {
                        public void run() {
                            Ctx c = Ctx.current();
                            if (c != null) InventoryAuto.sortInventory(c, true);
                        }
                    });
            y = rowY + 30;
            header("Pesca e coleta");
            check("autoReel", "Puxar a linha quando o peixe fisgar", null);
            check("autoRecast", "Lancar a linha de novo depois de cada peixe", "Enquanto a vara estiver na mao.");
            check("fishNeedBait", "Nao lancar sem isca", null);
            check("gatherHold", "Coletar segurando a tecla de coleta",
                    "Com uma ferramenta na mao, continua batendo no bloco apontado enquanto a tecla esta segurada.");
            check("gatherPin", "Manter o primeiro alvo ate quebrar", "Mesmo que o cursor saia de cima dele.");
            header("Marcadores no mapa");
            check("markers", "Marcadores (tecla na aba Atalhos)",
                    "A tecla cria um marcador no mapa do jogo, onde voce esta. O proprio jogo guarda os marcadores junto com o mapa do mundo.");
            check("deathMarker", "Marcar o local da morte", "Cria o marcador \"[SA] Morte\"; so o da ultima morte fica.");
            button("Remover marcadores do Solo Assist", 300, ButtonColor.RED,
                    "Apaga so os marcadores que comecam com [SA]; os seus do jogo ficam.",
                    new Runnable() {
                        public void run() {
                            Ctx c = Ctx.current();
                            if (c != null) Hooks.chat(c, soloassist.Markers.removeAll(c) + " marcador(es) removido(s).");
                        }
                    });
            header("Tochas automaticas");
            check("autoTorch", "Colocar tocha quando estiver escuro",
                    "Usa o mesmo caminho da tecla de tocha do jogo, num bloco perto de voce. Gasta tochas da mochila. Precisa da chave geral.");
            check("torchCaveOnly", "So em cavernas", null);
            slider("torchLight", "Luz abaixo de", 5, 90, "%");
            slider("torchSpacing", "Distancia da tocha anterior", 3, 20, " blocos");
            resetButton();
            endPage();
        }

        private void buildAutonomous() {
            page(5);
            hint("Um modo autonomo joga sozinho ate voce mexer: qualquer tecla de movimento, clique do mouse, menu aberto, "
                    + "vida baixa ou troca de mapa para o modo na hora. Precisa da chave geral da automacao ligada.");
            gap(4);
            String[] modes = new String[Config.MODE_FARM - Config.MODE_GUARD + 1];
            for (int m = Config.MODE_GUARD; m <= Config.MODE_FARM; m++) {
                modes[m - Config.MODE_GUARD] = Autonomous.modeName(m) + (m == Config.MODE_ROAM ? " (experimental)" : "");
            }
            pick("autoMode", "Modo", modes, Config.MODE_GUARD,
                    "Vigia: parado, ataca inimigos ao alcance. Protecao: segue o jogador mais proximo e ataca o que chegar perto dele. Pesca: lanca e puxa a linha. Coleta parada: minerios e "
                            + "arvores ao alcance. Coleta andando: anda ate eles dentro do raio (experimental, pode travar). "
                            + "Fazenda: colhe plantacoes maduras dentro do raio de Coleta e planta a mesma semente de novo (precisa de uma ferramenta na barra).");
            startShownActive = Autonomous.isActive();
            startButton = buttonAt(8, y, startLabel(startShownActive), 200, ButtonColor.GREEN,
                    "Iniciar fecha este menu, porque um menu aberto para qualquer modo autonomo.",
                    new Runnable() {
                        public void run() { startOrStop(); }
                    });
            y += 32;
            header("Paradas de seguranca");
            percent("autoStopHealth", "Parar com a vida abaixo de", 10, 90);
            check("autoStopHostile", "Parar quando um inimigo chegar perto", "Nao vale para o modo Vigia.");
            slider("autoHostileTiles", "Distancia do inimigo", 2, 30, " blocos");
            check("autoEvade", "Auto-esquiva de projeteis inimigos",
                    "Da um passo para o lado quando um projetil inimigo vai te acertar. Seu proprio movimento tem prioridade.");
            header("Vigia");
            slider("guardRange", "Alcance (0 = alcance da arma)", 0, 1200, " px");
            check("guardAutoWeapon", "Usar toda a barra: arma de curto, medio e longo alcance",
                    "O Vigia troca de arma conforme a distancia do inimigo e enxerga ate o maior alcance entre as armas da barra. "
                            + "Sem municao ou mana, usa outra arma; sem nenhuma, espera 5 s e para.");
            check("guardMove", "Vigia ativo: andar ate inimigos / manter distancia",
                    "Corpo a corpo persegue; arma a distancia recua se chegarem perto. Volta ao ponto inicial. Usa o raio de Coleta.");
            slider("guardChaseTiles", "Distancia para notar inimigos", 3, 25, " blocos");
            check("guardRetreat", "Vigia ativo com arma a distancia: recuar de inimigos proximos",
                    "Da passos para longe do alvo, sem sair do raio de Coleta e sem andar para dentro de parede.");
            slider("guardRetreatTiles", "Recuar abaixo de", 2, 12, " blocos");
            header("Protecao");
            pick("protectWho", "Quem proteger", new String[] {"Clicar em um aliado ou criatura", "Jogador mais proximo"}, Config.PROTECT_CLICK,
                    "Clicar: ao iniciar, clique em quem proteger (aliado, morador, animal, invocacao, outro jogador). "
                            + "Um anel amarelo mostra o que esta sob o cursor e um verde marca o protegido.");
            slider("protectFollowTiles", "Distancia que mantem do jogador", 2, 15, " blocos");
            slider("protectRangeTiles", "Ataca inimigos a ate", 4, 25, " blocos do jogador");
            header("Coleta");
            check("autoOres", "Minerios", null);
            check("autoTrees", "Arvores", null);
            check("autoPickups", "Itens no chao (so andando)", null);
            check("autoSwapTool", "Trocar para picareta ou machado conforme o alvo", null);
            slider("autoLeashTiles", "Raio maximo andando", 3, 40, " blocos");
            header("Fazenda");
            check("farmReplant", "Plantar de novo depois de colher",
                    "Usa a semente igual da mochila no mesmo bloco, pelo mesmo caminho de usar um item. Sem semente, so colhe.");
            resetButton();
            endPage();
        }

        private void buildKeys() {
            page(7);
            hint("Clique no botao e aperte a nova tecla (ou um botao do mouse que nao seja o esquerdo). Esc deixa sem atalho. "
                    + "Clique esquerdo cancela.");
            gap(4);
            for (int i = 0; i < Keys.BINDS.length; i++) {
                final Keys.Bind b = Keys.BINDS[i];
                pg.addComponent(new FormLabel(b.label, new FontOptions(16).color(textColor), FormLabel.ALIGN_LEFT, 8, y + 4));
                FormTextButton btn = pg.addComponent(new FormTextButton("-", inner - 142, y, 150, FormInputSize.SIZE_24, ButtonColor.BASE));
                btn.onClicked(new FormEventListener<FormInputEvent<FormButton>>() {
                    public void onEvent(FormInputEvent<FormButton> e) { beginCapture(b); }
                });
                keyButtons[i] = btn;
                keyWarnings[i] = pg.addComponent(new FormLabel("", new FontOptions(12).color(Settings.UI.errorTextColor),
                        FormLabel.ALIGN_LEFT, 16, y + 26));
                y += 42;
            }
            hint("Mirar e Coletar podem usar a mesma tecla: com uma arma na mao ela mira, com uma ferramenta ela coleta.");
            endPage();
        }

        private void buildItems() {
            page(6);
            header("Buscar item e ver receita");
            hint("Digite parte do nome do item (sem acento). A busca olha a mochila e os baus que o jogo ja enviou para "
                    + "voce (os proximos); baus longe nao entram. Os baus com o item ficam marcados no mundo por 30 s.");
            itemQuery = pg.addComponent(new FormTextInput(8, y, FormInputSize.SIZE_24, 360, 40));
            itemQuery.placeHolder = new StaticMessage("nome do item");
            itemQuery.onSubmit(new FormEventListener<FormInputEvent<FormTextInput>>() {
                public void onEvent(FormInputEvent<FormTextInput> e) { runFind(); }
            });
            y += 32;
            int rowY = y;
            buttonAt(8, rowY, "Procurar nos baus", 200, ButtonColor.BASE,
                    "Lista os baus conhecidos que tem o item e a quantidade, e marca esses baus no mundo.",
                    new Runnable() { public void run() { runFind(); } });
            buttonAt(216, rowY, "Ver receita", 160, ButtonColor.BASE,
                    "Mostra as receitas do item, o que ha na mochila e nos baus conhecidos e o que falta.",
                    new Runnable() { public void run() { runRecipe(); } });
            buttonAt(384, rowY, "Limpar marcas", 160, ButtonColor.BASE, "Tira as marcas dos baus do mundo.",
                    new Runnable() { public void run() { Finder.onLeftWorld(); } });
            y = rowY + 36;
            itemResultY = y;
            itemResult = pg.addComponent(new FormLabel("", new FontOptions(14).color(textColor), FormLabel.ALIGN_LEFT, 8, y, inner));
            itemBox = pg;
            y += 60;
            endPage();
        }

        private void runFind() {
            Ctx c = Ctx.current();
            if (c == null) return;
            showItemResult(Finder.search(c, itemQuery.getText()));
        }

        private void runRecipe() {
            Ctx c = Ctx.current();
            if (c == null) return;
            showItemResult(Crafting.describe(c, itemQuery.getText()));
        }

        private void showItemResult(String[] lines) {
            itemResult.setText(lines[0], inner);
            for (int i = 1; i < lines.length; i++) itemResult.addLine(lines[i], inner);
            itemBox.setContentBox(new Rectangle(0, 0, fw - 16, itemResultY + itemResult.getHeight() + 16));
        }

        // ------------------------------------------------------------------ layout helpers

        private void page(int index) {
            pgIndex = index;
            pg = boxes[index];
            y = 8;
        }

        private void endPage() {
            pg.setContentBox(new Rectangle(0, 0, fw - 16, y + 8));
        }

        private void gap(int px) { y += px; }

        private void track(String name) {
            if (name.equals("automation")) return; // the master switch is not part of a tab's "restore"
            ArrayList<String> l = pageFields.get(pgIndex);
            if (!l.contains(name)) l.add(name);
        }

        /** "Restaurar padroes desta aba": asks twice (second click within 3 s). */
        private void resetButton() {
            final ArrayList<String> names = pageFields.get(pgIndex);
            final Reset r = new Reset();
            gap(14);
            r.b = buttonAt(8, y, RESET_LABEL, 260, ButtonColor.RED,
                    "Volta todas as opcoes desta aba ao valor original. Clique duas vezes para confirmar. Posicoes dos paineis e atalhos nao mudam.",
                    new Runnable() {
                        public void run() {
                            long now = System.currentTimeMillis();
                            if (now > r.until) {
                                r.until = now + 3000;
                                r.b.setText("Clique de novo para confirmar");
                                return;
                            }
                            r.until = 0;
                            r.b.setText(RESET_LABEL);
                            Config.resetToDefaults(names);
                            Config.clampAll();
                            Config.save();
                        }
                    });
            resets.add(r);
            y += 32;
        }

        private void header(String text) {
            y += 6;
            pg.addComponent(new FormLabel(text, new FontOptions(20).color(headColor), FormLabel.ALIGN_LEFT, 8, y));
            y += 24;
            pg.addComponent(new FormBreakLine(FormBreakLine.ALIGN_BEGINNING, 8, y, inner, true));
            y += 6;
        }

        private void hint(String text) {
            FormLabel l = pg.addComponent(new FormLabel(text, new FontOptions(12).color(dimColor), FormLabel.ALIGN_LEFT,
                    8, y, inner));
            y += Math.max(14, l.getHeight()) + 4;
        }

        private void check(String fieldName, String label, String tip) {
            final Field f = field(fieldName);
            if (f == null) return;
            final Bool b = new Bool();
            b.f = f;
            b.tip = tip;
            b.page = pgIndex;
            track(fieldName);
            b.box = pg.addComponent(new FormCheckBox(label, 8, y, inner, Config.getBool(fieldName)));
            b.box.onClicked(new FormEventListener<FormInputEvent<FormCheckBox>>() {
                public void onEvent(FormInputEvent<FormCheckBox> e) {
                    try {
                        boolean on = e.from.checked;
                        f.setBoolean(null, on);
                        if (f.getName().equals("automation") && !on) {
                            Automation.stopAll(Ctx.current(), "automacao desligada");
                        }
                        Config.save();
                    } catch (Throwable t) { Hooks.report(SLOT, "menu opcao", t); }
                }
            });
            bools.add(b);
            y += Math.max(18, b.box.getBoundingBox().height) + 4;
        }

        private void slider(String fieldName, String label, int min, int max, String unit) {
            addSlider(fieldName, label, min, max, unit, false, -1);
        }

        private void percent(String fieldName, String label, int min, int max) {
            addSlider(fieldName, label, min, max, "%", true, -1);
        }

        private void panelScale(String fieldName, String label, int max, int panel) {
            addSlider(fieldName, label, 60, max, "%", false, panel);
        }

        private void addSlider(String fieldName, String label, int min, int max, String unit, boolean fraction, int panel) {
            Field f = field(fieldName);
            if (f == null) return;
            final Num n = new Num();
            n.f = f;
            n.fraction = fraction;
            n.panel = panel;
            track(fieldName);
            int start = min;
            try { start = Math.max(min, Math.min(max, n.read())); } catch (Throwable t) { Hooks.report(SLOT, "menu valor", t); }
            n.s = pg.addComponent(new UnitSlider(label, 8, y, start, min, max, inner, unit));
            n.s.allowScroll = false; // the wheel scrolls the page instead of changing values by accident
            n.s.onChanged(new FormEventListener<FormInputEvent<FormSlider>>() {
                public void onEvent(FormInputEvent<FormSlider> e) { write(n); }
            });
            n.s.onGrab(new FormEventListener<FormGrabbedEvent<FormSlider>>() {
                public void onEvent(FormGrabbedEvent<FormSlider> e) {
                    if (!e.grabbed) { write(n); flush(); }
                }
            });
            nums.add(n);
            y += n.s.getTotalHeight() + 6;
        }

        private void write(Num n) {
            try {
                int v = n.s.getValue();
                if (v == n.read()) return;
                if (n.panel >= 0) Panels.setScale(n.panel, v);
                else if (n.fraction) n.f.setFloat(null, v / 100f);
                else n.f.setInt(null, v);
                markDirty();
            } catch (Throwable t) { Hooks.report(SLOT, "menu valor", t); }
        }

        private void pick(String fieldName, String label, String[] names, int base, String tip) {
            final Field f = field(fieldName);
            if (f == null) return;
            pg.addComponent(new FormLabel(label, new FontOptions(16).color(textColor), FormLabel.ALIGN_LEFT, 8, y + 4));
            Pick p = new Pick();
            p.f = f;
            p.names = names;
            p.base = base;
            p.tip = tip;
            p.page = pgIndex;
            track(fieldName);
            p.dd = pg.addComponent(new FormDropdownSelectionButton<Integer>(8 + inner - 260, y, FormInputSize.SIZE_24, ButtonColor.BASE, 260));
            for (int i = 0; i < names.length; i++) p.dd.options.add(Integer.valueOf(base + i), new StaticMessage(names[i]));
            int v = Math.max(base, Math.min(base + names.length - 1, Config.getInt(fieldName)));
            p.dd.setSelected(Integer.valueOf(v), new StaticMessage(names[v - base]));
            p.dd.onSelected(new FormEventListener<FormValueEvent<FormDropdownSelectionButton<?>, Integer>>() {
                public void onEvent(FormValueEvent<FormDropdownSelectionButton<?>, Integer> e) {
                    try {
                        if (e.value == null) return;
                        f.setInt(null, e.value.intValue());
                        Config.clampAll();
                        Config.save();
                    } catch (Throwable t) { Hooks.report(SLOT, "menu lista", t); }
                }
            });
            picks.add(p);
            y += 30;
        }

        private Runnable espPreset(final int level) {
            return new Runnable() {
                public void run() {
                    Config.espPreset(level);
                    Config.clampAll();
                    Config.save();
                }
            };
        }

        private void button(String text, int width, ButtonColor color, String tip, Runnable action) {
            buttonAt(8, y, text, width, color, tip, action);
            y += 30;
        }

        private FormTextButton buttonAt(int x, int by, String text, int width, ButtonColor color, String tip,
                final Runnable action) {
            FormTextButton b = pg.addComponent(new FormTextButton(text, x, by, width, FormInputSize.SIZE_24, color));
            b.onClicked(new FormEventListener<FormInputEvent<FormButton>>() {
                public void onEvent(FormInputEvent<FormButton> e) {
                    try { action.run(); } catch (Throwable t) { Hooks.report(SLOT, "menu botao", t); }
                }
            });
            if (tip != null) {
                Tip t = new Tip();
                t.b = b;
                t.tip = tip;
                t.page = pgIndex;
                tips.add(t);
            }
            return b;
        }

        // ------------------------------------------------------------------ behaviour

        private void selectTab(int index) {
            if (index < 0 || index >= TABS.length) index = 0;
            if (capture != null && index != tab) endCapture();
            tab = index;
            lastTab = index;
            if (Config.menuTab != index) { Config.menuTab = index; markDirty(); }
            shown = index == COMBAT_TAB ? SUB0 + Config.combatSub : index;
            pages.makeCurrent(boxes[shown]);
            for (int i = 0; i < TABS.length; i++) tabButtons[i].setToggled(i == index);
            for (int p = 0; p < SUBS.length; p++)
                for (int i = 0; i < SUBS.length; i++) if (subButtons[p][i] != null) subButtons[p][i].setToggled(i == Config.combatSub);
        }

        private static String startLabel(boolean active) {
            return active ? "Parar modo autonomo" : "Iniciar modo autonomo";
        }

        private void startOrStop() {
            Ctx c = Ctx.current();
            if (c == null) return;
            if (Autonomous.isActive()) {
                Autonomous.stop(c, "parado pelo menu");
                return;
            }
            if (!Config.automation) {
                Hooks.chat(c, "Ligue a automacao (chave geral) antes de iniciar um modo autonomo.");
                return;
            }
            pendingStart = Config.autoMode;
            pendingUntil = System.currentTimeMillis() + 3000;
            Menu.close();
            Config.save();
        }

        private void beginCapture(Keys.Bind b) {
            capture = b;
            Keys.capturing = true;
            refreshKeys();
        }

        private void endCapture() {
            capture = null;
            Keys.capturing = false;
            refreshKeys();
        }

        private void refreshKeys() {
            for (int i = 0; i < Keys.BINDS.length; i++) {
                Keys.Bind b = Keys.BINDS[i];
                if (keyButtons[i] == null) continue;
                keyButtons[i].setText(b == capture ? "..." : b.keyName());
                String warn = "";
                int key = b.key();
                if (b != capture && key != -1) {
                    String vanilla = Keys.vanillaConflict(key);
                    if (Config.isNumpad(key)) warn = "Tecla do teclado numerico.";
                    else if (vanilla != null) warn = "O jogo tambem usa esta tecla: " + vanilla;
                }
                keyWarnings[i].setText(warn);
            }
        }

        /** Copies Config into the controls; cheap enough to run every frame (cached Field reads, no allocation). */
        private void sync() {
            for (int i = 0; i < bools.size(); i++) {
                Bool b = bools.get(i);
                try {
                    boolean v = b.f.getBoolean(null);
                    if (b.box.checked != v) b.box.checked = v;
                } catch (Throwable t) { Hooks.report(SLOT, "menu sync", t); }
            }
            for (int i = 0; i < nums.size(); i++) {
                Num n = nums.get(i);
                try {
                    if (n.s.isGrabbed()) continue;
                    int v = n.read();
                    if (n.s.getValue() != v) n.s.setValue(v);
                } catch (Throwable t) { Hooks.report(SLOT, "menu sync", t); }
            }
            for (int i = 0; i < picks.size(); i++) {
                Pick p = picks.get(i);
                try {
                    int v = p.f.getInt(null);
                    Integer sel = p.dd.getSelected();
                    if ((sel == null || sel.intValue() != v) && v >= p.base && v < p.base + p.names.length) {
                        p.dd.setSelected(Integer.valueOf(v), new StaticMessage(p.names[v - p.base]));
                    }
                } catch (Throwable t) { Hooks.report(SLOT, "menu sync", t); }
            }
            syncChips();
            syncCombatStatus();
            long nowMs = System.currentTimeMillis();
            for (int i = 0; i < resets.size(); i++) {
                Reset r = resets.get(i);
                if (r.until != 0 && nowMs > r.until) { r.until = 0; r.b.setText(RESET_LABEL); }
            }
            boolean active = Autonomous.isActive();
            if (startButton != null && active != startShownActive) {
                startShownActive = active;
                startButton.setText(startLabel(active));
            }
        }

        /** Live indicators at the top of each Combate sub-page (4 Hz, cheap). */
        private void syncCombatStatus() {
            if (tab != COMBAT_TAB) return;
            long now = System.currentTimeMillis();
            if (now - statusAt < 250) return;
            statusAt = now;
            int sub = Config.combatSub;
            FormLabel l = subStatus[sub];
            if (l == null) return;
            String text;
            try { text = soloassist.FightStatus.subPage(sub); } catch (Throwable t) { Hooks.report(SLOT, "menu status", t); text = ""; }
            l.setText(text == null ? "" : text, inner);
        }

        private void selectSub(int sub) {
            if (sub < 0 || sub >= SUBS.length) sub = 0;
            if (Config.combatSub != sub) { Config.combatSub = sub; markDirty(); }
            statusAt = 0;
            selectTab(COMBAT_TAB);
        }

        /** Row of sub-tab buttons + live status line, at the top of every Combate sub-page. */
        private void subPage(int sub) {
            page(SUB0 + sub);
            int bw = (inner - (SUBS.length - 1) * 2) / SUBS.length;
            for (int i = 0; i < SUBS.length; i++) {
                final int target = i;
                FormTextButtonToggle b = pg.addComponent(new FormTextButtonToggle(SUBS[i], 8 + i * (bw + 2), y, bw,
                        FormInputSize.SIZE_20, ButtonColor.BASE));
                b.onToggled(new FormEventListener<FormInputEvent<FormTextButtonToggle>>() {
                    public void onEvent(FormInputEvent<FormTextButtonToggle> e) { selectSub(target); }
                });
                subButtons[sub][i] = b;
            }
            y += 26;
            subStatus[sub] = pg.addComponent(new FormLabel("", new FontOptions(12).color(Settings.UI.highlightTextColor),
                    FormLabel.ALIGN_LEFT, 8, y, inner));
            y += 46;
        }

        private void keyHint(int... binds) {
            StringBuilder sb = new StringBuilder("Atalhos: ");
            for (int i = 0; i < binds.length; i++) {
                if (i > 0) sb.append(" | ");
                Keys.Bind b = Keys.BINDS[binds[i]];
                sb.append(b.label.replace("Combate: ", "")).append(" = ").append(b.keyName());
            }
            hint(sb.append(" (troque na aba Atalhos)").toString());
        }

        private void buildCombatAim() {
            subPage(0);
            header("Aimbot");
            check("aimAssist", "Aimbot (mira automatica)",
                    "Com a mira ativa (tecla de mirar segurada ou ligada) e uma arma na mao, o ataque vai para o alvo escolhido.");
            pick("aimMode", "Como ativar a mira", new String[] {"Segurar a tecla", "Ligar / desligar"}, Config.AIM_MODE_HOLD, null);
            check("aimSilent", "Mira silenciosa",
                    "Ligada: so o ataque vai para o alvo; o cursor e a camera nao se mexem. Desligada: o ponto de ataque desliza "
                            + "ate o alvo com a suavizacao abaixo (o cursor do sistema tambem nao se mexe: o jogo nao oferece isso).");
            slider("aimSmooth", "Suavizacao (sem mira silenciosa)", 0, 95, "%");
            slider("aimStrength", "Forca da mira", 0, 100, "%");
            check("aimLead", "Prever o movimento do alvo",
                    "Usa a velocidade real do projetil da arma e a velocidade do alvo (previsao do proprio jogo, iterada).");
            header("Campo de visao (FOV)");
            pick("aimFovMode", "Formato do FOV", new String[] {"Raio em volta do cursor", "Cone a partir de voce"}, Config.FOV_RADIUS,
                    "Raio: inimigos ate X px do cursor. Cone: inimigos dentro de um angulo em volta da direcao voce -> cursor.");
            slider("aimRadius", "Raio em volta do cursor", 20, 400, " px");
            slider("aimFovDeg", "Meia-abertura do cone", 5, 180, " graus");
            check("aimRing", "Mostrar o FOV", null);
            header("Selecao de alvo");
            pick("aimPriority", "Prioridade de alvo", soloassist.auto.FightTargets.MODE_NAMES, 0,
                    "Maior ameaca: dano que o inimigo pode causar, distancia, se esta vindo ate voce e se acabou de te acertar. "
                            + "Tipo: usa a escolha abaixo.");
            pick("aimTypeFirst", "Tipo primeiro", new String[] {"Chefes", "Atiradores (lancaram projeteis)", "Mais rapidos", "Mais fortes (vida maxima)"},
                    Config.TYPE_BOSS, null);
            check("summonFocus", "Invocacoes focam o alvo travado", null);
            keyHint(Keys.AIM_TOGGLE, Keys.SILENT_AIM, Keys.TARGET_LOCK, Keys.TARGET_CYCLE, Keys.PRIORITY_CYCLE);
            resetButton();
            endPage();
        }

        private void buildCombatAttack() {
            subPage(1);
            hint("Tudo nesta subaba precisa da chave geral da Automacao. Os ataques passam pelo caminho normal do jogo: "
                    + "respeitam recarga, velocidade de ataque, mana e municao.");
            header("Triggerbot");
            check("fightTrigger", "Atacar quando o cursor estiver sobre um inimigo",
                    "So ataca se o cursor estiver dentro da caixa do inimigo, ele estiver ao alcance da arma e houver linha de tiro.");
            check("triggerNeedKey", "... so com a mira ativa", null);
            slider("triggerDelayMs", "Atraso extra", 0, 500, " ms");
            header("Seguranca");
            check("avoidNpcFire", "Nao atacar com NPC ou animal na frente",
                    "Ataques automaticos (triggerbot, kill aura, auto combate, ataque com a tecla de mirar e a escolha de alvo do aimbot) "
                            + "esperam quando um morador, viajante ou animal esta entre voce e o alvo. "
                            + "No auto combate o personagem da um passo para o lado para liberar a linha. Invocacoes, mascotes e montarias nao contam.");
            header("Kill aura");
            check("fightAura", "Atacar sozinho inimigos ao alcance da arma",
                    "Escolhe o alvo pela prioridade abaixo e mira nele (mira silenciosa). Seu clique tem prioridade.");
            check("auraNeedKey", "... so com a mira ativa", null);
            slider("auraRange", "Alcance (0 = alcance da arma)", 0, 800, " px");
            pick("auraPriority", "Prioridade da aura", soloassist.auto.FightTargets.MODE_NAMES, 0, null);
            header("Auto combate");
            check("fightAuto", "Combate automatico (anda, ataca e troca de alvo)",
                    "Vai ate o inimigo, ataca, mantem distancia com arma a distancia e troca de alvo. Para ao mexer no teclado "
                            + "ou mouse por um instante (seu movimento sempre vence). A distancia e contada sempre a partir de voce: "
                            + "nao ha ponto fixo nem volta ao lugar onde foi ligado.");
            slider("autoCombatTiles", "Distancia para notar inimigos", 3, 40, " blocos");
            check("showAutoRange", "Mostrar o alcance do auto combate",
                    "Circulo em volta de voce com a distancia em que o auto combate nota inimigos (conta a borda do inimigo). "
                            + "So aparece com o auto combate ligado.");
            check("autoSwitchTarget", "Trocar para um alvo bem melhor no meio da luta", null);
            header("Arma");
            check("autoBestWeapon", "Auto weapon: arma por alcance (curto, medio, longo)", null);
            check("fightWeaponContext", "... com chefe por perto, a arma de maior DPS", null);
            slider("weaponShortPx", "Alcance curto ate", 30, 300, " px");
            slider("weaponMediumPx", "Alcance medio ate", 70, 700, " px");
            check("aimAutoAttack", "Atacar enquanto a tecla de mirar esta segurada", "Tem prioridade sobre aura e auto combate.");
            pick("reactionMode", "Tempo de reacao", new String[] {"Instantaneo", "Humanizado"}, Config.REACT_INSTANT, null);
            keyHint(Keys.TRIGGER, Keys.AURA, Keys.AUTO_COMBAT, Keys.AUTO_WEAPON, Keys.BEST_WEAPON);
            resetButton();
            endPage();
        }

        private void buildCombatMovement() {
            subPage(2);
            hint("Movimento simulado por teclas (nunca teleporte). Suas teclas de movimento sempre vencem.");
            header("Auto dodge");
            check("autoEvade", "Esquivar de projeteis inimigos", null);
            check("dodgeAreas", "... sair de areas de dano e de ataques de chefe previstos", null);
            check("dodgeMelee", "... sair do caminho de inimigos avancando", null);
            slider("dodgeLookMs", "Olhar a frente", 200, 1500, " ms");
            check("showMoveIntent", "Mostrar para onde o movimento automatico esta indo",
                    "Seta das teclas seguradas, rota, ponto de destino e o motivo (auto combate, kite, esquiva, fuga, modos autonomos), "
                            + "mais o raio do auto combate.");
            header("Auto kite");
            check("fightKite", "Manter distancia com arma a distancia",
                    "Abaixo do minimo recua; no auto combate tambem se aproxima acima do maximo.");
            slider("kiteMinTiles", "Distancia minima", 1, 10, " blocos");
            slider("kiteMaxTiles", "Distancia maxima", 2, 16, " blocos");
            check("kiteStrafe", "Andar de lado dentro da faixa", null);
            keyHint(Keys.DODGE, Keys.KITE);
            resetButton();
            endPage();
        }

        private void buildCombatDefense() {
            subPage(3);
            header("Auto escape");
            check("fightEscape", "Fugir de situacoes perigosas",
                    "Com vida baixa ou perigo alto, corre para longe dos inimigos e projeteis (sem entrar em parede). "
                            + "As pocoes e a reacao de emergencia continuam agindo.");
            percent("escapeHealth", "Vida abaixo de", 5, 80);
            slider("escapeDanger", "ou perigo acima de", 10, 100, "");
            slider("escapeTiles", "Correr ate", 3, 20, " blocos");
            header("Auto heal");
            check("autoPotion", "Beber pocao de vida", null);
            percent("potionHealth", "Vida abaixo de", 5, 90);
            check("healPredict", "Prever dano a caminho", "Bebe antes se os projeteis e ataques a caminho levariam a vida abaixo do limite.");
            check("autoMana", "Beber pocao de mana", null);
            percent("manaThreshold", "Mana abaixo de", 5, 90);
            header("Auto buff");
            check("autoBuffPotions", "Pocoes de efeito em combate",
                    "O jogo bebe TODAS as pocoes de efeito pendentes de uma vez; nao da para escolher uma.");
            check("buffBossOnly", "... so com um chefe por perto", null);
            slider("buffMinEnemies", "... com pelo menos", 1, 10, " inimigos");
            header("Emergencia");
            check("defEmergency", "Habilidade do conjunto / acessorio com vida baixa", null);
            percent("defEmergencyHealth", "Vida abaixo de", 5, 80);
            keyHint(Keys.ESCAPE, Keys.AUTO_HEAL, Keys.AUTO_BUFF);
            resetButton();
            endPage();
        }

        private void buildCombatVisuals() {
            subPage(4);
            hint("Independe da chave do ESP geral.");
            header("Projectile ESP");
            check("espProjectiles", "Projeteis inimigos vindo em sua direcao", null);
            check("projTrajectory", "Linha da trajetoria (ate o fim do alcance)", null);
            check("projImpact", "Marcar onde vao passar mais perto de voce", null);
            header("Danger zone ESP");
            check("espGroundAreas", "Areas de dano ativas", null);
            check("dangerTelegraphs", "Ataques previstos (chefes, investidas)", null);
            header("Combat ESP");
            check("combatEsp", "Dados ao lado dos inimigos", null);
            check("showMoveIntent", "Destino do movimento automatico", null);
            check("cespHp", "Vida", null);
            check("cespDist", "Distancia", null);
            check("cespArmor", "Armadura e resistencia", null);
            check("cespThreat", "Ameaca", null);
            slider("combatEspCount", "Inimigos com dados", 1, 20, "");
            keyHint(Keys.PROJ_ESP, Keys.DANGER_ESP, Keys.COMBAT_ESP);
            resetButton();
            endPage();
        }

        private void buildCombatBosses() {
            subPage(5);
            header("Boss assist");
            check("bossAssist", "Reconhecer fases e ataques de chefes",
                    "Fase pela vida e pelo estado do chefe; ataques conhecidos viram avisos no chao e alimentam a esquiva.");
            check("bossAnnounce", "Anunciar fase nova e ataque no chat", null);
            check("bossFocus", "Aura e auto combate preferem o chefe", null);
            check("bossHud", "Fase e proximo ataque no painel de luta", null);
            check("bossPanel", "Painel de luta (vida do chefe, DPS, tempo para matar)", null);
            keyHint(Keys.BOSS_ASSIST);
            resetButton();
            endPage();
        }

        private void tooltips() {
            String tip = null;
            for (int i = 0; tip == null && i < bools.size(); i++) {
                Bool b = bools.get(i);
                if (b.tip != null && b.page == shown && b.box.isHovering()) tip = b.tip;
            }
            for (int i = 0; tip == null && i < picks.size(); i++) {
                Pick p = picks.get(i);
                if (p.tip != null && p.page == shown && p.dd.isHovering()) tip = p.tip;
            }
            for (int i = 0; tip == null && i < tips.size(); i++) {
                Tip t = tips.get(i);
                if (t.page == shown && t.b.isHovering()) tip = t.tip;
            }
            if (tip != null) GameTooltipManager.addTooltip(new StringTooltips(tip, TIP_W), TooltipLocation.FORM_FOCUS);
        }

        /** Called each time the menu is shown: refresh every control from Config. */
        void onOpened() {
            capture = null;
            Keys.capturing = false;
            sync();
            refreshKeys();
        }

        @Override
        public void draw(TickManager tickManager, PlayerMob perspective, Rectangle renderBox) {
            try {
                // something else (close, world exit) ended the capture
                if (capture != null && !Keys.capturing) { capture = null; refreshKeys(); }
                sync();
                if (dirty && System.currentTimeMillis() - dirtyAt > 700) {
                    boolean grabbed = false;
                    for (int i = 0; !grabbed && i < nums.size(); i++) grabbed = nums.get(i).s.isGrabbed();
                    if (!grabbed) flush();
                }
            } catch (Throwable t) { Hooks.report(SLOT, "menu draw", t); }
            super.draw(tickManager, perspective, renderBox);
            try {
                tooltips();
            } catch (Throwable t) { Hooks.report(SLOT, "menu dica", t); }
        }

        @Override
        public void handleInputEvent(InputEvent event, TickManager tickManager, PlayerMob perspective) {
            try {
                // Esc must be consumed here: form input runs before the game's own Esc chain (pause menu).
                if (!isHidden() && !Keys.capturing && event.state && event.getID() == InputID.KEY_ESCAPE) {
                    event.use();
                    Menu.close();
                    Config.save();
                    return;
                }
                if (!isHidden() && Keys.capturing && capture != null) {
                    int id = event.getID();
                    if (event.isKeyboardEvent()) {
                        // bind on release, like the vanilla controls menu: the key is up again when hotkeys resume
                        if (!event.state) finishCapture(id);
                        event.use();
                        return;
                    }
                    if (event.isCharacterEvent()) {
                        event.use();
                        return;
                    }
                    if (event.isMouseClickEvent()) {
                        if (id == InputID.LEFT_CLICK) {
                            if (event.state) {
                                endCapture();
                                event.use();
                                return;
                            }
                        } else {
                            if (!event.state) finishCapture(id);
                            event.use();
                            return;
                        }
                    }
                }
            } catch (Throwable t) { Hooks.report(SLOT, "menu input", t); }
            super.handleInputEvent(event, tickManager, perspective);
        }

        private void finishCapture(int key) {
            Keys.Bind b = capture;
            capture = null;
            try {
                if (b != null) Keys.rebind(b, key);
            } finally {
                Keys.capturing = false;
                refreshKeys();
            }
        }
    }
}
