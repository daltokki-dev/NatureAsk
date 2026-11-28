package aromisoft.android.product.speciesid.hybrid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Changes made after the 2026-11-18 benchmark (257 photos): prompt, "not sure", synonym names. */
public class Benchmark1118Test {

    private static final List<String> CANDS = Arrays.asList("Ficus microcarpa (Chinese Banyan)", "Cinnamomum camphora");
    private static final List<Integer> PCTS = Arrays.asList(56, 20);

    @Test
    public void weakCandidatesAreHintsWithoutPercentages() {
        String p = HybridAi.expertPrompt(CANDS, PCTS, "United States", 5, false, true);
        assertTrue(p.contains("NOT sure"));
        assertTrue(p.contains("1. Ficus microcarpa (Chinese Banyan)\n"));
        assertFalse(p.contains("56%"));
        // the photo comes first, the candidates second
        assertTrue(p.indexOf("First look only at the photo") < p.indexOf("1. Ficus microcarpa"));
        assertTrue(p.contains("currently accepted scientific name"));
    }

    @Test
    public void sureCandidatesKeepTheirPercentages() {
        String p = HybridAi.expertPrompt(CANDS, PCTS, null, null, true, false);
        assertTrue(p.contains("1. Ficus microcarpa (Chinese Banyan) — 56%"));
        assertFalse(p.contains("NOT sure"));
        assertTrue(p.contains("Reply in Korean"));
    }

    @Test
    public void defaultPromptIsTheOriginal() {
        String p = HybridAi.expertPrompt(CANDS, PCTS, null, null, false, false);
        assertTrue(p.contains("An on-device model suggested these candidates (with its probability):\n"));
        assertTrue(p.contains("Identify the plant in the photo. It may or may not be one of the candidates.\n"));
        assertFalse(p.contains("First look only"));
    }

    @Test
    public void aicoreRetryRules() {
        String busy = "OTHER:zzeb:AICore failed with error type 2-INFERENCE_ERROR and error code 9-BUSY: Inference failed.";
        String bg = "OTHER:zzeb:AICore failed with error type 2-INFERENCE_ERROR and error code 30-BACKGROUND_USE_BLOCKED";
        assertEquals(2000L, HybridAi.retryDelayMs(busy, 0));
        assertEquals(4000L, HybridAi.retryDelayMs(busy, 1));
        assertEquals(-1L, HybridAi.retryDelayMs(busy, 2));
        assertEquals(-1L, HybridAi.retryDelayMs(bg, 0));
        assertEquals(800L, HybridAi.retryDelayMs("OTHER:IOException:x", 0));
        assertEquals(-1L, HybridAi.retryDelayMs("OTHER:IOException:x", 1));
        assertEquals(-1L, HybridAi.retryDelayMs("TIMEOUT:RequestTimeoutException", 0));
    }

    @Test
    public void unsureUnlessCloudHighOrEasy() {
        // cloud answers: sure only when in the cloud and "high"
        assertFalse(Routing.unsure(false, HybridAi.Source.IN_CLOUD, "high", false));
        assertTrue(Routing.unsure(false, HybridAi.Source.IN_CLOUD, "medium", false));
        assertTrue(Routing.unsure(true, HybridAi.Source.IN_CLOUD, "low", false));
        assertTrue(Routing.unsure(false, HybridAi.Source.ON_DEVICE, "high", false));   // offline fallback
        // no expert answer: Nano's pick is sure only for an easy case
        assertFalse(Routing.unsure(true, null, "", true));
        assertTrue(Routing.unsure(false, null, "", true));
        // nothing from an AI yet: no pill
        assertFalse(Routing.unsure(false, null, "", false));
    }

    @Test
    public void receiptRoutes() {
        HybridAi.Source C = HybridAi.Source.IN_CLOUD, D = HybridAi.Source.ON_DEVICE;
        assertEquals("cloud", Routing.receiptRoute(C, null, false, false));
        assertEquals("cloud", Routing.receiptRoute(null, C, false, false));      // easy case, phone without Nano
        assertEquals("cloud", Routing.receiptRoute(C, D, false, false));         // Nano + cloud (old parallel run)
        assertEquals("phone", Routing.receiptRoute(null, D, false, false));      // settled by Nano
        assertEquals("phone", Routing.receiptRoute(D, null, false, false));      // SDK fell back to the phone
        assertEquals("fallback", Routing.receiptRoute(null, D, true, false));    // cloud limit → Nano
        assertEquals(null, Routing.receiptRoute(null, null, true, false));
        assertEquals("phone", Routing.receiptRoute(null, null, false, true));   // trusted memory, instant
    }

    @Test
    public void trustedMemory() {
        assertTrue(Routing.trustLearned(5, 0.94, Routing.TRUST_SIM));
        assertTrue(Routing.trustLearned(5, 0.90, Routing.TRUST_SIM));
        assertFalse(Routing.trustLearned(5, 0.89, Routing.TRUST_SIM));   // Nano still checks 0.85–0.90
        assertFalse(Routing.trustLearned(-1, 0.99, Routing.TRUST_SIM));
        assertFalse(Routing.trustLearned(5, Double.NaN, Routing.TRUST_SIM));
    }

