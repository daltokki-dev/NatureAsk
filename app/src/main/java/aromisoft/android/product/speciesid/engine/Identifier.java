package aromisoft.android.product.speciesid.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 판별 엔진의 계산 부분(인수인계서 5장 3~7단계). Android 에 의존하지 않는다.
 *
 * 사진 임베딩(ImageEncoder 결과)과 격자 칸·월을 받아
 *   대분류 → 이름표 비교(상위 K) → 지역·월 보정 → softmax → 계층 판단
 * 순서로 IdResult 를 만든다.
 *
 * poc/natureask_core.py 의 identify() 와 한 줄씩 대응한다. 둘 중 하나를 고치면
 * 다른 쪽도 고치고 ParityTest(app/src/test) 를 다시 돌린다.
 */
public final class Identifier {
    private final NameTable table;
    private final List<Species> species;
    private final PriorTable prior;       // null 가능
    private final CoarseTable coarse;     // null 가능
    private final ScoringConfig cfg;
    private final RefIndex refs;          // v07 사진 직접 비교, null 가능

    public Identifier(NameTable table, List<Species> species, PriorTable prior, CoarseTable coarse,
                      ScoringConfig cfg) {
        this(table, species, prior, coarse, cfg, null);
    }

    public Identifier(NameTable table, List<Species> species, PriorTable prior, CoarseTable coarse,
                      ScoringConfig cfg, RefIndex refs) {
        if (table.n != species.size()) {
            throw new IllegalArgumentException("이름표 행 수와 종 수가 다르다: " + table.n + " / " + species.size());
        }
        if (prior != null && prior.n != table.n) {
            throw new IllegalArgumentException("확률표 종 수가 다르다: " + prior.n + " / " + table.n);
        }
        this.table = table;
        this.species = species;
        this.prior = prior;
        this.coarse = coarse;
        this.cfg = cfg;
        this.refs = refs;
    }

    public boolean hasRefIndex() {
        return refs != null && cfg.knnK > 0;
    }

    public Species species(int row) {
        return species.get(row);
    }

    public int speciesCount() {
        return species.size();
    }

    public PriorTable prior() {
        return prior;
    }

    public ScoringConfig config() {
        return cfg;
    }

    /**
     * @param emb    길이 1 사진 임베딩
     * @param lat    위도(모르면 NaN). 격자 칸 번호를 구하는 데만 쓰고 저장하지 않는다.
     * @param lon    경도(모르면 NaN)
     * @param month1 1~12, 모르면 0
     */
    public IdResult identify(float[] emb, double lat, double lon, int month1) {
        return identify(emb, lat, lon, month1, null);
    }

    /** @param mine photos this phone already confirmed (learning loop), null = none */
    public IdResult identify(float[] emb, double lat, double lon, int month1, PersonalMemory mine) {
        int cell = prior == null ? -1 : prior.cellIndex(lat, lon);
        return identifyCell(emb, cell, month1, mine);
    }

    /** 격자 칸 번호로 직접 판별한다(평가 도구·테스트용). cell = -1 이면 위치 없음. */
    public IdResult identifyCell(float[] emb, int cell, int month1) {
        return identifyCell(emb, cell, month1, null);
    }

