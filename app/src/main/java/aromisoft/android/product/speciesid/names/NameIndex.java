package aromisoft.android.product.speciesid.names;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.Species;

/**
 * v10 이름 검색 색인. 팩의 종(한국어·영어 이름, 학명) + 다른 이름(assets/names/aliases.tsv) + 속·과(학명).
 *
 * 검색 순서
 *  1. 정규화(NameNorm)한 이름에 질의가 들어 있는 것: 이름 전체가 같은 것 → 질의로 시작하는 것 → 중간에 든 것
 *  2. 결과가 적으면 '비슷한 이름'(자모 1/4 이하 다름) 최대 3개 — 벵골 → 뱅갈고무나무
 * 안드로이드 API 를 쓰지 않는다(JVM 테스트 NameIndexTest).
 */
public final class NameIndex {
    public enum Kind { SPECIES, GENUS, FAMILY }

    /** 검색 결과 한 줄. */
    public static final class Hit {
        public final Kind kind;
        public final Species species;      // SPECIES
        public final long key;             // GBIF 번호(종·속·과)
        public final String sci;           // 학명(종·속·과)
        public final String alias;         // 다른 이름으로 맞았으면 그 이름, 아니면 null
        public final boolean similar;      // '비슷한 이름' 제안

        Hit(Kind kind, Species species, long key, String sci, String alias, boolean similar) {
            this.kind = kind;
            this.species = species;
            this.key = key;
            this.sci = sci;
            this.alias = alias;
            this.similar = similar;
        }
    }

    private static final class Entry {
        final Hit base;
        final String[] keys;       // 정규화한 이름들
        final String[] raw;        // 원래 이름(다른 이름 표시용), keys 와 같은 순서. 대표 이름은 null

        Entry(Hit base, String[] keys, String[] raw) {
            this.base = base;
            this.keys = keys;
            this.raw = raw;
        }
    }

    private final List<Entry> species = new ArrayList<>();
    private final List<Entry> groups = new ArrayList<>();

    private static NameIndex cached;
    private static Identifier cachedFor;

    /** 같은 판별기(팩)면 한 번 만든 것을 쓴다. aliases 는 assets/names/aliases.tsv(없으면 null). */
    public static synchronized NameIndex of(Identifier id, InputStream aliases) {
        if (cached != null && cachedFor == id) return cached;
        List<Species> list = new ArrayList<>(id.speciesCount());
        for (int i = 0; i < id.speciesCount(); i++) list.add(id.species(i));
        cached = new NameIndex(list, readAliases(aliases));
        cachedFor = id;
        return cached;
    }

