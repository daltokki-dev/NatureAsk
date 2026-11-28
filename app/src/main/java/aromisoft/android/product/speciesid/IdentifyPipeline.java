package aromisoft.android.product.speciesid;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import aromisoft.android.product.speciesid.data.DexDb;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PersonalMemory;
import aromisoft.android.product.speciesid.engine.Preprocessor;
import aromisoft.android.product.speciesid.engine.Scoring;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.engine.TaxonNames;
import aromisoft.android.product.speciesid.geo.PhotoContext;
import aromisoft.android.product.speciesid.learn.LearnStore;
import aromisoft.android.product.speciesid.pack.Pack;

/**
 * 사진 한 장의 판별 흐름(인수인계서 5장 1~7단계 + 9단계 기록). worker 스레드에서만 부른다.
 *
 *  1) 입력: 사진, 월, 위치(격자 칸으로만)  2) 전처리  3·4) 임베딩
 *  5~7) 이름표 비교·보정·계층 판단(Identifier)  9) 내 도감 저장
 */
public final class IdentifyPipeline {
    public static final String SOURCE_CAMERA = "camera";
    public static final String SOURCE_GALLERY = "gallery";
    private static final int STORE_MAX_SIDE = 1280;

    public static final class Outcome {
        public final IdResult result;
        public final long inferMs;
        public final int cell;
        public final float[] emb;                 // v07: 판별에 쓴 임베딩(한 장 더 찍기에서 합친다)
        public final NatureAskApp.Engine engine;   // v07: 이 판별에 쓴 모델·팩

        Outcome(IdResult result, long inferMs, int cell, float[] emb, NatureAskApp.Engine engine) {
            this.result = result;
            this.inferMs = inferMs;
            this.cell = cell;
            this.emb = emb;
            this.engine = engine;
        }
    }

    private IdentifyPipeline() {}

    /** 판별하고 내 도감에 저장한다. @return 도감 항목 id */
    public static long identifyAndStore(Context c, Uri uri, String source) throws Exception {
        NatureAskApp app = NatureAskApp.get();
        if (app.state() != NatureAskApp.State.READY) {
            throw new IllegalStateException("엔진이 준비되지 않았다: " + app.error());
        }
        // 대회판: 위치를 쓰지 않는다(권한 없음, 사진 GPS 도 읽지 않음). 촬영 월만 쓴다.
        PhotoContext ctx = SOURCE_CAMERA.equals(source)
                ? PhotoContext.forCamera(null)
                : PhotoContext.forGallery(c.getContentResolver(), uri, null);

        Bitmap bm = Preprocessor.decode(c.getContentResolver(), uri, Preprocessor.DECODE_MIN_SHORT);
        String photo = storePhoto(c, bm);
        Outcome o = identify(bm, ctx);
        bm.recycle();

        DexEntry e = new DexEntry();
        e.createdAt = System.currentTimeMillis();
        e.photo = photo;
        e.source = source;
        e.gridCell = o.cell >= 0 ? o.cell : null;
        e.month = ctx.month > 0 ? ctx.month : null;
        e.locationSource = ctx.locationSource;
        fill(e, o);
        return DexDb.get(c).insert(e);
    }

    /**
     * v07 한 장 더 찍기: 같은 식물의 두 번째 사진을 첫 사진과 합쳐(임베딩 평균) 다시 판별하고 기록을 바꾼다.
     * 시험(재배 식물 133건): 1위 정답 69% → 76%, 3위 안 86% → 92%.
     */
    public static void addSecondPhoto(Context c, long entryId, Uri uri) throws Exception {
        NatureAskApp app = NatureAskApp.get();
        DexEntry e = DexDb.get(c).get(entryId);
        if (e == null) throw new IllegalStateException("기록이 없다: " + entryId);
        NatureAskApp.Engine eng = app.engine();
        long t0 = System.nanoTime();

        // 첫 사진 임베딩: 같은 모델로 만든 것이 있으면 그대로, 아니면 저장한 사진으로 다시 계산한다.
        float[] first = e.emb != null && eng.modelId.equals(e.embModel) ? fromBytes(e.emb) : null;
        if (first == null) {
            Bitmap b1 = Preprocessor.decode(c.getContentResolver(),
                    Uri.fromFile(photoFile(c, e.photo)), Preprocessor.DECODE_MIN_SHORT);
            first = embed(eng, b1);
            b1.recycle();
        }
        Bitmap b2 = Preprocessor.decode(c.getContentResolver(), uri, Preprocessor.DECODE_MIN_SHORT);
        String photo2 = storePhoto(c, b2);
        float[] second = embed(eng, b2);
        b2.recycle();

        float[] emb = Scoring.meanNormalized(new float[][]{first, second});
        int month = e.month != null ? e.month : 0;
        int cell = e.gridCell != null ? e.gridCell : -1;
        IdResult r = eng.pack.identifier.identifyCell(emb, cell, month, memory(eng));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (e.photo2 != null && !e.photo2.equals(photo2)) {
            //noinspection ResultOfMethodCallIgnored
            photoFile(c, e.photo2).delete();      // 다시 찍으면 앞의 두 번째 사진은 버린다
        }
        e.photo2 = photo2;
        fill(e, new Outcome(r, ms, cell, emb, eng));
        DexDb.get(c).updateResult(e);
    }