    public IdResult identifyCell(float[] emb, int cell, int month1, PersonalMemory mine) {
        // 1) 대분류
        String coarseClass = null;
        double coarseProb = 0;
        IdResult.Level override = null;
        if (coarse != null) {
            double[] cp = coarse.probabilities(emb, cfg.coarseTemperature);
            int best = 0;
            for (int i = 1; i < cp.length; i++) if (cp[i] > cp[best]) best = i;
            int t = coarse.targetIndex();
            if (best != t && cp[best] >= cfg.coarseMinProb) {
                coarseClass = coarse.classes.get(best);
                coarseProb = cp[best];
                override = CoarseTable.NOT_LIFE.equals(coarseClass)
                        ? IdResult.Level.NOT_LIFE : IdResult.Level.OTHER_GROUP;
            } else {
                coarseClass = coarse.target;
                coarseProb = t >= 0 ? cp[t] : 0;
            }
        }

        // 2) 이름표 비교 → 유사도 상위 K
        final double[] sims = table.similarities(emb);
        // 2-1) v07 사진 직접 비교: 참조 사진이 있는 종은 가장 비슷한 k장과의 유사도로 보정한다.
        if (refs != null && cfg.knnK > 0) refs.addBonus(emb, sims, cfg.knnK, cfg.knnLambda, cfg.knnBase);
        // 2-2) Learning loop: a photo very close to one this phone already confirmed answers that species.
        PersonalMemory.Match learned = mine == null ? null : mine.match(emb);
        if (learned != null && learned.row < sims.length) PersonalMemory.lift(sims, learned);
        else learned = null;
        Integer[] order = new Integer[sims.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> {
            int c = Double.compare(sims[b], sims[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        int k = Math.min(cfg.topK, order.length);
        double topSim = k > 0 ? sims[order[0]] : 0;

        // 3) 지역·월 보정
        boolean applied = prior != null && prior.hasData(cell, month1);
        double[] scores = new double[k];
        double[] logPriors = new double[k];
        for (int i = 0; i < k; i++) {
            int row = order[i];
            logPriors[i] = applied ? prior.logP(cell, month1, row) : Double.NaN;
            scores[i] = Scoring.score(sims[row], logPriors[i], cfg);
        }
        // 4) 후보끼리 확률(합 1). score 에 이미 1/T 가 들어 있으므로 온도 1.
        double[] probs = Scoring.softmax(scores, 1.0);
        List<IdResult.Candidate> cands = new ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            cands.add(new IdResult.Candidate(order[i], sims[order[i]], logPriors[i], scores[i], probs[i]));
        }
        cands.sort(Comparator.<IdResult.Candidate>comparingDouble(c -> -c.score)
                .thenComparingInt(c -> c.row));

        boolean low = topSim < cfg.oodMinTopSim;
        int topRow = cands.isEmpty() ? -1 : cands.get(0).row;

        if (override != null) {
            return new IdResult(override, coarseProb, -1, null, null, topRow, coarseClass, coarseProb,
                    topSim, applied, low, cands);
        }
        if (low || cands.isEmpty()) {
            return new IdResult(IdResult.Level.GROUP, coarseProb, -1, null, null, topRow, coarseClass,
                    coarseProb, topSim, applied, low, cands);
        }

        // 5) 계층 판단: 종 → 속 → 과 → 대분류 순으로 기준을 넘는 가장 낮은 계급
        IdResult.Candidate first = cands.get(0);
        if (learned != null && first.row == learned.row) {
            IdResult r = new IdResult(IdResult.Level.SPECIES, first.prob, first.row, null, null, first.row,
                    coarseClass, coarseProb, topSim, applied, false, cands);
            r.learnedRow = learned.row;
            r.learnedSim = learned.sim;
            return r;
        }
        if (first.prob >= cfg.thSpecies) {
            return new IdResult(IdResult.Level.SPECIES, first.prob, first.row, null, null, first.row,
                    coarseClass, coarseProb, topSim, applied, false, cands);
        }
        Map<String, double[]> genus = sumBy(cands, true);
        Map.Entry<String, double[]> g = best(genus);
        if (g != null && g.getValue()[0] >= cfg.thGenus) {
            return new IdResult(IdResult.Level.GENUS, g.getValue()[0], -1, g.getKey(), null,
                    (int) g.getValue()[1], coarseClass, coarseProb, topSim, applied, false, cands);
        }
        Map<String, double[]> family = sumBy(cands, false);
        Map.Entry<String, double[]> f = best(family);
        if (f != null && f.getValue()[0] >= cfg.thFamily) {
            return new IdResult(IdResult.Level.FAMILY, f.getValue()[0], -1, null, f.getKey(),
                    (int) f.getValue()[1], coarseClass, coarseProb, topSim, applied, false, cands);
        }
        return new IdResult(IdResult.Level.GROUP, coarseProb, -1, null, null, first.row, coarseClass,
                coarseProb, topSim, applied, false, cands);
    }

    /** 후보 확률을 속(genus=true) 또는 과로 합한다. 값 = {합, 대표 행(가장 확률 높은 후보)}. */
    private Map<String, double[]> sumBy(List<IdResult.Candidate> cands, boolean genus) {
        Map<String, double[]> m = new LinkedHashMap<>();
        for (IdResult.Candidate c : cands) {
            Species s = species.get(c.row);
            String key = genus ? s.genusGroupKey() : s.familyGroupKey();
            if (key == null) continue;
            double[] v = m.get(key);
            if (v == null) {
                m.put(key, new double[]{c.prob, c.row});
            } else {
                v[0] += c.prob;
            }
        }
        return m;
    }

    /** 합이 가장 큰 묶음. 같으면 먼저 나온(확률 높은 후보가 속한) 묶음. */
    private static Map.Entry<String, double[]> best(Map<String, double[]> m) {
        Map.Entry<String, double[]> best = null;
        for (Map.Entry<String, double[]> e : m.entrySet()) {
            if (best == null || e.getValue()[0] > best.getValue()[0]) best = e;
        }
        return best;
    }
}