    static Map<String, List<String>> readAliases(InputStream in) {
        Map<String, List<String>> out = new HashMap<>();
        if (in == null) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#") || line.isEmpty()) continue;
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                List<String> names = new ArrayList<>();
                for (String n : line.substring(tab + 1).split("\\|")) if (!n.trim().isEmpty()) names.add(n.trim());
                out.put(line.substring(0, tab).toLowerCase(java.util.Locale.ROOT), names);
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    NameIndex(List<Species> list, Map<String, List<String>> aliases) {
        Map<Long, String[]> genera = new LinkedHashMap<>();
        Map<Long, String[]> families = new LinkedHashMap<>();
        for (Species s : list) {
            List<String> al = aliases.get(s.scientific.toLowerCase(java.util.Locale.ROOT));
            int n = 3 + (al == null ? 0 : al.size());
            String[] keys = new String[n];
            String[] raw = new String[n];
            keys[0] = NameNorm.norm(s.nameKo);
            keys[1] = NameNorm.norm(s.nameEn);
            keys[2] = NameNorm.norm(s.scientific);
            if (al != null) {
                for (int k = 0; k < al.size(); k++) {
                    keys[3 + k] = NameNorm.norm(al.get(k));
                    raw[3 + k] = al.get(k);
                }
            }
            species.add(new Entry(new Hit(Kind.SPECIES, s, s.taxonKey, s.scientific, null, false), keys, raw));
            if (s.genusKey != 0 && s.genus != null && !genera.containsKey(s.genusKey)) {
                genera.put(s.genusKey, new String[]{s.genus});
            }
            if (s.familyKey != 0 && s.family != null && !families.containsKey(s.familyKey)) {
                families.put(s.familyKey, new String[]{s.family});
            }
        }
        for (Map.Entry<Long, String[]> g : genera.entrySet()) {
            groups.add(new Entry(new Hit(Kind.GENUS, null, g.getKey(), g.getValue()[0], null, false),
                    new String[]{NameNorm.norm(g.getValue()[0])}, new String[1]));
        }
        for (Map.Entry<Long, String[]> f : families.entrySet()) {
            groups.add(new Entry(new Hit(Kind.FAMILY, null, f.getKey(), f.getValue()[0], null, false),
                    new String[]{NameNorm.norm(f.getValue()[0])}, new String[1]));
        }
    }

    /**
     * @param withGroups 속·과도 찾는가(질문에 답할 때)
     */
    public List<Hit> search(String query, int max, boolean withGroups) {
        String q = NameNorm.norm(query);
        List<Hit> exact = new ArrayList<>();
        List<Hit> head = new ArrayList<>();
        List<Hit> rest = new ArrayList<>();
        if (q.isEmpty()) return head;
        Set<Entry> seen = new HashSet<>();
        for (Entry e : species) {
            if (head.size() >= max) break;
            match(e, q, exact, head, rest, seen);
        }
        if (withGroups) {
            for (Entry e : groups) {
                if (head.size() + rest.size() >= max * 2) break;
                match(e, q, exact, head, rest, seen);
            }
        }
        List<Hit> out = new ArrayList<>(exact);     // 이름 전체가 같은 것(종·속·과 모두) 맨 앞
        out.addAll(head);
        for (Hit h : rest) {
            if (out.size() >= max) break;
            out.add(h);
        }
        if (out.size() < 3) out.addAll(similar(q, seen, 3));
        return out;
    }

    private static void match(Entry e, String q, List<Hit> exact, List<Hit> head, List<Hit> rest, Set<Entry> seen) {
        for (int k = 0; k < e.keys.length; k++) {
            String key = e.keys[k];
            if (key == null || key.isEmpty()) continue;
            int at = key.indexOf(q);
            if (at < 0) continue;
            Hit h = e.raw[k] == null ? e.base
                    : new Hit(e.base.kind, e.base.species, e.base.key, e.base.sci, e.raw[k], false);
            (key.length() == q.length() ? exact : at == 0 ? head : rest).add(h);
            seen.add(e);
            return;
        }
    }

    /** '비슷한 이름'. 종 이름·다른 이름만 본다(속·과 학명은 제외). */
    private List<Hit> similar(String q, Set<Entry> seen, int max) {
        if (q.length() < 4) return new ArrayList<>();
        List<Object[]> cands = new ArrayList<>();
        for (Entry e : species) {
            if (seen.contains(e)) continue;
            int best = Integer.MAX_VALUE;
            int bestK = -1;
            for (int k = 0; k < e.keys.length; k++) {
                String key = e.keys[k];
                if (key == null || key.isEmpty() || key.length() + 3 < q.length()) continue;
                int d = NameNorm.partialDistance(q, key);
                if (d < best) {
                    best = d;
                    bestK = k;
                }
            }
            if (bestK >= 0 && NameNorm.closeEnough(q, best)) cands.add(new Object[]{best, e, bestK});
        }
        cands.sort((a, b) -> Integer.compare((int) a[0], (int) b[0]));
        List<Hit> out = new ArrayList<>();
        for (Object[] c : cands) {
            if (out.size() >= max) break;
            Entry e = (Entry) c[1];
            int k = (int) c[2];
            out.add(new Hit(e.base.kind, e.base.species, e.base.key, e.base.sci, e.raw[k], true));
        }
        return out;
    }
}
