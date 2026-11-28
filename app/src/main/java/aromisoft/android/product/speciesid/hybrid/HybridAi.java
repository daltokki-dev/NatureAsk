package aromisoft.android.product.speciesid.hybrid;

import android.graphics.Bitmap;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.firebase.ai.FirebaseAI;
import com.google.firebase.ai.GenerativeModel;
import com.google.firebase.ai.InferenceMode;
import com.google.firebase.ai.InferenceSource;
import com.google.firebase.ai.OnDeviceConfig;
import com.google.firebase.ai.OnDeviceExtension;
import com.google.firebase.ai.OnDeviceModelOption;
import com.google.firebase.ai.java.GenerativeModelFutures;
import com.google.firebase.ai.type.Content;
import com.google.firebase.ai.type.FirebaseAIOnDeviceNotAvailableException;
import com.google.firebase.ai.type.GenerateContentResponse;
import com.google.firebase.ai.type.GenerationConfig;
import com.google.firebase.ai.type.GenerativeBackend;
import com.google.firebase.ai.type.QuotaExceededException;
import com.google.firebase.ai.type.RequestOptions;
import com.google.firebase.ai.type.RequestTimeoutException;
import com.google.firebase.ai.type.Schema;
import com.google.firebase.ai.type.ThinkingConfig;
import com.google.firebase.ai.type.ThinkingLevel;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;

import aromisoft.android.product.speciesid.BuildConfig;
import aromisoft.android.product.speciesid.NatureAskApp;

/**
 * v12 하이브리드 AI(Firebase AI Logic). 판별 자체는 지금처럼 BioCLIP(ONNX)이 하고, 그 답을 Gemini 로 확인한다.
 *
 *  1) 검증(verify): BioCLIP 후보 2~3개 + '모두 아님'을 사진과 함께 보여 주고 번호 하나만 고르게 한다.
 *     기기 안 Gemini Nano 4(Fast) 를 먼저 쓴다. 실기기 시험에서 '모두 아님' 선택지가 없으면 정답이 없어도
 *     억지로 하나를 골랐다(2026-11-16, Fold7). 그래서 '모두 아님'을 꼭 넣는다.
 *  2) 정밀(expert): 검증이 '모두 아님'·다른 후보를 고르면, 또는 사용자가 원하면 클라우드 Gemini 에게
 *     사진·후보·지역·월을 주고 이름과 근거를 묻는다. 인터넷이 없으면 기기 안 모델로 넘어간다.
 *
 * 개인정보: 클라우드 동의 전에는 검증을 ONLY_ON_DEVICE 로 돌려 사진이 폰 밖으로 나가지 않는다.
 * 기기 안 추론 제약(firebase-ai-ondevice): 한 번 묻고 한 번 답, Bitmap 이미지 1장, 입력 4000 토큰, 출력 256 토큰 권장.
 */
public final class HybridAi {
    private static final String TAG = "HybridAi";

    public enum Source { ON_DEVICE, IN_CLOUD }

    public interface Callback<T> {
        void onResult(T result);

        void onError(Throwable error);
    }

    /** 검증 결과. choice: 1..n = 그 후보(보여 준 순서가 아니라 호출할 때 넘긴 순서), 0 = 모두 아님, -1 = 알아볼 수 없는 답. */
    public static final class Verdict {
        public final int choice;
        public final String raw;
        public final Source source;
        public final long ms;

        Verdict(int choice, String raw, Source source, long ms) {
            this.choice = choice;
            this.raw = raw;
            this.source = source;
            this.ms = ms;
        }
    }

    /** 정밀 확인 결과. candidate: 1..n = 그 후보와 같음, 0 = 후보 밖. */
    public static final class Expert {
        public final String name;
        public final String scientific;
        public final int candidate;
        public final String confidence;   // high / medium / low / ""
        public final String features;
        public final String lookalikes;
        public final String caution;
        /** When unsure: which part to photograph next to tell the look-alikes apart ("" if sure). */
        public final String nextPhoto;
        public final Source source;
        public final long ms;

        Expert(String name, String scientific, int candidate, String confidence, String features,
               String lookalikes, String caution, String nextPhoto, Source source, long ms) {
            this.name = name;
            this.scientific = scientific;
            this.candidate = candidate;
            this.confidence = confidence;
            this.features = features;
            this.lookalikes = lookalikes;
            this.caution = caution;
            this.nextPhoto = nextPhoto;
            this.source = source;
            this.ms = ms;
        }
    }

    private static final Executor MAIN = NatureAskApp::onMain;

    // 기다리는 한도. 넘으면 오류로 보이고 '다시 시도'를 띄운다(SDK 기본은 180초).
    private static final long VERIFY_TIMEOUT_MS = 20_000;
    private static final long EXPERT_TIMEOUT_MS = 30_000;

