package aromisoft.android.product.speciesid.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PairAnswer;
import aromisoft.android.product.speciesid.engine.Preprocessor;
import aromisoft.android.product.speciesid.engine.Species;
import aromisoft.android.product.speciesid.geo.PhotoContext;
import aromisoft.android.product.speciesid.hybrid.HybridAi;
import aromisoft.android.product.speciesid.hybrid.NameResolver;
import aromisoft.android.product.speciesid.hybrid.RemoteSettings;
import aromisoft.android.product.speciesid.hybrid.Routing;
import aromisoft.android.product.speciesid.learn.LearnStore;
import aromisoft.android.product.speciesid.pack.Pack;

/**
 * Debug-only benchmark: measures step 1, Gemini Nano and cloud Gemini on the same labeled photos.
 *
 * Put photos in one folder per species, named by scientific name, under the app's files folder:
 *   adb push eval /sdcard/Android/data/aromisoft.android.product.speciesid/files/
 *   → files/eval/Zamioculcas zamiifolia/1.jpg ...
 * Each photo goes through step 1 (without learned memories), then Gemini Nano (on device only)
 * and cloud Gemini at the same time, exactly as the app's "hard case" route.
 * If the app cannot see files pushed there (newer Android versions), copy the folder anywhere on the
 * phone instead, e.g. adb push eval /sdcard/Download/NatureAskEval, and tap "Choose folder".
 * Results: results_*.csv in the same folder and a summary on screen. Nothing is saved to the dex or learned.
 */
public final class BenchmarkActivity extends AppCompatActivity {

    private static final int VERIFY_PHOTO_MAX = 512;
    private static final int EXPERT_PHOTO_MAX = 768;
    private static final int REQ_TREE = 41;
    private static final String PREFS = "benchmark";
    private static final String KEY_TREE = "tree";

    private TextView log;
    private Button startBtn;
    private volatile boolean running;
    private volatile boolean stop;
    /** Folder chosen with the system picker; null = the app's own files/eval folder. */
    private Uri tree;

    /** One labeled photo: the folder name is the truth. */
    static final class Photo {
        final String truth, name;
        final Uri uri;

        Photo(String truth, String name, Uri uri) {
            this.truth = truth;
            this.name = name;
            this.uri = uri;
        }
    }

    /** One photo's results. */
    private static final class Row {
        String file, truth;
        String level;
        boolean easy;
        String top1;
        boolean top1Ok, inTop5;
        double conf;
        int nanoChoice = Integer.MIN_VALUE;   // MIN_VALUE = error / not run
        String nanoPick;
        boolean nanoOk;
        long nanoMs;
        String nanoErr;
        String cloudSci;
        String cloudConf;
        String cloudResolved;   // pack species the cloud's name maps to (synonyms via GBIF)
        boolean cloudOk, cloudGenusOk;
        long cloudMs;
        String cloudErr;
    }

