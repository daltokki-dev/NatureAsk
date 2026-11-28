package aromisoft.android.product.speciesid.engine;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * v07 사진 직접 비교. 팩의 참조 사진 임베딩(8비트)과 사진을 바로 비교해, 종마다 가장 비슷한 참조 사진 k장의
 * 평균 유사도를 구하고 lambda × (평균 − base) 를 이름표 유사도에 더한다.
 *
 * 왜: 이름표(텍스트 + 참조 사진 평균) 하나로는 같은 종 안의 다른 모습(율마 화분 vs 야생 몬터레이사이프러스)을
 * 담지 못한다. 가장 비슷한 사진 몇 장과 직접 비교하면 그 모습의 사진이 몇 장만 있어도 맞힌다.
 *
 * 파일 형식(tools/packbuild/build_pack.py --knn, poc/natureask_core.load_ref_index 와 같다)
 *   ref_index.bin : "NARI", int32 버전(1), 묶음 수 G, 사진 수 N, 차원 D, float32 scale,
 *                   G × (종 행, 시작 번호, 장수) int32, little-endian
 *   ref_emb.i8.bin: N × D int8, 값 = round(임베딩 × scale)
 *
 * 안드로이드 API 를 쓰지 않는다(JVM 테스트).
 */
public final class RefIndex {
    public final int groups;
    public final int count;
    public final int dim;
    private final float scale;
    private final int[] rows;
    private final int[] starts;
    private final int[] sizes;
    private final byte[] q;

    public RefIndex(byte[] index, byte[] emb) {
        ByteBuffer b = ByteBuffer.wrap(index).order(ByteOrder.LITTLE_ENDIAN);
        if (index.length < 24 || b.get(0) != 'N' || b.get(1) != 'A' || b.get(2) != 'R' || b.get(3) != 'I') {
            throw new IllegalArgumentException("ref_index 형식이 아니다");
        }
        b.position(4);
        int ver = b.getInt();
        if (ver != 1) throw new IllegalArgumentException("ref_index 버전 " + ver);
        groups = b.getInt();
        count = b.getInt();
        dim = b.getInt();
        scale = b.getFloat();
        if (index.length != 24 + 12L * groups) throw new IllegalArgumentException("ref_index 크기 불일치");
        if (emb.length != (long) count * dim) {
            throw new IllegalArgumentException("ref_emb 크기 불일치: " + emb.length + " != " + count + "x" + dim);
        }
        rows = new int[groups];
        starts = new int[groups];
        sizes = new int[groups];
        for (int g = 0; g < groups; g++) {
            rows[g] = b.getInt();
            starts[g] = b.getInt();
            sizes[g] = b.getInt();
            if (starts[g] < 0 || sizes[g] <= 0 || (long) starts[g] + sizes[g] > count) {
                throw new IllegalArgumentException("ref_index 묶음 범위 오류");
            }
        }
        q = emb;
    }

    /** 참조 사진이 있는 종의 sims 에 보정값을 더한다. emb 는 길이 1 사진 임베딩. */
    public void addBonus(float[] emb, double[] sims, int k, double lambda, double base) {
        if (emb.length != dim) throw new IllegalArgumentException("임베딩 차원 " + emb.length + " != " + dim);
        double[] top = new double[Math.max(1, k)];
        for (int g = 0; g < groups; g++) {
            sims[rows[g]] += lambda * (topMean(g, emb, k, top) - base);
        }
    }

    /** 묶음 g 에서 emb 와 가장 비슷한 k장의 평균 유사도. */
    private double topMean(int g, float[] emb, int k, double[] top) {
        int n = 0;
        for (int i = 0; i < sizes[g]; i++) {
            int off = (starts[g] + i) * dim;
            double acc = 0;
            for (int j = 0; j < dim; j++) acc += q[off + j] * (double) emb[j];
            double v = acc / scale;
            // 내림차순 상위 k 유지(삽입 정렬)
            if (n < k) {
                int p = n++;
                while (p > 0 && top[p - 1] < v) {
                    top[p] = top[p - 1];
                    p--;
                }
                top[p] = v;
            } else if (v > top[k - 1]) {
                int p = k - 1;
                while (p > 0 && top[p - 1] < v) {
                    top[p] = top[p - 1];
                    p--;
                }
                top[p] = v;
            }
        }
        double s = 0;
        for (int i = 0; i < n; i++) s += top[i];
        return s / n;
    }
}
