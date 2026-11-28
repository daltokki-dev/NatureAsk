package aromisoft.android.product.speciesid.names;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import aromisoft.android.product.speciesid.engine.Species;

/** 테스트에서 패키지 전용 생성자를 쓰기 위한 통로. */
public final class NameIndexAccess {
    private NameIndexAccess() {}

    public static Map<String, List<String>> readAliases(InputStream in) {
        return NameIndex.readAliases(in);
    }

    public static NameIndex create(List<Species> list, Map<String, List<String>> aliases) {
        return new NameIndex(list, aliases);
    }
}
