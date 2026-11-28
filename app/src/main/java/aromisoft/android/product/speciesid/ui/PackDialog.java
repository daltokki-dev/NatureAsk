package aromisoft.android.product.speciesid.ui;

import android.app.Activity;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import java.text.NumberFormat;
import java.util.List;

import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.pack.Pack;
import aromisoft.android.product.speciesid.pack.PackManifest;

/** 지역 팩 고르기. 앱에 내장된 팩(한국 식물, 미국 식물) 가운데 하나를 쓴다. */
final class PackDialog {
    private PackDialog() {}

    static void show(Activity a) {
        NatureAskApp app = NatureAskApp.get();
        if (app.state() != NatureAskApp.State.READY) return;
        Pack cur = app.pack();
        List<PackManifest> packs = app.store().installed();
        if (packs.isEmpty()) return;
        String[] labels = new String[packs.size()];
        int checked = -1;
        for (int i = 0; i < labels.length; i++) {
            PackManifest m = packs.get(i);
            labels[i] = a.getString(R.string.pack_choice, PackLabels.title(a, m),
                    NumberFormat.getIntegerInstance().format(m.speciesCount));
            if (cur != null && cur.manifest.packId.equals(m.packId)) checked = i;
        }
        new AlertDialog.Builder(a)
                .setTitle(R.string.menu_pack)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    PackManifest m = packs.get(which);
                    if (cur != null && cur.manifest.packId.equals(m.packId)) return;
                    app.store().setActivePackId(m.packId);
                    NatureAskApp.worker().execute(app::reloadPack);
                    Toast.makeText(a, a.getString(R.string.pack_switched, PackLabels.title(a, m)),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
