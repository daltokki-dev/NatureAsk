package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PersonalMemory;
import aromisoft.android.product.speciesid.learn.LearnFormat;

/** Learning loop: confirmed photos (PersonalMemory) and the server-ready record format. */
public class LearningLoopTest {

    private Identifier make() {
        return new Identifier(TestPacks.axes(4, 6), TestPacks.list(
                TestPacks.sp(0, "Viola a", 10, 1),
                TestPacks.sp(1, "Viola b", 10, 1),
                TestPacks.sp(2, "Rosa c", 20, 1),
                TestPacks.sp(3, "Pinus d", 30, 2)), null, null, TestPacks.cfg(0.85, 0.6, 0.5));
    }

    @Test
    public void memoryGateFiresOnlyForCloseAndUnambiguousPhotos() {
        PersonalMemory m = new PersonalMemory(6);
        m.add(1, TestPacks.unit(1, 1, 0, 0, 0.3f, 0));
        // nearly the same photo → fires
        PersonalMemory.Match hit = m.match(TestPacks.unit(1, 1, 0, 0, 0.25f, 0));
        assertNotNull(hit);
        assertEquals(1, hit.row);
        assertTrue(hit.sim > 0.99);
        // a different plant → below MIN_SIM
        assertNull(m.match(TestPacks.unit(0, 0, 1, 0, 0, 0)));
        // two different species remembered almost equally close → gap too small, no answer
        m.add(0, TestPacks.unit(1, 1, 0, 0, 0.28f, 0));
        assertNull(m.match(TestPacks.unit(1, 1, 0, 0, 0.29f, 0)));
    }

    @Test
    public void learnedPhotoTurnsGenusAnswerIntoSpecies() {
        Identifier id = make();
        float[] photo = TestPacks.unit(1, 1, 0, 0, 0.3f, 0);
        // without memory: the two Viola species tie → genus
        IdResult before = id.identifyCell(photo, -1, 0);
        assertEquals(IdResult.Level.GENUS, before.level);
        assertEquals(-1, before.learnedRow);

        PersonalMemory m = new PersonalMemory(6);
        m.add(1, TestPacks.unit(1, 1, 0, 0, 0.32f, 0));   // the cloud confirmed "Viola b" for this plant
        IdResult after = id.identifyCell(photo, -1, 0, m);
        assertEquals(IdResult.Level.SPECIES, after.level);
        assertEquals(1, after.speciesRow);
        assertEquals(1, after.learnedRow);
        assertTrue(after.confidence > 0.85);

        // stored with the dex entry and read back
        IdResult back = IdResult.fromJson(after.toJson());
        assertEquals(1, back.learnedRow);
        assertEquals(after.learnedSim, back.learnedSim, 1e-9);
        assertEquals(-1, IdResult.fromJson(before.toJson()).learnedRow);
    }

    @Test
    public void unrelatedMemoryDoesNotChangeTheAnswer() {
        Identifier id = make();
        PersonalMemory m = new PersonalMemory(6);
        m.add(3, TestPacks.unit(0, 0, 0, 1, 0, 0));
        float[] photo = TestPacks.unit(1, 0.1f, 0, 0, 0, 0);
        IdResult r = id.identifyCell(photo, -1, 0, m);
        assertEquals(IdResult.Level.SPECIES, r.level);
        assertEquals(0, r.speciesRow);
        assertEquals(-1, r.learnedRow);
    }

    @Test
    public void memoryRecordRoundTripsInServerFormat() throws Exception {
        LearnFormat.Memory m = new LearnFormat.Memory();
        m.recordId = "r-1";
        m.createdAt = 1_763_280_000_000L;
        m.taxonKey = 2868241L;
        m.scientific = "Zamioculcas zamiifolia";
        m.nameEn = "ZZ plant";
        m.emb = new float[]{0.5f, -0.25f, 0.125f};
        m.embModel = "bioclip-2.5-mobile";
        m.packId = "us-plantae";
        m.packVersion = "2026.11.16.1";
        m.evidence = LearnFormat.EV_CLOUD_NANO;
        m.teacher = "gemini-3.5-flash-lite";
        m.cloudConfidence = "high";
        JSONObject o = LearnFormat.toJson(m);
        assertEquals("natureask-learning", o.getString("format"));
        assertEquals(1, o.getInt("schema"));
        assertEquals(0, o.getInt("sync_state"));
        // no photo, no location in a record
        assertTrue(!o.has("photo") && !o.has("lat") && !o.has("grid_cell"));

        LearnFormat.Memory b = LearnFormat.memoryFromJson(new JSONObject(o.toString()));
        assertEquals(m.scientific, b.scientific);
        assertEquals(m.taxonKey, b.taxonKey);
        assertArrayEquals(m.emb, b.emb, 0f);
        assertEquals(m.evidence, b.evidence);
    }

    @Test
    public void tipLineIsShortAndNamed() {
        LearnFormat.Hint h = new LearnFormat.Hint();
        h.scientific = "Zamioculcas zamiifolia";
        h.features = "Thick, glossy, dark green leaflets on swollen stems.";
        h.lookalikes = "Unlike Carissa macrocarpa it has no thorns and no white flowers.";
        String line = LearnFormat.tipLine(h, 220);
        assertTrue(line.startsWith("Zamioculcas zamiifolia: Thick, glossy"));
        assertTrue(line.contains("no thorns"));
        String cut = LearnFormat.tipLine(h, 40);
        assertTrue(cut.length() <= "Zamioculcas zamiifolia: ".length() + 40);
        assertTrue(cut.endsWith("…"));
        h.features = " ";
        h.lookalikes = null;
        assertNull(LearnFormat.tipLine(h, 220));
    }
}
