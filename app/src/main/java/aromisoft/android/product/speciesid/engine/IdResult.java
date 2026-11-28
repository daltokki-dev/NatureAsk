package aromisoft.android.product.speciesid.engine;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 판별 결과. 내 도감 DB 에 JSON 으로 저장되고, 2단계에서 질문을 올릴 때
 * 'AI 상위 5개 후보와 점수'로 그대로 쓰인다(인수인계서 7장).
 */
public final class IdResult {

    /** 답한 계급. 기준을 넘은 가장 낮은 계급(인수인계서 5장 6단계). */
    public enum Level {
        SPECIES,      // 종까지 답함
        GENUS,        // 속까지
        FAMILY,       // 과까지
        GROUP,        // 대분류(예: 식물)까지만
        OTHER_GROUP,  // 이 팩이 다루지 않는 분류군(곤충·새 등)으로 보임
        NOT_LIFE      // 생물이 아닌 것으로 보임
    }

    public static final class Candidate {
        public final int row;
        public final double sim;
        public final double logPrior;   // NaN = 보정 없음
        public final double score;
        public final double prob;

        public Candidate(int row, double sim, double logPrior, double score, double prob) {
            this.row = row;
            this.sim = sim;
            this.logPrior = logPrior;
            this.score = score;
            this.prob = prob;
        }
    }

    public final Level level;
    public final double confidence;          // 답한 계급의 확률
    public final int speciesRow;             // level == SPECIES 일 때 행, 아니면 -1
    public final String genusGroupKey;       // level == GENUS
    public final String familyGroupKey;      // level == FAMILY
    public final int representativeRow;      // 속·과 이름을 꺼낼 대표 행(가장 확률 높은 후보)
    public final String coarseClass;         // 대분류 결과(예: plant, insect)
    public final double coarseProb;
    public final double topSim;
    public final boolean priorApplied;
    public final boolean lowSimilarity;      // 가장 가까운 종과도 거리가 멂(팩에 없는 종일 수 있음)
    public final List<Candidate> candidates; // 확률 높은 순
    /** Learning loop: row of the species matched from this phone's confirmed photos, -1 = none. */
    public int learnedRow = -1;
    /** Cosine similarity to that confirmed photo. */
    public double learnedSim = Double.NaN;

    public IdResult(Level level, double confidence, int speciesRow, String genusGroupKey,
                    String familyGroupKey, int representativeRow, String coarseClass, double coarseProb,
                    double topSim, boolean priorApplied, boolean lowSimilarity, List<Candidate> candidates) {
        this.level = level;
        this.confidence = confidence;
        this.speciesRow = speciesRow;
        this.genusGroupKey = genusGroupKey;
        this.familyGroupKey = familyGroupKey;
        this.representativeRow = representativeRow;
        this.coarseClass = coarseClass;
        this.coarseProb = coarseProb;
        this.topSim = topSim;
        this.priorApplied = priorApplied;
        this.lowSimilarity = lowSimilarity;
        this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
    }

    public List<Candidate> top(int k) {
        return candidates.subList(0, Math.min(k, candidates.size()));
    }

    /** Android org.json 은 NaN·무한대를 넣으면 예외를 던진다. 그런 값은 null 로 바꿔 저장한다. */
    private static Object num(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? JSONObject.NULL : (Object) v;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("level", level.name());
            o.put("confidence", num(confidence));
            o.put("species_row", speciesRow);
            o.put("genus_group", genusGroupKey == null ? JSONObject.NULL : genusGroupKey);
            o.put("family_group", familyGroupKey == null ? JSONObject.NULL : familyGroupKey);
            o.put("rep_row", representativeRow);
            o.put("coarse", coarseClass == null ? JSONObject.NULL : coarseClass);
            o.put("coarse_prob", num(coarseProb));
            o.put("top_sim", num(topSim));
            o.put("prior_applied", priorApplied);
            o.put("low_similarity", lowSimilarity);
            JSONArray a = new JSONArray();
            for (Candidate c : candidates) {
                JSONObject j = new JSONObject();
                j.put("row", c.row);
                j.put("sim", num(c.sim));
                j.put("log_prior", num(c.logPrior));
                j.put("score", num(c.score));
                j.put("prob", num(c.prob));
                a.put(j);
            }
            o.put("candidates", a);
            if (learnedRow >= 0) {
                o.put("learned_row", learnedRow);
                o.put("learned_sim", num(learnedSim));
            }
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    public static IdResult fromJson(JSONObject o) {
        List<Candidate> cs = new ArrayList<>();
        JSONArray a = o.optJSONArray("candidates");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.optJSONObject(i);
                cs.add(new Candidate(j.optInt("row"), j.optDouble("sim"),
                        j.isNull("log_prior") ? Double.NaN : j.optDouble("log_prior"),
                        j.optDouble("score"), j.optDouble("prob")));
            }
        }
        IdResult r = new IdResult(Level.valueOf(o.optString("level", "GROUP")), o.optDouble("confidence", 0),
                o.optInt("species_row", -1),
                o.isNull("genus_group") ? null : o.optString("genus_group", null),
                o.isNull("family_group") ? null : o.optString("family_group", null),
                o.optInt("rep_row", -1),
                o.isNull("coarse") ? null : o.optString("coarse", null), o.optDouble("coarse_prob", 0),
                o.optDouble("top_sim", 0), o.optBoolean("prior_applied", false),
                o.optBoolean("low_similarity", false), cs);
        r.learnedRow = o.optInt("learned_row", -1);
        r.learnedSim = o.optDouble("learned_sim", Double.NaN);
        return r;
    }
}
