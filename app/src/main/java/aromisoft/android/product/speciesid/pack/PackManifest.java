package aromisoft.android.product.speciesid.pack;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import aromisoft.android.product.speciesid.engine.ScoringConfig;

/** 지역 팩의 manifest.json. 형식은 docs/PACK_FORMAT.md. */
public final class PackManifest {
    public static final int SUPPORTED_FORMAT = 1;

    public final JSONObject raw;
    public final int format;
    public final String packId;
    public final String version;
    public final String region;
    public final String taxonGroup;
    public final String modelId;
    public final int embeddingDim;
    public final int speciesCount;
    public final Map<String, String> files;     // 역할(text_table 등) → 파일 이름
    public final Map<String, String> sha256;    // 파일 이름 → sha256
    public final List<String> coarseClasses;    // 없으면 빈 목록
    public final String coarseTarget;
    public final ScoringConfig scoring;

    private PackManifest(JSONObject o) throws org.json.JSONException {
        raw = o;
        format = o.optInt("format", 0);
        packId = o.getString("pack_id");
        version = o.getString("version");
        region = o.optString("region", "");
        taxonGroup = o.optString("taxon_group", "");
        JSONObject model = o.getJSONObject("model");
        modelId = model.getString("id");
        embeddingDim = model.getInt("embedding_dim");
        speciesCount = o.getInt("species_count");
        files = strMap(o.getJSONObject("files"));
        sha256 = strMap(o.getJSONObject("sha256"));
        JSONObject coarse = o.optJSONObject("coarse");
        List<String> cls = new ArrayList<>();
        String target = null;
        if (coarse != null) {
            JSONArray a = coarse.getJSONArray("classes");
            for (int i = 0; i < a.length(); i++) cls.add(a.getString(i));
            target = coarse.optString("target", null);
        }
        coarseClasses = Collections.unmodifiableList(cls);
        coarseTarget = target;
        scoring = ScoringConfig.fromManifest(o);
    }

    public static PackManifest parse(String json) throws PackException {
        try {
            PackManifest m = new PackManifest(new JSONObject(json));
            if (m.format != SUPPORTED_FORMAT) {
                throw new PackException("지원하지 않는 팩 형식 " + m.format);
            }
            if (!m.files.containsKey("text_table") || !m.files.containsKey("species")) {
                throw new PackException("필수 파일(text_table, species)이 매니페스트에 없다");
            }
            for (String fn : m.files.values()) {
                if (!m.sha256.containsKey(fn)) throw new PackException("체크섬 없음: " + fn);
                if (fn.contains("/") || fn.contains("\\") || fn.startsWith(".")) {
                    throw new PackException("잘못된 파일 이름: " + fn);
                }
            }
            return m;
        } catch (org.json.JSONException e) {
            throw new PackException("매니페스트를 읽지 못했다: " + e.getMessage());
        }
    }

    /** 버전 비교. "2026.11.09" 같은 점 구분 숫자. 숫자가 아닌 부분은 문자열로 비교한다. */
    public static int compareVersion(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0";
            String q = i < y.length ? y[i] : "0";
            int c;
            try {
                c = Long.compare(Long.parseLong(p), Long.parseLong(q));
            } catch (NumberFormatException e) {
                c = p.compareTo(q);
            }
            if (c != 0) return c;
        }
        return 0;
    }

    private static Map<String, String> strMap(JSONObject o) throws org.json.JSONException {
        Map<String, String> m = new LinkedHashMap<>();
        for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!o.isNull(k)) m.put(k, o.getString(k));
        }
        return Collections.unmodifiableMap(m);
    }
}
