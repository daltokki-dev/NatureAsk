package aromisoft.android.product.speciesid.engine;

import org.json.JSONObject;

/**
 * 팩의 species.jsonl 한 줄. row 는 이름표(text_table)의 행 번호와 같다.
 * 종 식별은 학명과 GBIF taxonKey 로 하고, 일반명은 표시용이다(인수인계서 6장).
 */
public final class Species {
    public final int row;
    public final long taxonKey;        // 0 = GBIF 매칭 실패
    public final String scientific;
    public final long genusKey;
    public final String genus;
    public final long familyKey;
    public final String family;
    public final String order;
    public final String nameKo;
    public final String nameEn;
    public final boolean isProtected;
    public final int regionRecords;
    /** v06: 재배·실내 식물(iNaturalist 한국 재배 관찰 또는 국내 유통 목록). */
    public final boolean cultivated;

    public Species(int row, long taxonKey, String scientific, long genusKey, String genus,
                   long familyKey, String family, String order, String nameKo, String nameEn,
                   boolean isProtected, int regionRecords) {
        this(row, taxonKey, scientific, genusKey, genus, familyKey, family, order, nameKo, nameEn,
                isProtected, regionRecords, false);
    }

    public Species(int row, long taxonKey, String scientific, long genusKey, String genus,
                   long familyKey, String family, String order, String nameKo, String nameEn,
                   boolean isProtected, int regionRecords, boolean cultivated) {
        this.row = row;
        this.taxonKey = taxonKey;
        this.scientific = scientific;
        this.genusKey = genusKey;
        this.genus = genus;
        this.familyKey = familyKey;
        this.family = family;
        this.order = order;
        this.nameKo = nameKo;
        this.nameEn = nameEn;
        this.isProtected = isProtected;
        this.regionRecords = regionRecords;
        this.cultivated = cultivated;
    }

    public static Species fromJson(JSONObject o) throws org.json.JSONException {
        JSONObject names = o.optJSONObject("names");
        return new Species(
                o.getInt("row"),
                o.isNull("taxon_key") ? 0 : o.optLong("taxon_key", 0),
                o.getString("scientific"),
                o.isNull("genus_key") ? 0 : o.optLong("genus_key", 0),
                optStr(o, "genus"),
                o.isNull("family_key") ? 0 : o.optLong("family_key", 0),
                optStr(o, "family"),
                optStr(o, "order"),
                names == null ? null : optStr(names, "ko"),
                names == null ? null : optStr(names, "en"),
                o.optBoolean("protected", false),
                o.optInt("region_records", 0),
                o.optBoolean("cultivated", false));
    }

    private static String optStr(JSONObject o, String k) {
        if (!o.has(k) || o.isNull(k)) return null;
        String s = o.optString(k, null);
        return (s == null || s.isEmpty()) ? null : s;
    }

    /** 속 묶음 키. GBIF 키가 없으면 속 이름으로 묶는다. */
    public String genusGroupKey() {
        if (genusKey != 0) return "g" + genusKey;
        if (genus != null) return "gn:" + genus;
        return "gs:" + scientific;
    }

    /** 과 묶음 키. 과를 모르면 null(과 단계 합산에서 빠진다). */
    public String familyGroupKey() {
        if (familyKey != 0) return "f" + familyKey;
        if (family != null) return "fn:" + family;
        return null;
    }

    /** 사용자 언어의 일반명. 없으면 null. */
    public String commonName(String lang) {
        if ("ko".equals(lang)) return nameKo;
        return nameEn;
    }
}