    private static GenerativeModelFutures verifyLocal;
    private static GenerativeModelFutures verifyHybrid;
    private static GenerativeModelFutures expertModel;
    private static GenerativeModelFutures knowledgeModel;
    private static GenerativeModelFutures askLocal;
    private static GenerativeModelFutures askHybrid;
    private static final long KNOWLEDGE_TIMEOUT_MS = 30_000;
    private static final long ASK_TIMEOUT_MS = 30_000;

    private HybridAi() {}

    private static OnDeviceConfig onDevice(InferenceMode mode, int maxTokens, float temperature) {
        // Gemini Nano 4 Fast [Preview] 를 쓴다(대회 요건 Nano 4). 프리뷰가 없는 폰은 모드에 따라 클라우드로 넘어가거나 실패한다.
        return new OnDeviceConfig(mode, maxTokens, temperature, 1, null, 1, OnDeviceModelOption.PREVIEW_FAST);
    }

    /**
     * Cloud provider: Agent Platform Gemini API (formerly Vertex AI; billed to the project's Cloud
     * Billing account, so Google Cloud credits apply) or the Gemini Developer API. Remote Config
     * "cloud_backend" switches between them without an app update.
     */
    static GenerativeBackend backend() {
        if ("agent".equals(RemoteSettings.string(RemoteSettings.CLOUD_BACKEND))) {
            return GenerativeBackend.agentPlatform(RemoteSettings.string(RemoteSettings.CLOUD_LOCATION));
        }
        return GenerativeBackend.googleAI();
    }

    private static GenerativeModelFutures build(String cloudModel, GenerationConfig gc, OnDeviceConfig od,
                                                long timeoutMs) {
        GenerativeModel m = FirebaseAI.getInstance(backend())
                .generativeModel(cloudModel, gc, null, null, null, null, new RequestOptions(timeoutMs), od);
        return GenerativeModelFutures.from(m);
    }

    /** 검증 모델. cloudAllowed=false 면 기기 안에서만 돈다(사진이 폰 밖으로 나가지 않는다). */
    private static synchronized GenerativeModelFutures verifier(boolean cloudAllowed) {
        if (cloudAllowed) {
            if (verifyHybrid == null) {
                // 번호 하나만 받으면 되니 '생각' 단계를 최소로 한다(v12 실기기: 생각이 길면 30초 이상 걸렸다).
                GenerationConfig gc = new GenerationConfig.Builder()
                        .setTemperature(0f)
                        .setMaxOutputTokens(256)
                        .setThinkingConfig(new ThinkingConfig.Builder().setThinkingLevel(ThinkingLevel.MINIMAL).build())
                        .build();
                verifyHybrid = build(RemoteSettings.string(RemoteSettings.VERIFY_MODEL), gc,
                        onDevice(InferenceMode.PREFER_ON_DEVICE, 8, 0f), VERIFY_TIMEOUT_MS);
            }
            return verifyHybrid;
        }
        if (verifyLocal == null) {
            verifyLocal = build(RemoteSettings.string(RemoteSettings.VERIFY_MODEL), null,
                    onDevice(InferenceMode.ONLY_ON_DEVICE, 8, 0f), VERIFY_TIMEOUT_MS);
        }
        return verifyLocal;
    }

    private static synchronized GenerativeModelFutures expert() {
        if (expertModel == null) {
            // v12 실기기: 기본 '생각' 단계로는 36초~176초, LOW 로도 30초 초과 → v12.2 flash-lite + MINIMAL, 30초 한도.
            GenerationConfig gc = new GenerationConfig.Builder()
                    .setTemperature(0.2f)
                    .setMaxOutputTokens(1024)
                    .setResponseMimeType("application/json")
                    // Structured output: the cloud reply always has these keys (parseJsonLoose stays as a
                    // safety net for the on-device fallback, which ignores the schema).
                    .setResponseSchema(expertSchema())
                    .setThinkingConfig(new ThinkingConfig.Builder().setThinkingLevel(ThinkingLevel.MINIMAL).build())
                    .build();
            expertModel = build(RemoteSettings.string(RemoteSettings.EXPERT_MODEL), gc,
                    onDevice(InferenceMode.PREFER_IN_CLOUD, 256, 0.2f), EXPERT_TIMEOUT_MS);
        }
        return expertModel;
    }

    static Schema expertSchema() {
        Map<String, Schema> p = new HashMap<>();
        p.put("name", Schema.str());
        p.put("scientific_name", Schema.str());
        p.put("candidate", Schema.numInt());
        p.put("confidence", Schema.enumeration(Arrays.asList("high", "medium", "low")));
        p.put("features", Schema.str());
        p.put("lookalikes", Schema.str());
        p.put("caution", Schema.str());
        p.put("next_photo", Schema.str());
        return Schema.obj(p);
    }

