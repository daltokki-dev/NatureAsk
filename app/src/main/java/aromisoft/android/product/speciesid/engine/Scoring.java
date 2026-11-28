package aromisoft.android.product.speciesid.engine;

/** 점수 계산 공용 함수. poc/natureask_core.py 와 같은 식이어야 한다. */
public final class Scoring {
    private Scoring() {}

    /**
     * v06: 여러 부분 임베딩(각각 길이 1)의 평균을 다시 길이 1로 맞춘다. 하나면 그대로 돌려준다.
     * poc/natureask_core.py 의 mean_normalized() 와 같다.
     */
    public static float[] meanNormalized(float[][] embs) {
        if (embs.length == 1) return embs[0];
        int d = embs[0].length;
        double[] acc = new double[d];
        for (float[] e : embs) for (int i = 0; i < d; i++) acc[i] += e[i];
        double n = 0;
        for (double v : acc) n += v * v;
        n = Math.sqrt(n);
        float[] out = new float[d];
        for (int i = 0; i < d; i++) out[i] = (float) (n > 0 ? acc[i] / n : acc[i]);
        return out;
    }

    /** softmax(x / T). 큰 값 빼기로 넘침을 막는다. */
    public static double[] softmax(double[] x, double temperature) {
        double[] out = new double[x.length];
        if (x.length == 0) return out;
        double max = Double.NEGATIVE_INFINITY;
        for (double v : x) max = Math.max(max, v / temperature);
        double sum = 0;
        for (int i = 0; i < x.length; i++) {
            out[i] = Math.exp(x[i] / temperature - max);
            sum += out[i];
        }
        for (int i = 0; i < x.length; i++) out[i] /= sum;
        return out;
    }

    /**
     * 인수인계서 5장의 보정식.
     *   score(s) = sim(s) / T + β · log P(s | cell, month)
     * logPrior 가 NaN 이면(보정 없음) 첫 항만 쓴다. 바닥값(priorFloor)보다 낮은 로그 확률은
     * 바닥값으로 올린다. 기록이 없다는 이유만으로 후보가 사라지지 않게 하기 위해서다.
     */
    public static double score(double sim, double logPrior, ScoringConfig c) {
        double s = sim / c.temperature;
        if (!Double.isNaN(logPrior)) s += c.beta * Math.max(logPrior, c.priorFloor);
        return s;
    }
}
