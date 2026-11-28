package aromisoft.android.product.speciesid;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import aromisoft.android.product.speciesid.engine.NameTable;
import aromisoft.android.product.speciesid.engine.ScoringConfig;
import aromisoft.android.product.speciesid.engine.Species;

/** 테스트용 작은 팩 재료. */
final class TestPacks {
    private TestPacks() {}

    static ScoringConfig cfg(double thS, double thG, double thF) {
        return new ScoringConfig(25, 0.01, 0.01, 0.1, -12.0, thS, thG, thF, 0.12, 0.5, false);
    }

    /** d 차원 단위 벡터 e_i 들로 된 이름표(행 i = 축 i). */
    static NameTable axes(int n, int d) {
        float[] a = new float[n * d];
        for (int i = 0; i < n; i++) a[i * d + i] = 1f;
        return new NameTable(a, n, d);
    }

    static Species sp(int row, String sci, long genusKey, long familyKey) {
        return new Species(row, 1000 + row, sci, genusKey, sci.split(" ")[0], familyKey, "Fam" + familyKey,
                null, null, null, false, 0);
    }

    static float[] unit(float... v) {
        double s = 0;
        for (float x : v) s += x * x;
        float[] o = new float[v.length];
        for (int i = 0; i < v.length; i++) o[i] = (float) (v[i] / Math.sqrt(s));
        return o;
    }

    /** NAPR 형식 확률표를 만든다. q[cell][month][row] (uint8) */
    static byte[] prior(int rows, int cols, int n, float lat0, float lon0, float deg, float step,
                        byte[] has, byte[] q) {
        int cells = rows * cols;
        int head = 40 + cells * 12;
        int pad = (4 - head % 4) % 4;
        ByteBuffer b = ByteBuffer.allocate(head + pad + q.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'N', 'A', 'P', 'R'});
        b.putInt(1).putInt(rows).putInt(cols).putInt(12).putInt(n);
        b.putFloat(lat0).putFloat(lon0).putFloat(deg).putFloat(step);
        b.put(has);
        for (int i = 0; i < pad; i++) b.put((byte) 0);
        b.put(q);
        return b.array();
    }

    static List<Species> list(Species... s) {
        List<Species> l = new ArrayList<>();
        for (Species x : s) l.add(x);
        return l;
    }
}
