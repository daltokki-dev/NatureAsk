package aromisoft.android.product.speciesid;

import android.content.Context;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

/**
 * App language (Korean / English), chosen in the menu. Until the user picks one it follows the
 * phone: Korean phones start in Korean, every other phone in English.
 */
public final class AppLang {
    public static final String KO = "ko";
    public static final String EN = "en";
    /** Default UI language until the user picks one: the phone's own language (ko → ko, else en). */
    public static String deviceDefault() {
        return isKorean(systemLanguage()) ? KO : EN;
    }

    public static boolean isKorean(String language) {
        return language != null && language.toLowerCase(java.util.Locale.ROOT).startsWith("ko");
    }

    /** Korean phone language, or a Korean SIM / network. */
    public static boolean isKoreanPhone(Context c) {
        if (isKorean(systemLanguage())) return true;
        String country = "";
        try {
            android.telephony.TelephonyManager tm =
                    (android.telephony.TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                country = tm.getSimCountryIso();
                if (country == null || country.isEmpty()) country = tm.getNetworkCountryIso();
            }
        } catch (RuntimeException ignored) {
            country = "";
        }
        return "kr".equalsIgnoreCase(country);
    }

    /** The phone's language, ignoring the per-app language this class sets. */
    public static String systemLanguage() {
        try {
            android.os.LocaleList l = android.content.res.Resources.getSystem().getConfiguration().getLocales();
            if (!l.isEmpty()) return l.get(0).getLanguage();
        } catch (RuntimeException ignored) {
            // fall through
        }
        return java.util.Locale.getDefault().getLanguage();
    }

    private AppLang() {}

    private static android.content.SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    /** "ko" or "en": UI strings, species names and the language of Gemini's explanations. */
    public static String get(Context c) {
        String v = p(c).getString("lang", null);
        if (v == null) {
            v = deviceDefault();
            p(c).edit().putString("lang", v).apply();   // stays put even if the phone language changes later
        }
        return EN.equals(v) ? EN : KO;
    }

    public static void set(Context c, String lang) {
        p(c).edit().putString("lang", EN.equals(lang) ? EN : KO).apply();
        apply(c);
    }

    /** Applies the saved language to the whole app (activities are recreated by AppCompat). */
    public static void apply(Context c) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(get(c)));
    }
}
