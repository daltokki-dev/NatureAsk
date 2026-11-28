package aromisoft.android.product.speciesid.hybrid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** Plant card (offline questions, pet safety) and the follow-up question prompt. */
public class KnowledgeTest {

    private static Knowledge card() throws Exception {
        JSONObject o = new JSONObject("{\"name\":\"ZZ plant\",\"cats\":\"toxic\",\"dogs\":\"Mild\","
                + "\"children\":\"safe\",\"toxic_parts\":\"All parts; mouth irritation.\","
                + "\"light\":\"Bright indirect\",\"water\":\"When the soil is dry\",\"care_tip\":\"Do not overwater.\","
                + "\"facts\":[\"Stores water in its rhizomes.\",\"\",\"Native to East Africa.\"]}");
        return Knowledge.fromModel(o, "Zamioculcas zamiifolia", "en", "gemini-3.5-flash-lite", 1L);
    }

    @Test
    public void readsModelReplyAndNormalisesLevels() throws Exception {
        Knowledge k = card();
        assertEquals(Knowledge.TOXIC, k.cats);
        assertEquals(Knowledge.MILD, k.dogs);
        assertEquals(Knowledge.SAFE, k.children);
        assertEquals(2, k.facts.size());   // empty fact dropped
        assertTrue(k.anyRisk());
        assertEquals(Knowledge.UNKNOWN, Knowledge.level("maybe"));
    }

    @Test
    public void emptyReplyIsRejected() throws Exception {
        assertNull(Knowledge.fromModel(new JSONObject("{\"cats\":\"unknown\"}"), "X y", "en", "m", 1L));
        assertNull(Knowledge.fromModel(null, "X y", "en", "m", 1L));
    }

    @Test
    public void roundTripsForStorage() throws Exception {
        Knowledge k = card();
        Knowledge b = Knowledge.fromJson(new JSONObject(k.toJson().toString()));
        assertEquals(k.scientific, b.scientific);
        assertEquals(k.cats, b.cats);
        assertEquals(k.facts, b.facts);
        assertEquals("en", b.lang);
        Knowledge safe = new Knowledge("A b", "", "safe", "safe", "unknown", "", "", "", "", null, "en", "", 0);
        assertFalse(safe.anyRisk());
    }

    @Test
    public void askPromptKeepsNanoToTheCard() throws Exception {
        String p = HybridAi.askPrompt(card(), "ZZ plant", "Can my cat chew it?", false);
        assertTrue(p.contains("ONLY the facts below"));
        assertTrue(p.contains("- Toxicity to cats: toxic"));
        assertTrue(p.contains("say that you do not know"));
        assertTrue(p.endsWith("Question: Can my cat chew it?"));
        assertTrue(HybridAi.askPrompt(card(), "ZZ", "q", true).contains("Answer in Korean"));
    }

    @Test
    public void repeatedSentencesAreDropped() {
        String nano = "배수가 잘 되는 흙에 심고 겉흙이 마르면 충분히 물을 주세요. 흙이 마르면 듬뿍 주세요. "
                + "배수가 잘 되는 흙에 심고 겉흙이 마르면 충분히 물을 주세요.";
        assertEquals("배수가 잘 되는 흙에 심고 겉흙이 마르면 충분히 물을 주세요. 흙이 마르면 듬뿍 주세요.",
                HybridAi.dedupeSentences(nano));
        assertEquals("Keep it dry.", HybridAi.dedupeSentences("  Keep it dry.  "));
        assertEquals("", HybridAi.dedupeSentences(null));
    }
}
