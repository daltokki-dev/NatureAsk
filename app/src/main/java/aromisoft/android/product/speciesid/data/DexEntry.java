package aromisoft.android.product.speciesid.data;

import android.database.Cursor;

/** 내 도감 한 건. */
public final class DexEntry {
    // v08 사용자 정답 출처(user_pick_source)
    public static final String PICK_PAIR = "pair";        // 두 후보 답에서 고름
    public static final String PICK_DETAIL = "detail";    // 후보 상세 화면 '이 후보가 맞아요'
    public static final String PICK_SEARCH = "search";    // '다른 이름 고르기'로 팩 목록에서 찾음
    public static final String PICK_TEXT = "text";        // 목록에 없어 이름을 직접 적음
    public static final String PICK_NONE = "none";        // '둘 다 아니에요'(정답 모름)
    public static final String PICK_CONFIRM = "confirm";  // 종 답에 'AI 답이 맞아요'
    public static final String PICK_COMMUNITY = "community"; // v09 내 질문에 달린 답을 '이 답이 맞아요'로 고름(서버에 이미 있다)

    public long id;
    public long createdAt;
    public String photo;          // files/dex/ 아래 파일 이름(EXIF 없는 재인코딩본)
    public String source;         // camera / gallery
    public String level;          // IdResult.Level 이름
    public Long taxonKey;         // 종까지 답했을 때
    public String scientific;     // 답한 계급의 학명(종·속·과)
    public String nameKo;
    public String nameEn;
    public double confidence;
    public String resultJson;
    public String packId;
    public String packVersion;
    public String modelId;
    public Integer gridCell;
    public Integer month;
    public String locationSource;
    public long inferMs;
    public boolean disputed;
    public boolean askPending;
    public Integer userPickRow;   // '이 후보가 맞아요'로 고른 후보(팩 행 번호), 없으면 null
    public byte[] emb;            // v07: 판별에 쓴 사진 임베딩(float32 little-endian). 한 장 더 찍기에 쓴다
    public String embModel;       // emb 를 만든 모델 ID
    public String photo2;         // v07: 두 번째 사진 파일 이름(files/dex/), 없으면 null
    public Long userPickTaxon;    // v08: 사용자 정답의 GBIF 키
    public String userPickSci;    // v08: 사용자 정답 학명
    public String userPickText;   // v08: 목록에 없어 직접 적은 이름
    public String userPickSource; // v08: PICK_* , 없으면 null
    public Long userPickAt;       // v08: 고른 시각
    public Long askId;            // v09: 서버 질문 번호
    public String askState;       // v09: pending / sent / failed, 없으면 null
    public String askNote;        // v09: 질문 한마디
    public String askError;       // v09: 마지막 실패 이유
    public int labelSync;         // v09: 0 없음, 1 올릴 차례, 2 올림, 3 거둬들일 차례

    /** 사용자가 정답(이름)을 알려 줬는가. PICK_NONE 은 정답이 아니다. */
    public boolean hasUserAnswer() {
        return userPickSource != null && !PICK_NONE.equals(userPickSource);
    }

    static DexEntry from(Cursor c) {
        DexEntry e = new DexEntry();
        e.id = c.getLong(c.getColumnIndexOrThrow("_id"));
        e.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        e.photo = str(c, "photo");
        e.source = str(c, "source");
        e.level = str(c, "level");
        int tk = c.getColumnIndexOrThrow("taxon_key");
        e.taxonKey = c.isNull(tk) ? null : c.getLong(tk);
        e.scientific = str(c, "scientific");
        e.nameKo = str(c, "name_ko");
        e.nameEn = str(c, "name_en");
        e.confidence = c.getDouble(c.getColumnIndexOrThrow("confidence"));
        e.resultJson = str(c, "result_json");
        e.packId = str(c, "pack_id");
        e.packVersion = str(c, "pack_version");
        e.modelId = str(c, "model_id");
        int gc = c.getColumnIndexOrThrow("grid_cell");
        e.gridCell = c.isNull(gc) ? null : c.getInt(gc);
        int mo = c.getColumnIndexOrThrow("month");
        e.month = c.isNull(mo) ? null : c.getInt(mo);
        e.locationSource = str(c, "location_source");
        e.inferMs = c.getLong(c.getColumnIndexOrThrow("infer_ms"));
        e.disputed = c.getInt(c.getColumnIndexOrThrow("disputed")) != 0;
        e.askPending = c.getInt(c.getColumnIndexOrThrow("ask_pending")) != 0;
        int up = c.getColumnIndexOrThrow("user_pick_row");
        e.userPickRow = c.isNull(up) ? null : c.getInt(up);
        int em = c.getColumnIndex("emb");
        e.emb = em < 0 || c.isNull(em) ? null : c.getBlob(em);
        e.embModel = c.getColumnIndex("emb_model") < 0 ? null : str(c, "emb_model");
        e.photo2 = c.getColumnIndex("photo2") < 0 ? null : str(c, "photo2");
        int ut = c.getColumnIndex("user_pick_taxon");
        e.userPickTaxon = ut < 0 || c.isNull(ut) ? null : c.getLong(ut);
        e.userPickSci = opt(c, "user_pick_sci");
        e.userPickText = opt(c, "user_pick_text");
        e.userPickSource = opt(c, "user_pick_source");
        int ua = c.getColumnIndex("user_pick_at");
        e.userPickAt = ua < 0 || c.isNull(ua) ? null : c.getLong(ua);
        int ai = c.getColumnIndex("ask_id");
        e.askId = ai < 0 || c.isNull(ai) ? null : c.getLong(ai);
        e.askState = opt(c, "ask_state");
        e.askNote = opt(c, "ask_note");
        e.askError = opt(c, "ask_error");
        int ls = c.getColumnIndex("label_sync");
        e.labelSync = ls < 0 ? 0 : c.getInt(ls);
        return e;
    }

    private static String opt(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return i < 0 || c.isNull(i) ? null : c.getString(i);
    }

    private static String str(Cursor c, String col) {
        int i = c.getColumnIndexOrThrow(col);
        return c.isNull(i) ? null : c.getString(i);
    }
}
