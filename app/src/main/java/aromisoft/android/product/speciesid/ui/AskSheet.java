package aromisoft.android.product.speciesid.ui;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import aromisoft.android.product.speciesid.AppLang;
import aromisoft.android.product.speciesid.NatureAskApp;
import aromisoft.android.product.speciesid.R;
import aromisoft.android.product.speciesid.hybrid.HybridAi;
import aromisoft.android.product.speciesid.hybrid.HybridSettings;
import aromisoft.android.product.speciesid.hybrid.Knowledge;
import aromisoft.android.product.speciesid.hybrid.RemoteSettings;
import aromisoft.android.product.speciesid.learn.LearnStore;

/**
 * Follow-up questions about the identified plant ("Is it safe for my cat?").
 *
 * Cloud Gemini fetches the plant card once; after that Gemini Nano answers every question on the
 * phone from that card alone, so it also works in airplane mode. Phones without Nano get the
 * answer from the cloud when online. Without a card the sheet says so instead of guessing.
 */
final class AskSheet {
    private AskSheet() {}

    static void show(Activity a, String scientific, String name) {
        BottomSheetDialog d = new BottomSheetDialog(a);
        View v = LayoutInflater.from(a).inflate(R.layout.sheet_ask, null, false);
        d.setContentView(v);
        ((TextView) v.findViewById(R.id.askTitle)).setText(a.getString(R.string.ask_title, name));
        EditText input = v.findViewById(R.id.askInput);
        LinearLayout chips = v.findViewById(R.id.askChips);
        int[] suggested = {R.string.ask_q_pets, R.string.ask_q_care, R.string.ask_q_toxic};
        int pad = Math.round(12 * a.getResources().getDisplayMetrics().density);
        for (int q : suggested) {
            TextView c = new TextView(a);
            c.setText(q);
            c.setTextSize(13);
            c.setTextColor(a.getColor(R.color.ai_badge));
            c.setBackgroundResource(R.drawable.bg_pill_ai);
            c.setPadding(pad, pad / 2, pad, pad / 2);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(pad / 2);
            c.setOnClickListener(x -> ask(a, v, scientific, name, a.getString(q)));
            chips.addView(c, lp);
        }
        v.findViewById(R.id.askSend).setOnClickListener(x -> submit(a, v, input, scientific, name));
        input.setOnEditorActionListener((tv, actionId, ev) -> {
            boolean send = actionId == EditorInfo.IME_ACTION_SEND
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN);
            if (send) submit(a, v, input, scientific, name);
            return send;
        });
        d.show();
    }

    private static void submit(Activity a, View v, EditText input, String sci, String name) {
        String q = input.getText().toString().trim();
        if (q.isEmpty()) return;
        input.setText("");
        ask(a, v, sci, name, q);
    }

    /** One question and its answer bubble in the conversation. */
    private static final class Turn {
        final TextView answer;
        final TextView meta;
        final View dots;

        Turn(TextView answer, TextView meta, View dots) {
            this.answer = answer;
            this.meta = meta;
            this.dots = dots;
        }
    }

    private static Turn addTurn(Activity a, View v, String question) {
        LinearLayout thread = v.findViewById(R.id.askThread);
        float dp = a.getResources().getDisplayMetrics().density;
        int pad = Math.round(12 * dp);

        TextView q = new TextView(a);
        q.setText(question);
        q.setTextSize(15);
        q.setTextColor(a.getColor(R.color.ink));
        q.setBackgroundResource(R.drawable.bg_bubble_user);
        q.setPadding(pad, pad * 3 / 4, pad, pad * 3 / 4);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        qlp.gravity = android.view.Gravity.END;
        qlp.topMargin = thread.getChildCount() == 0 ? 0 : pad;
        qlp.setMarginStart(Math.round(48 * dp));
        thread.addView(q, qlp);

        LinearLayout bubble = new LinearLayout(a);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setBackgroundResource(R.drawable.bg_bubble_ai);
        bubble.setPadding(pad, pad * 3 / 4, pad, pad * 3 / 4);
        ShimmerTextView dots = new ShimmerTextView(a);
        dots.setText(R.string.ask_thinking);
        dots.setTextSize(14);
        dots.setTextColor(a.getColor(R.color.ink_muted));
        dots.setShimmering(true);
        bubble.addView(dots);
        TextView ans = new TextView(a);
        ans.setTextSize(15);
        ans.setLineSpacing(0, 1.2f);
        ans.setTextColor(a.getColor(R.color.ink));
        ans.setVisibility(View.GONE);
        bubble.addView(ans);
        TextView meta = new TextView(a);
        meta.setTextSize(11);
        meta.setTextColor(a.getColor(R.color.ai_badge));
        meta.setPadding(0, pad / 2, 0, 0);
        meta.setVisibility(View.GONE);
        bubble.addView(meta);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = pad / 2;
        blp.setMarginEnd(Math.round(32 * dp));
        thread.addView(bubble, blp);

        // Keep the conversation at most ~360dp tall so the text box stays on screen.
        View scroll = v.findViewById(R.id.askScroll);
        scroll.post(() -> {
            int max = Math.round(360 * dp);
            android.view.ViewGroup.LayoutParams lp = scroll.getLayoutParams();
            if (thread.getHeight() > max && lp.height != max) {
                lp.height = max;
                scroll.setLayoutParams(lp);
            }
            ((android.widget.ScrollView) scroll).fullScroll(View.FOCUS_DOWN);
        });
        return new Turn(ans, meta, dots);
    }

    private static void ask(Activity a, View v, String sci, String name, String question) {
        final Turn turn = addTurn(a, v, question);
        final boolean korean = AppLang.KO.equals(AppLang.get(a));
        final boolean online = HybridAi.isOnline(a);
        final boolean cloudAllowed = HybridSettings.cloudAiConsent(a) && online;
        final android.content.Context ctx = a.getApplicationContext();
        NatureAskApp.worker().execute(() -> {
            Knowledge cached = LearnStore.get(ctx).knowledge(sci, korean ? "ko" : "en");
            NatureAskApp.onMain(() -> {
                if (a.isFinishing()) return;
                if (cached != null) {
                    answer(a, v, turn, cached, name, question, korean, cloudAllowed);
                } else if (cloudAllowed && RemoteSettings.flag(RemoteSettings.KNOWLEDGE_ENABLED)) {
                    // No plant card yet: get it once from the cloud, then answer on the phone.
                    HybridAi.knowledge(sci, name, korean, new HybridAi.Callback<Knowledge>() {
                        @Override
                        public void onResult(Knowledge k) {
                            NatureAskApp.worker().execute(() -> LearnStore.get(ctx).putKnowledge(k));
                            answer(a, v, turn, k, name, question, korean, cloudAllowed);
                        }

                        @Override
                        public void onError(Throwable error) {
                            done(v, turn, a.getString(HybridAi.kind(error) == HybridAi.ErrorKind.QUOTA
                                    ? R.string.ask_quota : R.string.ask_failed), null);
                        }
                    });
                } else {
                    done(v, turn, a.getString(R.string.ask_no_card), null);
                }
            });
        });
    }

    private static void answer(Activity a, View v, Turn turn, Knowledge k, String name, String question,
                               boolean korean, boolean cloudAllowed) {
        final boolean[] streamed = {false};
        HybridAi.askStream(k, name, question, korean, cloudAllowed, new HybridAi.StreamCallback() {
            @Override
            public void onPartial(String soFar) {
                if (!streamed[0]) {
                    streamed[0] = true;
                    ((ShimmerTextView) turn.dots).setShimmering(false);
                    turn.dots.setVisibility(View.GONE);
                    turn.answer.setVisibility(View.VISIBLE);
                }
                turn.answer.setText(soFar);
                View scroll = v.findViewById(R.id.askScroll);
                if (scroll instanceof android.widget.ScrollView) {
                    ((android.widget.ScrollView) scroll).fullScroll(View.FOCUS_DOWN);
                }
            }

            @Override
            public void onResult(HybridAi.Answer r) {
                final android.content.Context ctx = a.getApplicationContext();
                NatureAskApp.worker().execute(() -> {
                    try {
                        LearnStore.get(ctx).recordAsk(r.source == HybridAi.Source.ON_DEVICE, r.ms);
                    } catch (Throwable ignored) {
                        // the receipt is a nice-to-have
                    }
                });
                String secs = String.format(java.util.Locale.ROOT, "%.1f", r.ms / 1000.0);
                String m = a.getString(r.source == HybridAi.Source.ON_DEVICE ? R.string.ask_meta_device
                        : R.string.ask_meta_cloud, secs);
                String text = r.text.isEmpty() ? a.getString(R.string.ask_failed) : r.text;
                if (streamed[0]) finish(v, turn, text, m);
                else done(v, turn, text, m);
            }

            @Override
            public void onError(Throwable error) {
                HybridAi.ErrorKind kind = HybridAi.kind(error);
                done(v, turn, a.getString(kind == HybridAi.ErrorKind.DEVICE_UNAVAILABLE ? R.string.ask_no_nano
                        : kind == HybridAi.ErrorKind.QUOTA ? R.string.ask_quota : R.string.ask_failed), null);
            }
        });
    }

    /** After a streamed answer: final (cleaned) text and the source line, no typewriter. */
    private static void finish(View v, Turn turn, String text, String meta) {
        turn.answer.setText(text);
        turn.meta.setVisibility(meta != null ? View.VISIBLE : View.GONE);
        turn.meta.setText(meta != null ? meta : "");
        View scroll = v.findViewById(R.id.askScroll);
        if (scroll instanceof android.widget.ScrollView) {
            ((android.widget.ScrollView) scroll).fullScroll(View.FOCUS_DOWN);
        }
    }

    /** Shows the answer with a short typewriter effect, then the source line. */
    private static void done(View v, Turn turn, String text, String meta) {
        ((ShimmerTextView) turn.dots).setShimmering(false);
        turn.dots.setVisibility(View.GONE);
        turn.answer.setVisibility(View.VISIBLE);
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final int step = Math.max(1, text.length() / 40);   // whole answer in about 0.6 s
        final View scroll = v.findViewById(R.id.askScroll);
        Runnable tick = new Runnable() {
            int shown = 0;

            @Override
            public void run() {
                shown = Math.min(text.length(), shown + step);
                turn.answer.setText(text.substring(0, shown));
                if (shown < text.length()) {
                    h.postDelayed(this, 15);
                } else {
                    turn.meta.setVisibility(meta != null ? View.VISIBLE : View.GONE);
                    turn.meta.setText(meta != null ? meta : "");
                    ((android.widget.ScrollView) scroll).fullScroll(View.FOCUS_DOWN);
                }
            }
        };
        h.post(tick);
    }
}
