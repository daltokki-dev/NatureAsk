package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import aromisoft.android.product.speciesid.engine.PriorTable;

public class PriorTableTest {
    @Test
    public void cellIndexAndLookup() {
        int rows = 2, cols = 3, n = 2;
        byte[] has = new byte[rows * cols * 12];
        byte[] q = new byte[rows * cols * 12 * n];
        // 칸 4(ry=1,cx=1), 5월: 종0 = -1.0, 종1 = -2.5
        int cell = 4, m = 5;
        has[cell * 12 + (m - 1)] = 1;
        q[(cell * 12 + (m - 1)) * n] = 10;
        q[(cell * 12 + (m - 1)) * n + 1] = 25;
        PriorTable p = PriorTable.parse(TestPacks.prior(rows, cols, n, 33f, 124f, 1f, 0.1f, has, q));
        assertEquals(4, p.cellIndex(34.5, 125.2));
        assertEquals(0, p.cellIndex(33.0, 124.0));
        assertEquals(-1, p.cellIndex(32.99, 124.5));
        assertEquals(-1, p.cellIndex(34.5, 127.0));
        assertEquals(-1, p.cellIndex(Double.NaN, 125));
        assertTrue(p.hasData(4, 5));
        assertFalse(p.hasData(4, 6));
        assertFalse(p.hasData(4, 0));
        assertEquals(-1.0, p.logP(4, 5, 0), 1e-6);
        assertEquals(-2.5, p.logP(4, 5, 1), 1e-6);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsWrongLength() {
        byte[] has = new byte[12];
        PriorTable.parse(TestPacks.prior(1, 1, 2, 0, 0, 1, 0.1f, has, new byte[5]));
    }
}
