package aromisoft.android.product.speciesid.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.animation.LinearInterpolator;

import androidx.appcompat.widget.AppCompatTextView;

import aromisoft.android.product.speciesid.R;

/**
 * Text with a moving Gemini-gradient shimmer, used while an AI is working ("Gemini Nano checking…").
 * Call {@link #setShimmering(boolean)}; when off it is an ordinary TextView.
 */
public class ShimmerTextView extends AppCompatTextView {
    private ValueAnimator animator;
    private LinearGradient gradient;
    private final Matrix matrix = new Matrix();
    private float shift;
    private boolean shimmering;

    public ShimmerTextView(Context c) {
        super(c);
    }

    public ShimmerTextView(Context c, AttributeSet a) {
        super(c, a);
    }

    public ShimmerTextView(Context c, AttributeSet a, int s) {
        super(c, a, s);
    }

    public void setShimmering(boolean on) {
        if (on == shimmering) return;
        shimmering = on;
        if (on) {
            start();
        } else {
            stop();
        }
    }

    private void start() {
        buildGradient(getWidth());
        if (animator == null) {
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(1600);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                shift = (float) a.getAnimatedValue();
                invalidate();
            });
        }
        animator.start();
    }

    private void stop() {
        if (animator != null) animator.cancel();
        getPaint().setShader(null);
        gradient = null;
        invalidate();
    }

    private void buildGradient(int w) {
        if (w <= 0) return;
        int base = getCurrentTextColor();
        gradient = new LinearGradient(0, 0, w, 0,
                new int[]{base, getContext().getColor(R.color.gem_1), getContext().getColor(R.color.gem_2),
                        getContext().getColor(R.color.gem_3), base},
                new float[]{0f, 0.35f, 0.5f, 0.65f, 1f}, Shader.TileMode.CLAMP);
        getPaint().setShader(gradient);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (shimmering) buildGradient(w);
    }

    @Override
    protected void onDraw(android.graphics.Canvas canvas) {
        if (shimmering && gradient == null) buildGradient(getWidth());
        if (gradient != null) {
            float w = getWidth();
            matrix.setTranslate((shift * 2f - 1f) * w, 0);   // sweep from left to right
            gradient.setLocalMatrix(matrix);
        }
        super.onDraw(canvas);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) animator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (shimmering && animator != null) animator.start();
    }
}
