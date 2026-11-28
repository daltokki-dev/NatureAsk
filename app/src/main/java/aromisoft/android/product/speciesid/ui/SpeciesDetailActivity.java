package aromisoft.android.product.speciesid.ui;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;
import java.util.Locale;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.data.DexDb;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.engine.TaxonNames;
import aromisoft.android.product.speciesid.online.ImageLoader;
import aromisoft.android.product.speciesid.online.WikiClient;
import aromisoft.android.product.speciesid.online.WikiText;
import aromisoft.android.product.speciesid.pack.Pack;
import aromisoft.android.product.speciesid.pack.SpeciesDetails;

/**
 * 후보를 누르면 열리는 종 상세 화면(v04, 1차 온라인판).
 *  - 같은 종 사진(iNaturalist CC0·CC BY / 위키미디어 공용), 사진마다 촬영자·라이선스 표시
 *  - 내 사진과 나란히 보기
 *  - 위키백과 머리말 + 이름·어원·분포·문화·신화 단락. 식용·약용 내용은 빼고, 안전 경고는 고정(결정 12)
 *  - '이 후보가 맞아요': AI 결과는 그대로 두고 사용자 선택만 기록(결정 10)
 * 인터넷이 없으면 팩에 있는 이름·과·속·한국 관찰 정도만 보여 준다.
 */
public class SpeciesDetailActivity extends AppCompatActivity {
    public static final String EXTRA_ROW = "row";
    public static final String EXTRA_ENTRY_ID = "entry_id";

    private int row;
    private long entryId;
    private Species sp;
    private Pack pack;

    public static void open(Context c, int row, long entryId) {
        Intent i = new Intent(c, SpeciesDetailActivity.class);
        i.putExtra(EXTRA_ROW, row);
        i.putExtra(EXTRA_ENTRY_ID, entryId);
        c.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_species_detail);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        row = getIntent().getIntExtra(EXTRA_ROW, -1);
        entryId = getIntent().getLongExtra(EXTRA_ENTRY_ID, -1);
        pack = NatureAskApp.get().pack();
        if (pack == null || row < 0 || row >= pack.identifier.speciesCount()) {
            finish();
            return;
        }
        sp = pack.identifier.species(row);
        String lang = aromisoft.android.product.speciesid.AppLang.get(this);

