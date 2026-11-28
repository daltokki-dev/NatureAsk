package aromisoft.android.product.speciesid.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONObject;

import java.io.File;
import java.util.Locale;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.data.DexDb;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PairAnswer;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.engine.TaxonNames;
import aromisoft.android.product.speciesid.learn.LearnStore;
import aromisoft.android.product.speciesid.pack.Pack;

/**
 * 판별 결과 화면(인수인계서 5장 7단계, 8단계 표시).
 *  - AI 답은 항상 'AI'로 표시한다(결정 10).
 *  - '틀린 것 같아요'를 항상 보여 준다. 고른 정답은 기기 안에만 저장한다.
 *  - 대회판: 1) 폰 안 분류 모델(BioCLIP) → 2) 빠른 확인(폰 안 Gemini Nano) → 3) 자세히(클라우드 Gemini).
 *  - 식물·버섯에는 식용·약용 판단 금지 경고를 고정으로 띄운다(결정 12).
 */
public class ResultActivity extends AppCompatActivity {
    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_ENTRY_ID = "entry_id";
    private static final String TAG = "Result";

    private long entryId = -1;
    private ProgressBar progress;
    private View content;
    private Uri pendingCameraUri;
    private HybridPanel hybridPanel;   // v12 하이브리드 AI 확인 카드

