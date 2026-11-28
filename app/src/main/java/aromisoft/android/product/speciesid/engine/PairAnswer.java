package aromisoft.android.product.speciesid.engine;

/**
 * v08 두 후보 답. 종까지 확신하지 못했지만 1·2위 두 종에 확률이 몰려 있으면 'A 또는 B'로 답한다.
 *
 * 판별 계산(Identifier)과 저장 형식(IdResult)은 바꾸지 않고, 결과를 보여 줄 때만 이 규칙을 쓴다.
 * poc/natureask_core.py 의 pair_answer() 와 같다.
 *
 * 실측(정밀 AI, 합 ≥ 0.80, 2위 ≥ 0.10): 이 규칙에 걸린 사진에서 1위만 보면 정답 44~65%,
 * 두 후보 안에는 82~89%(재배 598장 중 125장, 야생 300장 중 37장, 큰 사진 120장 중 9장).
 */
public final class PairAnswer {
    private static final double EPS = 1e-9;

    private PairAnswer() {}

    /** @return {1위 행, 2위 행}, 해당하지 않으면 null */
    public static int[] of(IdResult r, ScoringConfig cfg) {
        if (r == null || cfg == null) return null;
        if (r.level != IdResult.Level.GENUS && r.level != IdResult.Level.FAMILY
                && r.level != IdResult.Level.GROUP) return null;
        if (r.lowSimilarity || r.candidates.size() < 2) return null;
        IdResult.Candidate a = r.candidates.get(0);
        IdResult.Candidate b = r.candidates.get(1);
        // 경계값은 포함한다(0.70 + 0.10 같은 부동소수 오차로 빠지지 않게 EPS 만큼 너그럽게).
        if (b.prob < cfg.pairSecondMin - EPS) return null;
        if (a.prob + b.prob < cfg.pairMin - EPS) return null;
        return new int[]{a.row, b.row};
    }

    /** 두 후보 확률의 합(화면의 확신도). */
    public static double confidence(IdResult r) {
        return r.candidates.size() < 2 ? 0 : r.candidates.get(0).prob + r.candidates.get(1).prob;
    }
}
