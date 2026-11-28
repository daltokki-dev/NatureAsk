package aromisoft.android.product.speciesid.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import aromisoft.android.product.speciesid.BuildConfig;
import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.engine.TaxonNames;
import aromisoft.android.product.speciesid.hybrid.HybridAi;
import aromisoft.android.product.speciesid.hybrid.HybridSettings;
import aromisoft.android.product.speciesid.hybrid.NameResolver;
import aromisoft.android.product.speciesid.hybrid.Routing;
import aromisoft.android.product.speciesid.hybrid.Knowledge;
import aromisoft.android.product.speciesid.hybrid.RemoteSettings;
import aromisoft.android.product.speciesid.learn.LearnFormat;
import aromisoft.android.product.speciesid.learn.LearnStore;
import aromisoft.android.product.speciesid.pack.Pack;

/**
 * v12 결과 화면의 '하이브리드 AI 확인' 카드.
 *  - 화면이 열리면 기기 안 Gemini Nano 로 BioCLIP 답을 검증한다(동의 전에는 기기 안에서만).
 *  - 검증이 '모두 아님'·다른 후보를 고르면 클라우드 Gemini 로 넘긴다(동의했으면 자동, 아니면 버튼).
 *  - 결과는 프로세스 안에만 보관한다(같은 기록을 다시 열면 다시 묻지 않는다). DB 에는 남기지 않는다.
 *  - AI 답은 사용자 정답과 섞지 않는다(결정 10). 여기 결과로 정답을 저장하지 않는다.
 *
 * Routing (online, cloud allowed):
 *  - Easy: step 1 is sure at species level, or matched a learned photo → Gemini Nano checks it on the
 *    phone; the cloud is called only if Nano disagrees.
 *  - Hard: genus/group level, low confidence or a two-way pair → cloud Gemini (~5 s). Gemini Nano is skipped here: in the 2026-11-18 benchmark it could not
 *    tell look-alikes apart (Remote Config "nano_on_hard_cases" turns the old parallel run back on).
 *  - Offline or no consent: Gemini Nano only.
 *  - The answer is marked "Not sure · add a photo" unless cloud Gemini was confident or the case was easy.
 *
 * Learning loop ("the cloud teaches, the phone learns"):
 *  - When cloud Gemini names a species with high confidence and Gemini Nano did not contradict it,
 *    the photo's embedding is stored as a confirmed example and the cloud's distinguishing note is
 *    stored as a hint (LearnStore). Otherwise the user can tap "Remember this answer".
 *  - Next time, step 1 matches the confirmed example, Gemini Nano checks it with the hint in its
 *    prompt, and the case is settled on the phone: one cloud call saved.
 */
final class HybridPanel {

    private static final int VERIFY_PHOTO_MAX = 512;   // 폰 안 확인: 작을수록 빠르다(v12 실기기 768 에서 8.7~12초)
    private static final int EXPERT_PHOTO_MAX = 768;   // 클라우드 정밀 확인
    private static final int EXPERT_CANDIDATES = 5;
    private static final int TIP_MAX = 3;          // learned notes per Nano prompt
    private static final int TIP_CHARS = 220;      // per note (Nano input limit is about 4000 tokens)

    /** 기록 하나의 하이브리드 확인 상태. 콜백은 메인 스레드에서만 바꾼다. */
    private static final class State {
        HybridAi.Verdict verdict;
        Throwable verifyError;
        boolean verifyRunning;
        long verifyStart;
        long expertStart;
        HybridAi.Expert expert;
        Throwable expertError;
        boolean expertRunning;
        boolean parallel;        // hard case: Nano and cloud started together
        boolean cloudFallback;   // cloud failed (e.g. daily limit): Gemini Nano answered on the phone instead
        String receiptSig;       // last route written to the hybrid receipt (write once per change)
        boolean manualAsk;       // the user tapped "Ask cloud Gemini": tell them what came back
        // plant card (pet safety, care, facts) for the answer: stored on the phone, used offline
        Knowledge knowledge;
        String knowledgeKey;     // species the card belongs to (or is being fetched for)
        boolean knowledgeLoading;
        boolean learnDecided;
        // learning loop
        int tipsUsed;
        long learnedAt;          // when the matched species was confirmed (result.learnedRow >= 0)
        boolean settled;         // learned match + Nano agreed → no cloud call needed
        boolean memorySettled;   // learned match close enough to trust at once (no Nano, no cloud)
        boolean taught;          // something was learned from this entry
        Species teachable;       // cloud answer the user may confirm ("Remember this answer")
        boolean teaching;
        Runnable onChange;

        void changed() {
            if (onChange != null) onChange.run();
        }
    }

