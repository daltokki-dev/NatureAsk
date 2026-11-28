package aromisoft.android.product.speciesid.online;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 위키백과 본문(plain text) 받기 + 폰 캐시(30일). 인터넷이 안 되면 오래된 캐시라도 쓴다.
 * 요청에는 문서 제목만 들어간다(사진·위치·사용자 정보는 보내지 않는다).
 */
public final class WikiClient {
    // 위키미디어 User-Agent 정책: 연락처(웹 주소나 이메일)가 없으면 요청 제한(429)에 걸린다(v04 시험에서 확인).
    // 개인 이메일 대신 앱 스토어 주소를 연락처로 쓴다. 웹사이트가 생기면 그 주소로 바꾼다.
    static final String USER_AGENT = "NatureAsk-Android/"
            + aromisoft.android.product.speciesid.BuildConfig.VERSION_NAME
            + " (https://play.google.com/store/apps/details?id=aromisoft.android.product.speciesid)";
    private static final long TTL_MS = 30L * 24 * 3600 * 1000;

    public static final class Article {
        public final String lang;
        public final String title;
        public final String extract;
        public final String url;

        Article(String lang, String title, String extract) {
            this.lang = lang;
            this.title = title;
            this.extract = extract;
            this.url = "https://" + lang + ".wikipedia.org/wiki/" + enc(title.replace(' ', '_'));
        }
    }

    private WikiClient() {}

    /** 네트워크 스레드에서 부른다. 문서가 없거나 받지 못하면 null. */
    public static Article fetch(Context c, String lang, String title) {
        File f = cacheFile(c, lang, title);
        String cached = null;
        long age = Long.MAX_VALUE;
        if (f.exists()) {
            try {
                cached = new String(readAll(new FileInputStream(f)), StandardCharsets.UTF_8);
                age = System.currentTimeMillis() - f.lastModified();
            } catch (IOException ignored) {
            }
        }
        if (cached != null && age < TTL_MS) return new Article(lang, title, cached);
        try {
            String api = "https://" + lang + ".wikipedia.org/w/api.php?action=query&prop=extracts"
                    + "&explaintext=1&redirects=1&format=json&formatversion=2&titles=" + enc(title);
            JSONObject o = new JSONObject(new String(get(api), StandardCharsets.UTF_8));
            JSONArray pages = o.getJSONObject("query").getJSONArray("pages");
            if (pages.length() == 0) return cached == null ? null : new Article(lang, title, cached);
            String text = pages.getJSONObject(0).optString("extract", "");
            if (text.isEmpty()) return cached == null ? null : new Article(lang, title, cached);
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (OutputStream out = new FileOutputStream(f)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return new Article(lang, title, text);
        } catch (Exception e) {
            return cached == null ? null : new Article(lang, title, cached);
        }
    }

    static byte[] get(String url) throws IOException {
        for (int attempt = 0; ; attempt++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            try {
                int code = c.getResponseCode();
                if (code == 429 && attempt == 0) {          // 요청 제한: 잠깐 쉬고 한 번만 다시
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("중단됨");
                    }
                    continue;
                }
                if (code != 200) throw new IOException("HTTP " + code);
                return readAll(c.getInputStream());
            } finally {
                c.disconnect();
            }
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = i.read(buf)) > 0) bo.write(buf, 0, r);
            return bo.toByteArray();
        }
    }

    private static File cacheFile(Context c, String lang, String title) {
        return new File(new File(c.getCacheDir(), "wiki"), lang + "_" + ImageLoader.sha1(title) + ".txt");
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
