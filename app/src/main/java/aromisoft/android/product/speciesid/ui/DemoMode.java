package aromisoft.android.product.speciesid.ui;

import android.app.Activity;
import android.content.Context;
import android.view.WindowManager;

import androidx.appcompat.app.AlertDialog;

import java.util.List;

import aromisoft.android.product.speciesid.IdentifyPipeline;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.data.DexDb;
import aromisoft.android.product.speciesid.data.DexEntry;
import aromisoft.android.product.speciesid.learn.LearnStore;

/**
 * Demo mode (menu, off by default) for recording the submission video:
 * <ul>
 *   <li>the hybrid route ("Phone 0.3 s → Gemini Nano 3 s…") is shown live under the answer,</li>
 *   <li>the screen stays on (Gemini Nano refuses to run while the screen is off),</li>
 *   <li>the sample-photo link stays on the home screen,</li>
 *   <li>"Reset demo" starts a take from a clean phone.</li>
 * </ul>
 */
public final class DemoMode {
    private DemoMode() {}

    private static android.content.SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    public static boolean on(Context c) {
        return p(c).getBoolean("demo_mode", false);
    }

    public static void set(Context c, boolean on) {
        p(c).edit().putBoolean("demo_mode", on).apply();
    }

    /** Keeps the screen on while demo mode is on. Call from onStart. */
    public static void applyWindow(Activity a) {
        if (on(a)) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /**
     * Forgets what the phone learned, the hybrid receipt and the field guide (photos included), so
     * the learning scene can be recorded again. Plant cards are kept: offline questions still work.
     */
    public static void confirmReset(Activity a, Runnable done) {
        new AlertDialog.Builder(a)
                .setTitle(R.string.demo_reset)
                .setMessage(R.string.demo_reset_confirm)
                .setPositiveButton(R.string.demo_reset_ok, (d, w) -> {
                    final Context ctx = a.getApplicationContext();
                    NatureAskApp.worker().execute(() -> {
                        try {
                            DexDb dex = DexDb.get(ctx);
                            List<DexEntry> all = dex.list();
                            for (DexEntry e : all) {
                                dex.delete(e.id);
                                if (e.photo != null) {
                                    //noinspection ResultOfMethodCallIgnored
                                    IdentifyPipeline.photoFile(ctx, e.photo).delete();
                                }
                                if (e.photo2 != null) {
                                    //noinspection ResultOfMethodCallIgnored
                                    IdentifyPipeline.photoFile(ctx, e.photo2).delete();
                                }
                            }
                            LearnStore store = LearnStore.get(ctx);
                            store.forgetAll();
                            store.clearReceipt();
                        } catch (Throwable ignored) {
                            // best effort
                        }
                        NatureAskApp.onMain(() -> {
                            android.widget.Toast.makeText(ctx, R.string.demo_reset_done,
                                    android.widget.Toast.LENGTH_SHORT).show();
                            if (done != null) done.run();
                        });
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
