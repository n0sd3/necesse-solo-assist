package soloassist.util;

/**
 * Small pure helpers shared by several modules. No game classes: everything here is covered by test/ and runs
 * without Necesse.jar.
 */
public final class Num {
    private Num() {}

    /** Two ints in one long (x high, y low): the format the attack-point hook returns. */
    public static long pack(int x, int y) { return ((long) x << 32) | (y & 0xffffffffL); }
    public static int unpackX(long p) { return (int) (p >> 32); }
    public static int unpackY(long p) { return (int) p; }

    public static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    /** Like {@link #clamp(int, int, int)}; NaN becomes lo so a corrupt setting can never propagate. */
    public static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * True when event time t is known and is at most maxAge before now. Long.MIN_VALUE means "never" and is checked
     * first, because now - Long.MIN_VALUE overflows to a negative number and would read as "just happened".
     */
    public static boolean within(long now, long t, long maxAge) {
        if (t == Long.MIN_VALUE) return false;
        long since = now - t;
        return since >= 0 && since <= maxAge;
    }
}
