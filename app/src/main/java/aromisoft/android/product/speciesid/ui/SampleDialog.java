package aromisoft.android.product.speciesid.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.R;

/**
 * "Try a sample photo": four bundled photos (iNaturalist, CC0 / CC BY) so the app can be tried without
 * a plant nearby, e.g. on an emulator. Each one shows a different hybrid route:
 * an easy case settled on the phone, a hard case for cloud Gemini, and the same plant twice for the
 * learning loop (confirm the first, the second is answered at once).
 */
final class SampleDialog {

    private static final class Sample {
        final String file;
        final int title, hint;
        final String credit;

        Sample(String file, int title, int hint, String credit) {
            this.file = file;
            this.title = title;
            this.hint = hint;
            this.credit = credit;
        }
    }

    private static final Sample[] SAMPLES = {
            new Sample("echinacea.jpg", R.string.sample_easy_title, R.string.sample_easy_hint,
                    "Justine Anderson, CC BY 4.0, iNaturalist"),
            new Sample("snake_plant.jpg", R.string.sample_hard_title, R.string.sample_hard_hint,
                    "Damien Wallace, CC0, iNaturalist"),
            new Sample("monstera_1.jpg", R.string.sample_learn1_title, R.string.sample_learn1_hint,
                    "Angus Campbell, CC BY 4.0, iNaturalist"),
            new Sample("monstera_2.jpg", R.string.sample_learn2_title, R.string.sample_learn2_hint,
                    "Angus Campbell, CC BY 4.0, iNaturalist"),
    };

    private SampleDialog() {}

    static void show(Activity a) {
        float d = a.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * d), thumb = Math.round(72 * d);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, Math.round(8 * d), pad, Math.round(8 * d));
        AlertDialog[] dlg = new AlertDialog[1];
        for (Sample s : SAMPLES) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Math.round(8 * d), 0, Math.round(8 * d));
            TypedValue tv = new TypedValue();
            a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            row.setBackgroundResource(tv.resourceId);

            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundResource(R.drawable.bg_thumb);
            iv.setClipToOutline(true);
            iv.setImageBitmap(thumb(a, s.file, thumb));
            row.addView(iv, new LinearLayout.LayoutParams(thumb, thumb));

            LinearLayout texts = new LinearLayout(a);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            tl.setMarginStart(Math.round(14 * d));
            TextView t = new TextView(a);
            t.setText(s.title);
            t.setTextSize(16);
            t.setTextColor(a.getColor(R.color.ink));
            TextView h = new TextView(a);
            h.setText(s.hint);
            h.setTextSize(13);
            h.setTextColor(a.getColor(R.color.ink_muted));
            TextView c = new TextView(a);
            c.setText(s.credit);
            c.setTextSize(11);
            c.setTextColor(a.getColor(R.color.ink_faint));
            texts.addView(t);
            texts.addView(h);
            texts.addView(c);
            row.addView(texts, tl);

            row.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                open(a, s.file);
            });
            list.addView(row);
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(list);
        dlg[0] = new AlertDialog.Builder(a)
                .setTitle(R.string.sample_title)
                .setView(sv)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static Bitmap thumb(Activity a, String file, int px) {
        try (InputStream in = a.getAssets().open("samples/" + file)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4;
            return BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
    }

    /** Copies the sample out of the APK and opens it like a gallery photo. */
    private static void open(Activity a, String file) {
        try {
            File dir = new File(a.getCacheDir(), "samples");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("cache");
            File out = new File(dir, file);
            try (InputStream in = a.getAssets().open("samples/" + file);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
            }
            Intent i = new Intent(a, ResultActivity.class);
            i.setData(Uri.fromFile(out));
            i.putExtra(ResultActivity.EXTRA_SOURCE, IdentifyPipeline.SOURCE_GALLERY);
            a.startActivity(i);
        } catch (Exception e) {
            android.widget.Toast.makeText(a, R.string.sample_failed, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /** Small link on the home screen while the collection is empty. */
    static void bindLink(Activity a, TextView link, boolean visible) {
        link.setVisibility(visible ? View.VISIBLE : View.GONE);
        link.setOnClickListener(v -> show(a));
    }
}
