package aromisoft.android.product.speciesid.learn;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;

/**
 * Server-ready record format of the learning loop (schema 1).
 *
 * Today every record stays on the phone (sync_state = 0). The format is fixed now so that a later
 * opt-in sync (e.g. Cloud Firestore) can upload records as they are, and a pack build can fold the
 * confirmed embeddings of many users into the next region pack. A record never contains the photo,
 * the location or any account id — only the image embedding, the confirmed name and how it was confirmed.
 *
 * Pure Java + org.json so it can be unit-tested on the JVM.
 */
public final class LearnFormat {
    public static final String FORMAT = "natureask-learning";
    public static final int SCHEMA = 1;

    // evidence: who confirmed the name
    public static final String EV_CLOUD_NANO = "cloud+nano";   // cloud Gemini (high confidence) and Gemini Nano agreed
    public static final String EV_CLOUD = "cloud";             // cloud Gemini (high confidence), Nano did not contradict
    public static final String EV_USER = "user";               // the user confirmed or picked the name

    // sync_state: where the record is
    public static final int SYNC_LOCAL_ONLY = 0;
    public static final int SYNC_QUEUED = 1;    // reserved for a future opt-in upload
    public static final int SYNC_UPLOADED = 2;  // reserved

    private LearnFormat() {}

    /** A confirmed photo (as an embedding) — learning loop part 1. */
    public static final class Memory {
        public String recordId;
        public long createdAt;
        public Long taxonKey;
        public String scientific;
        public String nameEn;
        public float[] emb;
        public String embModel;
        public String packId;
        public String packVersion;
        public String evidence;
        public String teacher;          // cloud model name, or "user"
        public String cloudConfidence;  // high / medium / low / null
        public int syncState;
    }

    /** A distinguishing note written by cloud Gemini — learning loop part 2 (fed to Gemini Nano). */
    public static final class Hint {
        public String recordId;
        public long createdAt;
        public String scientific;       // the species the note describes
        public String versus;           // the candidate it was confused with, or null
        public String features;
        public String lookalikes;
        public String teacher;
        public String packId;
        public int syncState;
    }

    public static JSONObject toJson(Memory m) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("format", FORMAT);
        o.put("schema", SCHEMA);
        o.put("kind", "memory");
        o.put("record_id", m.recordId);
        o.put("created_at", m.createdAt);
        o.put("taxon_key", m.taxonKey == null ? JSONObject.NULL : m.taxonKey);
        o.put("scientific", m.scientific);
        o.put("name_en", m.nameEn == null ? JSONObject.NULL : m.nameEn);
        o.put("emb_model", m.embModel);
        o.put("emb_dim", m.emb.length);
        o.put("emb_f32_b64", Base64.getEncoder().encodeToString(toBytes(m.emb)));
        o.put("pack_id", m.packId == null ? JSONObject.NULL : m.packId);
        o.put("pack_version", m.packVersion == null ? JSONObject.NULL : m.packVersion);
        o.put("evidence", m.evidence);
        o.put("teacher", m.teacher == null ? JSONObject.NULL : m.teacher);
        o.put("cloud_confidence", m.cloudConfidence == null ? JSONObject.NULL : m.cloudConfidence);
        o.put("sync_state", m.syncState);
        return o;
    }

    public static Memory memoryFromJson(JSONObject o) throws JSONException {
        if (!FORMAT.equals(o.optString("format")) || !"memory".equals(o.optString("kind"))) {
            throw new JSONException("not a learning memory record");
        }
        Memory m = new Memory();
        m.recordId = o.getString("record_id");
        m.createdAt = o.getLong("created_at");
        m.taxonKey = o.isNull("taxon_key") ? null : o.getLong("taxon_key");
        m.scientific = o.getString("scientific");
        m.nameEn = o.isNull("name_en") ? null : o.getString("name_en");
        m.embModel = o.getString("emb_model");
        m.emb = fromBytes(Base64.getDecoder().decode(o.getString("emb_f32_b64")));
        if (m.emb.length != o.getInt("emb_dim")) throw new JSONException("emb_dim mismatch");
        m.packId = o.isNull("pack_id") ? null : o.getString("pack_id");
        m.packVersion = o.isNull("pack_version") ? null : o.getString("pack_version");
        m.evidence = o.getString("evidence");
        m.teacher = o.isNull("teacher") ? null : o.getString("teacher");
        m.cloudConfidence = o.isNull("cloud_confidence") ? null : o.getString("cloud_confidence");
        m.syncState = o.optInt("sync_state", SYNC_LOCAL_ONLY);
        return m;
    }

    public static JSONObject toJson(Hint h) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("format", FORMAT);
        o.put("schema", SCHEMA);
        o.put("kind", "hint");
        o.put("record_id", h.recordId);
        o.put("created_at", h.createdAt);
        o.put("scientific", h.scientific);
        o.put("versus", h.versus == null ? JSONObject.NULL : h.versus);
        o.put("features", h.features == null ? "" : h.features);
        o.put("lookalikes", h.lookalikes == null ? "" : h.lookalikes);
        o.put("teacher", h.teacher == null ? JSONObject.NULL : h.teacher);
        o.put("pack_id", h.packId == null ? JSONObject.NULL : h.packId);
        o.put("sync_state", h.syncState);
        return o;
    }

    /**
     * One line for the Gemini Nano prompt, e.g. "Zamioculcas zamiifolia: thick glossy leaflets ...".
     * Kept short: the on-device model accepts about 4000 input tokens.
     */
    public static String tipLine(Hint h, int maxChars) {
        StringBuilder b = new StringBuilder();
        if (h.features != null && !h.features.trim().isEmpty()) b.append(h.features.trim());
        if (h.lookalikes != null && !h.lookalikes.trim().isEmpty()) {
            if (b.length() > 0) b.append(' ');
            b.append(h.lookalikes.trim());
        }
        String text = b.toString().replaceAll("\\s+", " ");
        if (text.isEmpty()) return null;
        if (text.length() > maxChars) {
            int cut = text.lastIndexOf(' ', maxChars - 1);
            text = text.substring(0, cut > maxChars / 2 ? cut : maxChars - 1) + "…";
        }
        return h.scientific + ": " + text;
    }

    public static byte[] toBytes(float[] v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : v) b.putFloat(f);
        return b.array();
    }

    public static float[] fromBytes(byte[] a) {
        ByteBuffer b = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
        float[] v = new float[a.length / 4];
        for (int i = 0; i < v.length; i++) v[i] = b.getFloat();
        return v;
    }
}
