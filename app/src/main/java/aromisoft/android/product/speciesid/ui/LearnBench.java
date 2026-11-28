package aromisoft.android.product.speciesid.ui;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PairAnswer;
import aromisoft.android.product.speciesid.engine.PersonalMemory;
import aromisoft.android.product.speciesid.engine.Preprocessor;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.geo.PhotoContext;
import aromisoft.android.product.speciesid.hybrid.HybridAi;
import aromisoft.android.product.speciesid.hybrid.NameResolver;
import aromisoft.android.product.speciesid.hybrid.Routing;
import aromisoft.android.product.speciesid.pack.Pack;

/**
 * Learning benchmark (debug): does the phone need the cloud less once it has learned a plant?
 *
 * Input: species folders with photo pairs of the same plant, {@code <obs>_a.jpg} and {@code <obs>_b.jpg}
 * (tools/evalset/fetch_eval.py --pairs). Phase 1 teaches every "a" photo, as if the user or cloud
 * Gemini had confirmed it (an in-memory {@link PersonalMemory}; the phone's real learning store is not
 * touched). Phase 2 identifies every "b" photo twice, before and after learning, and follows the app's
 * routing: easy → Gemini Nano confirms on the phone; otherwise → cloud Gemini.
 * The cloud is asked at most once per photo (its answer is reused for the "after" route).
 * Not covered: the cloud's distinguishing notes (idea 2), which would need a cloud call per "a" photo.
 */
final class LearnBench {
    private static final int VERIFY_PHOTO_MAX = 512;
    private static final int EXPERT_PHOTO_MAX = 768;
    private static final PhotoContext NO_PLACE = new PhotoContext(Double.NaN, Double.NaN, 0, "none");

    interface Log {
        void line(String s);
    }

    /** One route (before or after learning) for one test photo. */
    static final class Route {
        String level;
        String top;
        boolean topOk;
        boolean easy;
        int nano = Integer.MIN_VALUE;   // Nano's choice (1 = step 1's answer), MIN = not asked
        String nanoErr;
        boolean settled;                // finished on the phone, no cloud call
        boolean finalOk;
    }

    static final class Row {
        String file, truth;
        final Route before = new Route(), after = new Route();
        boolean learned;                // the learned memory matched
        String learnedAs;
        double learnedSim = Double.NaN;
        boolean learnedOk;
        String cloudSci, cloudErr;
        boolean cloudAsked, cloudOk;
        String error;
    }

    private LearnBench() {}

    /** True when every photo is named like {@code 123_a.jpg} / {@code 123_b.jpg}. */
    static boolean isLearningSet(List<BenchmarkActivity.Photo> photos) {
        if (photos.isEmpty()) return false;
        for (BenchmarkActivity.Photo p : photos) {
            String n = p.name.toLowerCase(Locale.ROOT);
            if (!n.matches(".*_[ab]\\.(jpe?g|png|webp)")) return false;
        }
        return true;
    }

    private static String obsKey(BenchmarkActivity.Photo p) {
        return p.truth + "/" + p.name.substring(0, p.name.lastIndexOf('_'));
    }