    private final List<Row> rows = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Gemini Nano refuses to run in the background (AICore BACKGROUND_USE_BLOCKED): keep the screen on.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        // Edge-to-edge (Android 15+): keep the buttons out from under the status bar.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars()
                            | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom);
            return insets;
        });
        startBtn = new Button(this);
        startBtn.setText("Start benchmark");
        startBtn.setOnClickListener(v -> {
            if (running) {
                stop = true;
                startBtn.setText("Stopping…");
            } else {
                begin();
            }
        });
        root.addView(startBtn);
        Button pickBtn = new Button(this);
        pickBtn.setText("Choose folder");
        pickBtn.setOnClickListener(v -> {
            if (running) return;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_TREE);
        });
        root.addView(pickBtn);
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_TREE, null);
        if (saved != null) tree = Uri.parse(saved);
        log = new TextView(this);
        log.setTextIsSelectable(true);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setTextSize(11);
        ScrollView sv = new ScrollView(this);
        sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        setTitle("Benchmark (debug)");
        showSource();
    }

    private void showSource() {
        List<Photo> own = listPhotos(evalDir());
        if (!own.isEmpty()) tree = null;   // the app's own folder wins when it has photos
        List<Photo> ps = own.isEmpty() && tree != null ? listTree(tree) : own;
        log.setText("Folder: " + (own.isEmpty() && tree != null ? tree.getLastPathSegment() : evalDir().getAbsolutePath()) + "\n"
                + "One sub-folder per species, named by scientific name.\n"
                + "Found " + ps.size() + " photos.\n"
                + (ps.isEmpty() ? "Tap \"Choose folder\" and pick the folder that holds the species folders.\n" : ""));
    }

    private List<Photo> currentPhotos() {
        List<Photo> own = listPhotos(evalDir());
        if (!own.isEmpty() || tree == null) return own;
        return listTree(tree);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TREE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // still usable for this session
        }
        SharedPreferences.Editor e = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        e.putString(KEY_TREE, u.toString()).apply();
        tree = u;
        List<Photo> ps = listTree(u);
        log.setText("Folder: " + u.getLastPathSegment() + "\n"
                + "One sub-folder per species, named by scientific name.\n"
                + "Found " + ps.size() + " photos.\n");
    }

    /** Children of a document folder: {documentId, displayName, mimeType}. */
    private List<String[]> children(Uri treeUri, String parentDocId) {
        List<String[]> out = new ArrayList<>();
        Uri q = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = getContentResolver().query(q, cols, null, null, null)) {
            while (c != null && c.moveToNext()) out.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
        } catch (Exception ignored) {
            // permission lost or folder gone → empty
        }
        return out;
    }

    private List<Photo> listTree(Uri treeUri) {
        List<Photo> out = new ArrayList<>();
        String rootId;
        try {
            rootId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Exception e) {
            return out;
        }
        List<String[]> species = children(treeUri, rootId);
        species.sort((a, b) -> a[1].compareTo(b[1]));
        for (String[] sd : species) {
            if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(sd[2])) continue;
            List<String[]> ps = children(treeUri, sd[0]);
            ps.sort((a, b) -> a[1].compareTo(b[1]));
            for (String[] p : ps) {
                if (isPhoto(p[1])) {
                    out.add(new Photo(sd[1], p[1], DocumentsContract.buildDocumentUriUsingTree(treeUri, p[0])));
                }
            }
        }
        return out;
    }

    private static boolean isPhoto(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp");
    }

    @Override
    protected void onDestroy() {
        stop = true;
        super.onDestroy();
    }

    private File evalDir() {
        return new File(getExternalFilesDir(null), "eval");
    }

    private static List<Photo> listPhotos(File dir) {
        List<Photo> out = new ArrayList<>();
        File[] species = dir.listFiles(File::isDirectory);
        if (species == null) return out;
        Arrays.sort(species);
        for (File sd : species) {
            File[] ps = sd.listFiles(f -> isPhoto(f.getName()));
            if (ps == null) continue;
            Arrays.sort(ps);
            for (File p : ps) out.add(new Photo(sd.getName(), p.getName(), Uri.fromFile(p)));
        }
        return out;
    }

    private void begin() {
        final List<Photo> photos = currentPhotos();
        final Uri csvTree = listPhotos(evalDir()).isEmpty() ? tree : null;
        if (photos.isEmpty()) {
            append("No photos found.");
            return;
        }
        if (LearnBench.isLearningSet(photos)) {
            beginLearning(photos, csvTree);
            return;
        }
        running = true;
        stop = false;
        rows.clear();
        startBtn.setText("Stop");
        final String stamp = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(new Date());
        final String csvName = "results_" + stamp + ".csv";
        new Thread(() -> {
            for (int i = 0; i < photos.size() && !stop; i++) {
                Photo ph = photos.get(i);
                Row r = runOne(ph.truth, ph.name, ph.uri);
                rows.add(r);
                final String line = String.format(Locale.ROOT, "%d/%d %s | s1 %s %s | nano %s | cloud %s",
                        i + 1, photos.size(), r.truth, r.level, r.top1Ok ? "OK" : "x",
                        r.nanoErr != null ? "err" : r.nanoOk ? "OK" : String.valueOf(r.nanoChoice),
                        r.cloudErr != null ? "err" : r.cloudOk ? "OK" : String.valueOf(r.cloudSci));
                NatureAskApp.onMain(() -> append(line));
            }
            final String summary = summary(rows);
            String saved;
            try {
                if (csvTree != null) {
                    Uri parent = DocumentsContract.buildDocumentUriUsingTree(csvTree,
                            DocumentsContract.getTreeDocumentId(csvTree));
                    Uri doc = DocumentsContract.createDocument(getContentResolver(), parent, "text/csv", csvName);
                    if (doc == null) throw new IOException("cannot create " + csvName);
                    try (OutputStream os = getContentResolver().openOutputStream(doc)) {
                        if (os == null) throw new IOException("cannot open " + csvName);
                        writeCsv(new PrintWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8)), rows);
                    }
                    saved = "CSV: " + csvName + " (in the chosen folder)";
                } else {
                    File csv = new File(evalDir(), csvName);
                    writeCsv(new PrintWriter(new FileWriter(csv)), rows);
                    saved = "CSV: " + csv.getAbsolutePath();
                }
            } catch (IOException e) {
                saved = "CSV failed: " + e;
            }
            final String msg = saved;
            NatureAskApp.onMain(() -> {
                append("\n" + summary + "\n" + msg);
                running = false;
                startBtn.setText("Start benchmark");
            });
        }, "benchmark").start();
    }

    /** Learning benchmark: photo pairs (<obs>_a / <obs>_b), see LearnBench. */
    private void beginLearning(List<Photo> photos, Uri csvTree) {
        running = true;
        stop = false;
        startBtn.setText("Stop");
        append("Learning benchmark: " + photos.size() / 2 + " plants (two photos each).");
        final String csvName = "learn_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(new Date()) + ".csv";
        new Thread(() -> {
            List<LearnBench.Row> lr = LearnBench.run(this, photos,
                    s -> NatureAskApp.onMain(() -> append(s)), () -> stop);
            final String summary = LearnBench.summary(lr);
            String saved;
            try {
                if (csvTree != null) {
                    Uri parent = DocumentsContract.buildDocumentUriUsingTree(csvTree,
                            DocumentsContract.getTreeDocumentId(csvTree));
                    Uri doc = DocumentsContract.createDocument(getContentResolver(), parent, "text/csv", csvName);
                    if (doc == null) throw new IOException("cannot create " + csvName);
                    try (OutputStream os = getContentResolver().openOutputStream(doc)) {
                        if (os == null) throw new IOException("cannot open " + csvName);
                        LearnBench.writeCsv(new PrintWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8)), lr);
                    }
                    saved = "CSV: " + csvName + " (in the chosen folder)";
                } else {
                    File csv = new File(evalDir(), csvName);
                    try (PrintWriter w = new PrintWriter(new FileWriter(csv))) {
                        LearnBench.writeCsv(w, lr);
                    }
                    saved = "CSV: " + csv.getAbsolutePath();
                }
            } catch (IOException e) {
                saved = "CSV failed: " + e;
            }
            final String msg = saved;
            NatureAskApp.onMain(() -> {
                append("\n" + summary + "\n" + msg);
                running = false;
                startBtn.setText("Start benchmark");
            });
        }, "learn-benchmark").start();
    }

    private Row runOne(String truth, String photoName, Uri photo) {
        Row r = new Row();
        r.file = truth + "/" + photoName;
        r.truth = truth;
        try {
            Bitmap bm = Preprocessor.decode(getContentResolver(), photo, Preprocessor.DECODE_MIN_SHORT);
            IdentifyPipeline.Outcome o = IdentifyPipeline.identify(bm, new PhotoContext(Double.NaN, Double.NaN, 0, "none"), false);
            Identifier id = o.engine.pack.identifier;
            IdResult res = o.result;
            boolean pair = PairAnswer.of(res, id.config()) != null;
            r.level = pair ? "PAIR" : res.level.name();
            r.easy = Routing.isEasy(res, pair);
            Species top = id.species(res.candidates.get(0).row);
            r.top1 = top.scientific;
            r.conf = res.confidence;
            r.top1Ok = same(top.scientific, truth);
            for (IdResult.Candidate c : res.top(5)) if (same(id.species(c.row).scientific, truth)) r.inTop5 = true;

            // Gemini Nano (on device only) and cloud Gemini on every photo, so both can be measured;
            // the summary then applies the app's routing rules.
            final List<Species> shown = HybridPanel.shownFor(res, id, pair);
            final List<String> options = new ArrayList<>();
            for (Species sp : shown) options.add(HybridPanel.promptName(sp));
            final int[] order = HybridPanel.shuffledOrder(options.size(), photoName.hashCode());
            final List<String> names = new ArrayList<>();
            final List<Integer> pcts = new ArrayList<>();
            final List<IdResult.Candidate> top5 = res.top(5);
            for (IdResult.Candidate c : top5) {
                names.add(HybridPanel.promptName(id.species(c.row)));
                pcts.add((int) Math.round(c.prob * 100));
            }
            Pack pack = NatureAskApp.get().pack();
            String region = HybridAi.regionName(pack != null ? pack.manifest.region : null);
            Bitmap small = scale(bm, VERIFY_PHOTO_MAX);
            Bitmap medium = scale(bm, EXPERT_PHOTO_MAX);
            CountDownLatch done = new CountDownLatch(2);
            HybridAi.verify(small, options, order, null, false, new HybridAi.Callback<HybridAi.Verdict>() {
                @Override
                public void onResult(HybridAi.Verdict v) {
                    r.nanoChoice = v.choice;
                    r.nanoMs = v.ms;
                    if (v.choice >= 1 && v.choice <= shown.size()) {
                        r.nanoPick = shown.get(v.choice - 1).scientific;
                        r.nanoOk = same(r.nanoPick, truth);
                    }
                    done.countDown();
                }

                @Override
                public void onError(Throwable error) {
                    r.nanoErr = HybridAi.describe(error);
                    done.countDown();
                }
            });
            // Same rule as the app (prompt variant B only when Remote Config turns it on).
            boolean weak = RemoteSettings.flag(RemoteSettings.WEAK_CANDIDATE_HINTS)
                    && !pair && res.level != IdResult.Level.SPECIES;
            final HybridAi.Expert[] expert = new HybridAi.Expert[1];
            HybridAi.explain(medium, names, pcts, region, null, false, weak, new HybridAi.Callback<HybridAi.Expert>() {
                @Override
                public void onResult(HybridAi.Expert x) {
                    expert[0] = x;
                    done.countDown();
                }

                @Override
                public void onError(Throwable error) {
                    r.cloudErr = HybridAi.describe(error);
                    done.countDown();
                }
            });
            if (!done.await(90, TimeUnit.SECONDS)) {
                if (r.nanoChoice == Integer.MIN_VALUE && r.nanoErr == null) r.nanoErr = "WAIT";
                if (expert[0] == null && r.cloudErr == null) r.cloudErr = "WAIT";
            }
            HybridAi.Expert x = expert[0];
            if (x != null) {
                r.cloudMs = x.ms;
                r.cloudConf = x.confidence;
                String sci = x.scientific;
                if ((sci == null || sci.isEmpty()) && x.candidate >= 1 && x.candidate <= top5.size()) {
                    sci = id.species(top5.get(x.candidate - 1).row).scientific;
                }
                r.cloudSci = sci;
                // Older names and synonyms count when GBIF maps them to the same species (as in the app).
                Species cs = NameResolver.resolve(id, sci);
                Species ts = NameResolver.local(id, truth);
                r.cloudResolved = cs != null ? cs.scientific : null;
                r.cloudOk = cs != null && ts != null ? cs.row == ts.row : same(sci, truth);
                r.cloudGenusOk = genus(cs != null ? cs.scientific : sci).equals(genus(truth));
                if (x.source != HybridAi.Source.IN_CLOUD) r.cloudErr = "OFFLINE_FALLBACK";
            }
        } catch (Throwable t) {
            r.level = "ERROR:" + t.getClass().getSimpleName();
        }
        return r;
    }

    static Bitmap scale(Bitmap bm, int maxSide) {
        int w = bm.getWidth(), h = bm.getHeight(), m = Math.max(w, h);
        if (m <= maxSide) return bm;
        float k = maxSide / (float) m;
        return Bitmap.createScaledBitmap(bm, Math.round(w * k), Math.round(h * k), true);
    }

    static boolean same(String a, String b) {
        return a != null && b != null && LearnStore.key(a).equals(LearnStore.key(b));
    }

    private static String genus(String s) {
        String k = LearnStore.key(s);
        int sp = k.indexOf(' ');
        return sp < 0 ? k : k.substring(0, sp);
    }

    /** The numbers that decide the routing (see README "Measured accuracy"). */
    static String summary(List<Row> rows) {
        int n = 0, top1 = 0, top5 = 0, species = 0, speciesOk = 0;
        int easy = 0, easyNanoAgree = 0, easyNanoAgreeOk = 0;
        int nanoRan = 0, nanoPicked = 0, nanoPickOk = 0, nanoNone = 0;
        int cloudRan = 0, cloudOk = 0, cloudGenusOk = 0;
        int both = 0, bothOk = 0;
        int routedOk = 0, routedCloud = 0, deviceOnlyOk = 0;
        int sure = 0, sureOk = 0, unsure = 0, unsureOk = 0, cloudHigh = 0, cloudHighOk = 0;
        for (Row r : rows) {
            if (r.level == null || r.level.startsWith("ERROR")) continue;
            n++;
            if (r.top1Ok) top1++;
            if (r.inTop5) top5++;
            if ("SPECIES".equals(r.level)) {
                species++;
                if (r.top1Ok) speciesOk++;
            }
            boolean nanoOkRun = r.nanoErr == null && r.nanoChoice != Integer.MIN_VALUE;
            if (nanoOkRun) {
                nanoRan++;
                if (r.nanoChoice == 0) nanoNone++;
                if (r.nanoPick != null) {
                    nanoPicked++;
                    if (r.nanoOk) nanoPickOk++;
                }
            }
            boolean cloudRun = r.cloudErr == null && r.cloudSci != null;
            if (cloudRun) {
                cloudRan++;
                if (r.cloudOk) cloudOk++;
                if (r.cloudGenusOk) cloudGenusOk++;
            }
            if (nanoOkRun && cloudRun && r.nanoPick != null && same(r.nanoPick, r.cloudResolved != null ? r.cloudResolved : r.cloudSci)) {
                both++;
                if (r.cloudOk) bothOk++;
            }
            // Routing: easy + Nano agrees with step-1 top → settled on the phone; everything else → cloud.
            boolean settled = r.easy && nanoOkRun && r.nanoChoice == 1;
            if (r.easy) {
                easy++;
                if (settled) {
                    easyNanoAgree++;
                    if (r.top1Ok) easyNanoAgreeOk++;
                }
            }
            boolean finalOk = settled ? r.top1Ok : r.cloudOk;
            if (finalOk) routedOk++;
            if (!settled) routedCloud++;
            if (cloudRun && "high".equals(r.cloudConf)) {
                cloudHigh++;
                if (r.cloudOk) cloudHighOk++;
            }
            // What the app shows: settled on the phone = sure; cloud answers are sure only when "high".
            boolean shownSure = settled || (cloudRun && "high".equals(r.cloudConf));
            if (shownSure) {
                sure++;
                if (finalOk) sureOk++;
            } else {
                unsure++;
                if (finalOk) unsureOk++;
            }
            boolean deviceAnswerOk = nanoOkRun && r.nanoPick != null ? r.nanoOk : r.top1Ok;
            if (deviceAnswerOk) deviceOnlyOk++;
        }
        return "== Summary (" + n + " photos) ==\n"
                + line("Step 1 top-1 correct", top1, n)
                + line("Step 1 truth in top 5", top5, n)
                + line("Step 1 species-level answers", species, n)
                + line("  … of which correct", speciesOk, species)
                + line("Nano picked a candidate", nanoPicked, nanoRan)
                + line("  … of which correct", nanoPickOk, nanoPicked)
                + line("Nano said 'none of these'", nanoNone, nanoRan)
                + line("Cloud species correct", cloudOk, cloudRan)
                + line("Cloud genus correct", cloudGenusOk, cloudRan)
                + line("Cloud 'high' confidence", cloudHigh, cloudRan)
                + line("  … of which correct", cloudHighOk, cloudHigh)
                + line("Nano and cloud agree", both, n)
                + line("  … of which correct", bothOk, both)
                + line("Easy cases (step 1 species-level)", easy, n)
                + line("  … Nano agreed (settled on phone)", easyNanoAgree, easy)
                + line("  … … of which correct  ← key number", easyNanoAgreeOk, easyNanoAgree)
                + line("Routing: final answer correct", routedOk, n)
                + line("Routing: photos sent to cloud", routedCloud, n)
                + line("Shown as sure", sure, n)
                + line("  … of which correct", sureOk, sure)
                + line("Shown as 'Not sure · add a photo'", unsure, n)
                + line("  … of which correct", unsureOk, unsure)
                + line("Phone only (no cloud) correct", deviceOnlyOk, n);
    }

    static String line(String label, int k, int of) {
        return String.format(Locale.ROOT, "%-42s %4d / %-4d %5.1f%%\n", label, k, of, of == 0 ? 0 : 100.0 * k / of);
    }

    private static void writeCsv(PrintWriter out, List<Row> rows) throws IOException {
        try (PrintWriter w = out) {
            w.println("file,truth,level,easy,step1_top1,step1_ok,in_top5,confidence,nano_choice,nano_pick,nano_ok,nano_ms,nano_err,"
                    + "cloud_scientific,cloud_resolved,cloud_conf,cloud_ok,cloud_genus_ok,cloud_ms,cloud_err");
            for (Row r : rows) {
                w.println(String.join(",", q(r.file), q(r.truth), q(r.level), b(r.easy), q(r.top1), b(r.top1Ok), b(r.inTop5),
                        String.format(Locale.ROOT, "%.3f", r.conf),
                        r.nanoChoice == Integer.MIN_VALUE ? "" : String.valueOf(r.nanoChoice), q(r.nanoPick), b(r.nanoOk),
                        String.valueOf(r.nanoMs), q(r.nanoErr), q(r.cloudSci), q(r.cloudResolved), q(r.cloudConf), b(r.cloudOk), b(r.cloudGenusOk),
                        String.valueOf(r.cloudMs), q(r.cloudErr)));
            }
        }
    }

    private static String q(String s) {
        return s == null ? "" : "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String b(boolean v) {
        return v ? "1" : "0";
    }

    private void append(String s) {
        log.append(s + "\n");
        View p = (View) log.getParent();
        if (p instanceof ScrollView) ((ScrollView) p).post(() -> ((ScrollView) p).fullScroll(View.FOCUS_DOWN));
    }
}
