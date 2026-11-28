package aromisoft.android.product.speciesid.hybrid;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** v12 Gemini 답 읽기(번호 하나, JSON). 모델 호출 없이 글만 확인한다. */
public class HybridAiTest {

    @Test
    public void firstNumber_readsPlainAndWrappedAnswers() {
        assertEquals(2, HybridAi.firstNumber("2"));
        assertEquals(3, HybridAi.firstNumber("3. None of these"));
        assertEquals(1, HybridAi.firstNumber("Option 1"));
        assertEquals(-1, HybridAi.firstNumber("Weeping Fig"));
        assertEquals(-1, HybridAi.firstNumber(""));
        assertEquals(-1, HybridAi.firstNumber(null));
    }

    @Test
    public void parseExpert_readsJsonInsideCodeFence() {
        String text = "```json\n{\"name\":\"벤자민고무나무\",\"scientific_name\":\"Ficus benjamina\","
                + "\"candidate\":0,\"confidence\":\"High\",\"features\":\"잎 가장자리에 흰 무늬\","
                + "\"lookalikes\":\"고무나무는 잎이 훨씬 크다\",\"caution\":\"\"}\n```";
        HybridAi.Expert x = HybridAi.parseExpert(text, HybridAi.Source.IN_CLOUD, 1200);
        assertEquals("벤자민고무나무", x.name);
        assertEquals("Ficus benjamina", x.scientific);
        assertEquals(0, x.candidate);
        assertEquals("high", x.confidence);
        assertEquals("", x.caution);
        assertEquals(HybridAi.Source.IN_CLOUD, x.source);
        assertEquals(1200, x.ms);
    }

    @Test
    public void parseExpert_keepsPlainTextWhenNotJson() {
        HybridAi.Expert x = HybridAi.parseExpert("It looks like a weeping fig.", HybridAi.Source.ON_DEVICE, 900);
        assertEquals(-1, x.candidate);
        assertEquals("It looks like a weeping fig.", x.features);
        assertEquals("", x.name);
    }

    @Test
    public void parseExpert_repairsMissingClosingBrace() {
        // v12.2 Fold7 폰 안 모델 답(오프라인): ```json 울타리 + 닫는 괄호 없음
        String text = "```json\n{\n  \"name\": \"ZZ Plant (Zamioculcas zamiifolia)\",\n"
                + "  \"scientific_name\": \"Zamioculcas zamiifolia\",\n  \"candidate\": 1,\n"
                + "  \"confidence\": \"high\",\n\"features\": \"Glossy leaves.\",\n"
                + "\"lookalikes\": \"Thicker leaves than Natal Plum.\",\n\"caution\": \"\"\n```";
        HybridAi.Expert x = HybridAi.parseExpert(text, HybridAi.Source.ON_DEVICE, 15400);
        assertEquals("Zamioculcas zamiifolia", x.scientific);
        assertEquals(1, x.candidate);
        assertEquals("Glossy leaves.", x.features);
        assertEquals("Thicker leaves than Natal Plum.", x.lookalikes);
    }

    @Test
    public void verifyPrompt_addsLearnedNotesBeforeTheOptions() {
        java.util.List<String> opts = java.util.Arrays.asList("Zamioculcas zamiifolia (ZZ plant)",
                "Carissa macrocarpa (Natal plum)");
        String plain = HybridAi.verifyPrompt(opts, new int[]{1, 0}, null);
        org.junit.Assert.assertFalse(plain.contains("Notes"));
        org.junit.Assert.assertTrue(plain.contains("1. Carissa macrocarpa (Natal plum)\n2. Zamioculcas"));
        org.junit.Assert.assertTrue(plain.contains("3. None of these"));

        String tipped = HybridAi.verifyPrompt(opts, new int[]{0, 1}, java.util.Collections.singletonList(
                "Zamioculcas zamiifolia: thick glossy leaflets; no thorns."));
        int notes = tipped.indexOf("- Zamioculcas zamiifolia: thick glossy leaflets");
        int question = tipped.indexOf("Which option matches it?");
        org.junit.Assert.assertTrue(notes > 0 && notes < question);
        org.junit.Assert.assertTrue(tipped.endsWith("Answer with the option number only."));
    }
}
