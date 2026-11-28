package aromisoft.android.product.speciesid.ui;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;
import java.text.NumberFormat;

import aromisoft.android.product.speciesid.BuildConfig;
import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.hybrid.HybridAi;
import aromisoft.android.product.speciesid.hybrid.HybridSettings;
import aromisoft.android.product.speciesid.learn.LearnStore;
import aromisoft.android.product.speciesid.pack.Pack;

/** 첫 화면: 사진 찍기 / 갤러리 / 내 도감. 지역 팩과 폰 안 Gemini Nano 상태를 한 줄씩 보여 준다. */
public class MainActivity extends AppCompatActivity implements NatureAskApp.Listener {

    private TextView status;
    private TextView nanoStatus;
    private TextView learnStatus;
    private View cameraBtn;
    private View galleryBtn;
    private Uri pendingCameraUri;

    private final ActivityResultLauncher<Uri> takePicture =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), ok -> {
                if (ok && pendingCameraUri != null) {
                    openResult(pendingCameraUri, IdentifyPipeline.SOURCE_CAMERA);
                }
            });

    private final ActivityResultLauncher<PickVisualMediaRequest> pickMedia =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null) openResult(uri, IdentifyPipeline.SOURCE_GALLERY);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        status = findViewById(R.id.packStatus);
        nanoStatus = findViewById(R.id.nanoStatus);
        learnStatus = findViewById(R.id.learnStatus);
        learnStatus.setOnClickListener(v -> LearnDialog.show(this, this::updateLearnStatus));
        findViewById(R.id.statusChip).setOnClickListener(v -> PackDialog.show(this));
        updateVersion();
        cameraBtn = findViewById(R.id.btnCamera);
        galleryBtn = findViewById(R.id.btnGallery);
        cameraBtn.setOnClickListener(v -> launchCamera());
        galleryBtn.setOnClickListener(v -> pickMedia.launch(
                new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));
        findViewById(R.id.btnDex).setOnClickListener(v ->
                startActivity(new Intent(this, DexActivity.class)));
        findViewById(R.id.menuButton).setOnClickListener(this::showMenu);
        OfflineBadge.bind(this, findViewById(R.id.offlineBadge));
        if (savedInstanceState != null) {
            String u = savedInstanceState.getString("camera_uri");
            if (u != null) pendingCameraUri = Uri.parse(u);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pendingCameraUri != null) out.putString("camera_uri", pendingCameraUri.toString());
    }

    @Override
    protected void onStart() {
        super.onStart();
        NatureAskApp.get().addListener(this);
        updateVersion();
        DemoMode.applyWindow(this);
        HybridAi.nanoStatus(this::showNanoStatus);
        updateLearnStatus();
        updateRecent();
    }

    /** Up to three recent identifications as round thumbnails; tap opens the result. */
    private void updateRecent() {
        final android.content.Context ctx = getApplicationContext();
        final int px = Math.round(64 * getResources().getDisplayMetrics().density);
        NatureAskApp.worker().execute(() -> {
            java.util.List<aromisoft.android.product.speciesid.data.DexEntry> all;
            try {
                all = aromisoft.android.product.speciesid.data.DexDb.get(ctx).list();
            } catch (Throwable t) {
                return;
            }
            final java.util.List<long[]> ids = new java.util.ArrayList<>();
            final java.util.List<android.graphics.Bitmap> bms = new java.util.ArrayList<>();
            for (aromisoft.android.product.speciesid.data.DexEntry e : all) {
                if (bms.size() >= 3) break;
                if (e.photo == null) continue;
                File f = IdentifyPipeline.photoFile(ctx, e.photo);
                if (!f.exists()) continue;
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                int sample = 1;
                while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= px) sample *= 2;
                o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = sample;
                android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                if (bm == null) continue;
                bms.add(bm);
                ids.add(new long[]{e.id});
            }
            NatureAskApp.onMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                android.widget.LinearLayout row = findViewById(R.id.recentRow);
                row.removeAllViews();
                for (int i = 0; i < bms.size(); i++) {
                    android.widget.ImageView iv = new android.widget.ImageView(this);
                    iv.setImageBitmap(bms.get(i));
                    iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundResource(R.drawable.bg_thumb);
                    iv.setClipToOutline(true);
                    iv.setContentDescription(getString(R.string.recent_desc));
                    android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(px, px);
                    if (i > 0) lp.setMarginStart(px / 5);
                    final long id = ids.get(i)[0];
                    iv.setOnClickListener(v -> {
                        Intent it = new Intent(this, ResultActivity.class);
                        it.putExtra(ResultActivity.EXTRA_ENTRY_ID, id);
                        startActivity(it);
                    });
                    row.addView(iv, lp);
                }
                row.setVisibility(bms.isEmpty() ? View.GONE : View.VISIBLE);
                SampleDialog.bindLink(this, findViewById(R.id.sampleLink), bms.isEmpty() || DemoMode.on(this));
            });
        });
    }

    /** Learning loop summary: what the phone learned from cloud Gemini and how many cloud calls it saved. */
    private void updateLearnStatus() {
        final android.content.Context ctx = getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            LearnStore.Stats st;
            int sv;
            try {
                st = LearnStore.get(ctx).stats();
                sv = LearnStore.get(ctx).receipt().cloudCallsSaved();
            } catch (Throwable t) {
                return;
            }
            final LearnStore.Stats s = st;
            final int saved = sv;   // same number as the hybrid receipt
            NatureAskApp.onMain(() -> {
                if (isFinishing() || isDestroyed()) return;
                // Quiet until the phone has learned something.
                boolean any = s.species > 0 || saved > 0;
                learnStatus.setVisibility(any ? View.VISIBLE : View.GONE);
                if (any) {
                    learnStatus.setText(getString(R.string.learn_status,
                            getResources().getQuantityString(R.plurals.learn_plants, s.species, s.species),
                            getResources().getQuantityString(R.plurals.learn_saved, saved, saved)));
                }
            });
        });
    }

    @Override
    protected void onStop() {
        NatureAskApp.get().removeListener(this);
        super.onStop();
    }

    private void showNanoStatus(HybridAi.NanoStatus s) {
        if (isFinishing() || isDestroyed()) return;
        int res;
        switch (s) {
            case AVAILABLE: res = R.string.nano_ready; break;
            case DOWNLOADING: res = R.string.nano_downloading; break;
            case DOWNLOADABLE: res = R.string.nano_downloadable; break;
            default: res = R.string.nano_unavailable; break;
        }
        nanoStatus.setText(" · " + getString(res));
        nanoStatus.setVisibility(View.VISIBLE);
    }

    /** 홈 아래 '앱 버전 · 빌드 번호'. 화면 캡처로 어느 빌드인지 확인할 수 있게. */
    private void updateVersion() {
        ((TextView) findViewById(R.id.versionInfo)).setText(versionLine(this));
    }

    /** 빌드 정보(결과 화면도 같이 쓴다). */
    static String versionLine(android.content.Context c) {
        return c.getString(R.string.version_info, BuildConfig.VERSION_NAME, BuildConfig.DEV_BUILD);
    }

    @Override
    public void onEngineState(NatureAskApp.State state) {
        boolean ready = state == NatureAskApp.State.READY;
        cameraBtn.setEnabled(ready);
        galleryBtn.setEnabled(ready);
        cameraBtn.setAlpha(ready ? 1f : 0.5f);
        galleryBtn.setAlpha(ready ? 1f : 0.5f);
        switch (state) {
            case LOADING:
                status.setText(R.string.status_loading);
                break;
            case FAILED:
                status.setText(R.string.status_failed);
                break;
            case READY:
                updateVersion();
                Pack p = NatureAskApp.get().pack();
                status.setText(getString(R.string.status_ready,
                        PackLabels.title(this, p.manifest),
                        NumberFormat.getIntegerInstance().format(p.manifest.speciesCount)));
                break;
        }
    }

    private void launchCamera() {
        File dir = new File(getCacheDir(), "camera");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File f = new File(dir, "shot_" + System.currentTimeMillis() + ".jpg");
        pendingCameraUri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
        try {
            takePicture.launch(pendingCameraUri);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_camera_app, Toast.LENGTH_LONG).show();
        }
    }

    private void openResult(Uri uri, String source) {
        Intent i = new Intent(this, ResultActivity.class);
        i.setData(uri);
        i.putExtra(ResultActivity.EXTRA_SOURCE, source);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }

    private void showMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(0, 1, 0, R.string.menu_pack);
        m.getMenu().add(0, 6, 0, R.string.menu_language);
        m.getMenu().add(0, 3, 1, R.string.menu_learned);
        m.getMenu().add(0, 5, 1, R.string.menu_cloud_ai).setCheckable(true)
                .setChecked(HybridSettings.cloudAiConsent(this));
        m.getMenu().add(0, 7, 0, R.string.menu_sample);
        m.getMenu().add(0, 8, 2, R.string.menu_demo).setCheckable(true).setChecked(DemoMode.on(this));
        if (DemoMode.on(this)) m.getMenu().add(0, 9, 2, R.string.demo_reset);
        m.getMenu().add(0, 2, 2, R.string.menu_about);
        if (BuildConfig.DEBUG) m.getMenu().add(0, 4, 3, "Benchmark (debug)");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    PackDialog.show(this);
                    return true;
                case 2:
                    AboutDialog.show(this);
                    return true;
                case 3:
                    LearnDialog.show(this, this::updateLearnStatus);
                    return true;
                case 6: {
                    String[] codes = {aromisoft.android.product.speciesid.AppLang.KO, aromisoft.android.product.speciesid.AppLang.EN};
                    String cur = aromisoft.android.product.speciesid.AppLang.get(this);
                    new androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle(R.string.menu_language)
                            .setSingleChoiceItems(new String[]{"한국어", "English"},
                                    cur.equals(codes[1]) ? 1 : 0, (d, which) -> {
                                        d.dismiss();
                                        if (!codes[which].equals(cur)) {
                                            aromisoft.android.product.speciesid.AppLang.set(this, codes[which]);
                                        }
                                    })
                            .show();
                    return true;
                }
                case 5: {
                    boolean on = !HybridSettings.cloudAiConsent(this);
                    HybridSettings.setCloudAiConsent(this, on);
                    android.widget.Toast.makeText(this, on ? R.string.cloud_ai_on : R.string.cloud_ai_off,
                            android.widget.Toast.LENGTH_SHORT).show();
                    return true;
                }
                case 4:
                    startActivity(new Intent(this, BenchmarkActivity.class));
                    return true;
                case 7:
                    SampleDialog.show(this);
                    return true;
                case 8: {
                    boolean on = !DemoMode.on(this);
                    DemoMode.set(this, on);
                    DemoMode.applyWindow(this);
                    Toast.makeText(this, on ? R.string.demo_on : R.string.demo_off, Toast.LENGTH_SHORT).show();
                    updateRecent();
                    return true;
                }
                case 9:
                    DemoMode.confirmReset(this, () -> {
                        updateLearnStatus();
                        updateRecent();
                    });
                    return true;
            }
            return false;
        });
        m.show();
    }
}
