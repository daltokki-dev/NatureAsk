package aromisoft.android.product.speciesid.hybrid;

import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.learn.LearnStore;

/**
 * Maps the scientific name cloud Gemini gave to a species of the region pack.
 *
 * Plant names change (Sansevieria trifasciata is now Dracaena trifasciata; Philodendron micans is a
 * variety of Philodendron hederaceum). Benchmark 2026-11-18: 8 of 257 cloud answers were right but
 * used such an older name. When the name is not in the pack, the GBIF name-matching service gives the
 * accepted species; its GBIF key is the pack's taxon key. Results are cached for the app's lifetime.
 * Only a plant name is sent to GBIF, never a photo. The lookup runs only right after a cloud answer,
 * so the phone is online.
 */
public final class NameResolver {
    private static final String TAG = "NameResolver";
    private static final int TIMEOUT_MS = 4000;
    /** binomial key → GBIF species key of the accepted name (0 = no match). */
    private static final Map<String, Long> CACHE = new ConcurrentHashMap<>();

    private NameResolver() {}

    /** Exact name in the pack (the first two words, case-insensitive), or null. Never uses the network. */
    @Nullable
    public static Species local(Identifier id, @Nullable String scientific) {
        if (scientific == null) return null;
        String k = LearnStore.key(scientific);
        if (k.indexOf(' ') < 0) return null;   // genus only
        for (int i = 0; i < id.speciesCount(); i++) {
            if (LearnStore.key(id.species(i).scientific).equals(k)) return id.species(i);
        }
        return null;
    }

    /** Local name first, then an earlier GBIF lookup from the cache. Never uses the network. */
    @Nullable
    public static Species cached(Identifier id, @Nullable String scientific) {
        Species sp = local(id, scientific);
        if (sp != null || scientific == null) return sp;
        Long key = CACHE.get(LearnStore.key(scientific));
        return key == null || key == 0 ? null : byTaxonKey(id, key);
    }

    /**
     * Local name, else GBIF (blocking, call on a worker thread). Fills the cache for {@link #cached}.
     */
    @Nullable
    public static Species resolve(Identifier id, @Nullable String scientific) {
        Species sp = local(id, scientific);
        if (sp != null || scientific == null) return sp;
        String k = LearnStore.key(scientific);
        if (k.indexOf(' ') < 0) return null;
        Long key = CACHE.get(k);
        if (key == null) {
            key = lookup(k);
            CACHE.put(k, key);
        }
        return key == 0 ? null : byTaxonKey(id, key);
    }

    @Nullable
    private static Species byTaxonKey(Identifier id, long key) {
        for (int i = 0; i < id.speciesCount(); i++) {
            if (id.species(i).taxonKey == key) return id.species(i);
        }
        return null;
    }

    private static long lookup(String binomial) {
        HttpURLConnection c = null;
        try {
            URL u = new URL("https://api.gbif.org/v1/species/match?kingdom=Plantae&name="
                    + URLEncoder.encode(binomial, "UTF-8"));
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            if (c.getResponseCode() != 200) return 0;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                long key = speciesKeyFromMatch(new String(out.toByteArray(), StandardCharsets.UTF_8));
                Log.i(TAG, binomial + " → GBIF species " + key);
                return key;
            }
        } catch (Throwable t) {
            Log.w(TAG, "GBIF lookup failed for " + binomial, t);
            return 0;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * The accepted species key from a GBIF /species/match reply, or 0. Only exact or confident fuzzy
     * matches of plants count. Package-private for tests.
     */
    static long speciesKeyFromMatch(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String type = o.optString("matchType", "NONE");
            if ("NONE".equals(type) || "HIGHERRANK".equals(type)) return 0;
            if (!"EXACT".equals(type) && o.optInt("confidence", 0) < 90) return 0;
            if (!"Plantae".equals(o.optString("kingdom", "Plantae"))) return 0;
            return o.optLong("speciesKey", 0);
        } catch (Throwable t) {
            return 0;
        }
    }
}
