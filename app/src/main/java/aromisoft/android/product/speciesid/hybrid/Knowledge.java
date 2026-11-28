package aromisoft.android.product.speciesid.hybrid;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A plant card fetched once from cloud Gemini and kept on the phone: pet and child safety, care
 * and a few facts. Gemini Nano answers follow-up questions from this card alone, so they work
 * offline. The card is ordinary generated text (no Google Search grounding), which may be stored.
 *
 * Pure Java + org.json so it can be unit-tested on the JVM.
 */
public final class Knowledge {
    /** Toxicity levels, as returned by the model. */
    public static final String TOXIC = "toxic";
    public static final String MILD = "mild";
    public static final String SAFE = "safe";
    public static final String UNKNOWN = "unknown";

    public final String scientific;
    public final String name;
    public final String cats, dogs, children;
    public final String toxicParts;
    public final String light, water, careTip;
    public final List<String> facts;
    public final String lang;
    public final String model;
    public final long createdAt;

    public Knowledge(String scientific, String name, String cats, String dogs, String children, String toxicParts,
                     String light, String water, String careTip, List<String> facts, String lang, String model,
                     long createdAt) {
        this.scientific = nz(scientific);
        this.name = nz(name);
        this.cats = level(cats);
        this.dogs = level(dogs);
        this.children = level(children);
        this.toxicParts = nz(toxicParts);
        this.light = nz(light);
        this.water = nz(water);
        this.careTip = nz(careTip);
        this.facts = facts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(facts));
        this.lang = nz(lang);
        this.model = nz(model);
        this.createdAt = createdAt;
    }

    /** Any risk for pets or children (toxic or mildly toxic). */
    public boolean anyRisk() {
        return risky(cats) || risky(dogs) || risky(children);
    }

    public static boolean risky(String level) {
        return TOXIC.equals(level) || MILD.equals(level);
    }

    /** Normalises the model's toxicity word; anything unexpected is "unknown". */
    static String level(String v) {
        String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("toxic") || s.equals("high") || s.equals("dangerous")) return TOXIC;
        if (s.startsWith("mild") || s.equals("low") || s.equals("moderate")) return MILD;
        if (s.startsWith("safe") || s.equals("non-toxic") || s.equals("nontoxic")) return SAFE;
        return UNKNOWN;
    }

    /** Reads the model's JSON reply. Returns null when it is not usable. */
    public static Knowledge fromModel(JSONObject o, String scientific, String lang, String model, long now) {
        if (o == null) return null;
        List<String> facts = new ArrayList<>();
        JSONArray a = o.optJSONArray("facts");
        if (a != null) {
            for (int i = 0; i < a.length() && facts.size() < 4; i++) {
                String f = a.optString(i, "").trim();
                if (!f.isEmpty()) facts.add(f);
            }
        }
        Knowledge k = new Knowledge(scientific, o.optString("name", ""), o.optString("cats", ""),
                o.optString("dogs", ""), o.optString("children", ""), o.optString("toxic_parts", ""),
                o.optString("light", ""), o.optString("water", ""), o.optString("care_tip", ""), facts,
                lang, model, now);
        boolean empty = k.facts.isEmpty() && k.light.isEmpty() && k.water.isEmpty()
                && UNKNOWN.equals(k.cats) && UNKNOWN.equals(k.dogs) && UNKNOWN.equals(k.children);
        return empty ? null : k;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("scientific", scientific);
        o.put("name", name);
        o.put("cats", cats);
        o.put("dogs", dogs);
        o.put("children", children);
        o.put("toxic_parts", toxicParts);
        o.put("light", light);
        o.put("water", water);
        o.put("care_tip", careTip);
        o.put("facts", new JSONArray(facts));
        o.put("lang", lang);
        o.put("model", model);
        o.put("created_at", createdAt);
        return o;
    }

    public static Knowledge fromJson(JSONObject o) {
        if (o == null) return null;
        List<String> facts = new ArrayList<>();
        JSONArray a = o.optJSONArray("facts");
        if (a != null) for (int i = 0; i < a.length(); i++) facts.add(a.optString(i, ""));
        return new Knowledge(o.optString("scientific", ""), o.optString("name", ""), o.optString("cats", ""),
                o.optString("dogs", ""), o.optString("children", ""), o.optString("toxic_parts", ""),
                o.optString("light", ""), o.optString("water", ""), o.optString("care_tip", ""), facts,
                o.optString("lang", ""), o.optString("model", ""), o.optLong("created_at", 0));
    }

    /** The card as plain lines for the Gemini Nano prompt (English labels; values in the card's language). */
    public String asFacts() {
        StringBuilder b = new StringBuilder();
        b.append("- Toxicity to cats: ").append(cats).append('\n');
        b.append("- Toxicity to dogs: ").append(dogs).append('\n');
        b.append("- Toxicity to children: ").append(children).append('\n');
        if (!toxicParts.isEmpty()) b.append("- Toxic parts / symptoms: ").append(toxicParts).append('\n');
        if (!light.isEmpty()) b.append("- Light: ").append(light).append('\n');
        if (!water.isEmpty()) b.append("- Water: ").append(water).append('\n');
        if (!careTip.isEmpty()) b.append("- Care tip: ").append(careTip).append('\n');
        for (String f : facts) b.append("- ").append(f).append('\n');
        return b.toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }
}