    static Schema knowledgeSchema() {
        List<String> levels = Arrays.asList(Knowledge.TOXIC, Knowledge.MILD, Knowledge.SAFE, Knowledge.UNKNOWN);
        Map<String, Schema> p = new HashMap<>();
        p.put("name", Schema.str());
        p.put("cats", Schema.enumeration(levels));
        p.put("dogs", Schema.enumeration(levels));
        p.put("children", Schema.enumeration(levels));
        p.put("toxic_parts", Schema.str());
        p.put("light", Schema.str());
        p.put("water", Schema.str());
        p.put("care_tip", Schema.str());
        p.put("facts", Schema.array(Schema.str()));
        return Schema.obj(p);
    }

    /** Plant card: cloud only (facts must not come from the small on-device model). */
    private static synchronized GenerativeModelFutures knowledgeModel() {
        if (knowledgeModel == null) {
            GenerationConfig gc = new GenerationConfig.Builder()
                    .setTemperature(0.2f)
                    .setMaxOutputTokens(1024)
                    .setResponseMimeType("application/json")
                    .setResponseSchema(knowledgeSchema())
                    .setThinkingConfig(new ThinkingConfig.Builder().setThinkingLevel(ThinkingLevel.MINIMAL).build())
                    .build();
            knowledgeModel = build(RemoteSettings.string(RemoteSettings.KNOWLEDGE_MODEL), gc,
                    onDevice(InferenceMode.ONLY_IN_CLOUD, 256, 0.2f), KNOWLEDGE_TIMEOUT_MS);
        }
        return knowledgeModel;
    }

    /** Follow-up questions: Gemini Nano on the phone; with cloudAllowed, phones without Nano use the cloud. */
    private static synchronized GenerativeModelFutures asker(boolean cloudAllowed) {
        if (cloudAllowed) {
            if (askHybrid == null) {
                GenerationConfig gc = new GenerationConfig.Builder()
                        .setTemperature(0.2f)
                        .setMaxOutputTokens(256)
                        .setThinkingConfig(new ThinkingConfig.Builder().setThinkingLevel(ThinkingLevel.MINIMAL).build())
                        .build();
                askHybrid = build(RemoteSettings.string(RemoteSettings.VERIFY_MODEL), gc,
                        onDevice(InferenceMode.PREFER_ON_DEVICE, 256, 0.2f), ASK_TIMEOUT_MS);
            }
            return askHybrid;
        }
        if (askLocal == null) {
            askLocal = build(RemoteSettings.string(RemoteSettings.VERIFY_MODEL), null,
                    onDevice(InferenceMode.ONLY_ON_DEVICE, 256, 0.2f), ASK_TIMEOUT_MS);
        }
        return askLocal;
    }

    /** Gets the plant card (pet and child safety, care, a few facts) from cloud Gemini. */
    public static void knowledge(String scientific, String name, boolean korean, Callback<Knowledge> cb) {
        String lang = korean ? "Korean" : "English";
        String prompt = "You are a careful botanist. Describe the plant " + scientific
                + (name != null && !name.isEmpty() && !name.equals(scientific) ? " (" + name + ")" : "")
                + " for a plant identification app user.\n"
                + "Reply as one JSON object with these keys:\n"
                + "\"name\": common name in " + lang + ",\n"
                + "\"cats\", \"dogs\", \"children\": toxicity if eaten or chewed: \"toxic\", \"mild\", \"safe\" or \"unknown\",\n"
                + "\"toxic_parts\": which parts are toxic and the usual symptoms, one short sentence (empty if safe),\n"
                + "\"light\": light needs, one short phrase,\n"
                + "\"water\": watering, one short phrase,\n"
                + "\"care_tip\": one short care tip,\n"
                + "\"facts\": two or three short interesting facts.\n"
                + "Write every value in " + lang + ". Use \"unknown\" when you are not sure. "
                + "Never say that a plant is safe to eat.";
        final String model = RemoteSettings.string(RemoteSettings.KNOWLEDGE_MODEL);
        call(knowledgeModel().generateContent(new Content.Builder().addText(prompt).build()),
                new Callback<GenerateContentResponse>() {
                    @Override
                    public void onResult(GenerateContentResponse r) {
                        Knowledge k = Knowledge.fromModel(parseJsonLoose(safeText(r)), scientific,
                                korean ? "ko" : "en", model, System.currentTimeMillis());
                        if (k == null) cb.onError(new IllegalStateException("empty plant card"));
                        else cb.onResult(k);
                    }

                    @Override
                    public void onError(Throwable error) {
                        cb.onError(error);
                    }
                });
    }

