package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.PairAnswer;
import aromisoft.android.product.speciesid.engine.ScoringConfig;

/** v08 두 후보 답 규칙. poc/natureask_core.pair_answer 와 같은 경계값을 쓴다. */
public class PairAnswerTest {

    private static IdResult result(IdResult.Level level, boolean low, double... probs) {
        List<IdResult.Candidate> cs = new ArrayList<>();
        for (int i = 0; i < probs.length; i++) cs.add(new IdResult.Candidate(10 + i, 0.3, Double.NaN, 0, probs[i]));
        return new IdResult(level, probs[0], -1, null, null, 10, "plant", 0.9, 0.3, false, low, cs);
    }

    private static ScoringConfig cfg() throws Exception {
        return ScoringConfig.fromManifest(new JSONObject("{}"));
    }

    @Test
    public void closeTopTwoGivesPair() throws Exception {
        assertArrayEquals(new int[]{10, 11}, PairAnswer.of(result(IdResult.Level.FAMILY, false, 0.53, 0.35, 0.05), cfg()));
        assertArrayEquals(new int[]{10, 11}, PairAnswer.of(result(IdResult.Level.GENUS, false, 0.70, 0.10, 0.1), cfg()));
        assertArrayEquals(new int[]{10, 11}, PairAnswer.of(result(IdResult.Level.GROUP, false, 0.45, 0.35), cfg()));
    }

    @Test
    public void otherCasesGiveNull() throws Exception {
        ScoringConfig c = cfg();
        assertNull(PairAnswer.of(result(IdResult.Level.SPECIES, false, 0.90, 0.05), c));      // 종까지 답함
        assertNull(PairAnswer.of(result(IdResult.Level.FAMILY, false, 0.50, 0.29, 0.2), c));   // 합 0.79
        assertNull(PairAnswer.of(result(IdResult.Level.GENUS, false, 0.78, 0.09, 0.1), c));    // 2위 0.09
        assertNull(PairAnswer.of(result(IdResult.Level.FAMILY, true, 0.50, 0.40), c));        // 거리가 멂
        assertNull(PairAnswer.of(result(IdResult.Level.OTHER_GROUP, false, 0.50, 0.40), c));
        assertNull(PairAnswer.of(result(IdResult.Level.NOT_LIFE, false, 0.50, 0.40), c));
        assertNull(PairAnswer.of(result(IdResult.Level.FAMILY, false, 0.95), c));
    }

    @Test
    public void manifestOverridesThresholds() throws Exception {
        ScoringConfig c = ScoringConfig.fromManifest(new JSONObject("{\"thresholds\":{\"pair\":0.7,\"pair_second\":0.2}}"));
        assertArrayEquals(new int[]{10, 11}, PairAnswer.of(result(IdResult.Level.FAMILY, false, 0.50, 0.20, 0.3), c));
        assertNull(PairAnswer.of(result(IdResult.Level.FAMILY, false, 0.60, 0.15, 0.25), c));
    }
}