    /** 판별 결과를 기록 항목에 옮긴다. */
    private static void fill(DexEntry e, Outcome o) {
        Pack pack = o.engine.pack;
        e.level = o.result.level.name();
        e.confidence = o.result.confidence;
        e.resultJson = o.result.toJson().toString();
        e.packId = pack.manifest.packId;
        e.packVersion = pack.manifest.version;
        e.modelId = o.engine.modelId;
        e.inferMs = o.inferMs;
        e.emb = toBytes(o.emb);
        e.embModel = o.engine.modelId;
        Identifier id = pack.identifier;
        e.taxonKey = null;
        e.nameKo = null;
        e.nameEn = null;
        switch (o.result.level) {
            case SPECIES: {
                Species s = id.species(o.result.speciesRow);
                e.taxonKey = s.taxonKey != 0 ? s.taxonKey : null;
                e.scientific = s.scientific;
                e.nameKo = s.nameKo;
                e.nameEn = s.nameEn;
                break;
            }
            case GENUS:
                e.scientific = TaxonNames.genus(id.species(o.result.representativeRow));
                break;
            case FAMILY:
                e.scientific = TaxonNames.family(id.species(o.result.representativeRow));
                break;
            default:
                e.scientific = null;
        }
    }

    /** 전처리 → 임베딩 → 판별. 평가 도구도 이 함수를 쓴다(앱과 같은 경로를 재야 하므로). */
    public static Outcome identify(Bitmap bm, PhotoContext ctx) throws Exception {
        return identify(bm, ctx, true);
    }

    /** @param useMemory false = ignore what this phone learned (benchmark runs must not be helped by it) */
    public static Outcome identify(Bitmap bm, PhotoContext ctx, boolean useMemory) throws Exception {
        NatureAskApp.Engine eng = NatureAskApp.get().engine();
        long t0 = System.nanoTime();
        float[] emb = embed(eng, bm);
        IdResult r = eng.pack.identifier.identify(emb, ctx.lat, ctx.lon, ctx.month, useMemory ? memory(eng) : null);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        int cell = eng.pack.identifier.prior() == null ? -1 : eng.pack.identifier.prior().cellIndex(ctx.lat, ctx.lon);
        return new Outcome(r, ms, cell, emb, eng);
    }

    /** Learning loop: photos this phone already confirmed (cloud Gemini or the user), as rows of this pack. */
    private static PersonalMemory memory(NatureAskApp.Engine eng) {
        try {
            return LearnStore.get(NatureAskApp.get()).memoryFor(eng.pack.identifier, eng.modelId);
        } catch (Throwable t) {
            return null;   // learning is optional; never block identification
        }
    }

    /** v06: 팩 설정(scoring.crops)대로 사진을 여러 부분 잘라 각각 임베딩한 뒤 평균한다. */
    public static float[] embed(NatureAskApp.Engine eng, Bitmap bm) throws Exception {
        float[][] xs = Preprocessor.toTensors(bm, eng.pack.identifier.config().crops);
        float[][] embs = new float[xs.length][];
        for (int i = 0; i < xs.length; i++) embs[i] = eng.encoder.encode(xs[i]);
        return Scoring.meanNormalized(embs);
    }

    static byte[] toBytes(float[] v) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(v.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float f : v) b.putFloat(f);
        return b.array();
    }

    public static float[] fromBytes(byte[] a) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(a).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        float[] v = new float[a.length / 4];
        for (int i = 0; i < v.length; i++) v[i] = b.getFloat();
        return v;
    }

    /** 사진을 다시 인코딩해 저장한다. 다시 인코딩하므로 EXIF(위치 포함)가 남지 않는다. */
    private static String storePhoto(Context c, Bitmap bm) throws IOException {
        File dir = new File(c.getFilesDir(), "dex");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        int w = bm.getWidth();
        int h = bm.getHeight();
        float s = Math.min(1f, STORE_MAX_SIDE / (float) Math.max(w, h));
        Bitmap out = s < 1f ? Bitmap.createScaledBitmap(bm, Math.round(w * s), Math.round(h * s), true) : bm;
        String name = "p" + System.currentTimeMillis() + ".jpg";
        try (OutputStream os = new FileOutputStream(new File(dir, name))) {
            out.compress(Bitmap.CompressFormat.JPEG, 85, os);
        }
        if (out != bm) out.recycle();
        return name;
    }

    public static File photoFile(Context c, String name) {
        return new File(new File(c.getFilesDir(), "dex"), name);
    }
}
