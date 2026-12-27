package io.github.hyperos.truerotationlock;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Custom smooth glass-styled toggle switch with DayNight support.
 */
public final class GlassSwitchView extends View {
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    private final int trackOffColor;
    private final int trackOnColor;
    private final int thumbColor;
    private final int strokeColor;
    private final float density;

    private boolean checked = false;
    private float progress = 0f;
    private ValueAnimator animator;

    public GlassSwitchView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        trackOffColor = context.getColor(R.color.switch_track_off);
        trackOnColor = context.getColor(R.color.switch_track_on);
        thumbColor = context.getColor(R.color.switch_thumb);
        strokeColor = context.getColor(R.color.glass_card_stroke);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(1f * density);
        thumbPaint.setColor(thumbColor);
        thumbPaint.setShadowLayer(3f * density, 0f, 1.5f * density, 0x33000000);
        setClickable(false);
        setFocusable(false);
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean isChecked, boolean animate) {
        if (this.checked == isChecked && (!animate || animator == null)) {
            this.progress = isChecked ? 1f : 0f;
            invalidate();
            return;
        }
        this.checked = isChecked;
        if (animator != null) {
            animator.cancel();
        }
        float target = isChecked ? 1f : 0f;
        if (!animate) {
            this.progress = target;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(progress, target);
        animator.setDuration(180L);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = Math.round(48f * density);
        int h = Math.round(28f * density);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float pad = 1f * density;
        trackRect.set(pad, pad, w - pad, h - pad);
        float radius = (h - 2f * pad) / 2f;

        trackPaint.setColor(blendColor(trackOffColor, trackOnColor, progress));
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

        strokePaint.setColor(strokeColor);
        canvas.drawRoundRect(trackRect, radius, radius, strokePaint);

        float thumbMargin = 3.5f * density;
        float thumbRadius = (h - 2f * thumbMargin) / 2f;
        float minCx = thumbMargin + thumbRadius;
        float maxCx = w - thumbMargin - thumbRadius;
        float cx = minCx + (maxCx - minCx) * progress;
        float cy = h / 2f;
        canvas.drawCircle(cx, cy, thumbRadius, thumbPaint);
    }

    private static int blendColor(int from, int to, float ratio) {
        float inv = 1f - ratio;
        int a = Math.round(Color.alpha(from) * inv + Color.alpha(to) * ratio);
        int r = Math.round(Color.red(from) * inv + Color.red(to) * ratio);
        int g = Math.round(Color.green(from) * inv + Color.green(to) * ratio);
        int b = Math.round(Color.blue(from) * inv + Color.blue(to) * ratio);
        return Color.argb(a, r, g, b);
    }
}
