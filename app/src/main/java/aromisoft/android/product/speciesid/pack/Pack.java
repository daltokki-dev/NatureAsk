package aromisoft.android.product.speciesid.pack;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import aromisoft.android.product.speciesid.engine.CoarseTable;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.NameTable;
import aromisoft.android.product.speciesid.engine.PriorTable;
import aromisoft.android.product.speciesid.engine.RefIndex;
import aromisoft.android.product.speciesid.engine.Species;

/**
 * 폴더에 설치된 지역 팩을 불러온다. Android 에 의존하지 않아 JVM 테스트에서도 쓴다.
 *
 * 모델 버전과 팩 버전이 어긋나면 판별이 무너진다(인수인계서 5장). 그래서 팩의 model.id 가
 * 앱에 들어 있는 모델의 ID 와 다르면 불러오지 않는다.
 */
public final class Pack {
    public final File dir;
    public final PackManifest manifest;
    public final Identifier identifier;
    private SpeciesDetails details;     // 상세 화면용 연결 자료. 처음 쓸 때 읽는다(v04)

    private Pack(File dir, PackManifest manifest, Identifier identifier) {
        this.dir = dir;
        this.manifest = manifest;
        this.identifier = identifier;
    }

    /** details.jsonl(없으면 빈 자료). 작업 스레드에서 부른다. */
    public synchronized SpeciesDetails details() {
        if (details == null) {
            String fn = manifest.files.get("details");
            try {
                details = fn == null ? SpeciesDetails.EMPTY : SpeciesDetails.load(new File(dir, fn));
            } catch (IOException e) {
                details = SpeciesDetails.EMPTY;
            }
        }
        return details;
    }

    public static PackManifest readManifest(File dir) throws PackException {
        try {
            return PackManifest.parse(new String(readAll(new File(dir, "manifest.json")),
                    StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new PackException("매니페스트 없음: " + dir, e);
        }
    }

    /**
     * @param expectedModelId 앱 모델의 ID(ModelInfo). null 이면 검사하지 않는다(PC 테스트용).
     * @param verifyChecksums true 면 파일 sha256 을 모두 확인한다(설치·다운로드 직후).
     */
    public static Pack load(File dir, String expectedModelId, boolean verifyChecksums) throws PackException {
        PackManifest m = readManifest(dir);
        if (expectedModelId != null && !expectedModelId.equals(m.modelId)) {
            throw new PackException("모델 불일치: 팩 " + m.modelId + ", 앱 " + expectedModelId);
        }
        if (verifyChecksums) verify(dir, m);
        try {
            int n = m.speciesCount;
            int d = m.embeddingDim;
            byte[] tb = readAll(new File(dir, m.files.get("text_table")));
            if (tb.length != (long) n * d * 2) {
                throw new PackException("이름표 크기 불일치: " + tb.length + " != " + n + "x" + d + "x2");
            }
            NameTable table = NameTable.fromF16(tb, n, d);
            List<Species> species = readSpecies(new File(dir, m.files.get("species")));
            if (species.size() != n) throw new PackException("종 수 불일치: " + species.size() + " != " + n);
            for (int i = 0; i < n; i++) {
                if (species.get(i).row != i) throw new PackException("species.jsonl 행 번호가 어긋남: " + i);
            }
            PriorTable prior = null;
            if (m.files.containsKey("prior")) {
                prior = PriorTable.parse(readAll(new File(dir, m.files.get("prior"))));
            }
            CoarseTable coarse = null;
            if (m.files.containsKey("coarse_table") && !m.coarseClasses.isEmpty()) {
                int c = m.coarseClasses.size();
                byte[] cb = readAll(new File(dir, m.files.get("coarse_table")));
                coarse = new CoarseTable(NameTable.fromF16(cb, c, d), m.coarseClasses, m.coarseTarget);
            }
            RefIndex refs = null;
            if (m.files.containsKey("ref_index") && m.files.containsKey("ref_emb")) {
                refs = new RefIndex(readAll(new File(dir, m.files.get("ref_index"))),
                        readAll(new File(dir, m.files.get("ref_emb"))));
                if (refs.dim != d) throw new PackException("참조 사진 차원 불일치: " + refs.dim + " != " + d);
            }
            return new Pack(dir, m, new Identifier(table, species, prior, coarse, m.scoring, refs));
        } catch (IOException e) {
            throw new PackException("팩 파일을 읽지 못했다: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new PackException("팩 파일이 손상됐다: " + e.getMessage(), e);
        }
    }

    public static void verify(File dir, PackManifest m) throws PackException {
        for (String fn : m.files.values()) {
            String want = m.sha256.get(fn);
            String got;
            try {
                got = sha256(new File(dir, fn));
            } catch (IOException e) {
                throw new PackException("파일 없음: " + fn, e);
            }
            if (!got.equalsIgnoreCase(want)) throw new PackException("체크섬 불일치: " + fn);
        }
    }

    static List<Species> readSpecies(File f) throws IOException {
        List<Species> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) out.add(Species.fromJson(new JSONObject(line)));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("species.jsonl 형식 오류: " + e.getMessage());
        }
        return out;
    }

    public static String sha256(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return sha256(in);
        }
    }

    public static String sha256(InputStream in) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.max(f.length(), 32));
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            return bo.toByteArray();
        }
    }
}
