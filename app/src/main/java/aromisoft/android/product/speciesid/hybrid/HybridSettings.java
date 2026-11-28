package aromisoft.android.product.speciesid.hybrid;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Cloud AI checks (the photo, without location, is sent to the Gemini API through Firebase).
 *
 * Hackathon build: ON by default, so judges see the full hybrid flow from the first photo without a
 * consent dialog. Every result card says when a cloud check sends the photo, and the user can turn
 * cloud checks off in the menu ("Use cloud AI"); then only on-device Gemini Nano is used.
 */
public final class HybridSettings {
    private HybridSettings() {}

    /** Cloud checks are allowed until the user turns them off. */
    public static final boolean DEFAULT_ON = true;

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("hybrid", Context.MODE_PRIVATE);
    }

    public static boolean cloudAiConsent(Context c) {
        return p(c).getBoolean("cloud_ai_consent", DEFAULT_ON);
    }

    public static void setCloudAiConsent(Context c, boolean v) {
        p(c).edit().putBoolean("cloud_ai_consent", v).apply();
    }
}
