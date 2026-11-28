package aromisoft.android.product.speciesid.ui;

import android.content.Context;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.engine.TaxonNames;
import aromisoft.android.product.speciesid.names.NameIndex;

/**
 * 이름 고르기(v10). 팩의 종 목록(한국어·영어 이름, 학명, 다른 이름)에서 찾는다.
 *  - ㅐ/ㅔ·띄어쓰기·대소문자 차이는 무시한다(벵갈 = 뱅갈, 'ficus audrey' = Ficus Audrey).
 *  - 찾은 것이 적으면 '비슷한 이름'을 붙여 보여 준다(벵골 → 뱅갈고무나무).
 *  - 목록에 없으면 적은 이름 그대로 고를 수 있다(마지막 줄).
 *
 * 모드
 *  LABEL  결과 화면 '다른 이름 고르기': 종 + 적은 이름 그대로 + (allowUnknown 이면) 모르겠어요
 *  ANSWER 질문에 답하기: 종 + 속·과 + 적은 이름 그대로 + 'AI 후보 중에는 없음'
 */
final class NamePicker {
    enum Mode { LABEL, ANSWER }

    interface Callback {
        /** 목록에서 종을 고름 */
        void onSpecies(Species s);

        /** 목록에 없어 적은 이름 그대로 */
        void onText(String text);

        /** 속·과까지만 고름(ANSWER) */
        default void onGroup(NameIndex.Kind kind, long key, String sci) {}

        /** 정답을 모름(LABEL, allowUnknown 일 때) */
        default void onUnknown() {}

        /** AI 후보 중에는 정답이 없다(ANSWER) */
        default void onNone() {}
    }

    private static final int MAX_RESULTS = 60;
    static final int TEXT_MAX = 30;
    private static final long DEBOUNCE_MS = 150;
    private static final ExecutorService SEARCH = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "name-search");
        t.setDaemon(true);
        return t;
    });

    private NamePicker() {}

    static void show(Context ctx, Identifier id, Mode mode, boolean allowUnknown, Callback cb) {
        String lang = aromisoft.android.product.speciesid.AppLang.get(ctx);
        int pad = Math.round(16 * ctx.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        EditText q = new EditText(ctx);
        q.setHint(mode == Mode.ANSWER ? R.string.picker_hint_answer : R.string.picker_hint);
        q.setSingleLine(true);
        q.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TEXT_MAX)});
        box.addView(q);
        TextView note = new TextView(ctx);
        note.setText(mode == Mode.ANSWER ? R.string.picker_note_answer : R.string.picker_note);
        note.setTextSize(12);
        note.setTextColor(ctx.getColor(R.color.ink_faint));
        note.setPadding(0, pad / 4, 0, pad / 4);
        box.addView(note);
        ListView list = new ListView(ctx);
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(320 * ctx.getResources().getDisplayMetrics().density)));

        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle(mode == Mode.ANSWER ? R.string.picker_title_answer : R.string.picker_title)
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null);
        if (mode == Mode.ANSWER) b.setNeutralButton(R.string.picker_none, (d, w) -> cb.onNone());
        else if (allowUnknown) b.setNeutralButton(R.string.picker_unknown, (d, w) -> cb.onUnknown());
        AlertDialog dlg = b.create();

        Adapter ad = new Adapter(ctx, lang);
        list.setAdapter(ad);
        list.setOnItemClickListener((parent, view, pos, rowId) -> {
            Object o = ad.getItem(pos);
            dlg.dismiss();
            if (o instanceof NameIndex.Hit) {
                NameIndex.Hit h = (NameIndex.Hit) o;
                if (h.kind == NameIndex.Kind.SPECIES) cb.onSpecies(h.species);
                else cb.onGroup(h.kind, h.key, h.sci);
            } else if (o instanceof String) {
                cb.onText((String) o);
            }
        });

        Context app = ctx.getApplicationContext();
        AtomicInteger seq = new AtomicInteger();
        Runnable[] pending = new Runnable[1];
        q.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

            @Override
            public void onTextChanged(CharSequence s, int st, int bf, int c) {}

            @Override
            public void afterTextChanged(Editable s) {
                String query = s.toString();
                int my = seq.incrementAndGet();
                if (pending[0] != null) list.removeCallbacks(pending[0]);
                pending[0] = () -> SEARCH.execute(() -> {
                    if (seq.get() != my) return;
                    NameIndex idx = index(app, id);
                    List<NameIndex.Hit> hits = idx.search(query, MAX_RESULTS, mode == Mode.ANSWER);
                    list.post(() -> {
                        if (seq.get() == my) ad.set(hits, query);
                    });
                });
                list.postDelayed(pending[0], DEBOUNCE_MS);
            }
        });
        SEARCH.execute(() -> index(app, id));    // 처음 한 번 색인을 미리 만든다
        dlg.show();
    }

    private static NameIndex index(Context app, Identifier id) {
        InputStream in = null;
        try {
            in = app.getAssets().open("names/aliases.tsv");
        } catch (Exception ignored) {
        }
        return NameIndex.of(id, in);
    }

    private static final class Adapter extends BaseAdapter {
        private final Context ctx;
        private final String lang;
        private final List<Object> items = new ArrayList<>();   // NameIndex.Hit 또는 적은 이름(String)

        Adapter(Context ctx, String lang) {
            this.ctx = ctx;
            this.lang = lang;
        }

        void set(List<NameIndex.Hit> hits, String query) {
            items.clear();
            items.addAll(hits);
            String t = query.trim();
            if (t.length() >= 2) items.add(t);     // 맨 끝: 목록에 없음 → 적은 이름 그대로
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int p) {
            return items.get(p);
        }

        @Override
        public long getItemId(int p) {
            return p;
        }

        @Override
        public View getView(int p, View v, ViewGroup parent) {
            if (v == null) {
                v = LayoutInflater.from(ctx).inflate(android.R.layout.simple_list_item_2, parent, false);
            }
            TextView t1 = v.findViewById(android.R.id.text1);
            TextView t2 = v.findViewById(android.R.id.text2);
            Object o = items.get(p);
            if (o instanceof NameIndex.Hit) {
                NameIndex.Hit h = (NameIndex.Hit) o;
                StringBuilder sub = new StringBuilder();
                switch (h.kind) {
                    case GENUS:
                        t1.setText(ctx.getString(R.string.name_genus, h.sci));
                        sub.append(ctx.getString(R.string.picker_genus_sub));
                        break;
                    case FAMILY:
                        t1.setText(ctx.getString(R.string.name_family, h.sci));
                        sub.append(ctx.getString(R.string.picker_family_sub));
                        break;
                    default: {
                        TaxonNames.Display d = TaxonNames.species(h.species, lang);
                        t1.setText(d.primary);
                        if (d.scientific != null) sub.append(d.scientific);
                    }
                }
                if (h.alias != null) {
                    if (sub.length() > 0) sub.append(" · ");
                    sub.append(ctx.getString(R.string.picker_alias, h.alias));
                }
                if (h.similar) {
                    if (sub.length() > 0) sub.append(" · ");
                    sub.append(ctx.getString(R.string.picker_similar));
                }
                t2.setText(sub);
            } else {
                t1.setText(ctx.getString(R.string.picker_free_text, (String) o));
                t2.setText(R.string.picker_free_text_sub);
            }
            return v;
        }
    }
}
