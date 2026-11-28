package aromisoft.android.product.speciesid.names;

/**
 * v10 이름 정규화와 비슷한 이름 찾기. 서버 inc/names.inc.php name_norm() 과 같은 규칙이다(두 곳을 함께 고칠 것,
 * JVM 테스트 NameNormTest 가 PHP 결과와 맞는지 확인한다).
 *
 * 정규화:
 *  1. 한글 음절을 자모(호환 자모 ㄱ…ㅣ)로 풀어 쓴다. 입력 중인 글자('벵가')도 '벵갈'의 앞부분으로 맞는다.
 *  2. 헷갈리기 쉬운 모음을 하나로: ㅐ→ㅔ, ㅒ→ㅖ, ㅙ·ㅚ→ㅞ  (뱅갈 = 벵갈)
 *  3. 영문 소문자, 공백·하이픈·점·따옴표·괄호 등 제거
 *
 * 비슷한 이름: 질의가 이름의 어느 부분과 가장 적게 다른지(편집 거리, 이름 앞뒤는 공짜)를 잰다.
 * '벵골' 은 '뱅갈고무나무' 의 '뱅갈' 과 1글자(자모) 다르다.
 */
public final class NameNorm {
    private NameNorm() {}

    private static final char[] L = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ".toCharArray();
    private static final char[] V = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ".toCharArray();
    private static final char[] T = "\0ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ".toCharArray();
    private static final String DROP = " \t\n\r-_.,·'\"()[]{}/\\~!?:;‘’“”「」『』";

    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() * 3);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0xAC00 && c <= 0xD7A3) {
                int x = c - 0xAC00;
                sb.append(L[x / 588]);
                sb.append(fold(V[(x % 588) / 28]));
                int t = x % 28;
                if (t != 0) sb.append(T[t]);
            } else if (c >= 'A' && c <= 'Z') {
                sb.append((char) (c + 32));
            } else if (DROP.indexOf(c) >= 0 || Character.isWhitespace(c)) {
                // 버림
            } else {
                sb.append(fold(c));
            }
        }
        return sb.toString();
    }

    static char fold(char v) {
        switch (v) {
            case 'ㅐ':
                return 'ㅔ';
            case 'ㅒ':
                return 'ㅖ';
            case 'ㅙ':
            case 'ㅚ':
                return 'ㅞ';
            default:
                return v;
        }
    }

    /**
     * 질의 q 를 이름 name 의 어느 부분에 맞췄을 때의 최소 편집 거리(이름의 앞뒤 나머지는 세지 않는다).
     * 둘 다 norm() 결과여야 한다.
     */
    public static int partialDistance(String q, String name) {
        int n = q.length();
        int m = name.length();
        if (n == 0) return 0;
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        // prev[j] = 0: 이름 어디서 시작해도 된다
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            char qc = q.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int sub = prev[j - 1] + (qc == name.charAt(j - 1) ? 0 : 1);
                int del = prev[j] + 1;
                int ins = cur[j - 1] + 1;
                cur[j] = Math.min(sub, Math.min(del, ins));
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        int best = Integer.MAX_VALUE;
        for (int j = 0; j <= m; j++) best = Math.min(best, prev[j]);   // 이름 어디서 끝나도 된다
        return best;
    }

    /**
     * 비슷하다고 볼 만한가: 자모 길이 4 이상, 다른 정도가 질의의 1/4 이하
     * (두 글자 '벵골'(자모 6) → 1군데까지, 여섯 글자면 3~4군데까지). 서버 names.inc.php 와 같은 기준.
     */
    public static boolean similar(String q, String name) {
        return closeEnough(q, partialDistance(q, name));
    }

    public static boolean closeEnough(String q, int distance) {
        return q.length() >= 4 && distance * 4 <= q.length();
    }
}