        TaxonNames.Display d = TaxonNames.species(sp, lang);
        ((TextView) findViewById(R.id.name)).setText(d.primary);
        TextView sci = findViewById(R.id.scientific);
        sci.setText(sp.scientific);
        sci.setVisibility(d.scientific != null ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.taxonomy)).setText(getString(R.string.detail_taxonomy,
                sp.family != null ? sp.family : "-", TaxonNames.genus(sp)));
        // v06: 야생 기록이 적은 재배·실내 식물은 '기록 없음' 대신 재배 식물로 안내한다.
        ((TextView) findViewById(R.id.koreaStatus)).setText(
                sp.cultivated && sp.regionRecords < 10 ? R.string.korea_cultivated : koreaStatus(sp.regionRecords));

        // Details only: picking the answer happens on the result screen.
        loadOnline(lang);
    }

    private int koreaStatus(int records) {
        if (records >= 1000) return R.string.korea_very_common;
        if (records >= 100) return R.string.korea_common;
        if (records >= 10) return R.string.korea_sometimes;
        if (records > 0) return R.string.korea_rare;
        return R.string.korea_none;
    }

    private void loadOnline(String lang) {
        final Context app = getApplicationContext();
        TextView status = findViewById(R.id.descStatus);
        status.setText(R.string.detail_loading);
        new Thread(() -> {
            SpeciesDetails.Entry de = pack.details().get(row);
            NatureAskApp.onMain(() -> showPhotos(de == null ? null : de.photos));
            WikiClient.Article art = null;
            if (de != null) {
                // 한국어 사용자는 한국어 문서 우선, 없으면 영어 원문. 그 밖의 언어는 영어 우선.
                boolean ko = "ko".equals(lang);
                String first = ko ? de.wikiKo : de.wikiEn;
                String second = ko ? de.wikiEn : de.wikiKo;
                if (first != null) art = WikiClient.fetch(app, ko ? "ko" : "en", first);
                if (art == null && second != null) art = WikiClient.fetch(app, ko ? "en" : "ko", second);
            }
            final WikiClient.Article a = art;
            final WikiText.Result r = a == null ? null : WikiText.select(a.extract);
            final boolean hasLink = de != null && (de.wikiKo != null || de.wikiEn != null);
            NatureAskApp.onMain(() -> showText(a, r, hasLink));
        }, "natureask-wiki").start();
    }

    private void showPhotos(List<SpeciesDetails.Photo> photos) {
        if (isFinishing()) return;
        RecyclerView rv = findViewById(R.id.photos);
        TextView none = findViewById(R.id.noPhotos);
        if (photos == null || photos.isEmpty()) {
            rv.setVisibility(View.GONE);
            none.setVisibility(View.VISIBLE);
            return;
        }
        rv.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        rv.setAdapter(new PhotoAdapter(photos));
    }

    private void showText(WikiClient.Article a, WikiText.Result r, boolean hasLink) {
        if (isFinishing()) return;
        TextView status = findViewById(R.id.descStatus);
        LinearLayout box = findViewById(R.id.descBox);
        TextView source = findViewById(R.id.descSource);
        box.removeAllViews();
        if (a == null || r == null || r.isEmpty()) {
            status.setText(hasLink ? R.string.detail_offline : R.string.detail_no_wiki);
            status.setVisibility(View.VISIBLE);
            source.setVisibility(View.GONE);
            return;
        }
        status.setVisibility(View.GONE);
        LayoutInflater inf = LayoutInflater.from(this);
        for (WikiText.Section s : r.sections) {
            View v = inf.inflate(R.layout.item_desc_section, box, false);
            TextView t = v.findViewById(R.id.sectionTitle);
            if (s.title == null) t.setVisibility(View.GONE);
            else t.setText(s.title);
            ((TextView) v.findViewById(R.id.sectionBody)).setText(s.text);
            box.addView(v);
        }
        if (r.removedSentences > 0 || r.removedSections) {
            TextView f = new TextView(this);
            f.setText(R.string.detail_filtered);
            f.setTextColor(getColor(R.color.warn_ink));
            f.setTextSize(12);
            f.setPadding(0, dp(8), 0, 0);
            box.addView(f);
        }
        source.setText("ko".equals(a.lang) ? R.string.detail_source_ko : R.string.detail_source_en);
        source.setVisibility(View.VISIBLE);
        source.setOnClickListener(v -> openUrl(a.url));
    }

    private void openUrl(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private final class PhotoAdapter extends RecyclerView.Adapter<PhotoHolder> {
        private final List<SpeciesDetails.Photo> photos;

        PhotoAdapter(List<SpeciesDetails.Photo> photos) {
            this.photos = photos;
        }

        @NonNull
        @Override
        public PhotoHolder onCreateViewHolder(@NonNull ViewGroup p, int t) {
            return new PhotoHolder(LayoutInflater.from(p.getContext()).inflate(R.layout.item_photo, p, false));
        }

        @Override
        public void onBindViewHolder(@NonNull PhotoHolder h, int i) {
            SpeciesDetails.Photo p = photos.get(i);
            ImageLoader.load(SpeciesDetailActivity.this, p.url, h.image, 720);
            String src = "commons".equals(p.source) ? "Wikimedia Commons" : "iNaturalist";
            h.credit.setText(getString(R.string.photo_credit, p.by, p.license, src));
            h.credit.setTypeface(null, Typeface.NORMAL);
            h.itemView.setOnClickListener(v -> openUrl(p.page));
        }

        @Override
        public int getItemCount() {
            return photos.size();
        }
    }

    private static final class PhotoHolder extends RecyclerView.ViewHolder {
        final ImageView image;
        final TextView credit;

        PhotoHolder(View v) {
            super(v);
            image = v.findViewById(R.id.photoImage);
            credit = v.findViewById(R.id.photoCredit);
        }
    }
}
