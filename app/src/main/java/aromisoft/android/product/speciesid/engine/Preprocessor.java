package aromisoft.android.product.speciesid.engine;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.IOException;
import java.io.InputStream;

/**
 * 전처리(인수인계서 5장 2단계 앞).
 *
 * 원본 증류 저장소의 평가 변환과 같게 맞춘다:
 *   짧은 변을 255 로 줄인다(int(224 × 1.14)) → 가운데 224×224 를 자른다 → RGB 0~1.
 * poc/natureask_core.py 의 preprocess() 와 같은 규칙(긴 변 = int(255 × 긴/짧은),
 * 자르기 시작점 = round((크기 - 224) / 2)).
 *
 * 큰 사진은 먼저 inSampleSize 로 줄여 읽어 메모리를 아낀다(짧은 변 DECODE_MIN_SHORT 이상). 방향(EXIF)을 반영한다.
 * v05: 축소를 createScaledBitmap 에서 Resampler(Pillow 와 같은 계산)로 바꿨다. 앱과 폰 평가 도구가 같은 경로를 쓴다.
 */
public final class Preprocessor {
    public static final int RESIZE_SHORT = 255;
    public static final int CROP = ImageEncoder.SIZE;
    /** 판별용으로 사진을 읽을 때 짧은 변 최소값. 앱(IdentifyPipeline)과 평가 도구(EvalRunner)가 같이 쓴다. */
    public static final int DECODE_MIN_SHORT = 1024;
    /**
     * v09 특징값 계산 방식 번호(서버로 보낼 때 함께 보낸다, 서버 config recipes 와 맞춘다).
     * 전처리(읽는 크기·축소·조각 수·평균)를 바꾸면 1 올리고 이전 방식과 유사도를 재서 호환 여부를 정할 것.
     * 1 = v04 이전(축소 방식이 PC 와 달랐다), 2 = v05 Pillow 와 같은 축소, 3 = v06 조각 3개 평균.
     */
    public static final int FEATURE_RECIPE = 3;

    private Preprocessor() {}

    /** 사진을 판별용 크기 근처로 줄여 읽는다. 짧은 변이 최소 minShort 이상이 되게 한다. */
    public static Bitmap decode(ContentResolver cr, Uri uri, int minShort) throws IOException {
        BitmapFactory.Options b = new BitmapFactory.Options();
        b.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, b);
        }
        if (b.outWidth <= 0 || b.outHeight <= 0) throw new IOException("사진을 읽을 수 없다");
        int shortSide = Math.min(b.outWidth, b.outHeight);
        int sample = 1;
        while (shortSide / (sample * 2) >= minShort) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bm;
        try (InputStream in = cr.openInputStream(uri)) {
            bm = BitmapFactory.decodeStream(in, null, o);
        }
        if (bm == null) throw new IOException("사진을 읽을 수 없다");
        int rot = 0;
        boolean flip = false;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in != null) {
                ExifInterface ex = new ExifInterface(in);
                rot = ex.getRotationDegrees();
                flip = ex.isFlipped();
            }
        } catch (IOException ignored) {
        }
        if (rot != 0 || flip) {
            Matrix mx = new Matrix();
            if (flip) mx.postScale(-1, 1);
            mx.postRotate(rot);
            Bitmap r = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), mx, true);
            if (r != bm) bm.recycle();
            bm = r;
        }
        return bm;
    }

    /** 짧은 변 255 축소 + 가운데 224 자르기 → CHW float(0~1). 축소는 Pillow 와 같은 계산(Resampler). */
    public static float[] toTensor(Bitmap src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        return pixelsToChw(resizeCrop(px, w, h));
    }

    /** 원본 픽셀(ARGB) → 짧은 변 255 → 가운데 224. JVM 테스트에서도 쓰도록 분리했다. */
    public static int[] resizeCrop(int[] px, int w, int h) {
        int nw, nh;
        if (w <= h) {
            nw = RESIZE_SHORT;
            nh = (int) ((long) RESIZE_SHORT * h / w);
        } else {
            nh = RESIZE_SHORT;
            nw = (int) ((long) RESIZE_SHORT * w / h);
        }
        // 파이썬 round() 는 .5 를 짝수 쪽으로 보낸다(16.5 → 16). Math.round 는 17 이 되어 1픽셀 어긋나므로 rint.
        int left = (int) Math.rint((nw - CROP) / 2.0);
        int top = (int) Math.rint((nh - CROP) / 2.0);
        return Resampler.resizeCrop(px, w, h, nw, nh, left, top, CROP, CROP);
    }

    /**
     * v06 여러 부분 잘라 보기. crops=1 이면 가운데 하나(toTensor 와 같다).
     * crops=3 이면 가운데 + 긴 축 양 끝의 정사각형(짧은 변 크기)을 각각 같은 규칙으로 줄여 돌려준다.
     * 세로 사진이면 위·가운데·아래, 가로 사진이면 왼쪽·가운데·오른쪽. 정사각형 사진이면 셋이 같으므로 하나만 낸다.
     * poc/natureask_core.py 의 crop_tensors() 와 같은 계산(JVM 테스트로 확인).
     */
    public static float[][] toTensors(Bitmap src, int crops) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[][] parts = cropPixels(px, w, h, crops);
        float[][] out = new float[parts.length][];
        for (int i = 0; i < parts.length; i++) out[i] = pixelsToChw(parts[i]);
        return out;
    }

    /** 원본 픽셀(ARGB) → 잘라 본 부분마다 224×224 픽셀. JVM 테스트용으로 분리했다. */
    public static int[][] cropPixels(int[] px, int w, int h, int crops) {
        if (crops != 3 || w == h) return new int[][]{resizeCrop(px, w, h)};
        int s = Math.min(w, h);
        int span = Math.max(w, h) - s;
        int[][] out = new int[3][];
        out[0] = resizeCrop(px, w, h);
        int[] sq = new int[s * s];
        for (int k = 0; k < 2; k++) {
            int off = k == 0 ? 0 : span;          // 파이썬 int((L - s) * t), t = 0, 1
            int x0 = w < h ? 0 : off;
            int y0 = w < h ? off : 0;
            for (int y = 0; y < s; y++) System.arraycopy(px, (y0 + y) * w + x0, sq, y * s, s);
            out[k + 1] = resizeCrop(sq, s, s);
        }
        return out;
    }

    /** ARGB 픽셀 → CHW float(0~1). JVM 테스트에서도 쓰도록 분리했다. */
    public static float[] pixelsToChw(int[] px) {
        int plane = CROP * CROP;
        float[] out = new float[3 * plane];
        for (int i = 0; i < plane; i++) {
            int c = px[i];
            out[i] = ((c >> 16) & 0xff) / 255f;
            out[plane + i] = ((c >> 8) & 0xff) / 255f;
            out[2 * plane + i] = (c & 0xff) / 255f;
        }
        return out;
    }
}
