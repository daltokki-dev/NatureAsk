package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import aromisoft.android.product.speciesid.engine.Preprocessor;

public class PreprocessorTest {
    @Test
    public void argbToChwPlanes() {
        int[] px = new int[224 * 224];
        px[0] = 0xFF102030;           // R=16, G=32, B=48
        px[224 * 224 - 1] = 0xFFFFFFFF;
        float[] x = Preprocessor.pixelsToChw(px);
        int plane = 224 * 224;
        assertEquals(16 / 255f, x[0], 0);
        assertEquals(32 / 255f, x[plane], 0);
        assertEquals(48 / 255f, x[2 * plane], 0);
        assertEquals(1f, x[3 * plane - 1], 0);
    }
}
