package aromisoft.android.product.speciesid.engine;

import java.util.List;

/**
 * 대분류 이름표(인수인계서 5장 2단계): 식물, 곤충, 새, 버섯, 포유류, 기타 생물, 생물 아님.
 * 문장 형식은 tools/packbuild/encode_text.py 의 COARSE_CLASSES. 같은 판별 모델의 임베딩을
 * 다시 쓰므로 모델을 한 번 더 돌리지 않는다.
 */
public final class CoarseTable {
    public static final String NOT_LIFE = "not_life";

    public final List<String> classes;
    public final String target;          // 이 팩이 다루는 분류군(예: plant)
    private final NameTable table;

    public CoarseTable(NameTable table, List<String> classes, String target) {
        if (table.n != classes.size()) throw new IllegalArgumentException("대분류 수 불일치");
        this.table = table;
        this.classes = classes;
        this.target = target;
    }

    public int targetIndex() {
        return classes.indexOf(target);
    }

    /** 대분류 확률(softmax(sim / T)). */
    public double[] probabilities(float[] emb, double temperature) {
        double[] s = table.similarities(emb);
        return Scoring.softmax(s, temperature);
    }
}
