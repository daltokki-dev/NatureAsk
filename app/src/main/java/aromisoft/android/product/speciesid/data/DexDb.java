package aromisoft.android.product.speciesid.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * 내 도감(폰 안에만 저장, 인수인계서 4장). 서버로 보내지 않는다.
 *
 * 위치는 격자 칸 번호(grid_cell)로만 저장한다. 좌표는 저장하지 않는다.
 * disputed: '틀린 것 같아요'를 누름(AI 이의 제기율 지표, 확신 기준 보정 자료).
 * ask_pending: '사람에게 묻기'를 누름(v09 부터는 ask_state 로 서버에 올린다. 옛 표시 기록 호환용).
 */
public final class DexDb extends SQLiteOpenHelper {
    private static final String NAME = "dex.db";
    private static final int VERSION = 5;   // v2(앱 0.4): user_pick_row, user_pick_taxon
                                            // v3(앱 0.7): emb, emb_model(사진 임베딩), photo2(한 장 더 찍기)
                                            // v4(앱 0.8): user_pick_sci/text/source/at(사용자 정답 기록)
                                            // v5(앱 0.9): ask_id/state/note/at/error(사람에게 묻기 서버), label_sync(정답 업로드)
    private static DexDb instance;

    public static synchronized DexDb get(Context c) {
        if (instance == null) instance = new DexDb(c.getApplicationContext());
        return instance;
    }

    private DexDb(Context c) {
        super(c, NAME, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE entries ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "created_at INTEGER NOT NULL,"
                + "photo TEXT,"
                + "source TEXT,"
                + "level TEXT NOT NULL,"
                + "taxon_key INTEGER,"
                + "scientific TEXT,"
                + "name_ko TEXT,"
                + "name_en TEXT,"
                + "confidence REAL,"
                + "result_json TEXT NOT NULL,"
                + "pack_id TEXT,"
                + "pack_version TEXT,"
                + "model_id TEXT,"
                + "grid_cell INTEGER,"
                + "month INTEGER,"
                + "location_source TEXT,"
                + "infer_ms INTEGER,"
                + "disputed INTEGER NOT NULL DEFAULT 0,"
                + "ask_pending INTEGER NOT NULL DEFAULT 0,"
                + "user_pick_row INTEGER,"
                + "user_pick_taxon INTEGER,"
                + "emb BLOB,"
                + "emb_model TEXT,"
                + "photo2 TEXT,"
                + "user_pick_sci TEXT,"
                + "user_pick_text TEXT,"
                + "user_pick_source TEXT,"
                + "user_pick_at INTEGER,"
                + "ask_id INTEGER,"
                + "ask_state TEXT,"
                + "ask_note TEXT,"
                + "ask_at INTEGER,"
                + "ask_error TEXT,"
                + "label_sync INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX idx_entries_created ON entries(created_at DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        // 사용자 도감이므로 지우지 않고 열만 더한다.
        if (oldV < 2) {
            db.execSQL("ALTER TABLE entries ADD COLUMN user_pick_row INTEGER");
            db.execSQL("ALTER TABLE entries ADD COLUMN user_pick_taxon INTEGER");
        }
        if (oldV < 3) {
            db.execSQL("ALTER TABLE entries ADD COLUMN emb BLOB");
            db.execSQL("ALTER TABLE entries ADD COLUMN emb_model TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN photo2 TEXT");
        }
        if (oldV < 4) {
            db.execSQL("ALTER TABLE entries ADD COLUMN user_pick_sci TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN user_pick_text TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN user_pick_source TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN user_pick_at INTEGER");
            // v0.4~0.7 에서 상세 화면으로 고른 후보도 학습 자료로 쓸 수 있게 출처를 채운다(학명은 내보낼 때 행으로 찾는다).
            db.execSQL("UPDATE entries SET user_pick_source='detail' WHERE user_pick_row IS NOT NULL");
        }
        if (oldV < 5) {
            db.execSQL("ALTER TABLE entries ADD COLUMN ask_id INTEGER");
            db.execSQL("ALTER TABLE entries ADD COLUMN ask_state TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN ask_note TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN ask_at INTEGER");
            db.execSQL("ALTER TABLE entries ADD COLUMN ask_error TEXT");
            db.execSQL("ALTER TABLE entries ADD COLUMN label_sync INTEGER NOT NULL DEFAULT 0");
        }
    }

    //--- v09 서버 ---------------------------------------------------------------------------------

    /** 사람에게 묻기 상태. state: pending(올릴 차례) / sent(올림, askId) / failed(다시 시도 필요, error). */
    public void setAsk(long id, String state, Long askId, String note, String error) {
        ContentValues cv = new ContentValues();
        cv.put("ask_state", state);
        if (askId != null) cv.put("ask_id", askId);
        if (note != null) cv.put("ask_note", note);
        cv.put("ask_error", error);
        if ("pending".equals(state)) cv.put("ask_at", System.currentTimeMillis());
        if ("pending".equals(state) || "sent".equals(state)) cv.put("ask_pending", 1);
        getWritableDatabase().update("entries", cv, "_id=?", new String[]{String.valueOf(id)});
    }

    /** v11 계정 삭제 뒤: 서버에 올린 기록 표시를 모두 지운다(도감 기록 자체와 고른 답은 기기에 남는다). */
    public void clearServerState() {
        ContentValues cv = new ContentValues();
        cv.putNull("ask_id");
        cv.putNull("ask_state");
        cv.putNull("ask_error");
        cv.put("ask_pending", 0);
        cv.put("label_sync", 0);
        getWritableDatabase().update("entries", cv, null, null);
    }

    /** 정답 업로드 상태: 0 없음, 1 올릴 차례, 2 올림, 3 거둬들일 차례(답을 모름으로 바꿈). */
    public void setLabelSync(long id, int v) {
        ContentValues cv = new ContentValues();
        cv.put("label_sync", v);
        getWritableDatabase().update("entries", cv, "_id=?", new String[]{String.valueOf(id)});
    }

    public List<DexEntry> listUploads() {
        List<DexEntry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("entries", null,
                "ask_state='pending' OR label_sync IN (1,3)", null, null, null, "created_at ASC")) {
            while (c.moveToNext()) out.add(DexEntry.from(c));
        }
        return out;
    }