    /** Runs both phases on the calling (worker) thread. */
    static List<Row> run(Context ctx, List<BenchmarkActivity.Photo> photos, Log log, StopFlag stop) {
        Map<String, BenchmarkActivity.Photo[]> pairs = new LinkedHashMap<>();
        for (BenchmarkActivity.Photo p : photos) {
            BenchmarkActivity.Photo[] ab = pairs.computeIfAbsent(obsKey(p), k -> new BenchmarkActivity.Photo[2]);
            ab[p.name.toLowerCase(Locale.ROOT).contains("_a.") ? 0 : 1] = p;
        }
        List<Row> rows = new ArrayList<>();
        PersonalMemory mine = null;
        Identifier id = null;

        // Phase 1: teach every "a" photo.
        int taught = 0;
        for (BenchmarkActivity.Photo[] ab : pairs.values()) {
            if (stop.stopped()) return rows;
            if (ab[0] == null || ab[1] == null) continue;
            try {
                Bitmap bm = Preprocessor.decode(ctx.getContentResolver(), ab[0].uri, Preprocessor.DECODE_MIN_SHORT);
                IdentifyPipeline.Outcome o = IdentifyPipeline.identify(bm, NO_PLACE, false);
                id = o.engine.pack.identifier;
                Species t = NameResolver.local(id, ab[0].truth);
                if (t == null) continue;
                if (mine == null) mine = new PersonalMemory(o.emb.length);
                mine.add(t.row, o.emb);
                taught++;
            } catch (Throwable ignored) {
                // skip unreadable photos
            }
        }
        log.line("Taught " + taught + " photos (one per plant). Now testing the second photo of each plant…");
        if (mine == null) return rows;

        // Phase 2: test every "b" photo, before and after learning.
        int i = 0, n = pairs.size();
        for (BenchmarkActivity.Photo[] ab : pairs.values()) {
            if (stop.stopped()) break;
            i++;
            if (ab[0] == null || ab[1] == null) continue;
            Row r = testOne(ctx, ab[1], mine);
            rows.add(r);
            log.line(String.format(Locale.ROOT, "%d/%d %s | before %s%s | after %s%s%s",
                    i, n, r.truth,
                    r.before.settled ? "phone " : "cloud ", r.before.finalOk ? "OK" : "x",
                    r.after.settled ? "phone " : "cloud ", r.after.finalOk ? "OK" : "x",
                    r.learned ? (r.learnedOk ? " (learned)" : " (learned WRONG)") : ""));
        }
        return rows;
    }

    interface StopFlag {
        boolean stopped();
    }

    private static Row testOne(Context ctx, BenchmarkActivity.Photo p, PersonalMemory mine) {
        Row r = new Row();
        r.file = p.truth + "/" + p.name;
        r.truth = p.truth;
        try {
            Bitmap bm = Preprocessor.decode(ctx.getContentResolver(), p.uri, Preprocessor.DECODE_MIN_SHORT);
            IdentifyPipeline.Outcome o = IdentifyPipeline.identify(bm, NO_PLACE, false);
            Identifier id = o.engine.pack.identifier;
            IdResult before = o.result;
            IdResult after = id.identify(o.emb, Double.NaN, Double.NaN, 0, mine);
            Bitmap small = BenchmarkActivity.scale(bm, VERIFY_PHOTO_MAX);

            fill(r.before, before, id, p, small);
            boolean nanoAsked = r.before.nano != Integer.MIN_VALUE || r.before.nanoErr != null;
            if (nanoAsked && sameShown(before, after, id)) {   // same question to Nano: reuse its answer
                copyNano(r.before, r.after);
                fill(r.after, after, id, p, null);
            } else {
                fill(r.after, after, id, p, small);
            }
            r.learned = after.learnedRow >= 0;
            if (r.learned) {
                r.learnedAs = id.species(after.learnedRow).scientific;
                r.learnedSim = after.learnedSim;
                r.learnedOk = BenchmarkActivity.same(r.learnedAs, p.truth);
            }

            // Cloud Gemini once, only if a route needs it.
            if (!r.before.settled || !r.after.settled) {
                r.cloudAsked = true;
                askCloud(r, before, id, BenchmarkActivity.scale(bm, EXPERT_PHOTO_MAX), p.truth);
            }
            r.before.finalOk = r.before.settled ? r.before.topOk : r.cloudOk;
            r.after.finalOk = r.after.settled ? r.after.topOk : r.cloudOk;
        } catch (Throwable t) {
            r.error = t.getClass().getSimpleName();
        }
        return r;
    }

