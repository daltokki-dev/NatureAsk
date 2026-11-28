package aromisoft.android.product.speciesid.online;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 위키백과 본문(plain text extract)에서 상세 화면에 보여 줄 부분을 고른다. Android 에 의존하지 않는다.
 *
 *  - 머리말(첫 단락 묶음)과, 제목이 이름·어원·분포·문화·상징·신화·전설 등인 단락만 고른다.
 *  - 쓰임새·식용·약용·요리·독성 단락은 통째로 빼고(하위 단락 포함), 남은 글에서도 먹거나 약으로 쓰는
 *    내용이 담긴 문장은 지운다(기획 결정 12: 식용·약용 판단 금지). 화면에는 안전 경고를 늘 함께 둔다.
 *  - 글은 고쳐 쓰지 않는다(지어내지 않음). 문장 단위로 빼기만 한다.
 */
public final class WikiText {

    public static final class Section {
        public final String title;   // 머리말은 null
        public final String text;

        Section(String title, String text) {
            this.title = title;
            this.text = text;
        }
    }

    public static final class Result {
        public final List<Section> sections;
        public final int removedSentences;   // 식용·약용 문장을 지운 수(0보다 크면 안내 문구를 보여 준다)
        public final boolean removedSections;

        Result(List<Section> sections, int removedSentences, boolean removedSections) {
            this.sections = Collections.unmodifiableList(sections);
            this.removedSentences = removedSentences;
            this.removedSections = removedSections;
        }

        public boolean isEmpty() {
            return sections.isEmpty();
        }
    }

    static final int LEAD_MAX = 1200;
    static final int SECTION_MAX = 1500;
    static final int MAX_SECTIONS = 6;

    private static final Pattern HEADING = Pattern.compile("^(={2,6})\\s*(.*?)\\s*\\1\\s*$");

    private static final String[] ALLOW = {
            "이름", "어원", "명칭", "유래", "분포", "원산", "문화", "상징", "신화", "전설", "민속", "꽃말", "역사", "이야기", "문학",
            "name", "etymology", "distribution", "native", "origin", "cultur", "symbol", "myth", "folklore",
            "legend", "in art", "literature", "religion", "tradition"};   // 영어 History 는 분류학 역사가 많아 뺀다
    private static final String[] EXCLUDE = {
            "쓰임", "이용", "용도", "식용", "약", "요리", "음식", "효능", "성분", "독성", "재배", "사진", "각주", "참고", "외부 링크",
            "같이 보기", "갤러리", "관련 항목",
            "use", "food", "culinar", "cuisine", "medic", "herbal", "remed", "toxic", "poison", "pharmac",
            "chemi", "constituent", "cultivation", "see also", "reference", "external link", "further reading",
            "note", "gallery", "bibliography", "source"};

    private static final Pattern FOOD_DRUG_KO = Pattern.compile(
            "먹|식용|나물|약용|약재|한약|약효|효능|생약|요리|데쳐|무쳐|담가|차로|차를|술을|술로|식재료|향신료|민간\\s?요법|치료|약으로|독성|독이");
    private static final Pattern FOOD_DRUG_EN = Pattern.compile(
            "\\b(edible|eaten|eat|eats|eating|food|foods|culinary|cook\\w*|cuisine|medicin\\w*|herbal|remed\\w*"
                    + "|treat(s|ed|ment|ing)?|tea|teas|infusion|spice\\w*|flavou?r\\w*|salad\\w*|consum\\w*|drug\\w*"
                    + "|pharmac\\w*|poison\\w*|toxic\\w*|ingest\\w*|dish|dishes|recipe\\w*|beverage\\w*|wine|liquor)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?。])\\s+");

    private WikiText() {}