    /** 내가 올린 질문 번호들(서버에서 답 소식을 확인할 때). */
    public int sentAskCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM entries WHERE ask_state='sent'", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    public DexEntry findByAskId(long askId) {
        try (Cursor c = getReadableDatabase().query("entries", null, "ask_id=?",
                new String[]{String.valueOf(askId)}, null, null, null, "1")) {
            return c.moveToFirst() ? DexEntry.from(c) : null;
        }
    }

    /**
     * 사용자가 상세 화면에서 '이 후보가 맞아요'를 누름. AI 결과는 바꾸지 않는다(결정 10).
     * 사람 답변으로 치지 않고, 확신 기준 보정·학습 자료로만 쓴다.
     */
    public void setUserPick(long id, int row, long taxonKey, String scientific) {
        setUserLabel(id, row, taxonKey != 0 ? taxonKey : null, scientific, null, DexEntry.PICK_DETAIL);
    }

    /**
     * v08 사용자 정답 기록(학습 자료). AI 결과(result_json)는 바꾸지 않는다(결정 10).
     *
     * @param row        현재 팩의 행 번호(목록에 있는 종), 없으면 null
     * @param taxonKey   GBIF 키, 없으면 null
     * @param scientific 학명. 팩이 바뀌어 행 번호가 달라져도 학습 자료는 학명으로 맞춘다
     * @param text       목록에 없어 사용자가 직접 적은 이름(PICK_TEXT), 아니면 null
     * @param source     DexEntry.PICK_* . null 이면 기록을 지운다
     */
    public void setUserLabel(long id, Integer row, Long taxonKey, String scientific, String text, String source) {
        ContentValues cv = new ContentValues();
        boolean clear = source == null;
        cv.put("user_pick_row", clear ? null : row);
        cv.put("user_pick_taxon", clear || taxonKey == null || taxonKey == 0 ? null : taxonKey);
        cv.put("user_pick_sci", clear ? null : scientific);
        cv.put("user_pick_text", clear ? null : text);
        cv.put("user_pick_source", source);
        cv.put("user_pick_at", clear ? null : System.currentTimeMillis());
        // '둘 다 아니에요'·직접 고른 다른 이름은 AI 답이 틀렸다는 뜻이므로 틀림 표시도 한다.
        if (DexEntry.PICK_NONE.equals(source) || DexEntry.PICK_SEARCH.equals(source)
                || DexEntry.PICK_TEXT.equals(source)) cv.put("disputed", 1);
        if (DexEntry.PICK_CONFIRM.equals(source)) cv.put("disputed", 0);
        getWritableDatabase().update("entries", cv, "_id=?", new String[]{String.valueOf(id)});
    }

    /** v08 학습 자료로 내보낼 수 있는 기록 수(사용자 정답 또는 틀림 표시가 있는 것). */
    public int labeledCount() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM entries WHERE user_pick_source IS NOT NULL OR disputed=1", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    public List<DexEntry> listLabeled() {
        List<DexEntry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("entries", null,
                "user_pick_source IS NOT NULL OR disputed=1", null, null, null, "created_at ASC")) {
            while (c.moveToNext()) out.add(DexEntry.from(c));
        }
        return out;
    }

    public long insert(DexEntry e) {
        ContentValues v = new ContentValues();
        v.put("created_at", e.createdAt);
        v.put("photo", e.photo);
        v.put("source", e.source);
        v.put("level", e.level);
        v.put("taxon_key", e.taxonKey);
        v.put("scientific", e.scientific);
        v.put("name_ko", e.nameKo);
        v.put("name_en", e.nameEn);
        v.put("confidence", e.confidence);
        v.put("result_json", e.resultJson);
        v.put("pack_id", e.packId);
        v.put("pack_version", e.packVersion);
        v.put("model_id", e.modelId);
        v.put("grid_cell", e.gridCell);
        v.put("month", e.month);
        v.put("location_source", e.locationSource);
        v.put("infer_ms", e.inferMs);
        v.put("emb", e.emb);
        v.put("emb_model", e.embModel);
        v.put("photo2", e.photo2);
        return getWritableDatabase().insert("entries", null, v);
    }

    public DexEntry get(long id) {
        try (Cursor c = getReadableDatabase().query("entries", null, "_id=?",
                new String[]{String.valueOf(id)}, null, null, null)) {
            return c.moveToFirst() ? DexEntry.from(c) : null;
        }
    }

    public List<DexEntry> list() {
        List<DexEntry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("entries", null, null, null, null, null,
                "created_at DESC")) {
            while (c.moveToNext()) out.add(DexEntry.from(c));
        }
        return out;
    }

    /** v07 한 장 더 찍기: 두 사진을 합친 판별 결과로 바꾼다(첫 사진·만든 시각은 그대로). */
    public void updateResult(DexEntry e) {
        ContentValues v = new ContentValues();
        v.put("level", e.level);
        v.put("taxon_key", e.taxonKey);
        v.put("scientific", e.scientific);
        v.put("name_ko", e.nameKo);
        v.put("name_en", e.nameEn);
        v.put("confidence", e.confidence);
        v.put("result_json", e.resultJson);
        v.put("pack_id", e.packId);
        v.put("pack_version", e.packVersion);
        v.put("model_id", e.modelId);
        v.put("infer_ms", e.inferMs);
        v.put("emb", e.emb);
        v.put("emb_model", e.embModel);
        v.put("photo2", e.photo2);
        getWritableDatabase().update("entries", v, "_id=?", new String[]{String.valueOf(e.id)});
    }

    public void setDisputed(long id, boolean v) {
        ContentValues cv = new ContentValues();
        cv.put("disputed", v ? 1 : 0);
        getWritableDatabase().update("entries", cv, "_id=?", new String[]{String.valueOf(id)});
    }

    public void setAskPending(long id, boolean v) {
        ContentValues cv = new ContentValues();
        cv.put("ask_pending", v ? 1 : 0);
        getWritableDatabase().update("entries", cv, "_id=?", new String[]{String.valueOf(id)});
    }

    public void delete(long id) {
        getWritableDatabase().delete("entries", "_id=?", new String[]{String.valueOf(id)});
    }
}
