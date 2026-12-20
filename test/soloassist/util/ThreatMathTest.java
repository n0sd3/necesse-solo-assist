package soloassist.util;

/** Plain-Java tests (no framework): run with ./test.sh. Exit code 1 on any failure. */
public final class ThreatMathTest {
    private static int failed, run;

    private static void check(String name, boolean ok) {
        run++;
        if (!ok) { failed++; System.out.println("FALHOU: " + name); }
    }

    private static boolean near(float a, float b) { return Math.abs(a - b) < 1e-3f; }

    public static void main(String[] a) {
        check("vindo direto", near(ThreatMath.closestTime(0, 0, 100, 0, 200, 0), 2f));
        check("afastando", ThreatMath.closestTime(0, 0, -100, 0, 200, 0) < 0f);
        check("parado", ThreatMath.closestTime(0, 0, 0, 0, 200, 0) == 0f);
        check("passa ao lado", near(ThreatMath.distAt(0, 0, 100, 0, 200, 30, ThreatMath.closestTime(0, 0, 100, 0, 200, 30)), 30f));
        check("acerto em cheio", near(ThreatMath.distAt(0, 0, 100, 0, 200, 0, 2f), 0f));

        check("contato ja", ThreatMath.contactTime(10, 20, 50) == 0f);
        check("contato tempo", near(ThreatMath.contactTime(120, 20, 50), 2f));
        check("nao fecha", ThreatMath.contactTime(120, 20, 0) < 0f);

        check("saida x", near(ThreatMath.exitX(0, 0, 3, 4), 0.6f) && near(ThreatMath.exitY(0, 0, 3, 4), 0.8f));
        check("saida no centro", near(ThreatMath.exitX(5, 5, 5, 5), 1f) && near(ThreatMath.exitY(5, 5, 5, 5), 0f));
        check("quant", ThreatMath.quant(0.9f) == 1 && ThreatMath.quant(-0.5f) == -1 && ThreatMath.quant(0.2f) == 0);

        check("perigo zero", ThreatMath.danger(0, 100, 100, 0, 0) == 0);
        check("perigo letal", ThreatMath.danger(150, 100, 200, 1, 0) >= 90);
        check("perigo limitado", ThreatMath.danger(10000, 1, 100, 50, 50) == 100);
        check("perigo cresce", ThreatMath.danger(40, 100, 100, 2, 1) > ThreatMath.danger(10, 100, 100, 1, 0));
        check("perigo sem vida max", ThreatMath.danger(10, 0, 0, 1, 1) == 0);

        System.out.println(run + " testes, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
