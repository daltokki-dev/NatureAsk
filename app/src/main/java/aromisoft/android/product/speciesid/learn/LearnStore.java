package aromisoft.android.product.speciesid.learn;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import aromisoft.android.product.speciesid.data.DexDb;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PersonalMemory;
import aromisoft.android.product.speciesid.engine.Species;

/**
 * The learning loop's storage: "the cloud teaches, the phone learns".
 *
 *  - memories: embeddings of photos whose name was confirmed (by cloud Gemini or by the user).
 *    Step 1 compares new photos with them (PersonalMemory), so a plant the cloud already
 *    identified once can be settled on the phone next time.
 *  - hints: distinguishing notes written by cloud Gemini. They are added to the Gemini Nano
 *    prompt whenever that species shows up again among the candidates.
 *  - settled: entries that were settled on the phone thanks to a memory ("cloud calls saved").
 *
 * Everything stays on the phone. Rows use the server-ready schema of LearnFormat (sync_state = 0)
 * so that a later opt-in sync can upload them unchanged. Deleting a dex entry deletes what was
 * learned from it. All calls run on the worker thread.
 */
public final class LearnStore extends SQLiteOpenHelper {
    private static final String NAME = "learn.db";
    private static final int VERSION = 3;   // 2: plant cards (knowledge), 3: hybrid receipt
    private static final int MAX_MEMORIES = 2000;
    private static LearnStore instance;

    public static synchronized LearnStore get(Context c) {
        if (instance == null) instance = new LearnStore(c.getApplicationContext());
        return instance;
    }

    private LearnStore(Context c) {
        super(c, NAME, null, VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE memories ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "record_id TEXT NOT NULL UNIQUE,"
                + "schema INTEGER NOT NULL,"
                + "created_at INTEGER NOT NULL,"
                + "entry_id INTEGER NOT NULL,"
                + "taxon_key INTEGER,"
                + "scientific TEXT NOT NULL,"
                + "name_en TEXT,"
                + "emb BLOB NOT NULL,"
                + "emb_model TEXT NOT NULL,"
                + "pack_id TEXT,"
                + "pack_version TEXT,"
                + "evidence TEXT NOT NULL,"
                + "teacher TEXT,"
                + "cloud_confidence TEXT,"
                + "sync_state INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX idx_mem_entry ON memories(entry_id)");
        db.execSQL("CREATE TABLE hints ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "record_id TEXT NOT NULL UNIQUE,"
                + "schema INTEGER NOT NULL,"
                + "created_at INTEGER NOT NULL,"
                + "entry_id INTEGER NOT NULL,"
                + "scientific TEXT NOT NULL,"
                + "versus TEXT,"
                + "features TEXT,"
                + "lookalikes TEXT,"
                + "teacher TEXT,"
                + "pack_id TEXT,"
                + "sync_state INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX idx_hint_sci ON hints(scientific)");
        db.execSQL("CREATE TABLE settled ("
                + "entry_id INTEGER PRIMARY KEY,"
                + "created_at INTEGER NOT NULL,"
                + "scientific TEXT)");
        createKnowledge(db);
        createReceipt(db);
    }

