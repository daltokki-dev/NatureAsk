package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import aromisoft.android.product.speciesid.engine.Preprocessor;
import aromisoft.android.product.speciesid.engine.Resampler;

/**
 * 앱 축소(Resampler)가 Pillow(PC 평가·이름표 기준)와 픽셀 단위로 같은지 확인한다(v05).
 * 기준값: poc/make_resample_vectors.py → resample_vectors.json
 */
public class ResamplerTest {

    /** make_resample_vectors.pattern() 과 같은 계산. */
    static int[] pattern(int w, int h, String kind, int seed) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = (x * 73856093) ^ (y * 19349663) ^ (seed * 83492791);
                v = (v ^ (v >>> 13)) * 0x5bd1e995;
                v = v ^ (v >>> 15);
                int r = v & 255, g = (v >>> 8) & 255, b = (v >>> 16) & 255;
                if (kind.equals("stripes")) {
                    int s = (x + 2 * y) % 3 == 0 ? 230 : 20;
                    r = s + (r & 15);
                    g = s * 3 / 4 + (g & 15);
                    b = (255 - s + (b & 15)) % 256;
                } else if (kind.equals("mix")) {
                    int gx = x * 255 / Math.max(w - 1, 1);
                    int gy = y * 255 / Math.max(h - 1, 1);
                    r = (gx + (r & 63)) % 256;
                    g = (gy + (g & 63)) % 256;
                    b = ((gx + gy) / 2 + (b & 31)) % 256;
                }
                px[y * w + x] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        return px;
    }

    @Test
    public void matchesPillow() throws Exception {
        JSONObject root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("resample_vectors.json")) {
            assertNotNull("resample_vectors.json 없음", in);
            root = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        JSONArray cases = root.getJSONArray("cases");
        assertTrue(cases.length() >= 6);
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            int w = c.getInt("w"), h = c.getInt("h");
            int[] out = Preprocessor.resizeCrop(pattern(w, h, c.getString("kind"), c.getInt("seed")), w, h);
            assertEquals(224 * 224, out.length);
            byte[] rgb = new byte[out.length * 3];
            long sum = 0;
            for (int k = 0; k < out.length; k++) {
                int p = out[k];
                rgb[k * 3] = (byte) (p >> 16);
                rgb[k * 3 + 1] = (byte) (p >> 8);
                rgb[k * 3 + 2] = (byte) p;
                sum += ((p >> 16) & 255) + ((p >> 8) & 255) + (p & 255);
            }
            String tag = w + "x" + h + " " + c.getString("kind");
            assertEquals("합계 " + tag, c.getLong("sum"), sum);
            assertEquals("해시 " + tag, c.getString("sha256"), hex(MessageDigest.getInstance("SHA-256").digest(rgb)));
        }
    }

    /** v06: 세 부분 잘라 보기도 Pillow(core.crop_tensors)와 픽셀 단위로 같아야 한다. */
    @Test
    public void cropsMatchPillow() throws Exception {
        JSONObject root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("resample_vectors.json")) {
            assertNotNull(in);
            root = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        JSONArray cases = root.getJSONArray("cases");
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            int w = c.getInt("w"), h = c.getInt("h");
            JSONArray want = c.getJSONArray("crops3");
            int[][] parts = Preprocessor.cropPixels(pattern(w, h, c.getString("kind"), c.getInt("seed")), w, h, 3);
            assertEquals("부분 수 " + w + "x" + h, want.length(), parts.length);
            for (int k = 0; k < parts.length; k++) {
                assertEquals("부분 " + k + " " + w + "x" + h, want.getString(k), hex(sha(parts[k])));
            }
        }
    }

    @Test
    public void meanNormalizedIsUnitLength() {
        float[] a = {1, 0, 0};
        float[] b = {0, 1, 0};
        float[] m = aromisoft.android.product.speciesid.engine.Scoring.meanNormalized(new float[][]{a, b});
        assertEquals(Math.sqrt(0.5), m[0], 1e-6);
        assertEquals(Math.sqrt(0.5), m[1], 1e-6);
        assertEquals(0, m[2], 0);
        assertTrue(aromisoft.android.product.speciesid.engine.Scoring.meanNormalized(new float[][]{a}) == a);
    }

    private static byte[] sha(int[] px) throws Exception {
        byte[] rgb = new byte[px.length * 3];
        for (int k = 0; k < px.length; k++) {
            rgb[k * 3] = (byte) (px[k] >> 16);
            rgb[k * 3 + 1] = (byte) (px[k] >> 8);
            rgb[k * 3 + 2] = (byte) px[k];
        }
        return MessageDigest.getInstance("SHA-256").digest(rgb);
    }

    @Test
    public void sameSizeIsIdentity() {
        int[] px = pattern(224, 224, "noise", 9);
        int[] out = Resampler.resizeCrop(px, 224, 224, 224, 224, 0, 0, 224, 224);
        for (int i = 0; i < px.length; i++) assertEquals(px[i], out[i]);
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}