    @Test
    public void gbifMatchGivesTheAcceptedSpecies() {
        // Philodendron micans → synonym; speciesKey is Philodendron hederaceum (2871003)
        String micans = "{\"usageKey\":2871010,\"acceptedUsageKey\":7228286,\"status\":\"SYNONYM\","
                + "\"matchType\":\"EXACT\",\"rank\":\"SPECIES\",\"kingdom\":\"Plantae\",\"speciesKey\":2871003,\"confidence\":98}";
        assertEquals(2871003L, NameResolver.speciesKeyFromMatch(micans));
        assertEquals(0L, NameResolver.speciesKeyFromMatch("{\"matchType\":\"NONE\"}"));
        assertEquals(0L, NameResolver.speciesKeyFromMatch("{\"matchType\":\"HIGHERRANK\",\"speciesKey\":5}"));
        assertEquals(0L, NameResolver.speciesKeyFromMatch(
                "{\"matchType\":\"FUZZY\",\"confidence\":70,\"kingdom\":\"Plantae\",\"speciesKey\":5}"));
        assertEquals(0L, NameResolver.speciesKeyFromMatch(
                "{\"matchType\":\"EXACT\",\"kingdom\":\"Animalia\",\"speciesKey\":5}"));
        assertEquals(0L, NameResolver.speciesKeyFromMatch("not json"));
    }

    @Test
    public void koreanLanguageDetection() {
        assertTrue(aromisoft.android.product.speciesid.AppLang.isKorean("ko"));
        assertTrue(aromisoft.android.product.speciesid.AppLang.isKorean("KO"));
        assertFalse(aromisoft.android.product.speciesid.AppLang.isKorean("en"));
        assertFalse(aromisoft.android.product.speciesid.AppLang.isKorean(null));
    }

    @Test
    public void expertNextPhotoParsed() {
        HybridAi.Expert x = HybridAi.parseExpert("{\"name\":\"Monstera\",\"confidence\":\"medium\","
                + "\"next_photo\":\" Close-up of a leaf underside \"}", HybridAi.Source.IN_CLOUD, 10);
        assertEquals("Close-up of a leaf underside", x.nextPhoto);
        assertTrue(HybridAi.expertPrompt(CANDS, PCTS, null, null, false, false).contains("next_photo"));
        HybridAi.Expert old = HybridAi.parseExpert("{\"name\":\"Monstera\"}", HybridAi.Source.IN_CLOUD, 10);
        assertEquals("", old.nextPhoto);
    }

    @Test
    public void rewordedSentenceDropped() {
        String in = "Provide moderate water and it is drought tolerant once established. "
                + "Cut back the stems in late winter or early spring to encourage new growth. "
                + "Cut back the stems to the ground in late winter or early spring to encourage fresh growth.";
        String out = HybridAi.dedupeSentences(in);
        assertEquals("Provide moderate water and it is drought tolerant once established. "
                + "Cut back the stems in late winter or early spring to encourage new growth.", out);
        assertEquals("All parts contain saponins which can cause mild gastrointestinal upset if ingested. "
                + "Do not eat or use it based on this app.",
                HybridAi.dedupeSentences("All parts contain saponins which can cause mild gastrointestinal upset if "
                        + "ingested. Ingesting any part can cause mild gastrointestinal upset. "
                        + "Do not eat or use it based on this app."));
        String keep = "Keep it in bright light. Water when the top inch of soil is dry.";
        assertEquals(keep, HybridAi.dedupeSentences(keep));
    }

    @Test
    public void firstOfSeveralNames() {
        assertEquals("Snake plant", aromisoft.android.product.speciesid.engine.TaxonNames.firstName(
                "Snake plant, Mother-in-law's tongue, Viper's bowstring hemp"));
        assertEquals("Monstera", aromisoft.android.product.speciesid.engine.TaxonNames.firstName("Monstera"));
        assertTrue(aromisoft.android.product.speciesid.engine.TaxonNames.firstName(null) == null);
    }

    @Test
    public void repeatedListItemDropped() {
        assertEquals("It causes nausea, vomiting, and numbness of the tongue.",
                HybridAi.dedupeSentences("It causes nausea, vomiting, vomiting, and numbness of the tongue."));
        assertEquals("Water it well, then let it dry.",
                HybridAi.dedupeSentences("Water it well, then let it dry."));
    }

    /** A pack whose files do not match its manifest fails to install on the phone. */
    @Test
    public void bundledPackChecksumsMatch() throws Exception {
        java.io.File packs = new java.io.File("src/main/assets/packs");
        if (!packs.isDirectory()) packs = new java.io.File("app/src/main/assets/packs");
        java.io.File[] dirs = packs.listFiles(java.io.File::isDirectory);
        assertTrue(dirs != null);
        assertTrue(dirs.length > 0);
        for (java.io.File dir : dirs) {
            String json = new String(java.nio.file.Files.readAllBytes(new java.io.File(dir, "manifest.json").toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            String block = json.substring(json.indexOf("\"sha256\""));
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"([^\"]+)\"\\s*:\\s*\"([0-9a-f]{64})\"").matcher(block);
            int n = 0;
            while (m.find()) {
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                byte[] h = md.digest(java.nio.file.Files.readAllBytes(new java.io.File(dir, m.group(1)).toPath()));
                StringBuilder hex = new StringBuilder();
                for (byte b : h) hex.append(String.format("%02x", b));
                assertEquals(dir.getName() + "/" + m.group(1), m.group(2), hex.toString());
                n++;
            }
            assertTrue(n > 0);
        }
    }
}
