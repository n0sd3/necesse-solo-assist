package soloassist.util;

/** Plain-Java tests (no framework): run with ./test.sh. Exit code 1 on any failure. */
public final class FightMathTest {
    private static int failed, run;

    private static void check(String name, boolean ok) {
        run++;
        if (!ok) { failed++; System.out.println("FALHOU: " + name); }
    }

    private static boolean near(double a, double b, double eps) { return Math.abs(a - b) <= eps; }

    public static void main(String[] a) {
        check("angulo igual", near(FightMath.angleDiffDeg(10, 10), 0, 1e-9));
        check("npc no meio da linha", FightMath.segmentHitsRect(0, 0, 100, 0, 40, -5, 10, 10));
        check("npc ao lado da linha", !FightMath.segmentHitsRect(0, 0, 100, 0, 40, 10, 10, 10));
        check("npc depois do alvo", !FightMath.segmentHitsRect(0, 0, 100, 0, 120, -5, 10, 10));
        check("linha diagonal cruza", FightMath.segmentHitsRect(0, 0, 100, 100, 45, 45, 10, 10));
        check("linha vertical", FightMath.segmentHitsRect(5, -50, 5, 50, 0, 0, 10, 10));
        check("angulo volta", near(FightMath.angleDiffDeg(350, 10), 20, 1e-9));
        check("angulo negativo", near(FightMath.angleDiffDeg(-170, 170), 20, 1e-9));
        check("angulo oposto", near(FightMath.angleDiffDeg(0, 180), 180, 1e-9));

        check("cone dentro", FightMath.inCone(0, 0, 100, 0, 100, 30, 20));     // ~16.7 deg
        check("cone fora", !FightMath.inCone(0, 0, 100, 0, 100, 50, 20));      // ~26.6 deg
        check("cone atras", !FightMath.inCone(0, 0, 100, 0, -100, 0, 90));
        check("cone 180 tudo", FightMath.inCone(0, 0, 100, 0, -100, 0, 180));
        check("cone origem deslocada", FightMath.inCone(50, 50, 150, 50, 200, 60, 10));
        check("cone direcao nula", FightMath.inCone(0, 0, 0, 0, 5, 5, 5));

        check("suavizar 0 encaixa", FightMath.smoothAlpha(0, 0.016) == 1.0);
        check("suavizar dt 0 parado", FightMath.smoothAlpha(40, 0) == 0.0);
        check("suavizar 1 quadro", near(FightMath.smoothAlpha(40, 1 / 60.0), 0.6, 1e-9));
        double two = FightMath.smoothStep(FightMath.smoothStep(0, 100, 50, 1 / 120.0), 100, 50, 1 / 120.0);
        check("suavizar independe do fps", near(two, FightMath.smoothStep(0, 100, 50, 1 / 60.0), 1e-9));
        check("suavizar nao passa", FightMath.smoothStep(0, 100, 95, 10) <= 100);

        check("score primario vence", FightMath.score(0, 9e7) < FightMath.score(1, 0));
        check("score desempate", FightMath.score(1, 5) < FightMath.score(1, 6));
        check("score desempate limitado", FightMath.score(0, 1e12) < FightMath.score(1, 0));
        check("score negativo", FightMath.score(-5, 0) < FightMath.score(-4, 0));
        check("vida fracao primeiro", FightMath.healthRank(500, 1000) < FightMath.healthRank(60, 100));
        check("vida absoluta depois", FightMath.healthRank(50, 100) < FightMath.healthRank(500, 1000));

        float far = FightMath.threat(0.1, 2000, 100, 800, 0, false);
        float close = FightMath.threat(0.1, 50, 100, 800, 0, false);
        check("ameaca perto maior", close > far);
        check("ameaca aproximando maior", FightMath.threat(0.1, 300, 100, 800, 1, false) > FightMath.threat(0.1, 300, 100, 800, -1, false));
        check("ameaca acerto recente", FightMath.threat(0.1, 300, 100, 800, 0, true) > FightMath.threat(0.1, 300, 100, 800, 0, false));
        check("ameaca dano maior", FightMath.threat(0.3, 300, 100, 800, 0, false) > FightMath.threat(0.05, 300, 100, 800, 0, false));
        float max = FightMath.threat(10, 0, 100, 800, 5, true);
        check("ameaca limite", max <= 1f && max > 0.99f && FightMath.threat(0, 5000, 100, 800, -1, false) == 0f);

        check("aproximacao tempo", near(FightMath.closestTime(-100, 10, 50, 0), 2.0, 1e-9));
        check("aproximacao distancia", near(FightMath.distSqAt(-100, 10, 50, 0, 2.0), 100, 1e-9));
        check("aproximacao afastando", FightMath.closestTime(100, 0, 50, 0) == 0);
        check("aproximacao parado", FightMath.closestTime(100, 0, 0, 0) == 0);
        check("velocidade fechando", near(FightMath.closingSpeed(100, 0, -30, 5), 30, 1e-9));
        check("clamp01 NaN", FightMath.clamp01(Double.NaN) == 0);

        System.out.println(run + " testes, " + failed + " falhas");
        if (failed > 0) System.exit(1);
    }
}