    /** Plant cards from cloud Gemini, one per species and language (used for offline questions). */
    private static void createKnowledge(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS knowledge ("
                + "species_key TEXT NOT NULL,"
                + "lang TEXT NOT NULL,"
                + "json TEXT NOT NULL,"
                + "created_at INTEGER NOT NULL,"
                + "PRIMARY KEY (species_key, lang))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) createKnowledge(db);
        if (oldV < 3) createReceipt(db);
    }

    // ---- hybrid receipt: which AI answered, and how often the cloud was not needed ----

    /** One row per identification (latest route wins) and one per question asked. */
    private static void createReceipt(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS routes ("
                + "entry_id INTEGER PRIMARY KEY,"
                + "route TEXT NOT NULL,"          // phone | cloud | fallback
                + "nano_ms INTEGER NOT NULL,"
                + "cloud_ms INTEGER NOT NULL,"
                + "at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS asks ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "on_device INTEGER NOT NULL,"
                + "ms INTEGER NOT NULL,"
                + "at INTEGER NOT NULL)");
    }

    public static final String ROUTE_PHONE = "phone";
    public static final String ROUTE_CLOUD = "cloud";
    /** Cloud failed (e.g. daily limit): Gemini Nano answered on the phone. */
    public static final String ROUTE_FALLBACK = "fallback";

    public synchronized void recordRoute(long entryId, String route, long nanoMs, long cloudMs) {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("entry_id", entryId);
        v.put("route", route);
        v.put("nano_ms", Math.max(0, nanoMs));
        v.put("cloud_ms", Math.max(0, cloudMs));
        v.put("at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("routes", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void recordAsk(boolean onDevice, long ms) {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put("on_device", onDevice ? 1 : 0);
        v.put("ms", Math.max(0, ms));
        v.put("at", System.currentTimeMillis());
        getWritableDatabase().insert("asks", null, v);
    }

    /** Demo reset: start the hybrid receipt from zero. */
    public synchronized void clearReceipt() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("routes", null, null);
        db.delete("asks", null, null);
    }

    public synchronized Receipt receipt() {
        SQLiteDatabase db = getReadableDatabase();
        return new Receipt(
                count(db, "SELECT COUNT(*) FROM routes"),
                count(db, "SELECT COUNT(*) FROM routes WHERE route='" + ROUTE_PHONE + "'"),
                count(db, "SELECT COUNT(*) FROM routes WHERE route='" + ROUTE_CLOUD + "'"),
                count(db, "SELECT COUNT(*) FROM routes WHERE route='" + ROUTE_FALLBACK + "'"),
                count(db, "SELECT COALESCE(AVG(nano_ms),0) FROM routes WHERE nano_ms>0"),
                count(db, "SELECT COALESCE(AVG(cloud_ms),0) FROM routes WHERE cloud_ms>0"),
                count(db, "SELECT COUNT(*) FROM asks WHERE on_device=1"),
                count(db, "SELECT COUNT(*) FROM asks WHERE on_device=0"));
    }

    /** Totals for the "hybrid receipt" in the What-this-phone-learned dialog. */
    public static final class Receipt {
        public final int ids, phone, cloud, fallback, avgNanoMs, avgCloudMs, askDevice, askCloud;

        Receipt(int ids, int phone, int cloud, int fallback, int avgNanoMs, int avgCloudMs, int askDevice, int askCloud) {
            this.ids = ids;
            this.phone = phone;
            this.cloud = cloud;
            this.fallback = fallback;
            this.avgNanoMs = avgNanoMs;
            this.avgCloudMs = avgCloudMs;
            this.askDevice = askDevice;
            this.askCloud = askCloud;
        }

        /** Answers that needed no cloud call (a cloud-only app would have made one each). */
        public int cloudCallsSaved() {
            return phone + askDevice;
        }
    }

    // ---- plant cards (offline questions, pet safety) ----

    public synchronized aromisoft.android.product.speciesid.hybrid.Knowledge knowledge(String scientific, String lang) {
        try (Cursor c = getReadableDatabase().query("knowledge", new String[]{"json"},
                "species_key=? AND lang=?", new String[]{key(scientific), lang}, null, null, null)) {
            if (!c.moveToFirst()) return null;
            return aromisoft.android.product.speciesid.hybrid.Knowledge.fromJson(new org.json.JSONObject(c.getString(0)));
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized void putKnowledge(aromisoft.android.product.speciesid.hybrid.Knowledge k) {
        try {
            ContentValues v = new ContentValues();
            v.put("species_key", key(k.scientific));
            v.put("lang", k.lang);
            v.put("json", k.toJson().toString());
            v.put("created_at", k.createdAt);
            getWritableDatabase().insertWithOnConflict("knowledge", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
            // optional
        }
    }

    // ---- memories (part 1) ----

    private int version;                 // bumped on every change; invalidates the cached PersonalMemory
    private PersonalMemory cached;
    private int cachedVersion = -1;
    private Identifier cachedId;
    private String cachedModel;

    /** Confirmed photos as rows of the current pack. Cached until something changes. */
    public synchronized PersonalMemory memoryFor(Identifier id, String modelId) {
        if (id == null || modelId == null) return null;
        if (cached != null && cachedVersion == version && cachedId == id && modelId.equals(cachedModel)) {
            return cached;
        }
        Map<String, Integer> rows = new HashMap<>();
        for (int i = 0; i < id.speciesCount(); i++) rows.put(key(id.species(i).scientific), i);
        PersonalMemory pm = null;
        try (Cursor c = getReadableDatabase().query("memories", new String[]{"scientific", "emb"},
                "emb_model=?", new String[]{modelId}, null, null, "created_at ASC")) {
            while (c.moveToNext()) {
                Integer row = rows.get(key(c.getString(0)));
                if (row == null) continue;   // species not in this region pack
                float[] emb = LearnFormat.fromBytes(c.getBlob(1));
                if (pm == null) pm = new PersonalMemory(emb.length);
                pm.add(row, emb);
            }
        }
        cached = pm;
        cachedVersion = version;
        cachedId = id;
        cachedModel = modelId;
        return pm;
    }

    /**
     * Remembers the photo of a dex entry as a confirmed example of species s.
     * Replaces whatever was learned from the same entry before.
     * @return true if stored (false when the entry has no usable embedding)
     */
    public synchronized boolean addMemory(DexEntry e, Species s, String evidence, String teacher,
                                          String cloudConfidence) {
        if (e == null || s == null || e.emb == null || e.embModel == null) return false;
        SQLiteDatabase db = getWritableDatabase();
        db.delete("memories", "entry_id=?", new String[]{String.valueOf(e.id)});
        ContentValues v = new ContentValues();
        v.put("record_id", UUID.randomUUID().toString());
        v.put("schema", LearnFormat.SCHEMA);
        v.put("created_at", System.currentTimeMillis());
        v.put("entry_id", e.id);
        v.put("taxon_key", s.taxonKey != 0 ? s.taxonKey : null);
        v.put("scientific", s.scientific);
        v.put("name_en", s.nameEn);
        v.put("emb", e.emb);
        v.put("emb_model", e.embModel);
        v.put("pack_id", e.packId);
        v.put("pack_version", e.packVersion);
        v.put("evidence", evidence);
        v.put("teacher", teacher);
        v.put("cloud_confidence", cloudConfidence);
        v.put("sync_state", LearnFormat.SYNC_LOCAL_ONLY);
        db.insert("memories", null, v);
        // keep the table bounded: drop the oldest
        db.execSQL("DELETE FROM memories WHERE _id IN (SELECT _id FROM memories ORDER BY created_at DESC LIMIT -1 OFFSET "
                + MAX_MEMORIES + ")");
        version++;
        return true;
    }

    public synchronized boolean hasMemory(long entryId) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM memories WHERE entry_id=? LIMIT 1",
                new String[]{String.valueOf(entryId)})) {
            return c.moveToFirst();
        }
    }

    /** Date the cloud (or the user) confirmed the species the result matched, or 0. */
    public synchronized long confirmedAt(String scientific) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT MAX(created_at) FROM memories WHERE scientific=?", new String[]{scientific})) {
            return c.moveToFirst() && !c.isNull(0) ? c.getLong(0) : 0;
        }
    }

    // ---- hints (part 2) ----

    public synchronized void addHint(long entryId, String scientific, String versus, String features,
                                     String lookalikes, String teacher, String packId) {
        if (scientific == null) return;
        boolean empty = (features == null || features.trim().isEmpty())
                && (lookalikes == null || lookalikes.trim().isEmpty());
        if (empty) return;
        SQLiteDatabase db = getWritableDatabase();
        db.delete("hints", "entry_id=?", new String[]{String.valueOf(entryId)});
        ContentValues v = new ContentValues();
        v.put("record_id", UUID.randomUUID().toString());
        v.put("schema", LearnFormat.SCHEMA);
        v.put("created_at", System.currentTimeMillis());
        v.put("entry_id", entryId);
        v.put("scientific", scientific);
        v.put("versus", versus);
        v.put("features", clip(features, 300));
        v.put("lookalikes", clip(lookalikes, 300));
        v.put("teacher", teacher);
        v.put("pack_id", packId);
        v.put("sync_state", LearnFormat.SYNC_LOCAL_ONLY);
        db.insert("hints", null, v);
        version++;
    }

    /** Newest note per species, as prompt lines for Gemini Nano (at most max lines). */
    public synchronized List<String> tipsFor(List<String> scientifics, int max, int maxChars) {
        List<String> out = new ArrayList<>();
        for (String sci : scientifics) {
            if (out.size() >= max) break;
            try (Cursor c = getReadableDatabase().query("hints",
                    new String[]{"scientific", "versus", "features", "lookalikes"}, "scientific=?",
                    new String[]{sci}, null, null, "created_at DESC", "1")) {
                if (!c.moveToFirst()) continue;
                LearnFormat.Hint h = new LearnFormat.Hint();
                h.scientific = c.getString(0);
                h.versus = c.getString(1);
                h.features = c.getString(2);
                h.lookalikes = c.getString(3);
                String line = LearnFormat.tipLine(h, maxChars);
                if (line != null) out.add(line);
            }
        }
        return out;
    }

    // ---- forgetting ----

    /** The dex entry was deleted, disputed or relabeled: forget what was learned from it. */
    public synchronized void forgetEntry(long entryId) {
        SQLiteDatabase db = getWritableDatabase();
        String[] a = {String.valueOf(entryId)};
        db.delete("memories", "entry_id=?", a);
        db.delete("hints", "entry_id=?", a);
        version++;
    }

    public synchronized void forgetAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("memories", null, null);
        db.delete("hints", null, null);
        db.delete("settled", null, null);
        version++;
    }

    /**
     * The user confirmed, picked or rejected a name on a dex entry. A user pick replaces what the
     * cloud taught from that entry; "none of these" / a free-text name just forgets it.
     */
    public void onUserLabel(Context ctx, long entryId, Identifier id) {
        DexEntry e = DexDb.get(ctx).get(entryId);
        forgetEntry(entryId);
        if (e == null || id == null || !e.hasUserAnswer() || e.userPickRow == null) return;
        if (DexEntry.PICK_TEXT.equals(e.userPickSource)) return;
        int row = e.userPickRow;
        if (row < 0 || row >= id.speciesCount()) return;
        Species s = id.species(row);
        if (e.userPickSci != null && !key(e.userPickSci).equals(key(s.scientific))) return;   // pack changed
        addMemory(e, s, LearnFormat.EV_USER, "user", null);
    }

    // ---- "cloud calls saved" ----

    /** Records that this entry was settled on the phone thanks to a memory. @return true if new */
    public synchronized boolean markSettled(long entryId, String scientific) {
        ContentValues v = new ContentValues();
        v.put("entry_id", entryId);
        v.put("created_at", System.currentTimeMillis());
        v.put("scientific", scientific);
        long r = getWritableDatabase().insertWithOnConflict("settled", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        if (r != -1) version++;
        return r != -1;
    }

    public static final class Stats {
        public final int species;
        public final int photos;
        public final int hints;
        public final int cloudSaved;

        Stats(int species, int photos, int hints, int cloudSaved) {
            this.species = species;
            this.photos = photos;
            this.hints = hints;
            this.cloudSaved = cloudSaved;
        }
    }

    public synchronized Stats stats() {
        SQLiteDatabase db = getReadableDatabase();
        return new Stats(count(db, "SELECT COUNT(DISTINCT scientific) FROM memories"),
                count(db, "SELECT COUNT(*) FROM memories"),
                count(db, "SELECT COUNT(DISTINCT scientific) FROM hints"),
                count(db, "SELECT COUNT(*) FROM settled"));
    }

    public static final class Learned {
        public final String scientific;
        public final String nameEn;
        public final String evidence;
        public final int photos;
        public final long lastAt;
        public final boolean hasHint;

        Learned(String scientific, String nameEn, String evidence, int photos, long lastAt, boolean hasHint) {
            this.scientific = scientific;
            this.nameEn = nameEn;
            this.evidence = evidence;
            this.photos = photos;
            this.lastAt = lastAt;
            this.hasHint = hasHint;
        }
    }

    /** One line per learned species, newest first. */
    public synchronized List<Learned> learned() {
        Map<String, Learned> out = new LinkedHashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT scientific, MAX(name_en), COUNT(*), MAX(created_at),"
                        + " (SELECT evidence FROM memories m2 WHERE m2.scientific=m.scientific ORDER BY created_at DESC LIMIT 1),"
                        + " EXISTS(SELECT 1 FROM hints h WHERE h.scientific=m.scientific)"
                        + " FROM memories m GROUP BY scientific ORDER BY MAX(created_at) DESC", null)) {
            while (c.moveToNext()) {
                out.put(c.getString(0), new Learned(c.getString(0), c.getString(1), c.getString(4),
                        c.getInt(2), c.getLong(3), c.getInt(5) != 0));
            }
        }
        return new ArrayList<>(out.values());
    }

    /** Every record in the server-ready format (for a future opt-in sync; not uploaded today). */
    public synchronized JSONArray export() throws JSONException {
        JSONArray a = new JSONArray();
        try (Cursor c = getReadableDatabase().query("memories", null, null, null, null, null, "created_at ASC")) {
            while (c.moveToNext()) {
                LearnFormat.Memory m = new LearnFormat.Memory();
                m.recordId = str(c, "record_id");
                m.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
                int tk = c.getColumnIndexOrThrow("taxon_key");
                m.taxonKey = c.isNull(tk) ? null : c.getLong(tk);
                m.scientific = str(c, "scientific");
                m.nameEn = str(c, "name_en");
                m.emb = LearnFormat.fromBytes(c.getBlob(c.getColumnIndexOrThrow("emb")));
                m.embModel = str(c, "emb_model");
                m.packId = str(c, "pack_id");
                m.packVersion = str(c, "pack_version");
                m.evidence = str(c, "evidence");
                m.teacher = str(c, "teacher");
                m.cloudConfidence = str(c, "cloud_confidence");
                m.syncState = c.getInt(c.getColumnIndexOrThrow("sync_state"));
                a.put(LearnFormat.toJson(m));
            }
        }
        try (Cursor c = getReadableDatabase().query("hints", null, null, null, null, null, "created_at ASC")) {
            while (c.moveToNext()) {
                LearnFormat.Hint h = new LearnFormat.Hint();
                h.recordId = str(c, "record_id");
                h.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
                h.scientific = str(c, "scientific");
                h.versus = str(c, "versus");
                h.features = str(c, "features");
                h.lookalikes = str(c, "lookalikes");
                h.teacher = str(c, "teacher");
                h.packId = str(c, "pack_id");
                h.syncState = c.getInt(c.getColumnIndexOrThrow("sync_state"));
                a.put(LearnFormat.toJson(h));
            }
        }
        return a;
    }

    // ---- helpers ----

    /** Pack-independent species key: "Genus species", lower case. */
    public static String key(String scientific) {
        if (scientific == null) return "";
        String[] w = scientific.trim().split("\\s+");
        String k = w.length >= 2 ? w[0] + " " + w[1] : w[0];
        return k.toLowerCase(Locale.ROOT);
    }

    private static String clip(String s, int max) {
        if (s == null) return null;
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static int count(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private static String str(Cursor c, String col) {
        int i = c.getColumnIndexOrThrow(col);
        return c.isNull(i) ? null : c.getString(i);
    }
}