    private static final Map<String, State> CACHE = new LinkedHashMap<String, State>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, State> eldest) {
            return size() > 30;
        }
    };

    private final AppCompatActivity act;
    private final View card;                 // status row (chips)
    private final View progress;          // Gemini sparkle shown while an AI works
    private final ShimmerTextView chip1;
    private final TextView chip2, caution, detailsToggle, details, action, ask;
    private final TextView title, scientific;
    private final View answerCard;
    private final android.widget.LinearLayout candidates;
    private boolean detailsOpen;

    private boolean attached = true;
    private final Runnable tick = () -> {
        State st = this.state;
        if (this.attached && st != null && (st.verifyRunning || st.expertRunning)) render();
    };
    private String key;
    private State state;
    private DexEntry entry;
    private IdResult result;
    private Identifier id;
    private boolean pair;
    private String lang;
    private List<Species> shown = new ArrayList<>();   // 검증에 쓴 후보(1번 = BioCLIP 1위)

    /** The hybrid route as step chips under the answer (live while checking). */
    private final android.widget.HorizontalScrollView routeScroll;
    private final android.widget.LinearLayout routeBar;
    private String routeSig = "";
    /** Step 1's answer, kept while cloud Gemini takes a closer look (the title says "Taking a closer look…"). */
    private CharSequence phoneTitle, phoneSci;

    HybridPanel(AppCompatActivity act) {
        this.act = act;
        card = act.findViewById(R.id.hybridCard);
        progress = act.findViewById(R.id.hybridProgress);
        chip1 = act.findViewById(R.id.hybridChip1);
        chip2 = act.findViewById(R.id.hybridChip2);
        caution = act.findViewById(R.id.hybridCaution);
        detailsToggle = act.findViewById(R.id.hybridDetailsToggle);
        ask = act.findViewById(R.id.hybridAsk);
        details = act.findViewById(R.id.hybridDetails);
        action = act.findViewById(R.id.hybridAction);
        routeScroll = act.findViewById(R.id.hybridRouteScroll);
        routeBar = act.findViewById(R.id.hybridRouteBar);
        title = act.findViewById(R.id.title);
        scientific = act.findViewById(R.id.scientific);
        answerCard = act.findViewById(R.id.answerCard);
        candidates = act.findViewById(R.id.candidates);
        detailsToggle.setOnClickListener(v -> {
            detailsOpen = !detailsOpen;
            render();
        });
    }

    /** Re-draw (e.g. after the candidate list was rebuilt). */
    void refresh() {
        render();
    }

    void detach() {
        cloudPick = null;
        attached = false;
        card.removeCallbacks(tick);
        if (state != null) state.onChange = null;
    }

    /** Cloud Gemini settled on a species of this pack (so the result screen can offer it for picking). */
    interface CloudPickListener {
        void onCloudPick(int row);
    }

    private CloudPickListener cloudPick;

    void bind(DexEntry e, IdResult r, Identifier id, boolean pair, CloudPickListener listener) {
        this.cloudPick = listener;
        boolean usable = id != null && r.candidates.size() >= 2
                && r.level != IdResult.Level.NOT_LIFE && r.level != IdResult.Level.OTHER_GROUP;
        if (!usable) {
            card.setVisibility(View.GONE);
            for (View v : new View[]{caution, detailsToggle, details, action}) v.setVisibility(View.GONE);
            return;
        }
        card.setVisibility(View.VISIBLE);
        this.entry = e;
        this.result = r;
        this.id = id;
        this.pair = pair;
        this.lang = aromisoft.android.product.speciesid.AppLang.get(act);
        shown = shownFor(r, id, pair);

        if (state != null) state.onChange = null;
        key = e.id + ":" + (e.resultJson == null ? 0 : e.resultJson.hashCode());
        State s = CACHE.get(key);
        if (s == null) {
            s = new State();
            CACHE.put(key, s);
        }
        state = s;
        state.onChange = () -> {
            if (attached && !act.isFinishing() && !act.isDestroyed()) render();
        };
        if (state.verdict == null && state.verifyError == null && !state.verifyRunning
                && state.expert == null && !state.expertRunning) {
            start(state);
        }
        loadLearnInfo(state);
        render();
    }

    /** Reads what the phone already learned about this entry / matched species (worker thread). */
    private void loadLearnInfo(State s) {
        final android.content.Context ctx = act.getApplicationContext();
        final long eid = entry.id;
        final String sci = result.learnedRow >= 0 ? id.species(result.learnedRow).scientific : null;
        NatureAskApp.worker().execute(() -> {
            LearnStore ls = LearnStore.get(ctx);
            final boolean has = ls.hasMemory(eid);
            final long at = sci != null ? ls.confirmedAt(sci) : 0;
            NatureAskApp.onMain(() -> {
                if (has) s.taught = true;
                if (at > 0) s.learnedAt = at;
                s.changed();
            });
        });
    }

    // ---- 실행 ----

    /**
     * Easy cases stay on the phone (Gemini Nano confirms step 1). Hard cases go straight to cloud
     * Gemini when online and allowed: the benchmark (2026-11-18, 257 photos) showed that Nano cannot
     * tell look-alike species apart (its non-top picks were right 3 of 49 times), so running it there
     * only cost ~10 s and battery. Offline, Nano still gives an on-device answer (marked unsure).
     */
    private void start(State s) {
        phoneTitle = null;
        phoneSci = null;
        // A plant this phone learned, matched very closely: answer at once on the phone.
        if (Routing.trustLearned(result.learnedRow, result.learnedSim, RemoteSettings.number(RemoteSettings.LEARNED_TRUST_SIM))) {
            s.memorySettled = true;
            markSettled(s);
            s.changed();
            return;
        }
        boolean consent = HybridSettings.cloudAiConsent(act);
        if (consent && !Routing.isEasy(result, pair) && HybridAi.isOnline(act)) {
            if (RemoteSettings.flag(RemoteSettings.NANO_ON_HARD_CASES)) {
                s.parallel = true;
                startVerify(s, false);   // Nano on the phone only: never a second cloud call
            }
            startExpert(s);
        } else {
            startVerify(s, consent);
        }
    }

    /** Step 1 was not sure and prompt variant B is on (Remote Config): candidates as hints only. */
    private boolean weakCandidates() {
        return RemoteSettings.flag(RemoteSettings.WEAK_CANDIDATE_HINTS)
                && result.learnedRow < 0 && !pair && result.level != IdResult.Level.SPECIES;
    }

    /** Candidates Gemini Nano chooses from (1 = step-1 top). */
    static List<Species> shownFor(IdResult r, Identifier id, boolean pair) {
        int n = (r.level == IdResult.Level.SPECIES || pair) ? 2 : 3;
        List<Species> out = new ArrayList<>();
        for (IdResult.Candidate c : r.top(n)) out.add(id.species(c.row));
        return out;
    }

    private void startVerify(State s, boolean cloud) {
        s.verifyRunning = true;
        s.verifyStart = System.currentTimeMillis();
        final List<String> options = new ArrayList<>();
        for (Species sp : shown) options.add(promptName(sp));
        final int[] order = shuffledOrder(options.size(), entry.id);
        final List<String> scis = new ArrayList<>();
        for (Species sp : shown) scis.add(sp.scientific);
        final android.content.Context ctx = act.getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            List<String> t;
            try {
                t = LearnStore.get(ctx).tipsFor(scis, TIP_MAX, TIP_CHARS);
            } catch (Throwable e) {
                t = null;
            }
            final List<String> tips = t;
            NatureAskApp.onMain(() -> runVerify(s, options, order, tips, cloud));
        });
    }

    private void runVerify(State s, List<String> options, int[] order, List<String> tips, boolean cloud) {
        s.tipsUsed = tips == null ? 0 : tips.size();
        withPhoto(VERIFY_PHOTO_MAX, photo -> {
            if (photo == null) {
                s.verifyRunning = false;
                s.verifyError = new IllegalStateException("photo");
                s.changed();
                return;
            }
            HybridAi.verify(photo, options, order, tips, cloud, new HybridAi.Callback<HybridAi.Verdict>() {
                @Override
                public void onResult(HybridAi.Verdict v) {
                    s.verifyRunning = false;
                    s.verdict = v;
                    if (!s.parallel && needsExpert(v) && HybridSettings.cloudAiConsent(act)
                            && s.expert == null && !s.expertRunning && s.expertError == null) {
                        startExpert(s);
                    } else if (!needsExpert(v) && result.learnedRow >= 0 && v.source == HybridAi.Source.ON_DEVICE) {
                        markSettled(s);
                    }
                    maybeLearn(s);
                    s.changed();
                }

                @Override
                public void onError(Throwable error) {
                    s.verifyRunning = false;
                    s.verifyError = error;
                    // Easy case on a phone without Nano goes to the cloud: say so when its limit is reached.
                    if (HybridAi.kind(error) == HybridAi.ErrorKind.QUOTA && !s.cloudFallback && !act.isFinishing()) {
                        android.widget.Toast.makeText(act, R.string.cloud_toast_quota, android.widget.Toast.LENGTH_LONG).show();
                    }
                    maybeLearn(s);
                    s.changed();
                }
            });
        });
    }

    private void startExpert(State s) {
        s.expertRunning = true;
        s.expertStart = System.currentTimeMillis();
        s.expertError = null;
        final List<String> names = new ArrayList<>();
        final List<Integer> pcts = new ArrayList<>();
        for (IdResult.Candidate c : result.top(EXPERT_CANDIDATES)) {
            names.add(promptName(id.species(c.row)));
            pcts.add((int) Math.round(c.prob * 100));
        }
        Pack pack = NatureAskApp.get().pack();
        final String region = HybridAi.regionName(pack != null ? pack.manifest.region : null);
        final Integer month = entry.month;
        final boolean korean = "ko".equals(lang);
        final boolean weak = weakCandidates();
        final Identifier ident = id;
        withPhoto(EXPERT_PHOTO_MAX, photo -> {
            if (photo == null) {
                s.expertRunning = false;
                s.expertError = new IllegalStateException("photo");
                s.changed();
                return;
            }
            HybridAi.explain(photo, names, pcts, region, month, korean, weak, new HybridAi.Callback<HybridAi.Expert>() {
                @Override
                public void onResult(HybridAi.Expert x) {
                    // Map an older or synonym name to the pack (GBIF, name only) before showing it.
                    NatureAskApp.worker().execute(() -> {
                        if (x.source == HybridAi.Source.IN_CLOUD) NameResolver.resolve(ident, x.scientific);
                        NatureAskApp.onMain(() -> apply(x));
                    });
                }

                private void apply(HybridAi.Expert x) {
                    s.expertRunning = false;
                    int before = currentRow(s);   // what the screen showed before the cloud answered
                    s.expert = x;
                    maybeLearn(s);
                    if (s.manualAsk) {
                        s.manualAsk = false;
                        announceCloud(x, before);
                    }
                    s.changed();
                }

                @Override
                public void onError(Throwable error) {
                    s.expertRunning = false;
                    s.expertError = error;
                    // Cloud failed (daily limit, network…): let Gemini Nano answer on the phone instead,
                    // and say why ("Cloud limit reached"). The answer is shown as "Not sure".
                    if (HybridAi.kind(error) == HybridAi.ErrorKind.QUOTA && !act.isFinishing()) {
                        android.widget.Toast.makeText(act, R.string.cloud_toast_quota, android.widget.Toast.LENGTH_LONG).show();
                    }
                    if (s.verdict == null && !s.verifyRunning) {
                        s.cloudFallback = true;
                        startVerify(s, false);
                    }
                    s.changed();
                }
            });
        });
        s.changed();
    }

    /** 클라우드로 정밀 확인. 처음이면 사진을 보내도 되는지 묻는다. */
    private void askExpert() {
        if (state == null || state.expertRunning) return;
        if (HybridSettings.cloudAiConsent(act)) {
            state.manualAsk = true;
            startExpert(state);
            return;
        }
        new AlertDialog.Builder(act)
                .setTitle(R.string.hybrid_consent_title)
                .setMessage(R.string.hybrid_consent_message)
                .setPositiveButton(R.string.hybrid_consent_ok, (d, w) -> {
                    HybridSettings.setCloudAiConsent(act, true);
                    if (state != null) {
                        state.manualAsk = true;
                        startExpert(state);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Pack row of the answer currently shown (Nano's pick, else step 1's species), or -1. */
    private int currentRow(State s) {
        HybridAi.Verdict v = s.verdict;
        if (v != null && v.choice >= 1 && v.choice <= shown.size()) return shown.get(v.choice - 1).row;
        if (result.level == IdResult.Level.SPECIES && !pair) return result.speciesRow;
        return -1;
    }

    /**
     * After a manual "Ask cloud Gemini": a short message with the outcome, and the Details opened,
     * so the user sees a result even when the cloud agrees and the answer does not change.
     */
    private void announceCloud(HybridAi.Expert x, int beforeRow) {
        Species sp = resolve(x);
        String secs = seconds(x.ms);
        String msg;
        if (x.source != HybridAi.Source.IN_CLOUD) {
            msg = act.getString(R.string.cloud_toast_offline, secs);
        } else if (sp != null && sp.row == beforeRow) {
            msg = act.getString(R.string.cloud_toast_same, secs);
        } else {
            String name = sp != null ? display(sp) : (!x.name.isEmpty() ? x.name : x.scientific);
            msg = act.getString(R.string.cloud_toast_new, name, secs);
        }
        android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_LONG).show();
        detailsOpen = true;
    }

    private boolean needsExpert(HybridAi.Verdict v) {
        if (v.choice <= 0) return true;                          // 모두 아님 / 알아볼 수 없음
        return result.level == IdResult.Level.SPECIES && !pair && v.choice != 1;   // 종 답과 다른 후보
    }

    // ---- learning loop ----

    /** A learned match was confirmed by Gemini Nano: settled on the phone, one cloud call saved. */
    private void markSettled(State s) {
        s.settled = true;
        final android.content.Context ctx = act.getApplicationContext();
        final long eid = entry.id;
        final String sci = id.species(result.learnedRow).scientific;
        NatureAskApp.worker().execute(() -> LearnStore.get(ctx).markSettled(eid, sci));
    }

    private Routing.Agreement agreement(State s, Species cloud) {
        HybridAi.Verdict v = s.verdict;
        if (v == null) return Routing.Agreement.NO_OPINION;
        int[] rows = new int[shown.size()];
        for (int i = 0; i < rows.length; i++) rows[i] = shown.get(i).row;
        return Routing.agreement(v.source == HybridAi.Source.ON_DEVICE, v.choice, rows, cloud != null ? cloud.row : -1);
    }

    /**
     * Once the cloud has answered and Nano has finished (or failed), decide what to learn:
     * high confidence and Nano agreed (or had nothing against it) → learn automatically;
     * otherwise offer "Remember this answer".
     */
    private void maybeLearn(State s) {
        HybridAi.Expert x = s.expert;
        if (x == null || s.verifyRunning || s.learnDecided) return;
        s.learnDecided = true;
        if (x.source != HybridAi.Source.IN_CLOUD || s.taught) return;   // only the cloud teaches
        final Species sp = resolve(x);
        if (sp == null) return;   // not a species of this region pack
        // Learn automatically only when all three agree: step 1's top candidate, Gemini Nano and
        // cloud Gemini (confident). Two AIs can be wrong together; otherwise the user teaches the
        // phone by picking the right candidate.
        Routing.Agreement a = agreement(s, sp);
        boolean high = "high".equals(x.confidence);
        boolean step1Top = !result.candidates.isEmpty() && result.candidates.get(0).row == sp.row;
        if (high && a == Routing.Agreement.AGREE && step1Top) {
            teach(s, sp, LearnFormat.EV_CLOUD_NANO, x);
        }
    }

    /** The species of this pack that the cloud named (by candidate number, else by scientific name). */
    private Species resolve(HybridAi.Expert x) {
        int n = Math.min(EXPERT_CANDIDATES, result.candidates.size());
        // The name the cloud wrote wins over its candidate number (the number may point at a wrong hint).
        Species byName = NameResolver.cached(id, x.scientific);
        if (byName != null) return byName;
        if (x.candidate >= 1 && x.candidate <= n && (x.scientific == null || x.scientific.trim().isEmpty())) {
            return id.species(result.candidates.get(x.candidate - 1).row);
        }
        return null;
    }

    private void teach(State s, Species sp, String evidence, HybridAi.Expert x) {
        if (s.teaching) return;
        s.teaching = true;
        final android.content.Context ctx = act.getApplicationContext();
        final DexEntry e = entry;
        Species top = id.species(result.candidates.get(0).row);
        final String versus = top.row != sp.row ? top.scientific : null;
        Pack pack = NatureAskApp.get().pack();
        final String packId = pack != null ? pack.manifest.packId : null;
        final String teacher = BuildConfig.AI_EXPERT_CLOUD_MODEL;
        NatureAskApp.worker().execute(() -> {
            boolean ok;
            try {
                LearnStore ls = LearnStore.get(ctx);
                ok = ls.addMemory(e, sp, evidence, teacher, x.confidence);
                if (ok) ls.addHint(e.id, sp.scientific, versus, x.features, x.lookalikes, teacher, packId);
            } catch (Throwable t) {
                ok = false;
            }
            final boolean done = ok;
            NatureAskApp.onMain(() -> {
                s.teaching = false;
                if (done) {
                    s.taught = true;
                    s.teachable = null;
                }
                s.changed();
            });
        });
    }

    // ---- 그리기 (lite: answer + chips; everything else folded into Details) ----

    private void render() {
        State s = state;
        if (s == null) return;
        boolean busy = s.verifyRunning || s.expertRunning;
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        chip1.setShimmering(busy);
        card.removeCallbacks(tick);
        if (busy) card.postDelayed(tick, 1000);   // count seconds while waiting

        if (!busy) recordReceipt(s);

        // 1) The answer: cloud Gemini's if it has one, else Gemini Nano's pick, else step 1's.
        HybridAi.Expert x = s.expert;
        HybridAi.Verdict v = s.verdict;
        Species finalSp = null;
        if (x != null && !(x.name.isEmpty() && x.scientific.isEmpty())) {
            setAnswer(!x.name.isEmpty() ? x.name : x.scientific);
            setOrHide(scientific, !x.name.isEmpty() ? x.scientific : "");
            finalSp = resolve(x);
            if (finalSp != null && cloudPick != null) {
                final int row = finalSp.row;
                card.post(() -> { if (cloudPick != null) cloudPick.onCloudPick(row); });
            }
        } else if (v != null && v.choice >= 1 && v.choice <= shown.size()) {
            finalSp = shown.get(v.choice - 1);
            setAnswer(display(finalSp));
            setOrHide(scientific, finalSp.scientific);
        } else if (s.expertRunning && !s.memorySettled) {
            // Hard photo: do not headline step 1's guess (often a group like "Family …") while the
            // cloud is still looking. Show it small instead.
            if (phoneTitle == null) {
                phoneTitle = title.getText();
                phoneSci = scientific.getText();
            }
            setAnswer(act.getString(R.string.title_checking));
            setOrHide(scientific, phoneTitle.length() > 0
                    ? act.getString(R.string.title_phone_guess, phoneTitle) : "");
        } else if (phoneTitle != null) {
            setAnswer(phoneTitle.toString());   // the cloud did not answer: back to step 1's answer
            setOrHide(scientific, phoneSci != null ? phoneSci.toString() : "");
        }
        markCandidate(finalSp != null ? finalSp.row : -1);
        renderUnsure(s, busy);
        if (finalSp != null) {
            final int row = finalSp.row;
            answerCard.setOnClickListener(c -> SpeciesDetailActivity.open(act, row, entry.id));
        }

        // 2) While checking: "checking… n s". When done, who answered and how fast moves into Details.
        if (busy) {
            card.setVisibility(View.VISIBLE);
            long since = Math.min(s.verifyRunning ? s.verifyStart : Long.MAX_VALUE,
                    s.expertRunning ? s.expertStart : Long.MAX_VALUE);
            int res = s.verifyRunning && s.expertRunning ? R.string.chip_checking_both
                    : s.expertRunning ? R.string.chip_checking_cloud : R.string.chip_checking_nano;
            chip1.setText(act.getString(res, elapsed(since)));
            chip2.setVisibility(View.GONE);
        } else {
            card.setVisibility(View.GONE);
        }

        // 3) Safety line (same single line as before): pet/child risk from the plant card, else the
        //    cloud's caution. Nothing is shown when there is no risk.
        String[] target = busy ? null : target(s, finalSp);
        if (target != null) ensureKnowledge(s, target[0], target[1]);
        Knowledge k = target != null && s.knowledge != null
                && LearnStore.key(target[0]).equals(LearnStore.key(s.knowledge.scientific)) ? s.knowledge : null;
        // The plant card decides when there is one (it may say "safe": then no line at all, so the
        // screen never contradicts the Ask answers). The cloud's caution only fills in without a card.
        String risk;
        if (k != null) risk = riskLine(k);
        else if (s.knowledgeLoading) risk = null;   // wait for the card instead of flashing a warning
        else risk = x != null && !x.caution.isEmpty() ? "⚠ " + x.caution : null;
        setOrHide(caution, risk != null ? risk : "");

        // 3-1) "Ask" opens follow-up questions (answered by Gemini Nano from the stored plant card).
        ask.setVisibility(target != null ? View.VISIBLE : View.GONE);
        if (target != null) {
            final String sci = target[0], name = target[1];
            ask.setOnClickListener(c -> AskSheet.show(act, sci, name));
        }

        // 4) Details (folded): why, look-alikes, timings, privacy.
        String more = busy ? null : detailsText(s, finalSp, k);
        detailsToggle.setVisibility(more != null ? View.VISIBLE : View.GONE);
        detailsToggle.setText(detailsOpen ? R.string.details_hide : R.string.details_show);
        details.setVisibility(more != null && detailsOpen ? View.VISIBLE : View.GONE);
        details.setText(more != null ? sectioned(more) : "");
        android.text.util.Linkify.addLinks(details, android.text.util.Linkify.WEB_URLS);

        // 4-1) The route as step chips: Phone → Gemini Nano → Cloud, live while checking.
        renderRoute(s, busy);

        // 5) One small action: ask the cloud / retry / remember the cloud's answer.
        // (Picking the right answer happens in the candidate list below.)
        boolean canAsk = x == null && !s.expertRunning && !s.verifyRunning;
        action.setVisibility(canAsk ? View.VISIBLE : View.GONE);
        if (canAsk) {
            action.setText(s.expertError != null ? R.string.action_retry : R.string.action_ask_cloud);
            action.setOnClickListener(c -> askExpert());
        }
    }

    /** Hybrid receipt: which AI answered this identification (one row per entry, latest wins). */
    private void recordReceipt(State s) {
        HybridAi.Expert x = s.expert;
        HybridAi.Verdict v = s.verdict;
        String route = Routing.receiptRoute(x != null ? x.source : null, v != null ? v.source : null,
                s.cloudFallback, s.memorySettled);
        if (route == null) return;
        long nanoMs = v != null && v.source == HybridAi.Source.ON_DEVICE ? v.ms : 0;
        long cloudMs = x != null && x.source == HybridAi.Source.IN_CLOUD ? x.ms
                : v != null && v.source == HybridAi.Source.IN_CLOUD ? v.ms : 0;
        String sig = route + nanoMs + "/" + cloudMs;
        if (sig.equals(s.receiptSig)) return;
        s.receiptSig = sig;
        final long id = entry.id;
        final android.content.Context ctx = act.getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            try {
                LearnStore.get(ctx).recordRoute(id, route, nanoMs, cloudMs);
            } catch (Throwable ignored) {
                // the receipt is a nice-to-have
            }
        });
    }

    /** "Not sure · add a photo" on the hero when the AI that answered was not confident. */
    private void renderUnsure(State s, boolean busy) {
        TextView pill = act.findViewById(R.id.answerUnsure);
        if (pill == null) return;
        HybridAi.Expert x = s.expert;
        boolean hasExpert = x != null && !(x.name.isEmpty() && x.scientific.isEmpty());
        HybridAi.Verdict v = s.verdict;
        boolean nanoPicked = !hasExpert && v != null && v.choice >= 1 && v.choice <= shown.size();
        boolean unsure = !busy && Routing.unsure(Routing.isEasy(result, pair),
                hasExpert ? x.source : null, hasExpert ? x.confidence : "", nanoPicked);
        pill.setVisibility(unsure ? View.VISIBLE : View.GONE);
        if (!unsure) return;
        View more = act.findViewById(R.id.btnMorePhoto);
        boolean canAdd = more != null && entry.photo2 == null;
        // Say what to photograph next (cloud Gemini's hint when it gave one, else a general tip).
        String hint = hasExpert && x.nextPhoto != null ? x.nextPhoto.trim() : "";
        if (!canAdd) pill.setText(R.string.answer_unsure);
        else if (hint.isEmpty()) pill.setText(R.string.answer_unsure_more);
        else pill.setText(act.getString(R.string.answer_unsure_hint, hint));
        pill.setOnClickListener(canAdd ? c -> more.performClick() : null);
        pill.setClickable(canAdd);
    }

    /** Replaces the answer with a short cross-fade when it actually changes (e.g. the cloud corrected step 1). */
    private String lastAnswer;

    private void setAnswer(String text) {
        if (text.contentEquals(title.getText())) return;
        boolean animate = title.getText().length() > 0 && title.isAttachedToWindow() && !text.equals(lastAnswer);
        lastAnswer = text;
        if (!animate) {   // first draw, or the screen was just re-rendered with the same answer
            title.animate().cancel();
            title.setAlpha(1f);
            title.setText(text);
            return;
        }
        title.animate().cancel();
        title.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            title.setText(text);
            title.animate().alpha(1f).setDuration(220).start();
        }).start();
    }

    /** Puts a check mark on the candidate the AIs settled on. */
    private void markCandidate(int row) {
        if (candidates == null) return;
        for (int i = 0; i < candidates.getChildCount(); i++) {
            View r = candidates.getChildAt(i);
            View mark = r.findViewById(R.id.candAi);
            if (mark != null) mark.setVisibility(row >= 0 && Integer.valueOf(row).equals(r.getTag()) ? View.VISIBLE : View.GONE);
        }
    }

    private String sourceChip(State s) {
        HybridAi.Expert x = s.expert;
        if (s.memorySettled && x == null && s.verdict == null) return act.getString(R.string.chip_memory);
        if (x != null) {
            return act.getString(x.source == HybridAi.Source.IN_CLOUD ? R.string.chip_cloud : R.string.chip_offline,
                    seconds(x.ms));
        }
        HybridAi.Verdict v = s.verdict;
        String why = s.cloudFallback && s.expertError != null ? cloudFailure(s.expertError) + " · " : "";
        if (v != null) {
            if (v.choice <= 0) return why + act.getString(R.string.chip_nano_unsure);
            if (!why.isEmpty()) return why + act.getString(R.string.chip_nano, seconds(v.ms));
            return act.getString(v.source == HybridAi.Source.ON_DEVICE ? R.string.chip_nano : R.string.chip_cloud,
                    seconds(v.ms));
        }
        Throwable t = s.expertError != null ? s.expertError : s.verifyError;
        if (t != null) {
            switch (HybridAi.kind(t)) {
                case DEVICE_UNAVAILABLE: return act.getString(R.string.chip_err_device);
                case QUOTA: return act.getString(R.string.chip_err_quota);
                case TIMEOUT: return act.getString(R.string.chip_err_timeout);
                default: return act.getString(R.string.chip_err);
            }
        }
        return act.getString(R.string.chip_step1);
    }

    /**
     * This answer's path through the hybrid pipeline, e.g.
     * "Route: Phone 0.3 s → Gemini Nano 9.8 s ✓ → Cloud not needed".
     */
    private String routeLine(State s) {
        List<String> p = new ArrayList<>();
        p.add(act.getString(R.string.route_phone, seconds(entry.inferMs)));
        HybridAi.Verdict v = s.verdict;
        HybridAi.Expert x = s.expert;
        boolean cloudUsed = false;
        if (s.memorySettled) {
            p.add(act.getString(R.string.route_memory));
        }
        if (v != null) {
            boolean ok = v.choice == 1;
            if (v.source == HybridAi.Source.IN_CLOUD) {
                cloudUsed = true;
                p.add(act.getString(R.string.route_cloud, seconds(v.ms)) + (ok ? " ✓" : ""));
            } else {
                p.add(act.getString(R.string.route_nano, seconds(v.ms)) + (ok ? " ✓" : v.choice == 0 ? " ?" : " ✗"));
            }
        } else if (s.verifyError != null && !s.memorySettled) {
            p.add(act.getString(R.string.route_nano_failed));
        }
        if (x != null) {
            if (x.source == HybridAi.Source.IN_CLOUD) {
                cloudUsed = true;
                p.add(act.getString(R.string.route_cloud, seconds(x.ms)));
            } else {
                p.add(act.getString(R.string.route_nano, seconds(x.ms)));
            }
        } else if (s.expertError != null) {
            cloudUsed = true;
            p.add(cloudFailure(s.expertError));
        }
        if (!cloudUsed && (s.memorySettled || (v != null && v.source == HybridAi.Source.ON_DEVICE && v.choice == 1))) {
            p.add(act.getString(R.string.route_no_cloud));
        }
        if (p.size() < 2) return "";
        return act.getString(R.string.route_title) + " " + android.text.TextUtils.join(" → ", p);
    }

    // ---- route chips ----

    private static final int CHIP_PHONE = 0, CHIP_NANO = 1, CHIP_CLOUD = 2, CHIP_MEMORY = 3;
    private static final int ST_DONE = 0, ST_RUNNING = 1, ST_SKIPPED = 2, ST_FAILED = 3;

    /** One step of the route: {kind, state} plus its label. */
    private static final class Chip {
        final int kind, state;
        final String label;

        Chip(int kind, int state, String label) {
            this.kind = kind;
            this.state = state;
            this.label = label;
        }
    }

    private List<Chip> routeChips(State s, boolean busy) {
        List<Chip> c = new ArrayList<>();
        c.add(new Chip(CHIP_PHONE, ST_DONE, act.getString(R.string.route_chip_phone, seconds(entry.inferMs))));
        if (s.memorySettled) c.add(new Chip(CHIP_MEMORY, ST_DONE, act.getString(R.string.route_chip_memory)));
        HybridAi.Verdict v = s.verdict;
        HybridAi.Expert x = s.expert;
        boolean cloudUsed = false;
        if (s.verifyRunning) {
            c.add(new Chip(CHIP_NANO, ST_RUNNING, act.getString(R.string.route_chip_nano_running, elapsed(s.verifyStart))));
        } else if (v != null) {
            String mark = v.choice == 1 ? " ✓" : v.choice == 0 ? " ?" : " ✗";
            if (v.source == HybridAi.Source.IN_CLOUD) {
                cloudUsed = true;
                c.add(new Chip(CHIP_CLOUD, ST_DONE, act.getString(R.string.route_chip_cloud, seconds(v.ms)) + mark));
            } else {
                c.add(new Chip(CHIP_NANO, v.choice == 1 ? ST_DONE : ST_FAILED,
                        act.getString(R.string.route_chip_nano, seconds(v.ms)) + mark));
            }
        } else if (s.verifyError != null && !s.memorySettled) {
            c.add(new Chip(CHIP_NANO, ST_FAILED, act.getString(R.string.route_nano_failed)));
        }
        if (s.expertRunning) {
            cloudUsed = true;
            c.add(new Chip(CHIP_CLOUD, ST_RUNNING, act.getString(R.string.route_chip_cloud_running, elapsed(s.expertStart))));
        } else if (x != null) {
            if (x.source == HybridAi.Source.IN_CLOUD) {
                cloudUsed = true;
                c.add(new Chip(CHIP_CLOUD, ST_DONE, act.getString(R.string.route_chip_cloud, seconds(x.ms))));
            } else {
                c.add(new Chip(CHIP_NANO, ST_DONE, act.getString(R.string.route_chip_nano, seconds(x.ms))));
            }
        } else if (s.expertError != null) {
            cloudUsed = true;
            c.add(new Chip(CHIP_CLOUD, ST_FAILED, "☁ " + cloudFailure(s.expertError)));
        }
        if (!busy && !cloudUsed && (s.memorySettled || (v != null && v.source == HybridAi.Source.ON_DEVICE && v.choice == 1))) {
            c.add(new Chip(CHIP_CLOUD, ST_SKIPPED, act.getString(R.string.route_chip_no_cloud)));
        }
        return c;
    }

    private void renderRoute(State s, boolean busy) {
        if (routeBar == null || routeScroll == null) return;
        List<Chip> chips = routeChips(s, busy);
        if (chips.size() < 2) {
            routeScroll.setVisibility(View.GONE);
            routeSig = "";
            return;
        }
        StringBuilder sig = new StringBuilder();
        for (Chip c : chips) sig.append(c.kind).append(c.state).append(c.label).append('|');
        routeScroll.setVisibility(View.VISIBLE);
        if (sig.toString().equals(routeSig)) return;
        routeSig = sig.toString();
        routeBar.removeAllViews();
        float dp = act.getResources().getDisplayMetrics().density;
        for (int i = 0; i < chips.size(); i++) {
            if (i > 0) {
                TextView arrow = new TextView(act);
                arrow.setText("›");
                arrow.setTextSize(16);
                arrow.setTextColor(act.getColor(R.color.ink_faint));
                arrow.setPadding(Math.round(6 * dp), 0, Math.round(6 * dp), 0);
                routeBar.addView(arrow);
            }
            routeBar.addView(chipView(chips.get(i), dp));
        }
        routeContentDescription(chips);
    }

    private TextView chipView(Chip c, float dp) {
        TextView t = new TextView(act);
        t.setText(c.label);
        t.setTextSize(12);
        t.setSingleLine(true);
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setPadding(Math.round(10 * dp), Math.round(5 * dp), Math.round(10 * dp), Math.round(5 * dp));
        int ink, fill, line;
        switch (c.state) {
            case ST_RUNNING:
                ink = act.getColor(R.color.ai_badge);
                fill = act.getColor(R.color.ai_badge_soft);
                line = act.getColor(R.color.ai_badge);
                break;
            case ST_SKIPPED:
                ink = act.getColor(R.color.ink_faint);
                fill = 0;
                line = act.getColor(R.color.hairline);
                break;
            case ST_FAILED:
                ink = act.getColor(R.color.warn_ink);
                fill = act.getColor(R.color.warn_bg);
                line = act.getColor(R.color.warn_line);
                break;
            default:
                boolean cloud = c.kind == CHIP_CLOUD;
                ink = act.getColor(cloud ? R.color.ai_badge : R.color.accent);
                fill = act.getColor(cloud ? R.color.ai_badge_soft : R.color.accent_soft);
                line = fill;
        }
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(14 * dp);
        bg.setColor(fill);
        bg.setStroke(Math.max(1, Math.round(dp)), line);
        t.setBackground(bg);
        t.setTextColor(ink);
        return t;
    }

    private void routeContentDescription(List<Chip> chips) {
        List<String> parts = new ArrayList<>();
        for (Chip c : chips) parts.add(c.label);
        routeBar.setContentDescription(act.getString(R.string.route_title) + " " + android.text.TextUtils.join(", ", parts));
    }

    /** Details: bold the short "Label:" at the start of a line (Look-alikes:, Care:, …). */
    private static CharSequence sectioned(String text) {
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(text);
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = text.length();
            int colon = text.indexOf(':', start);
            if (colon > start && colon < end && colon - start <= 24 && !text.startsWith("http", start)) {
                b.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, colon + 1,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            start = end + 1;
        }
        return b;
    }

    /** Why the cloud did not answer, in a few words ("Cloud limit reached"). */
    private String cloudFailure(Throwable t) {
        switch (HybridAi.kind(t)) {
            case QUOTA: return act.getString(R.string.chip_err_quota);
            case TIMEOUT: return act.getString(R.string.chip_err_timeout);
            default: return act.getString(R.string.chip_err_cloud);
        }
    }

    private String secondChip(State s, Species finalSp) {
        List<String> parts = new ArrayList<>();
        if (result.learnedRow >= 0 && s.settled) parts.add(act.getString(R.string.chip_learned_settled));
        HybridAi.Expert x = s.expert;
        if (x != null && x.source == HybridAi.Source.IN_CLOUD) {
            switch (agreement(s, finalSp)) {
                case AGREE: parts.add(act.getString(R.string.chip_agree)); break;
                case CONSISTENT: parts.add(act.getString(R.string.chip_consistent)); break;
                case NANO_OTHER:
                case NANO_NONE: parts.add(act.getString(R.string.chip_disagree)); break;
                default: break;
            }
        } else if (x == null && s.verdict != null && s.verdict.choice == 1 && Routing.isEasy(result, pair)) {
            parts.add(act.getString(R.string.chip_confirmed));
        }
        if (s.taught && result.learnedRow < 0) parts.add(act.getString(R.string.chip_taught));
        return parts.isEmpty() ? "" : android.text.TextUtils.join(" · ", parts);
    }

    /** Everything a curious user (or a judge) may want, folded by default. */
    private String detailsText(State s, Species finalSp, Knowledge k) {
        StringBuilder b = new StringBuilder();
        String route = routeLine(s);
        String second = secondChip(s, finalSp);
        if (!route.isEmpty()) {
            // the route line already carries who answered and how long it took
            b.append(route).append("\n");
            if (!second.isEmpty()) b.append(second).append("\n");
            b.append("\n");
        } else {
            b.append(sourceChip(s));
            if (!second.isEmpty()) b.append("  ").append(second);
            b.append("\n\n");
        }
        HybridAi.Expert x = s.expert;
        if (x != null) {
            if (!x.features.isEmpty()) b.append(x.features).append("\n\n");
            if (!x.lookalikes.isEmpty()) b.append(act.getString(R.string.hybrid_lookalikes, x.lookalikes)).append("\n\n");
            if (x.nextPhoto != null && !x.nextPhoto.isEmpty()) {
                b.append(act.getString(R.string.details_next_photo, x.nextPhoto)).append("\n\n");
            }
        }
        if (result.learnedRow >= 0) {
            int pct = (int) Math.round(Math.max(0, result.learnedSim) * 100);
            b.append(act.getString(R.string.details_learned, pct)).append('\n');
        }
        if (s.tipsUsed > 0) {
            b.append(act.getResources().getQuantityString(R.plurals.learn_tips_used, s.tipsUsed, s.tipsUsed)).append('\n');
        }
        HybridAi.Verdict v = s.verdict;
        if (v != null) {
            b.append(act.getString(R.string.details_nano, verdictShort(v), seconds(v.ms))).append('\n');
        }
        if (x != null && route.isEmpty()) {
            b.append(act.getString(R.string.details_cloud, seconds(x.ms))).append('\n');
        }
        if (k != null) {
            while (b.length() > 0 && b.charAt(b.length() - 1) == '\n') b.setLength(b.length() - 1);
            b.append("\n\n").append(knowledgeText(k));
        }
        if (b.length() == 0) return null;
        b.append('\n').append(act.getString(R.string.hybrid_privacy));
        return b.toString().trim();
    }

    // ---- plant card (pet safety, care) ----

    /** The plant the answer is about: {scientific, display name}, or null when there is none yet. */
    private String[] target(State s, Species finalSp) {
        HybridAi.Expert x = s.expert;
        if (finalSp != null) {
            // Same name as the answer on screen: the cloud's name in the user's language when the pack
            // has none (e.g. a Korean name missing from the pack).
            boolean cloudNamed = x != null && !x.name.isEmpty() && resolve(x) == finalSp;
            String name = cloudNamed && !hasLocalName(finalSp) ? x.name : display(finalSp);
            return new String[]{finalSp.scientific, name};
        }
        if (x != null && !x.scientific.isEmpty() && x.scientific.trim().indexOf(' ') > 0) {
            return new String[]{x.scientific, x.name.isEmpty() ? x.scientific : x.name};
        }
        if (result.level == IdResult.Level.SPECIES && !pair && result.speciesRow >= 0) {
            Species sp = id.species(result.speciesRow);
            return new String[]{sp.scientific, display(sp)};
        }
        return null;
    }

    /** The pack has a common name for this species in the app's language. */
    private boolean hasLocalName(Species sp) {
        String n = "ko".equals(lang) ? sp.nameKo : sp.nameEn;
        return n != null && !n.trim().isEmpty();
    }

    /** Loads the stored plant card, or fetches it once from the cloud when online and allowed. */
    private void ensureKnowledge(State s, String sci, String name) {
        String key = LearnStore.key(sci);
        if (key.equals(s.knowledgeKey)) return;   // already loaded or loading
        s.knowledgeKey = key;
        s.knowledge = null;
        s.knowledgeLoading = true;
        final android.content.Context ctx = act.getApplicationContext();
        final boolean korean = "ko".equals(lang);
        final boolean canFetch = HybridSettings.cloudAiConsent(act)
                && RemoteSettings.flag(RemoteSettings.KNOWLEDGE_ENABLED) && HybridAi.isOnline(act);
        NatureAskApp.worker().execute(() -> {
            Knowledge cached = LearnStore.get(ctx).knowledge(sci, korean ? "ko" : "en");
            NatureAskApp.onMain(() -> {
                if (!key.equals(s.knowledgeKey)) return;
                if (cached != null || !canFetch) {
                    s.knowledge = cached;
                    s.knowledgeLoading = false;
                    s.changed();
                    return;
                }
                HybridAi.knowledge(sci, name, korean, new HybridAi.Callback<Knowledge>() {
                    @Override
                    public void onResult(Knowledge k) {
                        NatureAskApp.worker().execute(() -> LearnStore.get(ctx).putKnowledge(k));
                        if (!key.equals(s.knowledgeKey)) return;
                        s.knowledge = k;
                        s.knowledgeLoading = false;
                        s.changed();
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (!key.equals(s.knowledgeKey)) return;
                        s.knowledgeLoading = false;
                        s.changed();
                    }
                });
            });
        });
    }

    /** "⚠ Toxic to cats and dogs" — only when there is a risk. */
    private String riskLine(Knowledge k) {
        List<String> who = new ArrayList<>();
        if (Knowledge.risky(k.cats)) who.add(act.getString(R.string.who_cats));
        if (Knowledge.risky(k.dogs)) who.add(act.getString(R.string.who_dogs));
        if (Knowledge.risky(k.children)) who.add(act.getString(R.string.who_children));
        if (who.isEmpty()) return null;
        boolean severe = Knowledge.TOXIC.equals(k.cats) || Knowledge.TOXIC.equals(k.dogs)
                || Knowledge.TOXIC.equals(k.children);
        return act.getString(severe ? R.string.risk_line : R.string.risk_line_mild, android.text.TextUtils.join(act.getString(R.string.who_sep), who));
    }

    private String levelText(String level) {
        switch (level) {
            case Knowledge.TOXIC: return act.getString(R.string.level_toxic);
            case Knowledge.MILD: return act.getString(R.string.level_mild);
            case Knowledge.SAFE: return act.getString(R.string.level_safe);
            default: return act.getString(R.string.level_unknown);
        }
    }

    private String knowledgeText(Knowledge k) {
        StringBuilder b = new StringBuilder();
        b.append(act.getString(R.string.card_safety, levelText(k.cats), levelText(k.dogs), levelText(k.children)))
                .append('\n');
        if (!k.toxicParts.isEmpty()) b.append(k.toxicParts).append('\n');
        if (!k.light.isEmpty() || !k.water.isEmpty()) {
            b.append(act.getString(R.string.card_care, k.light, k.water)).append('\n');
        }
        if (!k.careTip.isEmpty()) b.append(k.careTip).append('\n');
        b.append(act.getString(R.string.card_note)).append('\n');
        return b.toString();
    }

    private String verdictShort(HybridAi.Verdict v) {
        if (v.choice < 0) return act.getString(R.string.verdict_unclear);
        if (v.choice == 0) return act.getString(R.string.verdict_none);
        return display(shown.get(v.choice - 1));
    }

    private static void setOrHide(TextView v, String text) {
        boolean has = text != null && !text.isEmpty();
        v.setVisibility(has ? View.VISIBLE : View.GONE);
        v.setText(has ? text : "");
    }

    private String display(Species s) {
        return TaxonNames.species(s, lang).primary;
    }

    static String promptName(Species s) {
        return s.nameEn != null && !s.nameEn.isEmpty() ? s.scientific + " (" + s.nameEn + ")" : s.scientific;
    }

    private static long elapsed(long start) {
        return Math.max(0, (System.currentTimeMillis() - start) / 1000);
    }

    private static String seconds(long ms) {
        return String.format(Locale.ROOT, "%.1f", ms / 1000.0);
    }

    /** 순서 쏠림(1번을 고르는 버릇)을 줄이려고 기록마다 정해진 순서로 섞는다. */
    static int[] shuffledOrder(int n, long seed) {
        int[] a = new int[n];
        for (int i = 0; i < n; i++) a[i] = i;
        Random rnd = new Random(seed * 31 + 7);
        for (int i = n - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
        return a;
    }

    private interface PhotoCallback {
        void onPhoto(Bitmap photo);
    }

    /** 도감에 저장된 사진(EXIF 없음)을 긴 변 maxSide 로 줄여 넘긴다. 위치 정보는 보내지 않는다. */
    private void withPhoto(final int maxSide, PhotoCallback cb) {
        final String name = entry.photo;
        final android.content.Context ctx = act.getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            Bitmap out = null;
            try {
                File f = IdentifyPipeline.photoFile(ctx, name);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                int sample = 1;
                while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
                if (bm != null) {
                    int w = bm.getWidth(), h = bm.getHeight(), m = Math.max(w, h);
                    if (m > maxSide) {
                        float k = maxSide / (float) m;
                        Bitmap sc = Bitmap.createScaledBitmap(bm, Math.round(w * k), Math.round(h * k), true);
                        if (sc != bm) bm.recycle();
                        bm = sc;
                    }
                }
                out = bm;
            } catch (Throwable t) {
                out = null;
            }
            final Bitmap photo = out;
            NatureAskApp.onMain(() -> cb.onPhoto(photo));
        });
    }
}
