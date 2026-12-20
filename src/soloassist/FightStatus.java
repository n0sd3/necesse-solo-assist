package soloassist;

import necesse.entity.mobs.Mob;
import soloassist.auto.FightBosses;
import soloassist.auto.FightCore;
import soloassist.auto.FightTargets;
import soloassist.auto.FightThreats;

/**
 * Working indicators of the Combate category: one live line per menu sub-page, and the entries the InfoPanel "Ativo"
 * list shows. Strings only, built on demand (menu: 4 Hz; info panel: its own rebuild interval).
 */
public final class FightStatus {
    private FightStatus() {}

    private static String onOff(String name, boolean on, String state) {
        if (!on) return name + ": off";
        return state == null ? name + ": on" : name + ": " + state;
    }

    private static String needMaster() { return Config.automation ? "" : "  (automacao geral DESLIGADA)"; }

    public static String subPage(int sub) {
        switch (sub) {
            case 0: {
                String aim = !Config.aimAssist ? "off" : Keys.aimHeld() ? "mirando" : "aguardando tecla";
                String lock = AimAssist.lockedMob() != null ? "travado em " + AimAssist.lockedMob().getDisplayName() : "sem trava";
                return "Aimbot: " + aim + " | " + (Config.aimSilent ? "silenciosa" : "suave " + Config.aimSmooth + "%")
                        + " | " + lock + " | prioridade: " + FightTargets.MODE_NAMES[Config.aimPriority];
            }
            case 1:
                return onOff("Trigger", Config.fightTrigger, FightCore.state(FightCore.F_TRIGGER)) + " | "
                        + onOff("Aura", Config.fightAura, FightCore.state(FightCore.F_AURA)) + " | "
                        + onOff("Auto", Config.fightAuto, FightCore.state(FightCore.F_AUTO)) + needMaster();
            case 2: {
                FightThreats.Threat t = FightThreats.mostUrgent();
                String dodge = t == null ? "nada vindo" : "ameaca em " + String.format("%.1f", Math.max(0f, t.tHit)) + " s";
                return onOff("Dodge", Config.autoEvade, dodge) + " | " + onOff("Kite", Config.fightKite, FightCore.state(FightCore.F_KITE))
                        + needMaster();
            }
            case 3:
                return onOff("Escape", Config.fightEscape, FightCore.escaping() ? "FUGINDO" : FightCore.state(FightCore.F_ESCAPE))
                        + " | perigo " + FightThreats.danger() + " | dano a caminho " + FightThreats.incomingDamage(1f) + needMaster();
            case 4:
                return "Projeteis: " + (Config.espProjectiles ? "on" : "off") + " | Perigo: " + (Config.espGroundAreas ? "on" : "off")
                        + " | Dados: " + (Config.combatEsp ? "on" : "off") + " | ameacas vistas: " + FightThreats.count();
            case 5: {
                if (!Config.bossAssist) return "Boss assist: off";
                Mob b = FightBosses.boss();
                if (b == null) return "Boss assist: nenhum chefe por perto";
                String hint = FightBosses.attackHint();
                return b.getDisplayName() + " | " + FightBosses.phaseName() + (hint == null ? "" : " | " + hint);
            }
            default: return "";
        }
    }

    /** Sub-entries for InfoPanel's "Ativo" list (indented, only what is on). */
    public static void activeEntries(java.util.List<String> out) {
        if (Config.fightTrigger) out.add("  triggerbot" + note(FightCore.state(FightCore.F_TRIGGER)));
        if (Config.fightAura) out.add("  kill aura" + note(FightCore.state(FightCore.F_AURA)));
        if (Config.fightAuto) out.add("  auto combate" + note(FightCore.state(FightCore.F_AUTO)));
        if (Config.fightKite) out.add("  kite" + note(FightCore.state(FightCore.F_KITE)));
        if (Config.fightEscape) out.add("  fuga" + note(FightCore.escaping() ? "FUGINDO" : null));
        if (Config.bossAssist && FightBosses.boss() != null) out.add("  chefe: " + FightBosses.phaseName());
    }

    private static String note(String s) { return s == null ? "" : " - " + s; }
}
