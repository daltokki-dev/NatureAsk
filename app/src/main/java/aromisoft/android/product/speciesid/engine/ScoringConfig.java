package aromisoft.android.product.speciesid.engine;

import org.json.JSONObject;

/**
 * 점수·기준값 설정. 팩 매니페스트의 scoring / thresholds / ood 에서 읽는다.
 * 기준값은 분류군·지역마다 다를 수 있어 팩에 둔다(인수인계서 5장 '지켜야 할 조건').
 * tuned=false 인 팩의 값은 자리표시 값이다. 0단계 PoC 결과로 바꾼다.
 */
public final class ScoringConfig {
    public final int topK;
    public final double temperature;
    public final double coarseTemperature;   // 대분류 softmax 온도(종 온도와 따로 정한다)
    public final double beta;
    public final double priorFloor;
    public final double thSpecies;
    public final double thGenus;
    public final double thFamily;
    public final double oodMinTopSim;
    public final double coarseMinProb;
    public final boolean tuned;
    /** v06: 판별 때 사진을 몇 부분으로 잘라 볼지. 1 = 가운데, 3 = 가운데 + 긴 축 양 끝(평균). */
    public final int crops;
    /** v07 사진 직접 비교(RefIndex). knnK = 0 이면 끔. */
    public int knnK = 0;
    public double knnLambda = 0;
    public double knnBase = 0;
    /**
     * v08 두 후보 답: 종까지 못 답했을 때 1·2위 확률 합이 pairMin 이상이고 2위가 pairSecondMin 이상이면
     * 'A 또는 B'로 답한다(PairAnswer). 팩 thresholds.pair / thresholds.pair_second 로 바꿀 수 있다.
     */
    public double pairMin = 0.80;
    public double pairSecondMin = 0.10;

    public ScoringConfig(int topK, double temperature, double coarseTemperature, double beta, double priorFloor,
                         double thSpecies, double thGenus, double thFamily,
                         double oodMinTopSim, double coarseMinProb, boolean tuned) {
        this(topK, temperature, coarseTemperature, beta, priorFloor, thSpecies, thGenus, thFamily,
                oodMinTopSim, coarseMinProb, tuned, 1);
    }

    public ScoringConfig(int topK, double temperature, double coarseTemperature, double beta, double priorFloor,
                         double thSpecies, double thGenus, double thFamily,
                         double oodMinTopSim, double coarseMinProb, boolean tuned, int crops) {
        this.topK = topK;
        this.temperature = temperature;
        this.coarseTemperature = coarseTemperature;
        this.beta = beta;
        this.priorFloor = priorFloor;
        this.thSpecies = thSpecies;
        this.thGenus = thGenus;
        this.thFamily = thFamily;
        this.oodMinTopSim = oodMinTopSim;
        this.coarseMinProb = coarseMinProb;
        this.tuned = tuned;
        this.crops = crops == 3 ? 3 : 1;
    }

    public static ScoringConfig fromManifest(JSONObject m) {
        JSONObject s = m.optJSONObject("scoring");
        JSONObject t = m.optJSONObject("thresholds");
        JSONObject o = m.optJSONObject("ood");
        if (s == null) s = new JSONObject();
        if (t == null) t = new JSONObject();
        if (o == null) o = new JSONObject();
        ScoringConfig c = new ScoringConfig(
                s.optInt("top_k", 25),
                s.optDouble("temperature", 0.03),
                s.optDouble("coarse_temperature", 0.03),
                s.optDouble("beta", 0.5),
                s.optDouble("prior_floor", -12.0),
                t.optDouble("species", 0.85),
                t.optDouble("genus", 0.60),
                t.optDouble("family", 0.50),
                o.optDouble("min_top_sim", 0.0),
                o.optDouble("coarse_min_prob", 0.7),
                m.optBoolean("tuned", false),
                s.optInt("crops", 1));
        c.pairMin = t.optDouble("pair", c.pairMin);
        c.pairSecondMin = t.optDouble("pair_second", c.pairSecondMin);
        JSONObject kn = s.optJSONObject("knn");
        if (kn != null) {
            c.knnK = Math.max(0, kn.optInt("k", 0));
            c.knnLambda = kn.optDouble("lambda", 0);
            c.knnBase = kn.optDouble("base", 0);
        }
        return c;
    }
}
