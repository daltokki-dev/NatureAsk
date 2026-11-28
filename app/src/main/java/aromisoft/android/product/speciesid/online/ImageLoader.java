package aromisoft.android.product.speciesid.online;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 상세 화면 사진 불러오기. 메모리(약 16MB) + 디스크 캐시(cache/img). 외부 라이브러리 없이 만든다.
 * 같은 ImageView 가 다른 사진으로 재사용되면 늦게 온 결과는 버린다(tag 비교).
 */
public final class ImageLoader {
    private static final ExecutorService NET = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "natureask-img");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private ImageLoader() {}

    public static void load(Context c, String url, ImageView view, int maxPx) {
        view.setTag(url);
        Bitmap m = MEM.get(url);
        if (m != null) {
            view.setImageBitmap(m);
            return;
        }
        view.setImageDrawable(null);
        final Context app = c.getApplicationContext();
        NET.execute(() -> {
            Bitmap b = fetch(app, url, maxPx);
            if (b == null) return;
            MEM.put(url, b);
            MAIN.post(() -> {
                if (url.equals(view.getTag())) view.setImageBitmap(b);
            });
        });
    }

    private static Bitmap fetch(Context c, String url, int maxPx) {
        File f = new File(new File(c.getCacheDir(), "img"), sha1(url) + ".bin");
        try {
            if (!f.exists()) {
                byte[] data = WikiClient.get(url);
                //noinspection ResultOfMethodCallIgnored
                f.getParentFile().mkdirs();
                try (OutputStream out = new FileOutputStream(f)) {
                    out.write(data);
                }
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int s = 1;
            while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), d);
            if (b == null) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            return b;
        } catch (IOException e) {
            return null;
        }
    }

    static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
