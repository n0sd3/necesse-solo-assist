package soloassist.auto;

import java.util.concurrent.ThreadLocalRandom;
import soloassist.Config;

/**
 * Reaction time of the automations (attack, movement towards a target, dodging): instant = as soon as the game
 * allows, humanized = a random time in the range of a person's reaction.
 */
public final class Reaction {
    private Reaction() {}

    public static boolean instant() { return Config.reactionMode == Config.REACT_INSTANT; }

    /** Wait before the first attack / first step at a newly seen target. */
    public static int attackMs() {
        return instant() ? 0 : ThreadLocalRandom.current().nextInt(150, 301);
    }

    /** Wait before dodging a threat that just appeared (a bit faster: it is a reflex to something coming at you). */
    public static int dodgeMs() {
        return instant() ? 0 : ThreadLocalRandom.current().nextInt(110, 231);
    }

    /** Ticks (50 ms) between looks for a new target. */
    public static int scanTicks() { return instant() ? 1 : 4; }
}
