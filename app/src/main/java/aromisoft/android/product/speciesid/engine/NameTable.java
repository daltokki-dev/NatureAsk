package aromisoft.android.product.speciesid.engine;

/**
 * 종 이름표: [종 수 N, 차원 D] 텍스트 임베딩(행마다 길이 1).
 * 사진 임베딩과의 내적이 곧 코사인 유사도다(인수인계서 5장 4단계, 행렬곱 한 번).
 *
 * 파일은 fp16 이지만 불러올 때 float 로 한 번만 풀어 둔다(7,000종 기준 약 30MB).
 * 매번 fp16 을 푸는 것보다 판별이 몇 배 빠르다.
 */
public final class NameTable {
    public final int n;
    public final int d;
    private final float[] data;   // row-major, n*d

    public NameTable(float[] data, int n, int d) {
        if (data.length != n * d) {
            throw new IllegalArgumentException("이름표 크기 불일치: " + data.length + " != " + n + "x" + d);
        }
        this.data = data;
        this.n = n;
        this.d = d;
    }

    public static NameTable fromF16(byte[] bytes, int n, int d) {
        return new NameTable(Fp16.decodeLE(bytes, n * d), n, d);
    }

    /**
     * 모든 행과의 코사인 유사도. 누적은 double 로 한다.
     * PC PoC(numpy float64)와 같은 순위를 내기 위해서다. 7,000×1024 기준 중급 폰에서 수십 ms.
     */
    public double[] similarities(float[] emb) {
        if (emb.length != d) throw new IllegalArgumentException("임베딩 차원 " + emb.length + " != " + d);
        double[] out = new double[n];
        for (int r = 0; r < n; r++) {
            int base = r * d;
            double s = 0;
            for (int j = 0; j < d; j++) s += (double) data[base + j] * emb[j];
            out[r] = s;
        }
        return out;
    }

    public float get(int row, int col) {
        return data[row * d + col];
    }
}
