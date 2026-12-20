package soloassist.util;

/** The 8 movement directions of the keyboard (y grows downwards, like level pixels). Pure math, unit tested. */
public final class Dir8 {
    private Dir8() {}

    /** Index 0 = east, then clockwise on screen: SE, S, SW, W, NW, N, NE. */
    public static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    public static final int[] DY = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final float INV_SQRT2 = 0.70710678f;

    /** Nearest of the 8 directions to a vector, -1 for a (near) zero vector. */
    public static int of(float fx, float fy) {
        if (fx * fx + fy * fy < 1e-6f) return -1;
        double a = Math.atan2(fy, fx);
        int i = (int) Math.round(a / (Math.PI / 4));
        return ((i % 8) + 8) % 8;
    }

    /** Direction i turned by k eighths (positive = clockwise on screen). */
    public static int rot(int i, int k) {
        return (((i + k) % 8) + 8) % 8;
    }

    /** Unit x of direction i. */
    public static float ux(int i) { return DX[i] * (DX[i] != 0 && DY[i] != 0 ? INV_SQRT2 : 1f); }

    /** Unit y of direction i. */
    public static float uy(int i) { return DY[i] * (DX[i] != 0 && DY[i] != 0 ? INV_SQRT2 : 1f); }

    /** Cosine between direction i and a vector (0 for a zero vector). */
    public static float cos(int i, float fx, float fy) {
        float len = (float) Math.sqrt(fx * fx + fy * fy);
        if (len < 1e-6f) return 0f;
        return (ux(i) * fx + uy(i) * fy) / len;
    }
}
