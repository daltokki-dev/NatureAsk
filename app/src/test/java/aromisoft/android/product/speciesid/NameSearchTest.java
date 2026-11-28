package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.names.NameIndex;
import aromisoft.android.product.speciesid.names.NameIndexAccess;
import aromisoft.android.product.speciesid.names.NameNorm;

/** v10 이름 정규화(서버 name_norm 과 같은 결과)와 이름 찾기. */
public class NameSearchTest {
    /** 서버 PHP name_norm() 출력과 같아야 한다(names.inc.php 에서 확인한 값). */
    @Test
    public void normMatchesServer() {
        assertEquals("ㅂㅔㅇㄱㅏㄹ", NameNorm.norm("벵갈"));
        assertEquals("ㅂㅔㅇㄱㅏㄹㄱㅗㅁㅜㄴㅏㅁㅜ", NameNorm.norm("뱅갈고무나무"));
        assertEquals("ficusaudrey", NameNorm.norm("Ficus Audrey"));
        assertEquals("ㅂㅔㅇㄱㅏ", NameNorm.norm("벵가"));
        assertEquals("ㅁㅗㄴㅅㅡㅌㅔㄹㅏㅇㅏㄷㅏㄴㅅㅗㄴㅣ", NameNorm.norm("몬스테라 아단소니"));
        assertEquals("ㅇㅞㅅㅓㅇ", NameNorm.norm("왜성"));
        assertEquals("ㄱㄴ", NameNorm.norm("ㄱㄴ"));
        assertEquals("graptoveriafredives", NameNorm.norm("Graptoveria (Fred Ives)"));
        assertEquals(NameNorm.norm("뱅 갈"), NameNorm.norm("벵갈"));
        assertEquals("", NameNorm.norm(null));
    }

    @Test
    public void partialDistance() {
        assertEquals(0, NameNorm.partialDistance(NameNorm.norm("벵갈"), NameNorm.norm("뱅갈고무나무")));
        assertEquals(1, NameNorm.partialDistance(NameNorm.norm("벵골"), NameNorm.norm("뱅갈고무나무")));
        assertTrue(NameNorm.similar(NameNorm.norm("벵골"), NameNorm.norm("뱅갈고무나무")));
        assertTrue(NameNorm.similar(NameNorm.norm("카랑코에"), NameNorm.norm("칼랑코에")));
        assertFalse(NameNorm.similar(NameNorm.norm("양골"), NameNorm.norm("벵갈고무나무")));
        assertFalse(NameNorm.similar("ㄱㄴ", "ㄱㄴㄷ"));      // 너무 짧으면 비슷한 이름을 찾지 않는다
    }

    private static NameIndex index() {
        List<Species> list = new ArrayList<>();
        list.add(new Species(0, 2984588, "Ficus benghalensis", 2984560, "Ficus", 6640, "Moraceae", "Rosales",
                "뱅갈고무나무", "Banyan", false, 0));
        list.add(new Species(1, 5361909, "Ficus elastica", 2984560, "Ficus", 6640, "Moraceae", "Rosales",
                "인도고무나무", "Rubber fig", false, 0));
        list.add(new Species(2, 2766436, "Juniperus chinensis", 2684709, "Juniperus", 5207, "Cupressaceae", "Pinales",
                null, "Chinese juniper", false, 0));
        list.add(new Species(3, 3084023, "Kalanchoe blossfeldiana", 3084000, "Kalanchoe", 3109, "Crassulaceae", "Saxifragales",
                "칼랑코에", null, false, 0));
        String tsv = "# test\nJuniperus chinensis\t향나무\nFicus benghalensis\t벵갈고무나무|벵골고무나무\n";
        Map<String, List<String>> al = NameIndexAccess.readAliases(
                new ByteArrayInputStream(tsv.getBytes(StandardCharsets.UTF_8)));
        return NameIndexAccess.create(list, al);
    }

    @Test
    public void searchFoldsVowelsAndSpaces() {
        List<NameIndex.Hit> h = index().search("벵갈", 10, false);
        assertEquals("Ficus benghalensis", h.get(0).sci);
        assertFalse(h.get(0).similar);
        h = index().search("인도 고무", 10, false);
        assertEquals("Ficus elastica", h.get(0).sci);
    }

    @Test
    public void searchAliases() {
        List<NameIndex.Hit> h = index().search("향나무", 10, false);
        assertEquals(1, h.size());
        assertEquals("Juniperus chinensis", h.get(0).sci);
        assertEquals("향나무", h.get(0).alias);
    }

    @Test
    public void similarSuggestion() {
        List<NameIndex.Hit> h = index().search("카랑코에", 10, false);
        assertEquals(1, h.size());
        assertEquals("Kalanchoe blossfeldiana", h.get(0).sci);
        assertTrue(h.get(0).similar);
    }

    @Test
    public void groupsOnlyWhenAsked() {
        assertTrue(index().search("ficus", 10, false).stream().allMatch(x -> x.kind == NameIndex.Kind.SPECIES));
        List<NameIndex.Hit> h = index().search("ficus", 10, true);
        assertTrue(h.stream().anyMatch(x -> x.kind == NameIndex.Kind.GENUS && x.key == 2984560));
        assertEquals(NameIndex.Kind.GENUS, h.get(0).kind);
        h = index().search("moraceae", 10, true);
        assertEquals(NameIndex.Kind.FAMILY, h.get(0).kind);
        assertEquals(1, h.size());
    }
}
