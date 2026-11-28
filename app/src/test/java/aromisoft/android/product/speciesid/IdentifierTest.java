package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

import aromisoft.android.product.speciesid.engine.CoarseTable;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.NameTable;
import aromisoft.android.product.speciesid.engine.PriorTable;

/** 계층 판단(인수인계서 5장 6단계)과 보정·대분류 분기. */
public class IdentifierTest {
    // 0,1 = 같은 속(Viola, 과 1), 2 = 다른 속 같은 과(과 1), 3 = 다른 과(과 2)
    private Identifier make(PriorTable prior, CoarseTable coarse, double thS, double thG, double thF) {
        return new Identifier(TestPacks.axes(4, 6), TestPacks.list(
                TestPacks.sp(0, "Viola a", 10, 1),
                TestPacks.sp(1, "Viola b", 10, 1),
                TestPacks.sp(2, "Rosa c", 20, 1),
                TestPacks.sp(3, "Pinus d", 30, 2)), prior, coarse, TestPacks.cfg(thS, thG, thF));
    }

    @Test
    public void confidentSpecies() {
        IdResult r = make(null, null, 0.7, 0.6, 0.5).identifyCell(TestPacks.unit(1, 0.1f, 0, 0, 0, 0), -1, 0);
        assertEquals(IdResult.Level.SPECIES, r.level);
        assertEquals(0, r.speciesRow);
        assertTrue(r.confidence > 0.99);
        assertFalse(r.priorApplied);
    }

    @Test
    public void fallsBackToGenusThenFamily() {
        Identifier id = make(null, null, 0.7, 0.6, 0.5);
        // Viola 두 종이 비슷 → 종은 불확실, 속은 확실
        IdResult g = id.identifyCell(TestPacks.unit(1, 1, 0, 0, 0, 0), -1, 0);
        assertEquals(IdResult.Level.GENUS, g.level);
        assertEquals("g10", g.genusGroupKey);
        assertTrue(g.confidence > 0.99);
        // Viola 하나와 Rosa 가 비슷 → 속은 불확실(0.5), 과 1 은 확실
        IdResult f = id.identifyCell(TestPacks.unit(1, 0, 1, 0, 0, 0), -1, 0);
        assertEquals(IdResult.Level.FAMILY, f.level);
        assertEquals("f1", f.familyGroupKey);
        // 과도 반반으로 갈림(과 1 = 0.5 + 아주 작은 값) → 과 기준 0.55 에서는 대분류
        IdResult grp = make(null, null, 0.7, 0.6, 0.55).identifyCell(TestPacks.unit(1, 0, 0, 1, 0, 0), -1, 0);
        assertEquals(IdResult.Level.GROUP, grp.level);
        // 확률 합은 1
        double s = 0;
        for (IdResult.Candidate c : grp.candidates) s += c.prob;
        assertEquals(1.0, s, 1e-9);
    }

    @Test
    public void lowSimilarityAnswersGroupOnly() {
        // 이름표에 없는 축(5번)과 거의 같은 사진 → 최고 유사도 < 0.12
        IdResult r = make(null, null, 0.7, 0.6, 0.5).identifyCell(TestPacks.unit(0.05f, 0, 0, 0, 0, 1), -1, 0);
        assertEquals(IdResult.Level.GROUP, r.level);
        assertTrue(r.lowSimilarity);
    }

    @Test
    public void priorReordersCandidates() {
        int n = 4;
        byte[] has = new byte[12];
        byte[] q = new byte[12 * n];
        int m = 6;
        has[m - 1] = 1;
        // 6월에 종1 은 흔하고(log P = -1) 종0 은 드물다(-12)
        q[(m - 1) * n] = (byte) 120;
        q[(m - 1) * n + 1] = 10;
        q[(m - 1) * n + 2] = 50;
        q[(m - 1) * n + 3] = 50;
        PriorTable p = PriorTable.parse(TestPacks.prior(1, 1, n, 0, 0, 1, 0.1f, has, q));
        Identifier id = make(p, null, 0.7, 0.6, 0.5);
        float[] e = TestPacks.unit(1, 0.99f, 0, 0, 0, 0);   // 종0 이 조금 더 비슷
        IdResult without = id.identifyCell(e, -1, 0);
        IdResult with = id.identifyCell(e, 0, m);
        assertEquals(0, without.candidates.get(0).row);
        assertEquals(1, with.candidates.get(0).row);
        assertTrue(with.priorApplied);
        // 기록 없는 달은 보정하지 않는다
        assertFalse(id.identifyCell(e, 0, 7).priorApplied);
    }

    @Test
    public void coarseNotLifeAndOtherGroup() {
        NameTable ct = TestPacks.axes(2, 6);   // 0=plant(축0), 1=not_life(축1)
        CoarseTable coarse = new CoarseTable(ct, Arrays.asList("plant", "not_life"), "plant");
        Identifier id = make(null, coarse, 0.7, 0.6, 0.5);
        IdResult r = id.identifyCell(TestPacks.unit(0.2f, 1, 0, 0, 0, 0), -1, 0);
        assertEquals(IdResult.Level.NOT_LIFE, r.level);
        assertEquals("not_life", r.coarseClass);
        IdResult p = id.identifyCell(TestPacks.unit(1, 0.1f, 0, 0, 0, 0), -1, 0);
        assertEquals("plant", p.coarseClass);
        assertEquals(IdResult.Level.SPECIES, p.level);
    }

    /** v02: NaN 이 섞여도 저장(JSON)에서 예외가 나지 않아야 한다(Android org.json 은 NaN 을 거부한다). */
    @Test
    public void jsonToleratesNonFinite() throws Exception {
        java.util.List<IdResult.Candidate> cs = java.util.Collections.singletonList(
                new IdResult.Candidate(0, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY, Double.NaN));
        IdResult r = new IdResult(IdResult.Level.GROUP, Double.NaN, -1, null, null, 0, "plant", Double.NaN,
                Double.NaN, false, false, cs);
        IdResult b = IdResult.fromJson(new JSONObject(r.toJson().toString()));
        assertEquals(IdResult.Level.GROUP, b.level);
        assertEquals(1, b.candidates.size());
    }

    @Test
    public void jsonRoundTrip() throws Exception {
        IdResult r = make(null, null, 0.7, 0.6, 0.5).identifyCell(TestPacks.unit(1, 1, 0, 0, 0, 0), -1, 0);
        IdResult b = IdResult.fromJson(new JSONObject(r.toJson().toString()));
        assertEquals(r.level, b.level);
        assertEquals(r.genusGroupKey, b.genusGroupKey);
        assertEquals(r.candidates.size(), b.candidates.size());
        assertEquals(r.candidates.get(0).prob, b.candidates.get(0).prob, 1e-12);
        assertTrue(Double.isNaN(b.candidates.get(0).logPrior));
    }
}