    // v07 한 장 더 찍기
    private final ActivityResultLauncher<Uri> takeMore =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), ok -> {
                if (ok && pendingCameraUri != null) runSecondPhoto(pendingCameraUri);
            });
    private final ActivityResultLauncher<PickVisualMediaRequest> pickMore =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null) runSecondPhoto(uri);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_result);
        progress = findViewById(R.id.progress);
        content = findViewById(R.id.content);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        applyLayout();
        hybridPanel = new HybridPanel(this);
        OfflineBadge.bind(this, findViewById(R.id.offlineBadge));
        DemoMode.applyWindow(this);

        if (savedInstanceState != null) {
            entryId = savedInstanceState.getLong("entry", -1);
            String u = savedInstanceState.getString("camera_uri");
            if (u != null) pendingCameraUri = Uri.parse(u);
        }
        if (entryId < 0) entryId = getIntent().getLongExtra(EXTRA_ENTRY_ID, -1);

        if (entryId >= 0) {
            loadEntry(entryId);
        } else if (getIntent().getData() != null) {
            runIdentify(getIntent().getData(), getIntent().getStringExtra(EXTRA_SOURCE));
        } else {
            finish();
        }
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (entryId >= 0) loadEntry(entryId);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putLong("entry", entryId);
        if (pendingCameraUri != null) out.putString("camera_uri", pendingCameraUri.toString());
    }

    private void askMorePhoto() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.more_photo_title)
                .setMessage(R.string.more_photo_message)
                .setPositiveButton(R.string.more_photo_camera, (d, w) -> {
                    File dir = new File(getCacheDir(), "camera");
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                    File f = new File(dir, "more_" + System.currentTimeMillis() + ".jpg");
                    pendingCameraUri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
                    try {
                        takeMore.launch(pendingCameraUri);
                    } catch (android.content.ActivityNotFoundException ex) {
                        Toast.makeText(this, R.string.no_camera_app, Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton(R.string.more_photo_gallery, (d, w) -> pickMore.launch(
                        new PickVisualMediaRequest.Builder()
                                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                                .build()))
                .show();
    }

    private void runSecondPhoto(Uri uri) {
        if (entryId < 0) return;
        progress.setVisibility(View.VISIBLE);
        content.setVisibility(View.GONE);
        applyLayout();
        final android.content.Context ctx = getApplicationContext();
        final long id = entryId;
        NatureAskApp.worker().execute(() -> {
            try {
                IdentifyPipeline.addSecondPhoto(ctx, id, uri);
            } catch (Throwable e) {
                Log.e(TAG, "두 번째 사진 판별 실패", e);
                NatureAskApp.onMain(() -> Toast.makeText(this, R.string.identify_failed, Toast.LENGTH_LONG).show());
            }
            NatureAskApp.onMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                loadEntry(id);
            });
        });
    }

    private void runIdentify(Uri uri, String source) {
        progress.setVisibility(View.VISIBLE);
        content.setVisibility(View.GONE);
        applyLayout();
        final android.content.Context ctx = getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            try {
                long id = IdentifyPipeline.identifyAndStore(ctx, uri, source);
                NatureAskApp.onMain(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    entryId = id;
                    loadEntry(id);
                });
            } catch (Throwable e) {
                Log.e(TAG, "판별 실패", e);
                // 디버그 빌드에서는 원인을 화면에 바로 보여 준다(logcat 없이 원인을 알 수 있게).
                final String why = aromisoft.android.product.speciesid.BuildConfig.DEBUG
                        ? "\n" + e.getClass().getSimpleName() + ": " + e.getMessage() : "";
                NatureAskApp.onMain(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, getString(R.string.identify_failed) + why, Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        });
    }

    private void loadEntry(long id) {
        final android.content.Context ctx = getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            DexEntry e = DexDb.get(ctx).get(id);
            Bitmap bm = null;
            if (e != null && e.photo != null) {
                File f = IdentifyPipeline.photoFile(ctx, e.photo);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            }
            final Bitmap photo = bm;
            NatureAskApp.onMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (e == null) {
                    finish();
                    return;
                }
                render(e, photo);
            });
        });
    }

    @Override
    public void onConfigurationChanged(@androidx.annotation.NonNull android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        applyLayout();   // folding / unfolding: no restart (configChanges), the AI work keeps running
    }

    /**
     * Unfolded Fold7 or tablet (≥ 600dp wide): photo on the left, answer and candidates on the right.
     * The same views are moved, so every reference and listener stays valid.
     */
    private void applyLayout() {
        View card = findViewById(R.id.answerCard);
        android.view.ViewGroup pane = findViewById(R.id.heroPane);
        android.view.ViewGroup column = findViewById(R.id.resultColumn);
        if (card == null || pane == null || column == null) return;
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        android.view.ViewGroup parent = (android.view.ViewGroup) card.getParent();
        float d = getResources().getDisplayMetrics().density;
        if (wide && parent != pane) {
            parent.removeView(card);
            pane.addView(card, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (!wide && parent != column) {
            parent.removeView(card);
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, Math.round(320 * d));
            lp.setMarginStart(-Math.round(20 * d));
            lp.setMarginEnd(-Math.round(20 * d));
            column.addView(card, 0, lp);
        }
        pane.setVisibility(wide && content.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    private void render(DexEntry e, Bitmap photo) {
        progress.setVisibility(View.GONE);
        content.setVisibility(View.VISIBLE);
        applyLayout();
        ImageView iv = findViewById(R.id.photo);
        if (photo != null) iv.setImageBitmap(photo);

        IdResult r;
        try {
            r = IdResult.fromJson(new JSONObject(e.resultJson));
        } catch (Exception ex) {
            finish();
            return;
        }
        Pack pack = NatureAskApp.get().pack();
        // 저장 당시와 다른 팩이 설치돼 있으면 행 번호가 다를 수 있다. 그때는 저장된 이름만 보여 준다.
        boolean samePack = pack != null && pack.manifest.packId.equals(e.packId)
                && pack.manifest.version.equals(e.packVersion);
        Identifier id = samePack ? pack.identifier : null;
        String lang = aromisoft.android.product.speciesid.AppLang.get(this);

        TextView title = findViewById(R.id.title);
        TextView sci = findViewById(R.id.scientific);
        sci.setVisibility(View.GONE);
        switch (r.level) {
            case SPECIES: {
                if (id != null) {
                    TaxonNames.Display d = TaxonNames.species(id.species(r.speciesRow), lang);
                    title.setText(d.primary);
                    if (d.scientific != null) {
                        sci.setText(d.scientific);
                        sci.setVisibility(View.VISIBLE);
                    }
                } else {
                    String common = aromisoft.android.product.speciesid.engine.TaxonNames.firstName(e.nameEn);
                    title.setText(common != null ? common : e.scientific);
                    if (common != null) {
                        sci.setText(e.scientific);
                        sci.setVisibility(View.VISIBLE);
                    }
                }
                break;
            }
            case GENUS:
                title.setText(getString(R.string.genus_of, e.scientific));
                break;
            case FAMILY:
                title.setText(getString(R.string.family_of, e.scientific));
                break;
            case GROUP:
            case OTHER_GROUP:
                title.setText(groupLabel(r.coarseClass));
                break;
            case NOT_LIFE:
                title.setText(R.string.not_life_title);
                break;
        }

        // Two close candidates: "A or B" (picking happens on the candidate's detail page).
        int[] pair = id != null ? PairAnswer.of(r, id.config()) : null;
        if (pair != null) title.setText(AnswerText.pairTitle(this, id, pair, lang));

        // Species answer: tapping it opens the details (HybridPanel re-points this to Gemini's pick).
        View answerCard = findViewById(R.id.answerCard);
        if (r.level == IdResult.Level.SPECIES && id != null) {
            final int spRow = r.speciesRow;
            answerCard.setOnClickListener(v -> SpeciesDetailActivity.open(this, spRow, e.id));
        } else {
            answerCard.setOnClickListener(null);
            answerCard.setClickable(false);
        }

        // Not narrowed to a species: offer one more photo of the same plant (once).
        boolean narrowable = r.level == IdResult.Level.GENUS || r.level == IdResult.Level.FAMILY
                || r.level == IdResult.Level.GROUP;
        View more = findViewById(R.id.btnMorePhoto);
        more.setVisibility(narrowable && e.photo2 == null ? View.VISIBLE : View.GONE);
        more.setOnClickListener(v -> askMorePhoto());

        findViewById(R.id.safetyCard).setVisibility(r.level == IdResult.Level.NOT_LIFE ? View.GONE : View.VISIBLE);

        // Top 3 matches: tap the circle to pick "my answer", or "None of these".
        current = e;
        currentResult = r;
        currentId = id;
        extraRow = -1;
        renderCandidates();

        // Gemini Nano / cloud Gemini: may replace the answer above and mark its candidate.
        hybridPanel.bind(e, r, id, pair != null, this::onCloudPick);

        ((TextView) findViewById(R.id.footer)).setText(getString(R.string.result_footer,
                e.packId + " " + e.packVersion, e.inferMs) + "\n" + MainActivity.versionLine(this));
    }

    private DexEntry current;
    private IdResult currentResult;
    private Identifier currentId;
    private int extraRow = -1;   // cloud Gemini's species when it is not in the top 3

    /** Cloud Gemini named a pack species outside the top 3: add it as a 4th row so it can be picked. */
    private void onCloudPick(int row) {
        if (currentResult == null || row < 0 || row == extraRow) return;
        for (IdResult.Candidate c : currentResult.top(3)) if (c.row == row) return;
        extraRow = row;
        renderCandidates();
        hybridPanel.refresh();   // put the AI mark back on the rebuilt rows
    }

    private void renderCandidates() {
        final DexEntry e = current;
        final IdResult r = currentResult;
        final Identifier id = currentId;
        String lang = aromisoft.android.product.speciesid.AppLang.get(this);
        LinearLayout list = findViewById(R.id.candidates);
        list.removeAllViews();
        boolean showCands = id != null && r.level != IdResult.Level.NOT_LIFE
                && r.level != IdResult.Level.OTHER_GROUP;
        findViewById(R.id.candidatesTitle).setVisibility(showCands ? View.VISIBLE : View.GONE);
        findViewById(R.id.candidatesHint).setVisibility(showCands ? View.VISIBLE : View.GONE);
        list.setVisibility(showCands ? View.VISIBLE : View.GONE);
        if (!showCands) return;
        LayoutInflater inf = LayoutInflater.from(this);
        java.util.List<int[]> rows = new java.util.ArrayList<>();   // {row, percent}
        for (IdResult.Candidate c : r.top(3)) rows.add(new int[]{c.row, (int) Math.round(c.prob * 100)});
        if (extraRow >= 0) rows.add(new int[]{extraRow, -1});
        boolean pickedInList = false;
        for (int[] rp : rows) {
            final int candRow = rp[0];
            View row = inf.inflate(R.layout.item_candidate, list, false);
            row.setTag(candRow);
            Species s = id.species(candRow);
            TaxonNames.Display d = TaxonNames.species(s, lang);
            ((TextView) row.findViewById(R.id.candName)).setText(d.primary);
            TextView cs = row.findViewById(R.id.candSci);
            cs.setText(d.scientific != null ? d.scientific : "");
            cs.setTypeface(null, Typeface.ITALIC);
            TextView pct = row.findViewById(R.id.candPct);
            ProgressBar bar = row.findViewById(R.id.candBar);
            if (rp[1] >= 1) {
                pct.setText(getString(R.string.percent, rp[1]));
                bar.setProgress(rp[1]);
            } else if (rp[1] == 0) {
                pct.setText(R.string.percent_lt1);   // "<1%" instead of a bare 0%
                pct.setAlpha(0.6f);
                bar.setProgress(0);
            } else {
                pct.setText(R.string.cand_from_cloud);
                bar.setVisibility(View.GONE);
            }
            boolean mine = e.userPickRow != null && e.userPickRow == candRow
                    && !DexEntry.PICK_TEXT.equals(e.userPickSource);
            if (mine) pickedInList = true;
            ImageView sel = row.findViewById(R.id.candSelect);
            sel.setImageResource(mine ? R.drawable.ic_radio_on : R.drawable.ic_radio_off);
            sel.setImageTintList(android.content.res.ColorStateList.valueOf(
                    getColor(mine ? R.color.accent : R.color.ink_faint)));
            row.findViewById(R.id.candPicked).setVisibility(mine ? View.VISIBLE : View.GONE);
            row.findViewById(R.id.candSelectBox).setOnClickListener(v -> {
                if (mine) return;
                // A small "pop" and a tap of haptics, then save.
                v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                sel.setImageResource(R.drawable.ic_radio_on);
                sel.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.accent)));
                sel.setScaleX(0.6f);
                sel.setScaleY(0.6f);
                sel.animate().scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(3f))
                        .withEndAction(() -> saveLabel(e.id, candRow, s.taxonKey, s.scientific, null,
                                DexEntry.PICK_CONFIRM))
                        .start();
            });
            row.setOnClickListener(v -> SpeciesDetailActivity.open(this, candRow, e.id));
            list.addView(row);
        }
        // "None of these": the user's answer is outside the list (searched, typed or "don't know").
        View none = inf.inflate(R.layout.item_candidate_none, list, false);
        boolean noneMine = !pickedInList && (e.hasUserAnswer() || e.disputed);
        ImageView ni = none.findViewById(R.id.noneIcon);
        ni.setImageTintList(android.content.res.ColorStateList.valueOf(
                getColor(noneMine ? R.color.accent : R.color.ink_faint)));
        String mineText = noneMine ? AnswerText.userAnswerLine(this, e, id, lang) : null;
        TextView nm = none.findViewById(R.id.noneMine);
        nm.setVisibility(mineText != null ? View.VISIBLE : View.GONE);
        nm.setText(mineText != null ? mineText : "");
        none.setOnClickListener(v -> noneOfThese(e.id, id));
        list.addView(none);
    }

    /** None of the candidates: forget what was learned from this photo, then let the user name it. */
    private void noneOfThese(long eid, Identifier id) {
        final android.content.Context ctx = getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            DexDb.get(ctx).setDisputed(eid, true);
            LearnStore.get(ctx).forgetEntry(eid);   // never learn from an answer the user rejected
        });
        if (id == null) {
            Toast.makeText(this, R.string.dispute_saved, Toast.LENGTH_SHORT).show();
            return;
        }
        pickOtherName(eid, id, true);
    }

    @Override
    protected void onDestroy() {
        if (hybridPanel != null) hybridPanel.detach();
        super.onDestroy();
    }

    /** v08 사용자 정답을 기록하고 화면을 다시 그린다. */
    private void saveLabel(long eid, Integer row, Long taxonKey, String sci, String text, String source) {
        final android.content.Context ctx = getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            DexDb.get(ctx).setUserLabel(eid, row, taxonKey, sci, text, source);
            if (DexEntry.PICK_CONFIRM.equals(source)) DexDb.get(ctx).setDisputed(eid, false);
            // Learning loop: a name the user picked replaces what the cloud taught from this photo.
            Pack p = NatureAskApp.get().pack();
            LearnStore.get(ctx).onUserLabel(ctx, eid, p != null ? p.identifier : null);
            NatureAskApp.onMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, DexEntry.PICK_NONE.equals(source) ? R.string.label_saved_none
                        : R.string.label_saved, Toast.LENGTH_SHORT).show();
                loadEntry(eid);
            });
        });
    }

    /** v08 '둘 다 아니에요'·'바꾸기'·틀림 표시 뒤: 팩 목록에서 이름을 찾거나 직접 적는다. */
    private void pickOtherName(long eid, Identifier id, boolean allowUnknown) {
        if (id == null) return;
        NamePicker.show(this, id, NamePicker.Mode.LABEL, allowUnknown, new NamePicker.Callback() {
            @Override
            public void onSpecies(Species s) {
                saveLabel(eid, s.row, s.taxonKey, s.scientific, null, DexEntry.PICK_SEARCH);
            }

            @Override
            public void onText(String text) {
                saveLabel(eid, null, null, null, text, DexEntry.PICK_TEXT);
            }

            @Override
            public void onUnknown() {
                saveLabel(eid, null, null, null, null, DexEntry.PICK_NONE);
            }
        });
    }

    private String groupLabel(String coarse) {
        if (coarse == null) return getString(R.string.group_plant);
        switch (coarse) {
            case "insect": return getString(R.string.group_insect);
            case "bird": return getString(R.string.group_bird);
            case "fungus": return getString(R.string.group_fungus);
            case "mammal": return getString(R.string.group_mammal);
            case "other_life": return getString(R.string.group_other_life);
            default: return getString(R.string.group_plant);
        }
    }
}
