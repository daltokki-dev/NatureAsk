package aromisoft.android.product.speciesid.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Learning loop, part 1: photos that this phone has already confirmed ("cloud teaches the phone").
 *
 * Each memory is the image embedding of an earlier photo whose name was confirmed by cloud Gemini
 * (and not contradicted by Gemini Nano) or by the user. When a new photo is very close to one of them,
 * step 1 answers that species directly, so the case can be settled on the phone without a cloud call.
 *
 * The gate was tuned on 380 iNaturalist photos of 19 species (tools/learncalib, 2026-11-16):
 *   - another photo of the same plant: precision 0.96 when it fires
 *   - a plant whose species is not in memory: wrong fire 3.9% (Gemini Nano still checks every answer)
 *
 * Pure Java (no Android API) so it can be unit-tested on the JVM.
 */
public final class PersonalMemory {

    /** Minimum cosine similarity to an earlier confirmed photo. */
    public static final double MIN_SIM = 0.85;
    /** The best species must beat the best memory of any other species by this much. */
    public static final double MIN_GAP = 0.05;
    /** After a match, the learned species is lifted this far above the best other name similarity. */
    public static final double LIFT = 0.12;

    public static final class Match {
        public final int row;
        public final double sim;

        Match(int row, double sim) {
            this.row = row;
            this.sim = sim;
        }
    }

    private final List<float[]> embs = new ArrayList<>();
    private final List<Integer> rows = new ArrayList<>();
    private final int dim;

    public PersonalMemory(int dim) {
        this.dim = dim;
    }

    /** @param row  pack row of the confirmed species  @param emb unit-length image embedding */
    public void add(int row, float[] emb) {
        if (emb == null || emb.length != dim || row < 0) return;
        rows.add(row);
        embs.add(emb);
    }

    public int size() {
        return rows.size();
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    /** The confirmed species this photo matches, or null when no memory is close enough. */
    public Match match(float[] emb) {
        if (emb == null || emb.length != dim || rows.isEmpty()) return null;
        int bestRow = -1;
        double best = -2, second = -2;   // second = best similarity among OTHER species
        double[] perRow = new double[rows.size()];
        for (int i = 0; i < rows.size(); i++) perRow[i] = dot(embs.get(i), emb);
        for (int i = 0; i < rows.size(); i++) {
            if (perRow[i] > best) {
                best = perRow[i];
                bestRow = rows.get(i);
            }
        }
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i) != bestRow && perRow[i] > second) second = perRow[i];
        }
        if (best < MIN_SIM || best - second < MIN_GAP) return null;
        return new Match(bestRow, best);
    }

    /** Lifts the matched species above every other name similarity. */
    public static void lift(double[] sims, Match m) {
        double other = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < sims.length; i++) if (i != m.row && sims[i] > other) other = sims[i];
        sims[m.row] = Math.max(sims[m.row], other) + LIFT;
    }

    private static double dot(float[] a, float[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * (double) b[i];
        return s;
    }
}