    public static Result select(String extract) {
        List<Section> out = new ArrayList<>();
        int[] removed = {0};
        boolean droppedSection = false;
        if (extract == null || extract.trim().isEmpty()) return new Result(out, 0, false);

        // 단락 나누기
        List<String[]> raw = new ArrayList<>();   // {level, title, text}
        StringBuilder cur = new StringBuilder();
        String curTitle = null;
        int curLevel = 1;
        for (String line : extract.split("\n")) {
            Matcher m = HEADING.matcher(line.trim());
            if (m.matches()) {
                raw.add(new String[]{String.valueOf(curLevel), curTitle, cur.toString()});
                cur.setLength(0);
                curTitle = m.group(2);
                curLevel = m.group(1).length();
            } else {
                cur.append(line).append('\n');
            }
        }
        raw.add(new String[]{String.valueOf(curLevel), curTitle, cur.toString()});

        int excludedBelow = Integer.MAX_VALUE;  // 빠진 단락의 깊이. 그보다 깊은 하위 단락도 뺀다
        int allowedBelow = Integer.MAX_VALUE;   // 고른 단락의 깊이. 하위 단락도 따라 고른다
        for (String[] r : raw) {
            int level = Integer.parseInt(r[0]);
            String title = r[1];
            String text = clean(r[2]);
            if (title == null) {                 // 머리말
                String t = filter(text, removed, LEAD_MAX);
                if (!t.isEmpty()) out.add(new Section(null, t));
                continue;
            }
            if (level <= excludedBelow) excludedBelow = Integer.MAX_VALUE;
            if (level <= allowedBelow) allowedBelow = Integer.MAX_VALUE;
            String lt = title.toLowerCase(Locale.ROOT);
            if (excludedBelow != Integer.MAX_VALUE || contains(lt, EXCLUDE)) {
                if (excludedBelow == Integer.MAX_VALUE) excludedBelow = level;
                droppedSection |= hasFoodDrug(lt) || hasFoodDrug(text);
                continue;
            }
            boolean allow = allowedBelow != Integer.MAX_VALUE || contains(lt, ALLOW);
            if (!allow) continue;
            if (allowedBelow == Integer.MAX_VALUE) allowedBelow = level;
            if (out.size() >= MAX_SECTIONS + 1) continue;
            String t = filter(text, removed, SECTION_MAX);
            if (!t.isEmpty()) out.add(new Section(title, t));
        }
        return new Result(out, removed[0], droppedSection);
    }

    static boolean hasFoodDrug(String s) {
        return FOOD_DRUG_KO.matcher(s).find() || FOOD_DRUG_EN.matcher(s).find();
    }

    /** 식용·약용 문장을 빼고, 길이를 문장 경계에서 자른다. */
    static String filter(String text, int[] removed, int max) {
        if (text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String para : text.split("\n")) {
            StringBuilder p = new StringBuilder();
            for (String s : SENTENCE_END.split(para)) {
                if (s.trim().isEmpty()) continue;
                if (hasFoodDrug(s)) {
                    removed[0]++;
                    continue;
                }
                if (p.length() > 0) p.append(' ');
                p.append(s.trim());
            }
            if (p.length() == 0) continue;
            if (sb.length() > 0) sb.append("\n\n");
            if (sb.length() + p.length() > max) {
                if (sb.length() == 0) sb.append(cut(p.toString(), max));
                else sb.append('…');
                break;
            }
            sb.append(p);
        }
        return sb.toString().trim();
    }

    private static String cut(String s, int max) {
        if (s.length() <= max) return s;
        String head = s.substring(0, max);
        int end = Math.max(head.lastIndexOf(". "), head.lastIndexOf("다. "));
        return (end > max / 3 ? head.substring(0, end + 1) : head) + "…";
    }

    /** 위키백과 추출문에 남는 군더더기(빈 괄호, [*] 표시, 연속 공백)를 정리한다. */
    static String clean(String s) {
        String t = s.replace("[*]", "")
                .replaceAll("\\(\\s*[,;]?\\s*\\)", "")
                .replaceAll("[ \\t]+", " ")
                .replaceAll(" +([,.])", "$1")
                .replaceAll("\n{2,}", "\n");
        return t.trim();
    }

    private static boolean contains(String s, String[] keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }
}
