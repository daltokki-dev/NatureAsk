package aromisoft.android.product.speciesid.ui;

import android.app.Activity;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import aromisoft.android.product.speciesid.R;

/** 오픈소스·데이터 출처 표기(인수인계서 10장 라이선스, docs/LICENSES.md 와 같은 내용). */
final class AboutDialog {
    private AboutDialog() {}

    static void show(Activity a) {
        TextView tv = new TextView(a);
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad / 2, pad, pad / 2);
        tv.setText(R.string.about_text);
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);
        new AlertDialog.Builder(a)
                .setTitle(R.string.menu_about)
                .setView(sv)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }
}
