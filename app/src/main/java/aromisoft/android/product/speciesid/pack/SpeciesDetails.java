package aromisoft.android.product.speciesid.pack;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 팩의 details.jsonl: 상세 화면이 인터넷에서 무엇을 불러올지(위키백과 문서 제목, 사진 주소·출처).
 * 글과 사진 자체는 팩에 없다(v04 1차 온라인판). tools/packbuild/details_build.py 가 만든다.
 */
public final class SpeciesDetails {

    public static final class Photo {
        public final String url;
        public final String by;
        public final String license;
        public final String source;   // inaturalist / commons
        public final String page;

        Photo(String url, String by, String license, String source, String page) {
            this.url = url;
            this.by = by;
            this.license = license;
            this.source = source;
            this.page = page;
        }
    }

    public static final class Entry {
        public final int row;
        public final String wikidata;
        public final String wikiKo;
        public final String wikiEn;
        public final List<Photo> photos;

        Entry(int row, String wikidata, String wikiKo, String wikiEn, List<Photo> photos) {
            this.row = row;
            this.wikidata = wikidata;
            this.wikiKo = wikiKo;
            this.wikiEn = wikiEn;
            this.photos = Collections.unmodifiableList(photos);
        }
    }

    public static final SpeciesDetails EMPTY = new SpeciesDetails(new HashMap<>());

    private final Map<Integer, Entry> map;

    private SpeciesDetails(Map<Integer, Entry> map) {
        this.map = map;
    }

    /** 없으면 null. */
    public Entry get(int row) {
        return map.get(row);
    }

    public int size() {
        return map.size();
    }

    public static SpeciesDetails load(File f) throws IOException {
        Map<Integer, Entry> m = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                JSONObject o = new JSONObject(line);
                JSONObject w = o.optJSONObject("wiki");
                List<Photo> ps = new ArrayList<>();
                JSONArray a = o.optJSONArray("photos");
                if (a != null) {
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject p = a.getJSONObject(i);
                        String url = p.optString("url", "");
                        if (!url.startsWith("https://")) continue;   // 암호화되지 않은 주소는 쓰지 않는다
                        ps.add(new Photo(url, p.optString("by", ""), p.optString("license", ""),
                                p.optString("src", ""), p.optString("page", "")));
                    }
                }
                int row = o.getInt("row");
                m.put(row, new Entry(row, o.isNull("wd") ? null : o.optString("wd", null),
                        w == null ? null : nz(w.optString("ko", null)),
                        w == null ? null : nz(w.optString("en", null)), ps));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("details.jsonl 형식 오류: " + e.getMessage());
        }
        return new SpeciesDetails(m);
    }

    private static String nz(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