    /**
     * The small on-device model sometimes repeats a sentence (seen on a real device). Drops exact
     * repeats and keeps at most four sentences. Package-private for tests.
     */
    /**
     * True when most words of {@code sentence} already appear in one earlier sentence. Gemini Nano
     * sometimes repeats a sentence reworded ("Cut back the stems ... new growth. Cut back the stems
     * to the ground ... fresh growth.").
     */
    static boolean nearDuplicate(String sentence, String earlier) {
        java.util.Set<String> a = words(sentence);
        if (a.size() < 4 || earlier.isEmpty()) return false;
        for (String prev : earlier.split("(?<=[.!?。！？])\\s+")) {
            java.util.Set<String> b = words(prev);
            if (b.size() < 4) continue;
            int common = 0;
            for (String w : a) if (b.contains(w)) common++;
            if (common >= 0.7 * Math.min(a.size(), b.size())) return true;
        }
        return false;
    }

    private static java.util.Set<String> words(String s) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() > 1) out.add(stem(w));
        }
        return out;
    }

    /** Crude English stem so "parts"/"part" and "ingested"/"ingesting" count as the same word. */
    private static String stem(String w) {
        if (w.length() > 5 && w.endsWith("ing")) return w.substring(0, w.length() - 3);
        if (w.length() > 4 && w.endsWith("ed")) return w.substring(0, w.length() - 2);
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss")) return w.substring(0, w.length() - 1);
        return w;
    }

    static String dedupeSentences(String text) {
        if (text == null) return "";
        String t = text.replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) return t;
        // "nausea, vomiting, vomiting, and numbness" → "nausea, vomiting, and numbness"
        t = t.replaceAll("(?i)\\b([\\p{L}][\\p{L} '-]{0,30}?), (?:and |or )?\\1\\b", "$1");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[^.!?。！？]+[.!?。！？]*").matcher(t);
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        StringBuilder out = new StringBuilder();
        int kept = 0;
        while (m.find() && kept < 4) {
            String sentence = m.group().trim();
            if (sentence.isEmpty()) continue;
            String key = sentence.replaceAll("[\\s.!?。！？]", "");
            if (key.isEmpty() || !seen.add(key)) continue;
            if (nearDuplicate(sentence, out.toString())) continue;
            if (out.length() > 0) out.append(' ');
            out.append(sentence);
            kept++;
        }
        return out.length() > 0 ? out.toString() : t;
    }

    /** One answer to a follow-up question. */
    public static final class Answer {
        public final String text;
        public final Source source;
        public final long ms;

        Answer(String text, Source source, long ms) {
            this.text = text;
            this.source = source;
            this.ms = ms;
        }
    }

    /** The follow-up question prompt: answer only from the stored plant card. Package-private for tests. */
    static String askPrompt(Knowledge k, String plantName, String question, boolean korean) {
        String lang = korean ? "Korean" : "English";
        return "You answer questions about one plant using ONLY the facts below.\n"
                + "Plant: " + plantName + (k.scientific.isEmpty() ? "" : " (" + k.scientific + ")") + "\n"
                + "Facts:\n" + k.asFacts()
                + "If the facts do not answer the question, say that you do not know and suggest asking an expert.\n"
                + "If the question is about eating or medicine, say not to eat or use it based on this app.\n"
                + "Answer in " + lang + " in at most three short sentences. Do not repeat a sentence.\n"
                + "Question: " + question;
    }

    /**
     * Answers a follow-up question from the stored plant card. Gemini Nano on the phone answers it
     * (works offline); with cloudAllowed, phones without Nano get the answer from the cloud.
     */
    public static void ask(Knowledge k, String plantName, String question, boolean korean, boolean cloudAllowed,
                           Callback<Answer> cb) {
        final long t0 = System.currentTimeMillis();
        final Content content = new Content.Builder().addText(askPrompt(k, plantName, question, korean)).build();
        final GenerativeModelFutures model = asker(cloudAllowed);
        callRetry(() -> model.generateContent(content),
                new Callback<GenerateContentResponse>() {
                    @Override
                    public void onResult(GenerateContentResponse r) {
                        cb.onResult(new Answer(dedupeSentences(safeText(r)), source(r), System.currentTimeMillis() - t0));
                    }

                    @Override
                    public void onError(Throwable error) {
                        cb.onError(error);
                    }
                });
    }

    /** Streaming callback: {@link #onPartial} gets the text so far, on the main thread. */
    public interface StreamCallback extends Callback<Answer> {
        void onPartial(String textSoFar);
    }

    /**
     * Ask, streamed: the answer appears while it is being written. If the stream fails before the
     * first chunk (stream unsupported on this path, Nano busy...), falls back to {@link #ask}.
     * A failure after some text keeps what arrived.
     */
    public static void askStream(Knowledge k, String plantName, String question, boolean korean,
                                 boolean cloudAllowed, StreamCallback cb) {
        final long t0 = System.currentTimeMillis();
        final Content content = new Content.Builder().addText(askPrompt(k, plantName, question, korean)).build();
        final GenerativeModelFutures model = asker(cloudAllowed);
        final org.reactivestreams.Publisher<GenerateContentResponse> pub;
        try {
            pub = model.generateContentStream(content);
        } catch (Throwable e) {
            ask(k, plantName, question, korean, cloudAllowed, cb);
            return;
        }
        pub.subscribe(new org.reactivestreams.Subscriber<GenerateContentResponse>() {
            private final StringBuilder text = new StringBuilder();
            private volatile Source src = null;
            private boolean finished = false;

            @Override
            public void onSubscribe(org.reactivestreams.Subscription s) {
                s.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(GenerateContentResponse r) {
                String piece;
                try {
                    piece = r.getText();
                } catch (Throwable e) {
                    piece = null;
                }
                if (src == null) src = source(r);
                if (piece == null || piece.isEmpty()) return;
                final String soFar;
                synchronized (text) {
                    text.append(piece);
                    soFar = text.toString().trim();
                }
                mainHandler().post(() -> {
                    if (!finished) cb.onPartial(soFar);
                });
            }

            @Override
            public void onError(Throwable t) {
                final String soFar;
                synchronized (text) {
                    soFar = text.toString().trim();
                }
                mainHandler().post(() -> {
                    if (finished) return;
                    finished = true;
                    if (soFar.isEmpty() && kind(t) == ErrorKind.QUOTA) {
                        cb.onError(t);   // a second call would only hit the same limit
                    } else if (soFar.isEmpty()) {
                        Log.w(TAG, "ask stream failed before first chunk, retrying without stream: " + describe(t));
                        ask(k, plantName, question, korean, cloudAllowed, cb);
                    } else {
                        cb.onResult(new Answer(dedupeSentences(soFar), src == null ? Source.IN_CLOUD : src,
                                System.currentTimeMillis() - t0));
                    }
                });
            }

            @Override
            public void onComplete() {
                final String soFar;
                synchronized (text) {
                    soFar = text.toString().trim();
                }
                mainHandler().post(() -> {
                    if (finished) return;
                    finished = true;
                    if (soFar.isEmpty()) {
                        ask(k, plantName, question, korean, cloudAllowed, cb);
                    } else {
                        cb.onResult(new Answer(dedupeSentences(soFar), src == null ? Source.IN_CLOUD : src,
                                System.currentTimeMillis() - t0));
                    }
                });
            }
        });
    }

    /**
     * 사진이 후보 중 어느 것인지 고르게 한다.
     *
     * @param options 후보 이름(학명 + 영어 일반명). 1번이 BioCLIP 1위.
     * @param order   보여 줄 순서(options 의 인덱스). 순서 쏠림을 줄이려고 섞어서 넘긴다.
     */
    public static void verify(Bitmap photo, List<String> options, int[] order, boolean cloudAllowed,
                              Callback<Verdict> cb) {
        verify(photo, options, order, null, cloudAllowed, cb);
    }

    /**
     * @param tips learning loop part 2: distinguishing notes that cloud Gemini wrote earlier on this
     *             phone for some of the options ("Genus species: ..."). Null or empty = none.
     */
    public static void verify(Bitmap photo, List<String> options, int[] order, @Nullable List<String> tips,
                              boolean cloudAllowed, Callback<Verdict> cb) {
        final int noneNo = order.length + 1;
        String prompt = verifyPrompt(options, order, tips);
        final Content content = new Content.Builder().addImage(photo).addText(prompt).build();
        final GenerativeModelFutures model = verifier(cloudAllowed);
        final long t0 = System.currentTimeMillis();
        callRetry(() -> model.generateContent(content), new Callback<GenerateContentResponse>() {
            @Override
            public void onResult(GenerateContentResponse r) {
                String text = safeText(r);
                int shown = firstNumber(text);
                int choice;
                if (shown == noneNo) choice = 0;
                else if (shown >= 1 && shown <= order.length) choice = order[shown - 1] + 1;
                else choice = -1;
                Log.i(TAG, "verify '" + text + "' → " + choice + " (" + source(r) + ")");
                cb.onResult(new Verdict(choice, text, source(r), System.currentTimeMillis() - t0));
            }

            @Override
            public void onError(Throwable error) {
                cb.onError(error);
            }
        });
    }


    /** The Gemini Nano check prompt. Package-private for unit tests. */
    static String verifyPrompt(List<String> options, int[] order, @Nullable List<String> tips) {
        StringBuilder p = new StringBuilder();
        p.append("Look at the plant in the photo carefully.\n");
        if (tips != null && !tips.isEmpty()) {
            p.append("Notes from an earlier expert check (use them only if they fit the photo):\n");
            for (String t : tips) p.append("- ").append(t).append('\n');
        }
        p.append("Which option matches it?\n");
        for (int i = 0; i < order.length; i++) {
            p.append(i + 1).append(". ").append(options.get(order[i])).append('\n');
        }
        final int noneNo = order.length + 1;
        p.append(noneNo).append(". None of these\n")
                .append("Answer with the option number only.");
        return p.toString();
    }

    /**
     * 클라우드(없으면 기기 안) 모델에게 이름과 근거를 묻는다.
     *
     * @param candidates     후보 이름과 BioCLIP 확률. 1번부터.
     * @param weakCandidates prompt variant B (see {@link #expertPrompt}): candidates as hints only.
     */
    public static void explain(Bitmap photo, List<String> candidates, List<Integer> percents, String region,
                               Integer month, boolean korean, boolean weakCandidates, Callback<Expert> cb) {
        String prompt = expertPrompt(candidates, percents, region, month, korean, weakCandidates);
        Content content = new Content.Builder().addImage(photo).addText(prompt).build();
        final long t0 = System.currentTimeMillis();
        call(expert().generateContent(content), new Callback<GenerateContentResponse>() {
            @Override
            public void onResult(GenerateContentResponse r) {
                String text = safeText(r);
                cb.onResult(parseExpert(text, source(r), System.currentTimeMillis() - t0));
            }

            @Override
            public void onError(Throwable error) {
                cb.onError(error);
            }
        });
    }

    /**
     * The cloud expert prompt. Variant B (weakCandidates) puts the photo first and gives step 1's candidates
     * as hints only; on the 2026-11-18 benchmark it was not better (171 photos: 66.7% vs 69.0%), so it
     * is off by default and stays switchable from Remote Config. Package-private for tests.
     */
    static String expertPrompt(List<String> candidates, List<Integer> percents, String region, Integer month,
                               boolean korean, boolean weakCandidates) {
        String lang = korean ? "Korean" : "English";
        StringBuilder p = new StringBuilder();
        p.append("You are a careful botanist helping a user of a plant identification app");
        if (region != null && !region.isEmpty()) p.append(" in ").append(region);
        p.append('.');
        if (month != null && month >= 1 && month <= 12) p.append(" The photo was taken in month ").append(month).append('.');
        if (weakCandidates) {
            // Variant B (Remote Config "weak_candidate_hints"): photo first, candidates as hints only.
            p.append("\nFirst look only at the photo and decide which plant it is from what you can see ")
                    .append("(leaf shape and arrangement, flowers, fruit, bark, habit).\n")
                    .append("A small on-device model was NOT sure about this photo. Its guesses are below; ")
                    .append("they are often wrong, so use them only as hints and do not pick one unless the photo clearly fits it:\n");
        } else {
            p.append("\nAn on-device model suggested these candidates (with its probability):\n");
        }
        for (int i = 0; i < candidates.size(); i++) {
            p.append(i + 1).append(". ").append(candidates.get(i));
            if (!weakCandidates && percents != null && i < percents.size()) {
                p.append(" — ").append(percents.get(i)).append('%');
            }
            p.append('\n');
        }
        if (weakCandidates) {
            p.append("The answer may or may not be one of these. Use the currently accepted scientific name.\n")
                    .append("If the photo shows only bark, twigs, a seedling or a blurry plant, or you cannot tell the species, ")
                    .append("give your best guess with confidence \"low\" or \"medium\".\n");
        } else {
            p.append("Identify the plant in the photo. It may or may not be one of the candidates.\n");
        }
        p.append("Reply in ").append(lang).append(" as one JSON object with these keys:\n")
                .append("\"name\": common name in ").append(lang).append(" (scientific name if there is none),\n")
                .append("\"scientific_name\": scientific name,\n")
                .append("\"candidate\": number of the matching candidate, or 0 if none match,\n")
                .append("\"confidence\": \"high\", \"medium\" or \"low\",\n")
                .append("\"features\": one or two short sentences on features visible in this photo that support the answer,\n")
                .append("\"lookalikes\": one short sentence on how to tell it from the most similar candidate or look-alike,\n")
                .append("\"caution\": one short sentence on toxicity or safety if relevant, otherwise an empty string.\n")
                .append("\"next_photo\": if confidence is not \"high\", one short instruction (max 12 words) saying which part of ")
                .append("the plant to photograph next to tell it apart from its look-alikes, e.g. \"Photograph a flower up close.\" ")
                .append("If confidence is \"high\", an empty string.\n")
                .append("Write every value in ").append(lang).append(" except scientific_name.\n")
                .append("Never say that a plant is safe to eat. Keep the whole reply short.");
        return p.toString();
    }

    /**
     * 폰 안 모델을 미리 메모리에 올린다(첫 확인이 몇 초 빨라진다). 앱이 켜질 때 한 번 부른다.
     * 모델이 없는 폰에서는 조용히 실패한다.
     */
    public static void warmUp() {
        // worker() 는 팩 로드·판별이 쓰는 단일 스레드라 막지 않도록 따로 돌린다.
        new Thread(() -> {
            try {
                OnDeviceExtension ext = verifier(false).getGenerativeModel().getOnDeviceExtension();
                if (ext == null) return;
                final long t0 = System.currentTimeMillis();
                ext.warmUp(new Continuation<Object>() {
                    @NonNull
                    @Override
                    public CoroutineContext getContext() {
                        return EmptyCoroutineContext.INSTANCE;
                    }

                    @Override
                    public void resumeWith(@NonNull Object result) {
                        Log.i(TAG, "warmUp 끝 " + (System.currentTimeMillis() - t0) + "ms " + result);
                    }
                });
            } catch (Throwable t) {
                Log.i(TAG, "warmUp 건너뜀: " + t);
            }
        }, "nano-warmup").start();
    }

    /** 폰 안 Gemini Nano 4(Fast) 상태. 홈 화면에 한 줄로 보여 준다. */
    public enum NanoStatus { AVAILABLE, DOWNLOADING, DOWNLOADABLE, UNAVAILABLE }

    public interface StatusCallback {
        void onStatus(NanoStatus status);
    }

    /** 폰 안 모델 상태를 확인한다. 결과는 메인 스레드로 돌려준다. */
    public static void nanoStatus(StatusCallback cb) {
        new Thread(() -> {
            try {
                OnDeviceExtension ext = verifier(false).getGenerativeModel().getOnDeviceExtension();
                if (ext == null) {
                    NatureAskApp.onMain(() -> cb.onStatus(NanoStatus.UNAVAILABLE));
                    return;
                }
                Object r = ext.checkStatus(new Continuation<Object>() {
                    @NonNull
                    @Override
                    public CoroutineContext getContext() {
                        return EmptyCoroutineContext.INSTANCE;
                    }

                    @Override
                    public void resumeWith(@NonNull Object result) {
                        NanoStatus st = toNanoStatus(result);
                        NatureAskApp.onMain(() -> cb.onStatus(st));
                    }
                });
                // 멈추지 않고 바로 끝난 경우(값을 바로 돌려줌)
                if (r != kotlin.coroutines.intrinsics.IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
                    NanoStatus st = toNanoStatus(r);
                    NatureAskApp.onMain(() -> cb.onStatus(st));
                }
            } catch (Throwable t) {
                Log.i(TAG, "Nano 상태 확인 실패: " + t);
                NatureAskApp.onMain(() -> cb.onStatus(NanoStatus.UNAVAILABLE));
            }
        }, "nano-status").start();
    }

    private static NanoStatus toNanoStatus(Object r) {
        if (com.google.firebase.ai.OnDeviceModelStatus.AVAILABLE.equals(r)) return NanoStatus.AVAILABLE;
        if (com.google.firebase.ai.OnDeviceModelStatus.DOWNLOADING.equals(r)) return NanoStatus.DOWNLOADING;
        if (com.google.firebase.ai.OnDeviceModelStatus.DOWNLOADABLE.equals(r)) return NanoStatus.DOWNLOADABLE;
        return NanoStatus.UNAVAILABLE;
    }

    /** 오류를 사용자에게 보일 짧은 종류로 나눈다. */
    public enum ErrorKind { DEVICE_UNAVAILABLE, QUOTA, TIMEOUT, OTHER }

    public static ErrorKind kind(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof FirebaseAIOnDeviceNotAvailableException) return ErrorKind.DEVICE_UNAVAILABLE;
            if (c instanceof QuotaExceededException) return ErrorKind.QUOTA;
            if (c instanceof RequestTimeoutException || c instanceof java.util.concurrent.TimeoutException) {
                return ErrorKind.TIMEOUT;
            }
            if (c.getCause() == c) break;
        }
        return ErrorKind.OTHER;
    }

    /** Short text for logs and the benchmark CSV: kind, exception class and message. */
    public static String describe(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String m = root.getMessage() == null ? "" : root.getMessage().replace('\n', ' ').replace(',', ';');
        if (m.length() > 120) m = m.substring(0, 120);
        return kind(t).name() + ":" + root.getClass().getSimpleName() + (m.isEmpty() ? "" : ":" + m);
    }

    // ---- 내부 ----

    private interface Request {
        ListenableFuture<GenerateContentResponse> start();
    }

    private static final long RETRY_DELAY_MS = 800;
    private static android.os.Handler mainHandler;   // lazy: keeps the class loadable in JVM unit tests

    private static synchronized android.os.Handler mainHandler() {
        if (mainHandler == null) mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        return mainHandler;
    }

    /**
     * Gemini Nano calls made back to back are refused by AICore with "BUSY" (benchmark 2026-11-18,
     * Fold7: after ten photos, every second call). Retried after 2 s and 4 s; other unexplained errors
     * once after 0.8 s. Not for "model not available", quota, timeouts or background use.
     */
    private static void callRetry(Request req, Callback<GenerateContentResponse> cb) {
        attempt(req, cb, 0);
    }

    /** AICore's retry rules seen on a Fold7 (2026-11-18 benchmark). Package-private for tests. */
    static long retryDelayMs(String description, int attempt) {
        if (description == null || !description.startsWith(ErrorKind.OTHER.name())) return -1;
        if (description.contains("BACKGROUND_USE_BLOCKED")) return -1;   // app is in the background
        if (description.contains("BUSY")) return attempt < 2 ? 2000L << attempt : -1;   // 2 s, 4 s
        return attempt < 1 ? RETRY_DELAY_MS : -1;
    }

    private static void attempt(Request req, Callback<GenerateContentResponse> cb, int n) {
        call(req.start(), new Callback<GenerateContentResponse>() {
            @Override
            public void onResult(GenerateContentResponse r) {
                cb.onResult(r);
            }

            @Override
            public void onError(Throwable error) {
                String d = describe(error);
                long wait = retryDelayMs(d, n);
                if (wait < 0) {
                    cb.onError(error);
                    return;
                }
                Log.w(TAG, "retry " + (n + 1) + " in " + wait + " ms after: " + d);
                mainHandler().postDelayed(() -> attempt(req, cb, n + 1), wait);
            }
        });
    }

    private static void call(ListenableFuture<GenerateContentResponse> f, Callback<GenerateContentResponse> cb) {
        Futures.addCallback(f, new FutureCallback<GenerateContentResponse>() {
            @Override
            public void onSuccess(GenerateContentResponse r) {
                cb.onResult(r);
            }

            @Override
            public void onFailure(@NonNull Throwable t) {
                Log.w(TAG, "Gemini 호출 실패", t);
                cb.onError(t);
            }
        }, MAIN);
    }

    private static Source source(GenerateContentResponse r) {
        InferenceSource s = r.getInferenceSource();
        return InferenceSource.ON_DEVICE.equals(s) ? Source.ON_DEVICE : Source.IN_CLOUD;
    }

    private static String safeText(GenerateContentResponse r) {
        try {
            String t = r.getText();
            return t == null ? "" : t.trim();
        } catch (Throwable e) {
            return "";
        }
    }

    private static final Pattern NUMBER = Pattern.compile("\\d+");

    static int firstNumber(String s) {
        if (s == null) return -1;
        Matcher m = NUMBER.matcher(s);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static Expert parseExpert(String text, Source src, long ms) {
        JSONObject o = parseJsonLoose(text);
        if (o == null) {
            // JSON 이 아니면 받은 글을 그대로 근거 칸에 보여 준다.
            return new Expert("", "", -1, "", text == null ? "" : text, "", "", "", src, ms);
        }
        return new Expert(o.optString("name", "").trim(), o.optString("scientific_name", "").trim(),
                o.optInt("candidate", -1), o.optString("confidence", "").trim().toLowerCase(Locale.ROOT),
                o.optString("features", "").trim(), o.optString("lookalikes", "").trim(),
                o.optString("caution", "").trim(), o.optString("next_photo", "").trim(), src, ms);
    }

    /**
     * 모델이 준 JSON 을 너그럽게 읽는다. v12.2 실기기: 폰 안 모델이 ```json 으로 감싸고 마지막 '}' 를 빠뜨렸다.
     * 코드 울타리를 벗기고, 닫는 괄호가 없으면 붙여서 다시 읽는다.
     */
    static JSONObject parseJsonLoose(String text) {
        if (text == null) return null;
        int a = text.indexOf('{');
        if (a < 0) return null;
        String body = text.substring(a).replace("```", "").trim();
        int b = body.lastIndexOf('}');
        String[] tries = b >= 0
                ? new String[]{body.substring(0, b + 1), body + "}", body.substring(0, b + 1) + "}"}
                : new String[]{body + "}", body.replaceAll(",\\s*$", "") + "}", body + "\"}"};
        for (String t : tries) {
            try {
                return new JSONObject(t);
            } catch (Exception ignored) {
                // 다음 방법
            }
        }
        return null;
    }

    /** 팩 지역 코드를 프롬프트용 이름으로. */
    @Nullable
    /** True when the phone has a validated internet connection (used to decide whether to run Nano and the cloud together). */
    public static boolean isOnline(android.content.Context c) {
        try {
            android.net.ConnectivityManager cm = c.getSystemService(android.net.ConnectivityManager.class);
            if (cm == null) return false;
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc != null && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String regionName(@Nullable String code) {
        if (code == null || code.isEmpty()) return null;
        if ("KR".equalsIgnoreCase(code)) return "South Korea";
        if ("US".equalsIgnoreCase(code)) return "the United States";
        return code;
    }
}
