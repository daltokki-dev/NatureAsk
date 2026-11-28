package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import aromisoft.android.product.speciesid.pack.PackException;
import aromisoft.android.product.speciesid.pack.PackManifest;

public class PackManifestTest {
    private static final String OK = "{\"format\":1,\"pack_id\":\"kr-plantae\",\"version\":\"2026.11.09\","
            + "\"region\":\"KR\",\"taxon_group\":\"plantae\","
            + "\"model\":{\"id\":\"m@fp16:abc\",\"embedding_dim\":1024},\"species_count\":3,"
            + "\"files\":{\"text_table\":\"t.bin\",\"species\":\"s.jsonl\"},"
            + "\"sha256\":{\"t.bin\":\"00\",\"s.jsonl\":\"11\"},"
            + "\"scoring\":{\"temperature\":0.02,\"beta\":0.3},\"thresholds\":{\"species\":0.8},\"tuned\":true}";

    @Test
    public void parsesAndReadsScoring() throws Exception {
        PackManifest m = PackManifest.parse(OK);
        assertEquals("kr-plantae", m.packId);
        assertEquals("m@fp16:abc", m.modelId);
        assertEquals(0.02, m.scoring.temperature, 0);
        assertEquals(0.3, m.scoring.beta, 0);
        assertEquals(0.8, m.scoring.thSpecies, 0);
        assertEquals(0.60, m.scoring.thGenus, 0);   // 기본값
        assertTrue(m.scoring.tuned);
    }

    @Test
    public void rejectsPathInFileName() {
        try {
            PackManifest.parse(OK.replace("\"t.bin\":\"00\"", "\"../t.bin\":\"00\"")
                    .replace("\"text_table\":\"t.bin\"", "\"text_table\":\"../t.bin\""));
            fail();
        } catch (PackException expected) {
        }
    }

    @Test
    public void rejectsMissingChecksum() {
        try {
            PackManifest.parse(OK.replace("\"t.bin\":\"00\",", ""));
            fail();
        } catch (PackException expected) {
        }
    }

    @Test
    public void versionOrder() {
        assertTrue(PackManifest.compareVersion("2026.11.10", "2026.11.9") > 0);
        assertTrue(PackManifest.compareVersion("2026.11.09", "2026.11.9") == 0);
        assertTrue(PackManifest.compareVersion("2026.12", "2026.11.30") > 0);
    }
}