    private static boolean sameShown(IdResult a, IdResult b, Identifier id) {
        boolean pa = PairAnswer.of(a, id.config()) != null, pb = PairAnswer.of(b, id.config()) != null;
        List<Species> sa = HybridPanel.shownFor(a, id, pa), sb = HybridPanel.shownFor(b, id, pb);
        if (sa.size() != sb.size()) return false;
        for (int k = 0; k < sa.size(); k++) if (sa.get(k).row != sb.get(k).row) return false;
        return true;
    }

    private static void copyNano(Route from, Route to) {
        to.nano = from.nano;
        to.nanoErr = from.nanoErr;
    }

    /** Step 1 answer of one route; asks Gemini Nano when the route is easy (and small != null). */
    private static void fill(Route rt, IdResult res, Identifier id, BenchmarkActivity.Photo p, Bitmap small)
            throws InterruptedException {
        boolean pair = PairAnswer.of(res, id.config()) != null;
        rt.level = res.learnedRow >= 0 ? "LEARNED" : pair ? "PAIR" : res.level.name();
        rt.easy = Routing.isEasy(res, pair);
        Species top = id.species(res.candidates.get(0).row);
        rt.top = top.scientific;
        rt.topOk = BenchmarkActivity.same(top.scientific, p.truth);
        if (Routing.trustLearned(res.learnedRow, res.learnedSim, Routing.TRUST_SIM)) {
            rt.level = "LEARNED_TRUSTED";   // the app answers at once, no Nano
            rt.settled = true;
            return;
        }
        if (rt.easy && small != null) {
            List<Species> shown = HybridPanel.shownFor(res, id, pair);
            List<String> options = new ArrayList<>();
            for (Species sp : shown) options.add(HybridPanel.promptName(sp));
            int[] order = HybridPanel.shuffledOrder(options.size(), p.name.hashCode());
            CountDownLatch done = new CountDownLatch(1);
            HybridAi.verify(small, options, order, null, false, new HybridAi.Callback<HybridAi.Verdict>() {
                @Override
                public void onResult(HybridAi.Verdict v) {
                    rt.nano = v.choice;
                    done.countDown();
                }

                @Override
                public void onError(Throwable error) {
                    rt.nanoErr = HybridAi.describe(error);
                    done.countDown();
                }
            });
            if (!done.await(90, TimeUnit.SECONDS) && rt.nanoErr == null) rt.nanoErr = "WAIT";
        }
        rt.settled = rt.easy && rt.nanoErr == null && rt.nano == 1;
    }

    private static void askCloud(Row r, IdResult res, Identifier id, Bitmap medium, String truth)
            throws InterruptedException {
        List<String> names = new ArrayList<>();
        List<Integer> pcts = new ArrayList<>();
        List<IdResult.Candidate> top5 = res.top(5);
        for (IdResult.Candidate c : top5) {
            names.add(HybridPanel.promptName(id.species(c.row)));
            pcts.add((int) Math.round(c.prob * 100));
        }
        Pack pack = NatureAskApp.get().pack();
        String region = HybridAi.regionName(pack != null ? pack.manifest.region : null);
        final HybridAi.Expert[] ex = new HybridAi.Expert[1];
        CountDownLatch done = new CountDownLatch(1);
        HybridAi.explain(medium, names, pcts, region, null, false, false, new HybridAi.Callback<HybridAi.Expert>() {
            @Override
            public void onResult(HybridAi.Expert x) {
                ex[0] = x;
                done.countDown();
            }

            @Override
            public void onError(Throwable error) {
                r.cloudErr = HybridAi.describe(error);
                done.countDown();
            }
        });
        if (!done.await(90, TimeUnit.SECONDS) && r.cloudErr == null) r.cloudErr = "WAIT";
        HybridAi.Expert x = ex[0];
        if (x == null) return;
        String sci = x.scientific;
        if ((sci == null || sci.isEmpty()) && x.candidate >= 1 && x.candidate <= top5.size()) {
            sci = id.species(top5.get(x.candidate - 1).row).scientific;
        }
        r.cloudSci = sci;
        Species cs = NameResolver.resolve(id, sci), ts = NameResolver.local(id, truth);
        r.cloudOk = cs != null && ts != null ? cs.row == ts.row : BenchmarkActivity.same(sci, truth);
        if (x.source != HybridAi.Source.IN_CLOUD) r.cloudErr = "OFFLINE_FALLBACK";
    }

