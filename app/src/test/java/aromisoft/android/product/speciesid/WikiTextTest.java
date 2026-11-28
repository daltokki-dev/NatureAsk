package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileWriter;

import aromisoft.android.product.speciesid.online.WikiText;
import aromisoft.android.product.speciesid.pack.SpeciesDetails;

/** v04 상세 화면: 위키백과 단락 고르기, 식용·약용 문장 빼기, 연결 자료 읽기. */
public class WikiTextTest {
    private static final String EN = "Laurus nobilis is an evergreen tree. Its leaves are used in cooking.\n\n"
            + "== Description ==\nIt grows to 18 m.\n"
            + "== Human uses ==\nThe leaves are a spice.\n=== History ===\nRomans ate them.\n"
            + "== Symbolism ==\n=== Greece ===\nIn the myth of Apollo and Daphne, Daphne became a laurel. "
            + "Laurel tea was drunk at festivals.\n"
            + "== Taxonomy ==\n=== Names and etymology ===\nThe name comes from Latin.\n"
            + "== References ==\nfoo\n";

    @Test
    public void picksLeadAndCultureDropsUses() {
        WikiText.Result r = WikiText.select(EN);
        assertEquals(null, r.sections.get(0).title);
        assertEquals("Laurus nobilis is an evergreen tree.", r.sections.get(0).text);   // 요리 문장 빠짐
        StringBuilder titles = new StringBuilder();
        for (WikiText.Section s : r.sections) titles.append(s.title).append('|');
        String t = titles.toString();
        assertTrue(t, t.contains("Symbolism") || t.contains("Greece"));
        assertTrue(t, t.contains("Names and etymology"));     // 분류 단락 아래에 있어도 고른다
        assertFalse(t, t.contains("Human uses"));
        assertFalse(t, t.contains("History"));                // 빠진 단락의 하위 단락도 빠진다
        assertFalse(t, t.contains("References"));
        assertFalse(t, t.contains("Description"));
        for (WikiText.Section s : r.sections) assertFalse(s.text, s.text.contains("tea"));
        assertTrue(r.removedSentences >= 2);
        assertTrue(r.removedSections);
    }

    @Test
    public void koreanFoodAndMedicineSentencesRemoved() {
        String ko = "진달래는 진달래과의 관목이다. 꽃잎을 따서 화전을 부쳐 먹는다.\n"
                + "== 이름 ==\n두견새 전설 때문에 두견화라고도 한다.\n"
                + "== 쓰임새 ==\n약재로 쓴다.\n";
        WikiText.Result r = WikiText.select(ko);
        assertEquals("진달래는 진달래과의 관목이다.", r.sections.get(0).text);
        assertEquals("이름", r.sections.get(1).title);
        assertEquals(2, r.sections.size());
    }

    @Test
    public void emptyAndLongText() {
        assertTrue(WikiText.select("").isEmpty());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 400; i++) sb.append("This plant has green leaves number ").append(i).append(". ");
        WikiText.Result r = WikiText.select(sb.toString());
        assertTrue(r.sections.get(0).text.length() <= 1201 + 1);
        assertTrue(r.sections.get(0).text.endsWith("…"));
    }

    @Test
    public void detailsLoadSkipsNonHttps() throws Exception {
        File f = File.createTempFile("details", ".jsonl");
        try (FileWriter w = new FileWriter(f)) {
            w.write("{\"row\":3,\"wd\":\"Q1\",\"wiki\":{\"ko\":\"소나무\"},\"photos\":["
                    + "{\"url\":\"https://x/a.jpg\",\"by\":\"u\",\"license\":\"CC BY\",\"src\":\"inaturalist\",\"page\":\"p\"},"
                    + "{\"url\":\"http://x/b.jpg\",\"by\":\"u\",\"license\":\"CC0\",\"src\":\"commons\",\"page\":\"p\"}]}\n");
        }
        SpeciesDetails d = SpeciesDetails.load(f);
        assertEquals(1, d.size());
        assertEquals("소나무", d.get(3).wikiKo);
        assertEquals(null, d.get(3).wikiEn);
        assertEquals(1, d.get(3).photos.size());
        assertEquals(null, d.get(4));
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
