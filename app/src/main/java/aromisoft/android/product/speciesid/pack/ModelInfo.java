package aromisoft.android.product.speciesid.pack;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 앱에 들어 있는 판별 모델의 ID. 팩 매니페스트의 model.id 와 같아야 팩을 쓴다.
 * ID = "이름@빌드:sha256 앞 12자리". tools/packbuild/build_pack.py 의 model_id() 와 같은 규칙.
 *
 * sha256 은 앱 버전마다 한 번만 계산해 저장한다(24MB, 수십 ms).
 */
public final class ModelInfo {
    // v02: 파일 이름은 덮어쓰기 배포를 위해 그대로 두었지만, 내용은 '가중치 fp16 저장 + fp32 계산' 모델이다
    //      (tools/model/make_fp16_storage.py). 원래 fp16 계산 모델은 ARM 폰에서 값이 넘칠 수 있었다.
    public static final String ASSET = "models/flora_student_fp16.onnx";
    public static final String NAME = "bioclip-2.5-mobile-fastvit";
    public static final String BUILD = "f16w";

    private ModelInfo() {}

    public static byte[] readModel(Context c) throws IOException {
        try (InputStream in = c.getAssets().open(ASSET)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(24 << 20);
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            return bo.toByteArray();
        }
    }

    public static String id(Context c, byte[] modelBytes) throws IOException {
        SharedPreferences p = c.getSharedPreferences("model", Context.MODE_PRIVATE);
        // 앱을 업데이트하면(모델이 바뀌었을 수 있다) 다시 계산한다.
        String key = "id_" + appVersionKey(c);
        String cached = p.getString(key, null);
        if (cached != null) return cached;
        String sha = Pack.sha256(new java.io.ByteArrayInputStream(modelBytes));
        String id = NAME + "@" + BUILD + ":" + sha.substring(0, 12);
        p.edit().clear().putString(key, id).apply();
        return id;
    }

    private static String appVersionKey(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.getLongVersionCode() + "_" + pi.lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }
}