    static String summary(List<Row> rows) {
        int n = 0, learned = 0, learnedOk = 0;
        int bPhone = 0, bPhoneOk = 0, bCloud = 0, bOk = 0;
        int aPhone = 0, aPhoneOk = 0, aCloud = 0, aOk = 0, cloudErr = 0;
        for (Row r : rows) {
            if (r.error != null) continue;
            n++;
            if (r.cloudErr != null) cloudErr++;
            if (r.learned) {
                learned++;
                if (r.learnedOk) learnedOk++;
            }
            if (r.before.settled) {
                bPhone++;
                if (r.before.finalOk) bPhoneOk++;
            } else bCloud++;
            if (r.before.finalOk) bOk++;
            if (r.after.settled) {
                aPhone++;
                if (r.after.finalOk) aPhoneOk++;
            } else aCloud++;
            if (r.after.finalOk) aOk++;
        }
        return "== Learning benchmark (" + n + " plants, 2nd photo after learning the 1st) ==\n"
                + BenchmarkActivity.line("Learned memory matched", learned, n)
                + BenchmarkActivity.line("  … of which the right plant", learnedOk, learned)
                + "-- before learning --\n"
                + BenchmarkActivity.line("Settled on the phone", bPhone, n)
                + BenchmarkActivity.line("  … of which correct", bPhoneOk, bPhone)
                + BenchmarkActivity.line("Cloud calls", bCloud, n)
                + BenchmarkActivity.line("Final answer correct", bOk, n)
                + "-- after learning --\n"
                + BenchmarkActivity.line("Settled on the phone", aPhone, n)
                + BenchmarkActivity.line("  … of which correct", aPhoneOk, aPhone)
                + BenchmarkActivity.line("Cloud calls", aCloud, n)
                + BenchmarkActivity.line("Final answer correct", aOk, n)
                + BenchmarkActivity.line("Cloud calls saved by learning", bCloud - aCloud, bCloud)
                + (cloudErr > 0 ? BenchmarkActivity.line("(cloud errors)", cloudErr, n) : "");
    }

    static void writeCsv(PrintWriter w, List<Row> rows) {
        w.println("file,truth,before_level,before_top,before_top_ok,before_easy,before_nano,before_settled,before_ok,"
                + "after_level,after_top,after_top_ok,after_easy,after_nano,after_settled,after_ok,"
                + "learned,learned_as,learned_sim,learned_ok,cloud_asked,cloud_scientific,cloud_ok,cloud_err,nano_err,error");
        for (Row r : rows) {
            w.println(String.join(",", q(r.file), q(r.truth),
                    q(r.before.level), q(r.before.top), b(r.before.topOk), b(r.before.easy), nano(r.before),
                    b(r.before.settled), b(r.before.finalOk),
                    q(r.after.level), q(r.after.top), b(r.after.topOk), b(r.after.easy), nano(r.after),
                    b(r.after.settled), b(r.after.finalOk),
                    b(r.learned), q(r.learnedAs), Double.isNaN(r.learnedSim) ? "" : String.format(Locale.ROOT, "%.3f", r.learnedSim),
                    b(r.learnedOk), b(r.cloudAsked), q(r.cloudSci), b(r.cloudOk), q(r.cloudErr),
                    q(r.before.nanoErr != null ? r.before.nanoErr : r.after.nanoErr), q(r.error)));
        }
        w.flush();
    }

    private static String nano(Route r) {
        return r.nano == Integer.MIN_VALUE ? "" : String.valueOf(r.nano);
    }

    private static String b(boolean v) {
        return v ? "1" : "0";
    }

    private static String q(String s) {
        return s == null ? "" : "\"" + s.replace("\"", "'") + "\"";
    }
}
