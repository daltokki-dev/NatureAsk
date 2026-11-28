package aromisoft.android.product.speciesid.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.data.DexDb;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.IdResult;

/** 내 도감: 판별 기록 목록(폰 안에만 저장). 길게 누르면 지운다. */
public class DexActivity extends AppCompatActivity {
    private final List<DexEntry> items = new ArrayList<>();
    private final LruCache<String, Bitmap> thumbs = new LruCache<>(60);
    private Adapter adapter;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dex);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        empty = findViewById(R.id.empty);
        RecyclerView rv = findViewById(R.id.list);
        rv.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(this,
                getResources().getConfiguration().screenWidthDp >= 600 ? 3 : 2));   // photo cards; 3 when unfolded
        adapter = new Adapter();
        rv.setAdapter(adapter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        final Context ctx = getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            List<DexEntry> list = DexDb.get(ctx).list();
            NatureAskApp.onMain(() -> {
                items.clear();
                items.addAll(list);
                adapter.notifyDataSetChanged();
                empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private String label(DexEntry e) {
        String lang = aromisoft.android.product.speciesid.AppLang.get(this);
        // v08 사용자가 정답을 알려 줬으면 그 이름, 두 후보 답이면 'A 또는 B'
        aromisoft.android.product.speciesid.engine.Identifier id = AnswerText.identifierFor(e);
        String mine = AnswerText.userAnswerName(e, id, lang);
        if (mine != null && !DexEntry.PICK_CONFIRM.equals(e.userPickSource)) {
            return mine + " · " + getString(R.string.picked_short);
        }
        int[] pair = AnswerText.pairOf(e, id);
        if (pair != null) return AnswerText.pairTitle(this, id, pair, lang);
        IdResult.Level l;
        try {
            l = IdResult.Level.valueOf(e.level);
        } catch (Exception ex) {
            l = IdResult.Level.GROUP;
        }
        switch (l) {
            case SPECIES: {
                String common = "ko".equals(lang) ? e.nameKo : e.nameEn;
                if (common == null) common = e.nameEn;
                common = aromisoft.android.product.speciesid.engine.TaxonNames.firstName(common);
                return common != null ? common : e.scientific;
            }
            case GENUS: return getString(R.string.genus_of, e.scientific);
            case FAMILY: return getString(R.string.family_of, e.scientific);
            case NOT_LIFE: return getString(R.string.not_life_title);
            default: return getString(R.string.dex_unknown);
        }
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup p, int t) {
            return new Holder(LayoutInflater.from(p.getContext()).inflate(R.layout.item_dex, p, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int pos) {
            DexEntry e = items.get(pos);
            h.name.setText(label(e));
            h.sub.setText(DateFormat.getMediumDateFormat(DexActivity.this).format(e.createdAt)
                    + (e.disputed ? " · " + getString(R.string.disputed_short) : ""));
            h.thumb.setImageBitmap(null);
            h.thumb.setTag(e.photo);
            if (e.photo != null) {
                Bitmap c = thumbs.get(e.photo);
                if (c != null) {
                    h.thumb.setImageBitmap(c);
                } else {
                    final Context ctx = getApplicationContext();
                    final String name = e.photo;
                    NatureAskApp.worker().execute(() -> {
                        File f = IdentifyPipeline.photoFile(ctx, name);
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inSampleSize = 4;   // card photo is about half the screen wide
                        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                        if (b == null) return;
                        NatureAskApp.onMain(() -> {
                            thumbs.put(name, b);
                            if (name.equals(h.thumb.getTag())) h.thumb.setImageBitmap(b);
                        });
                    });
                }
            }
            h.itemView.setOnClickListener(v -> {
                Intent i = new Intent(DexActivity.this, ResultActivity.class);
                i.putExtra(ResultActivity.EXTRA_ENTRY_ID, e.id);
                startActivity(i);
            });
            h.itemView.setOnLongClickListener(v -> {
                new AlertDialog.Builder(DexActivity.this)
                        .setMessage(R.string.dex_delete_confirm)
                        .setPositiveButton(R.string.delete, (d, w) -> {
                            final Context ctx = getApplicationContext();
                            NatureAskApp.worker().execute(() -> {
                                DexDb.get(ctx).delete(e.id);
                                // Learning loop: forget what was learned from this record too.
                                aromisoft.android.product.speciesid.learn.LearnStore.get(ctx).forgetEntry(e.id);
                                if (e.photo != null) {
                                    //noinspection ResultOfMethodCallIgnored
                                    IdentifyPipeline.photoFile(ctx, e.photo).delete();
                                }
                                if (e.photo2 != null) {
                                    //noinspection ResultOfMethodCallIgnored
                                    IdentifyPipeline.photoFile(ctx, e.photo2).delete();
                                }
                                NatureAskApp.onMain(DexActivity.this::reload);
                            });
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final ImageView thumb;
        final TextView name;
        final TextView sub;

        Holder(View v) {
            super(v);
            thumb = v.findViewById(R.id.thumb);
            name = v.findViewById(R.id.name);
            sub = v.findViewById(R.id.sub);
        }
    }
}
