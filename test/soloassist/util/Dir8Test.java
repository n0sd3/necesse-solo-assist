package soloassist.util;

/** Plain-Java tests (no framework): run with ./test.sh. Exit code 1 on any failure. */
public final class Dir8Test {
    private static int failed, run;

    private static void check(String name, boolean ok) {
        run++;
        if (!ok) { failed++; System.out.println("FALHOU: " + name); }
    }

    public static void main(String[] a) {
        check("leste", Dir8.of(5f, 0f) == 0);
        check("sul (y para baixo)", Dir8.of(0f, 3f) == 2);
        check("oeste", Dir8.of(-1f, 0.1f) == 4);
        check("norte", Dir8.of(0f, -2f) == 6);
        check("nordeste", Dir8.of(1f, -1f) == 7);
        check("sudoeste", Dir8.of(-1f, 1f) == 3);
        check("zero", Dir8.of(0f, 0f) == -1);
        check("oeste por baixo do eixo", Dir8.of(-1f, -0.1f) == 4);
        for (int i = 0; i < 8; i++) {
            check("ida e volta " + i, Dir8.of(Dir8.DX[i], Dir8.DY[i]) == i);
            check("unitario " + i, Math.abs(Dir8.ux(i) * Dir8.ux(i) + Dir8.uy(i) * Dir8.uy(i) - 1f) < 1e-4f);
            check("cos consigo " + i, Math.abs(Dir8.cos(i, Dir8.DX[i], Dir8.DY[i]) - 1f) < 1e-4f);
            check("oposto " + i, Math.abs(Dir8.cos(Dir8.rot(i, 4), Dir8.DX[i], Dir8.DY[i]) + 1f) < 1e-4f);
            check("perpendicular " + i, Math.abs(Dir8.cos(Dir8.rot(i, 2), Dir8.DX[i], Dir8.DY[i])) < 1e-4f);
        }
        check("rot negativo", Dir8.rot(0, -1) == 7);
        check("rot volta", Dir8.rot(7, 9) == 0);
        check("cos vetor zero", Dir8.cos(0, 0f, 0f) == 0f);
        System.out.println("Dir8Test: " + (run - failed) + "/" + run + " ok");
        if (failed > 0) System.exit(1);
    }
}
