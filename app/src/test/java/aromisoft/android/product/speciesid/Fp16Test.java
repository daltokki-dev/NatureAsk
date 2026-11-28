package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import aromisoft.android.product.speciesid.engine.Fp16;

public class Fp16Test {
    @Test
    public void knownValues() {
        assertEquals(0f, Fp16.toFloat((short) 0x0000), 0);
        assertEquals(1f, Fp16.toFloat((short) 0x3c00), 0);
        assertEquals(-2f, Fp16.toFloat((short) 0xc000), 0);
        assertEquals(0.5f, Fp16.toFloat((short) 0x3800), 0);
        assertEquals(65504f, Fp16.toFloat((short) 0x7bff), 0);
        // 가장 작은 비정규수 2^-24
        assertEquals((float) Math.pow(2, -24), Fp16.toFloat((short) 0x0001), 0);
        assertTrue(Float.isInfinite(Fp16.toFloat((short) 0x7c00)));
        assertTrue(Float.isNaN(Fp16.toFloat((short) 0x7e00)));
    }

    @Test
    public void decodeLittleEndian() {
        byte[] b = {0x00, 0x3c, 0x00, (byte) 0xc0};
        float[] f = Fp16.decodeLE(b, 2);
        assertEquals(1f, f[0], 0);
        assertEquals(-2f, f[1], 0);
    }
}
