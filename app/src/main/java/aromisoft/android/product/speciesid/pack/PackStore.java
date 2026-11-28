package aromisoft.android.product.speciesid.pack;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 기기에 설치된 지역 팩 관리(인수인계서 4장 '지역 팩 저장', 13장 1단계 '팩 다운로드와 버전 검증').
 *
 *  - 앱에 내장된 기본 팩(assets/packs/<id>/)은 처음 실행할 때 files/packs/<id>/ 로 복사한다.
 *    인터넷 없이 설치 직후부터 판별할 수 있게 하기 위해서다(산행 쐐기).
 *  - 설치는 임시 폴더에 받은 뒤 체크섬과 모델 ID 를 확인하고, 통째로 바꿔 넣는다.
 *    중간에 끊겨도 쓰던 팩이 망가지지 않는다.
 */
public final class PackStore {
    private static final String TAG = "PackStore";
    private static final String ASSET_DIR = "packs";

    private final Context app;
    private final File root;
    private final SharedPreferences prefs;

    public PackStore(Context context) {
        app = context.getApplicationContext();
        root = new File(app.getFilesDir(), "packs");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        prefs = app.getSharedPreferences("packs", Context.MODE_PRIVATE);
    }

    public File root() {
        return root;
    }

    /** 내장 팩이 설치본보다 새것이거나, 설치본이 지금 모델과 맞지 않으면 다시 설치한다. */
    public void installBundled(String modelId) throws IOException, PackException {
        AssetManager am = app.getAssets();
        String[] ids = am.list(ASSET_DIR);
        if (ids == null) return;
        for (String id : ids) {
            String base = ASSET_DIR + "/" + id;
            PackManifest bundled = PackManifest.parse(readAssetString(am, base + "/manifest.json"));
            if (!modelId.equals(bundled.modelId)) {
                Log.w(TAG, "내장 팩 " + id + " 의 모델이 앱 모델과 다르다. 건너뜀");
                continue;
            }
            File dir = new File(root, bundled.packId);
            boolean need = true;
            if (new File(dir, "manifest.json").exists()) {
                try {
                    PackManifest cur = Pack.readManifest(dir);
                    need = !modelId.equals(cur.modelId)
                            || PackManifest.compareVersion(bundled.version, cur.version) > 0;
                } catch (PackException e) {
                    need = true;
                }
            }
            if (!need) continue;
            File tmp = new File(root, ".tmp_" + bundled.packId);
            deleteRecursive(tmp);
            //noinspection ResultOfMethodCallIgnored
            tmp.mkdirs();
            copyAsset(am, base + "/manifest.json", new File(tmp, "manifest.json"));
            for (String fn : bundled.files.values()) copyAsset(am, base + "/" + fn, new File(tmp, fn));
            install(tmp, modelId);
            Log.i(TAG, "내장 팩 설치: " + bundled.packId + " " + bundled.version);
        }
    }

    /**
     * 임시 폴더의 팩을 확인하고 설치한다. 확인에 실패하면 임시 폴더를 지우고 예외를 던진다.
     * @return 설치된 팩 폴더
     */
    public File install(File tmp, String modelId) throws PackException {
        PackManifest m = Pack.readManifest(tmp);
        try {
            if (!modelId.equals(m.modelId)) {
                throw new PackException("모델 불일치: 팩 " + m.modelId + ", 앱 " + modelId);
            }
            Pack.verify(tmp, m);
            // 실제로 불러지는지까지 확인한다(파일 크기·행 번호 검사 포함).
            Pack.load(tmp, modelId, false);
        } catch (PackException e) {
            deleteRecursive(tmp);
            throw e;
        }
        File dir = new File(root, m.packId);
        File old = new File(root, ".old_" + m.packId);
        deleteRecursive(old);
        if (dir.exists() && !dir.renameTo(old)) throw new PackException("기존 팩을 옮기지 못했다");
        if (!tmp.renameTo(dir)) {
            //noinspection ResultOfMethodCallIgnored
            old.renameTo(dir);
            throw new PackException("팩을 설치하지 못했다");
        }
        deleteRecursive(old);
        return dir;
    }

    public List<PackManifest> installed() {
        List<PackManifest> out = new ArrayList<>();
        File[] ds = root.listFiles();
        if (ds == null) return out;
        for (File d : ds) {
            if (!d.isDirectory() || d.getName().startsWith(".")) continue;
            try {
                out.add(Pack.readManifest(d));
            } catch (PackException ignored) {
            }
        }
        return out;
    }

    /** 내장 팩: 한국 식물, 미국 식물. */
    public static final String PACK_KR = "kr-plantae";
    public static final String PACK_US = "us-plantae";

    /**
     * First region pack, chosen without location permission: Korean phone language, or a Korean
     * SIM/network → the Korea pack; everything else (judges, emulators) → the US pack.
     */
    public static String defaultPackId(Context c) {
        if (aromisoft.android.product.speciesid.AppLang.isKoreanPhone(c)) return PACK_KR;
        return PACK_US;
    }

    public String activePackId() {
        return prefs.getString("active", null);
    }

    public void setActivePackId(String id) {
        prefs.edit().putString("active", id).apply();
    }

    /** 선택된 팩(없으면 첫 번째로 쓸 수 있는 팩)을 불러온다. */
    public Pack loadActive(String modelId) throws PackException {
        String active = activePackId();
        if (active != null) {
            File d = new File(root, active);
            if (d.isDirectory()) {
                try {
                    return Pack.load(d, modelId, false);
                } catch (PackException e) {
                    Log.w(TAG, "선택된 팩을 쓸 수 없다: " + e.getMessage());
                }
            }
        }
        PackException last = new PackException("설치된 팩이 없다");
        for (PackManifest m : installed()) {
            try {
                Pack p = Pack.load(new File(root, m.packId), modelId, false);
                setActivePackId(m.packId);
                return p;
            } catch (PackException e) {
                last = e;
            }
        }
        throw last;
    }

    private static String readAssetString(AssetManager am, String path) throws IOException {
        try (InputStream in = am.open(path)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void copyAsset(AssetManager am, String path, File dst) throws IOException {
        try (InputStream in = am.open(path); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        }
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] cs = f.listFiles();
        if (cs != null) for (File c : cs) deleteRecursive(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
