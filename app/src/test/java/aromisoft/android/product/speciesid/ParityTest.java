package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.pack.Pack;

/**
 * 내장 팩(src/main/assets/packs/kr-plantae)으로 Java 엔진을 돌려 Python PoC(poc/make_parity.py)와
 * 같은 결과가 나오는지 확인한다. 엔진이나 팩을 바꾸면 make_parity.py 를 다시 돌려 벡터를 새로 만든다.
 */
public class ParityTest {
    @Test
    public void javaMatchesPython() throws Exception {
        check(find("src/main/assets/packs/kr-plantae", "app/src/main/assets/packs/kr-plantae"),
                "parity_vectors.json");
    }

    private static File find(String p1, String p2) {
        File dir = new File(p1);
        if (!dir.isDirectory()) dir = new File(p2);
        assertTrue("팩이 없다: " + dir.getAbsolutePath(), dir.isDirectory());
        return dir;
    }

    private void check(File dir, String resource) throws Exception {
        Pack pack = Pack.load(dir, null, true);   // 체크섬까지 확인

        JSONObject root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(resource + " 없음", in);
            root = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals("벡터를 만든 팩과 내장 팩이 다르다. make_parity.py 를 다시 돌릴 것",
                root.getString("pack"), pack.manifest.packId + " " + pack.manifest.version);
        JSONArray cases = root.getJSONArray("cases");
        assertTrue(cases.length() > 10);
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            JSONArray ea = c.getJSONArray("emb");
            float[] emb = new float[ea.length()];
            for (int j = 0; j < emb.length; j++) emb[j] = (float) ea.getDouble(j);
            IdResult r = pack.identifier.identifyCell(emb, c.getInt("cell"), c.getInt("month"));
            JSONObject x = c.getJSONObject("expect");
            String name = c.getString("name");
            assertEquals(name + " level", x.getString("level"), r.level.name());
            assertEquals(name + " species_row", x.getInt("species_row"), r.speciesRow);
            assertEquals(name + " rep_row", x.getInt("rep_row"), r.representativeRow);
            assertEquals(name + " genus", x.isNull("genus_group") ? null : x.getString("genus_group"),
                    r.genusGroupKey);
            assertEquals(name + " family", x.isNull("family_group") ? null : x.getString("family_group"),
                    r.familyGroupKey);
            assertEquals(name + " prior", x.getBoolean("prior_applied"), r.priorApplied);
            assertEquals(name + " confidence", x.getDouble("confidence"), r.confidence, 1e-6);
            assertEquals(name + " top_sim", x.getDouble("top_sim"), r.topSim, 1e-6);
            assertEquals(name + " coarse", x.isNull("coarse") ? null : x.getString("coarse"), r.coarseClass);
            JSONArray top = x.getJSONArray("top");
            for (int k = 0; k < top.length(); k++) {
                JSONArray t = top.getJSONArray(k);
                assertEquals(name + " top" + k + " row", t.getInt(0), r.candidates.get(k).row);
                assertEquals(name + " top" + k + " prob", t.getDouble(1), r.candidates.get(k).prob, 1e-6);
            }
        }
    }
}
