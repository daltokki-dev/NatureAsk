package aromisoft.android.product.speciesid.engine;

/** 결과를 화면용 이름으로 바꾼다. 일반명이 없으면 학명을 쓴다. */
public final class TaxonNames {
    private TaxonNames() {}

    public static final class Display {
        public final String primary;     // 큰 글씨: 일반명 또는 학명
        public final String scientific;  // 작은 글씨: 학명(primary 가 학명이면 null)

        Display(String primary, String scientific) {
            this.primary = primary;
            this.scientific = scientific;
        }
    }

    public static Display species(Species s, String lang) {
        String common = s.commonName(lang);
        if (common == null && !"en".equals(lang)) common = s.nameEn;
        common = firstName(common);
        return common == null ? new Display(s.scientific, null) : new Display(common, s.scientific);
    }

    /**
     * A few pack entries list several names ("Snake plant, Mother-in-law's tongue, …"):
     * show the first one.
     */
    public static String firstName(String names) {
        if (names == null) return null;
        int i = names.indexOf(", ");
        String first = (i > 0 ? names.substring(0, i) : names).trim();
        return first.isEmpty() ? null : first;
    }

    /** 속·과는 일반명 자료가 없어 학명으로만 표시한다. */
    public static String genus(Species rep) {
        return rep.genus != null ? rep.genus : rep.scientific.split(" ")[0];
    }

    public static String family(Species rep) {
        return rep.family;
    }
}
