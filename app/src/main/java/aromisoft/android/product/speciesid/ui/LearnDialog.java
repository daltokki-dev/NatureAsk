package aromisoft.android.product.speciesid.ui;

import android.app.Activity;
import android.text.format.DateFormat;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.util.Date;
import java.util.List;

import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.learn.LearnFormat;
import aromisoft.android.product.speciesid.learn.LearnStore;

/** "What this phone learned": plants confirmed by cloud Gemini or the user, and cloud calls saved. */
final class LearnDialog {
    private LearnDialog() {}

    static void show(Activity a, Runnable onChanged) {
        final android.content.Context ctx = a.getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            List<LearnStore.Learned> list;
            LearnStore.Stats st;
            LearnStore.Receipt rc;
            try {
                LearnStore ls = LearnStore.get(ctx);
                list = ls.learned();
                st = ls.stats();
                rc = ls.receipt();
            } catch (Throwable t) {
                return;
            }
            final List<LearnStore.Learned> items = list;
            final LearnStore.Stats stats = st;
            final LearnStore.Receipt receipt = rc;
            NatureAskApp.onMain(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                open(a, items, stats, receipt, onChanged);
            });
        });
    }

    private static void open(Activity a, List<LearnStore.Learned> items, LearnStore.Stats st,
                             LearnStore.Receipt rc, Runnable onChanged) {
        StringBuilder b = new StringBuilder();
        b.append(receipt(a, rc)).append("\n\n");
        b.append(a.getString(R.string.learn_dialog_intro)).append("\n\n");
        b.append(a.getString(R.string.learn_dialog_saved, st.cloudSaved)).append("\n\n");
        if (items.isEmpty()) {
            b.append(a.getString(R.string.learn_dialog_empty));
        } else {
            java.text.DateFormat df = DateFormat.getMediumDateFormat(a);
            for (LearnStore.Learned l : items) {
                b.append("• ");
                if (l.nameEn != null && !l.nameEn.isEmpty()) b.append(aromisoft.android.product.speciesid.engine.TaxonNames.firstName(l.nameEn)).append(" (").append(l.scientific).append(')');
                else b.append(l.scientific);
                b.append('\n').append("   ").append(a.getString(R.string.learn_dialog_row,
                        evidence(a, l.evidence), l.photos, df.format(new Date(l.lastAt))));
                if (l.hasHint) b.append(" · ").append(a.getString(R.string.learn_dialog_hint));
                b.append('\n');
            }
        }
        float dp = a.getResources().getDisplayMetrics().density;
        int pad = (int) (20 * dp);
        android.widget.LinearLayout root = new android.widget.LinearLayout(a);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, pad / 2);
        if (rc.ids > 0 || rc.askDevice + rc.askCloud > 0) root.addView(receiptTiles(a, rc, dp));
        TextView tv = new TextView(a);
        tv.setText(b.toString().trim());
        tv.setTextColor(a.getColor(R.color.ink_muted));
        tv.setTextSize(13);
        tv.setLineSpacing(0, 1.15f);
        tv.setTextIsSelectable(true);
        tv.setPadding(0, (int) (14 * dp), 0, 0);
        root.addView(tv);
        ScrollView sv = new ScrollView(a);
        sv.addView(root);
        AlertDialog.Builder d = new AlertDialog.Builder(a)
                .setTitle(R.string.menu_learned)
                .setView(sv)
                .setPositiveButton(android.R.string.ok, null);
        if (!items.isEmpty() || st.cloudSaved > 0) {
            d.setNeutralButton(R.string.learn_forget_all, (x, w) -> confirmForget(a, onChanged));
        }
        d.show();
    }

    /** The receipt's headline numbers as a 2×2 grid of tiles (the full text follows below). */
    private static android.view.View receiptTiles(Activity a, LearnStore.Receipt r, float dp) {
        android.widget.LinearLayout grid = new android.widget.LinearLayout(a);
        grid.setOrientation(android.widget.LinearLayout.VERTICAL);
        java.util.List<String[]> t = new java.util.ArrayList<>();   // {number, label, color: a|b}
        if (r.ids > 0) t.add(new String[]{r.phone + "/" + r.ids, a.getString(R.string.receipt_tile_phone), "a"});
        t.add(new String[]{String.valueOf(r.cloudCallsSaved()), a.getString(R.string.receipt_tile_saved), "a"});
        if (r.avgNanoMs > 0) t.add(new String[]{secs(r.avgNanoMs) + " s", a.getString(R.string.receipt_tile_nano), "a"});
        if (r.avgCloudMs > 0) t.add(new String[]{secs(r.avgCloudMs) + " s", a.getString(R.string.receipt_tile_cloud), "b"});
        android.widget.LinearLayout row = null;
        for (int i = 0; i < t.size(); i++) {
            if (i % 2 == 0) {
                row = new android.widget.LinearLayout(a);
                row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                android.widget.LinearLayout.LayoutParams rp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rp.topMargin = (int) (8 * dp);
                grid.addView(row, rp);
            }
            String[] it = t.get(i);
            android.widget.LinearLayout tile = new android.widget.LinearLayout(a);
            tile.setOrientation(android.widget.LinearLayout.VERTICAL);
            tile.setBackgroundResource(R.drawable.bg_card);
            int p = (int) (12 * dp);
            tile.setPadding(p, p, p, p);
            TextView num = new TextView(a);
            num.setText(it[0]);
            num.setTextSize(24);
            num.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
            num.setTextColor(a.getColor("b".equals(it[2]) ? R.color.ai_badge : R.color.accent));
            TextView lab = new TextView(a);
            lab.setText(it[1]);
            lab.setTextSize(12);
            lab.setTextColor(a.getColor(R.color.ink_muted));
            tile.addView(num);
            tile.addView(lab);
            // WRAP_CONTENT: a MATCH_PARENT tile next to the half-width spacer collapses the row to 1px.
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(0,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 1) lp.leftMargin = (int) (8 * dp);
            row.addView(tile, lp);
        }
        if (t.size() % 2 == 1 && row != null) {   // keep the last tile half width
            row.addView(new android.view.View(a), new android.widget.LinearLayout.LayoutParams(0, 1, 1f));
            ((android.widget.LinearLayout.LayoutParams) row.getChildAt(row.getChildCount() - 1).getLayoutParams()).leftMargin = (int) (8 * dp);
        }
        return grid;
    }

    /** Hybrid receipt: where this phone's answers came from, and the cloud calls it did not need. */
    static String receipt(Activity a, LearnStore.Receipt r) {
        StringBuilder b = new StringBuilder(a.getString(R.string.receipt_title)).append('\n');
        if (r.ids == 0 && r.askDevice + r.askCloud == 0) {
            return b.append(a.getString(R.string.receipt_empty)).toString();
        }
        int pct = r.ids == 0 ? 0 : Math.round(100f * r.phone / r.ids);
        b.append(a.getString(R.string.receipt_ids, r.ids, r.phone, pct, r.cloud));
        if (r.fallback > 0) b.append(a.getString(R.string.receipt_fallback, r.fallback));
        b.append('\n');
        java.util.List<String> avg = new java.util.ArrayList<>();
        if (r.avgNanoMs > 0) avg.add(a.getString(R.string.receipt_avg_nano, secs(r.avgNanoMs)));
        if (r.avgCloudMs > 0) avg.add(a.getString(R.string.receipt_avg_cloud, secs(r.avgCloudMs)));
        if (!avg.isEmpty()) {
            b.append(a.getString(R.string.receipt_times, android.text.TextUtils.join(" · ", avg))).append('\n');
        }
        if (r.askDevice + r.askCloud > 0) {
            b.append(a.getString(R.string.receipt_asks, r.askDevice + r.askCloud, r.askDevice)).append('\n');
        }
        b.append(a.getString(R.string.receipt_saved, r.cloudCallsSaved()));
        return b.toString();
    }

    private static String secs(int ms) {
        return ms <= 0 ? "–" : String.format(java.util.Locale.ROOT, "%.1f", ms / 1000.0);
    }

    private static void confirmForget(Activity a, Runnable onChanged) {
        new AlertDialog.Builder(a)
                .setMessage(R.string.learn_forget_confirm)
                .setPositiveButton(R.string.learn_forget_all, (x, w) -> {
                    final android.content.Context ctx = a.getApplicationContext();
                    NatureAskApp.worker().execute(() -> {
                        LearnStore.get(ctx).forgetAll();
                        if (onChanged != null) NatureAskApp.onMain(onChanged);
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String evidence(Activity a, String ev) {
        if (LearnFormat.EV_CLOUD_NANO.equals(ev)) return a.getString(R.string.learn_ev_cloud_nano);
        if (LearnFormat.EV_CLOUD.equals(ev)) return a.getString(R.string.learn_ev_cloud);
        return a.getString(R.string.learn_ev_user);
    }
}
