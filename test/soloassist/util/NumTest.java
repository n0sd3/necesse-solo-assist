package soloassist.util;

/** Plain-Java tests (no framework): run with ./test.sh. Exit code 1 on any failure. */
public final class NumTest {
    private static int failed, run;

    private static void check(String name, boolean ok) {
        run++;
        if (!ok) { failed++; System.out.println("FALHOU: " + name); }
    }

    public static void main(String[] a) {
        int[][] pts = { {0, 0}, {1, -1}, {-1, 1}, {Integer.MAX_VALUE, Integer.MIN_VALUE}, {Integer.MIN_VALUE, Integer.MAX_VALUE}, {12345, -678} };
        for (int[] p : pts) {
            long k = Num.pack(p[0], p[1]);
            check("pack/unpack " + p[0] + "," + p[1], Num.unpackX(k) == p[0] && Num.unpackY(k) == p[1]);
        }
        check("pack igual ao formato do Bridge", Num.pack(3, -4) == (((long) 3 << 32) | (-4 & 0xffffffffL)));

        check("clamp int dentro", Num.clamp(5, 0, 10) == 5);
        check("clamp int abaixo", Num.clamp(-5, 0, 10) == 0);
        check("clamp int acima", Num.clamp(50, 0, 10) == 10);
        check("clamp float NaN", Num.clamp(Float.NaN, 0.1f, 0.9f) == 0.1f);
        check("clamp float acima", Num.clamp(2f, 0.1f, 0.9f) == 0.9f);
        check("clamp float infinito", Num.clamp(Float.NEGATIVE_INFINITY, 0.1f, 0.9f) == 0.1f);

        check("within nunca", !Num.within(1000L, Long.MIN_VALUE, 5000L));
        check("within nunca com now 0", !Num.within(0L, Long.MIN_VALUE, 5000L));
        check("within recente", Num.within(1000L, 800L, 5000L));
        check("within limite", Num.within(6000L, 1000L, 5000L));
        check("within antigo", !Num.within(7000L, 1000L, 5000L));
        check("within futuro", !Num.within(1000L, 2000L, 5000L));

        System.out.println(run + " testes, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
