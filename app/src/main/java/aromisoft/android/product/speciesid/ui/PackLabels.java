package aromisoft.android.product.speciesid.ui;

import android.content.Context;

import java.util.Locale;

import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.pack.PackManifest;

/** 팩 이름을 화면용으로 만든다. 예: "한국 · 식물". */
final class PackLabels {
    private PackLabels() {}

    static String title(Context c, PackManifest m) {
        String region;
        try {
            region = new Locale.Builder().setRegion(m.region).build().getDisplayCountry(Locale.forLanguageTag(aromisoft.android.product.speciesid.AppLang.get(c)));
        } catch (RuntimeException e) {
            region = "";
        }
        if (region.isEmpty()) region = m.region;
        return c.getString(R.string.pack_title, region, group(c, m.taxonGroup));
    }

    static String group(Context c, String g) {
        if (g == null) return "";
        switch (g) {
            case "plantae": return c.getString(R.string.group_plant);
            case "insecta": return c.getString(R.string.group_insect);
            case "aves": return c.getString(R.string.group_bird);
            case "fungi": return c.getString(R.string.group_fungus);
            default: return g;
        }
    }
}
