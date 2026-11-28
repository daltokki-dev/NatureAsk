package aromisoft.android.product.speciesid.hybrid;

import aromisoft.android.product.speciesid.learn.LearnStore;

import aromisoft.android.product.speciesid.engine.IdResult;

/**
 * Hybrid routing rules (pure Java, unit-tested).
 *
 *  - Easy case → Gemini Nano settles it on the phone; the cloud only if Nano disagrees.
 *  - Hard case + online + cloud allowed → cloud Gemini (Nano could not tell look-alikes apart in the
 *    2026-11-18 benchmark; Remote Config "nano_on_hard_cases" can run it as a second opinion).
 *  - Offline / no consent → Gemini Nano only (an on-device answer, shown as "not sure").
 */
public final class Routing {
    private Routing() {}

    /** How Gemini Nano's quick check relates to the cloud's answer. */
    public enum Agreement {
        /** Nano picked the species the cloud named. */
        AGREE,
        /** Nano said "none of these" and the cloud named a plant outside those candidates. */
        CONSISTENT,
        /** Nano picked a different candidate. */
        NANO_OTHER,
        /** Nano said "none of these" but the cloud picked one of them. */
        NANO_NONE,
        /** Nano did not run on the phone, failed, or gave no clear answer. */
        NO_OPINION
    }

    /**
     * Show the answer as "not sure" (with "add a photo"). Benchmark 2026-11-18: cloud answers marked
     * "high" were right 74% of the time, "medium"/"low" only 20%; the phone alone was right on 33% of
     * hard cases.
     *
     * @param expertSource    who wrote the expert answer, or null if there is none
     * @param expertConfidence the expert's confidence ("high", "medium", "low", "")
     * @param nanoPicked      Gemini Nano picked a candidate (and no expert answer replaced it)
     */
    public static boolean unsure(boolean easy, HybridAi.Source expertSource, String expertConfidence,
                                 boolean nanoPicked) {
        if (expertSource != null) {
            return expertSource != HybridAi.Source.IN_CLOUD || !"high".equals(expertConfidence);
        }
        return nanoPicked && !easy;
    }

    /**
     * The route of one identification for the hybrid receipt: "phone" (no cloud call), "cloud", or
     * "fallback" (the cloud failed and Gemini Nano answered). Null when no AI answered.
     *
     * @param expertSource  who wrote the expert answer, or null
     * @param verdictSource who gave the verify answer, or null
     */
    public static String receiptRoute(HybridAi.Source expertSource, HybridAi.Source verdictSource,
                                      boolean cloudFallback, boolean memorySettled) {
        if (memorySettled && expertSource == null && verdictSource == null) return LearnStore.ROUTE_PHONE;
        if (expertSource == HybridAi.Source.IN_CLOUD || verdictSource == HybridAi.Source.IN_CLOUD) {
            return LearnStore.ROUTE_CLOUD;
        }
        if (verdictSource == HybridAi.Source.ON_DEVICE && cloudFallback) return LearnStore.ROUTE_FALLBACK;
        if (verdictSource == HybridAi.Source.ON_DEVICE || expertSource == HybridAi.Source.ON_DEVICE) {
            return LearnStore.ROUTE_PHONE;
        }
        return null;
    }

    /**
     * A learned match this close is trusted without asking Gemini Nano: the phone answers at once.
     * Calibration set (380 photos): similarity ≥ 0.90 was the right plant 98.9% of the time, wrong
     * fires 0.8%. Learning benchmark (121 plant pairs): 35 of 35 right, while Nano had rejected 15
     * correct matches. Remote Config "learned_trust_sim" can move it.
     */
    public static final double TRUST_SIM = 0.90;

    public static boolean trustLearned(int learnedRow, double learnedSim, double trustSim) {
        return learnedRow >= 0 && !Double.isNaN(learnedSim) && learnedSim >= trustSim;
    }

    /** Step 1 is sure enough to let Gemini Nano settle it on the phone. */
    public static boolean isEasy(IdResult r, boolean pair) {
        return r.learnedRow >= 0 || (r.level == IdResult.Level.SPECIES && !pair);
    }

    /**
     * @param nanoOnDevice the quick check really ran on the phone (not the cloud fallback)
     * @param choice       Nano's answer: 1..n = option, 0 = none of these, -1 = unclear
     * @param shownRows    pack rows of the options Nano saw (option 1 first)
     * @param cloudRow     pack row of the species the cloud named, -1 = not a species of this pack
     */
    public static Agreement agreement(boolean nanoOnDevice, int choice, int[] shownRows, int cloudRow) {
        if (!nanoOnDevice || choice < 0 || choice > shownRows.length) return Agreement.NO_OPINION;
        boolean cloudShown = false;
        for (int r : shownRows) if (cloudRow >= 0 && r == cloudRow) cloudShown = true;
        if (choice == 0) return cloudShown ? Agreement.NANO_NONE : Agreement.CONSISTENT;
        return shownRows[choice - 1] == cloudRow ? Agreement.AGREE : Agreement.NANO_OTHER;
    }
}
