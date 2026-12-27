package io.github.hyperos.truerotationlock;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Multi-layer Liquid Glass surface drawable:
 * - 135° translucent glass fill gradient
 * - Top specular sheen band
 * - Asymmetric Fresnel rim border (bright upper-left highlight -> soft lower-right reflection)
 */
public final class LiquidGlassDrawable extends Drawable {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF sheenRect = new RectF();

    private final float radiusPx;
    private final float strokeWidthPx;
    private final int fillTop;
    private final int fillBottom;
    private final int rimStart;
    private final int rimMid;
    private final int rimEnd;
    private final int sheenTop;

    public LiquidGlassDrawable(Context context, float radiusDp, boolean elevated, boolean accentRim) {
        float d = context.getResources().getDisplayMetrics().density;
        this.radiusPx = radiusDp * d;
        this.strokeWidthPx = 1.15f * d;

        this.fillTop = context.getColor(elevated ? R.color.glass_elevated_top : R.color.glass_fill_top);
        this.fillBottom = context.getColor(elevated ? R.color.glass_elevated_bottom : R.color.glass_fill_bottom);
        this.rimStart = context.getColor(accentRim ? R.color.glass_chip_checked_stroke : R.color.glass_rim_highlight);
        this.rimMid = context.getColor(R.color.glass_rim_mid);
        this.rimEnd = context.getColor(accentRim ? R.color.glass_chip_checked_stroke : R.color.glass_rim_shadow);
        this.sheenTop = elevated ? 0x38FFFFFF : 0x24FFFFFF;

        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(strokeWidthPx);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        int w = bounds.width();
        int h = bounds.height();
        if (w <= 0 || h <= 0) return;

        float inset = strokeWidthPx * 0.5f;
        rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset);

        fillPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                fillTop, fillBottom, Shader.TileMode.CLAMP));

        sheenRect.set(rect.left + inset, rect.top + inset, rect.right - inset,
                rect.top + Math.min(rect.height() * 0.45f, radiusPx * 1.4f));
        sheenPaint.setShader(new LinearGradient(
                sheenRect.left, sheenRect.top, sheenRect.left, sheenRect.bottom,
                sheenTop, 0x00FFFFFF, Shader.TileMode.CLAMP));

        rimPaint.setShader(new LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                new int[]{rimStart, rimMid, rimEnd},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        if (rect.isEmpty()) return;
        canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint);

        // Clip to glass shape and paint soft top specular sheen
        int save = canvas.save();
        canvas.clipRect(rect.left, rect.top, rect.right, sheenRect.bottom);
        canvas.drawRoundRect(rect, radiusPx, radiusPx, sheenPaint);
        canvas.restoreToCount(save);

        canvas.drawRoundRect(rect, radiusPx, radiusPx, rimPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        sheenPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        sheenPaint.setColorFilter(colorFilter);
        rimPaint.setColorFilter(colorFilter);
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
