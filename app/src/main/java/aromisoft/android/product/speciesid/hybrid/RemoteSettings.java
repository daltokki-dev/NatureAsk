package aromisoft.android.product.speciesid.hybrid;

import android.util.Log;

import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;

import java.util.HashMap;
import java.util.Map;

import aromisoft.android.product.speciesid.BuildConfig;

/**
 * Firebase Remote Config for the hybrid AI: which cloud models to call and which routes are on.
 * The defaults below are what the app ships with; the console can change them without an app update
 * (for example, switch the cloud model if one is slow during judging). Every getter falls back to
 * the default if Remote Config is unavailable.
 */
public final class RemoteSettings {
    private static final String TAG = "RemoteSettings";

    public static final String VERIFY_MODEL = "verify_cloud_model";
    public static final String EXPERT_MODEL = "expert_cloud_model";
    public static final String KNOWLEDGE_MODEL = "knowledge_cloud_model";
    /**
     * Hard cases online: also run Gemini Nano next to cloud Gemini (off by default since the
     * 2026-11-18 benchmark: Nano did not help on hard cases).
     */
    public static final String NANO_ON_HARD_CASES = "nano_on_hard_cases";
    /**
     * Cloud prompt variant B for unsure cases: candidates as hints only (A/B switch; off by default,
     * it did not beat the default prompt on the 2026-11-18 benchmark).
     */
    public static final String WEAK_CANDIDATE_HINTS = "weak_candidate_hints";
    /** Learned matches at least this similar settle on the phone without Gemini Nano (see Routing.TRUST_SIM). */
    public static final String LEARNED_TRUST_SIM = "learned_trust_sim";
    /** Cloud provider: "dev" (Gemini Developer API, default, free tier) or "agent" (Agent Platform / Vertex AI, needs Blaze). */
    public static final String CLOUD_BACKEND = "cloud_backend";
    /** Agent Platform location for the cloud models. */
    public static final String CLOUD_LOCATION = "cloud_location";
    /** Fetch the plant card (pet safety, care, facts) used for offline questions. */
    public static final String KNOWLEDGE_ENABLED = "knowledge_enabled";

    private static final Map<String, Object> DEFAULTS = new HashMap<>();

    static {
        DEFAULTS.put(VERIFY_MODEL, BuildConfig.AI_VERIFY_CLOUD_MODEL);
        DEFAULTS.put(EXPERT_MODEL, BuildConfig.AI_EXPERT_CLOUD_MODEL);
        DEFAULTS.put(KNOWLEDGE_MODEL, BuildConfig.AI_EXPERT_CLOUD_MODEL);
        DEFAULTS.put(NANO_ON_HARD_CASES, false);
        DEFAULTS.put(CLOUD_BACKEND, "dev");
        DEFAULTS.put(LEARNED_TRUST_SIM, Routing.TRUST_SIM);
        DEFAULTS.put(CLOUD_LOCATION, "global");
        DEFAULTS.put(WEAK_CANDIDATE_HINTS, false);
        DEFAULTS.put(KNOWLEDGE_ENABLED, true);
    }

    private static volatile boolean ready;

    private RemoteSettings() {}

    /** Called once at app start. Uses the shipped defaults until a fetch succeeds. */
    public static void init() {
        try {
            FirebaseRemoteConfig rc = FirebaseRemoteConfig.getInstance();
            rc.setConfigSettingsAsync(new FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(BuildConfig.DEBUG ? 60 : 3600)
                    .build());
            rc.setDefaultsAsync(DEFAULTS);
            ready = true;
            rc.fetchAndActivate().addOnCompleteListener(t ->
                    Log.i(TAG, "Remote Config fetch: " + (t.isSuccessful() ? "ok" : String.valueOf(t.getException()))));
        } catch (Throwable t) {
            Log.w(TAG, "Remote Config unavailable, using defaults", t);
        }
    }

    public static String string(String key) {
        String def = String.valueOf(DEFAULTS.get(key));
        if (!ready) return def;
        try {
            String v = FirebaseRemoteConfig.getInstance().getString(key).trim();
            return v.isEmpty() ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    public static double number(String key) {
        Object d = DEFAULTS.get(key);
        double def = d instanceof Number ? ((Number) d).doubleValue() : 0;
        if (!ready) return def;
        try {
            double v = FirebaseRemoteConfig.getInstance().getDouble(key);
            return v > 0 ? v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    public static boolean flag(String key) {
        boolean def = Boolean.TRUE.equals(DEFAULTS.get(key));
        if (!ready) return def;
        try {
            return FirebaseRemoteConfig.getInstance().getBoolean(key);
        } catch (Throwable t) {
            return def;
        }
    }
}
