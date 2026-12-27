package io.github.hyperos.truerotationlock;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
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
 * - Supports zero-allocation animated rightInset for 120Hz+ pill morphing without requestLayout().
 */
public final class LiquidGlassDrawable extends Drawable {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF sheenRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();

    private final float radiusPx;
    private final float strokeWidthPx;
    private final int fillTop;
    private final int fillBottom;
    private final int rimStart;
    private final int rimMid;
    private final int rimEnd;
    private final int sheenTop;

    private LinearGradient fillShader;
    private LinearGradient sheenShader;
    private LinearGradient rimShader;
    private float baseWidth = 0f;
    private float rightInsetPx = 0f;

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

    public void setRightInset(float insetPx) {
        float clamped = Math.max(0f, insetPx);
        if (Math.abs(clamped - rightInsetPx) < 0.25f) return;
        rightInsetPx = clamped;
        updateRectsAndShaders(getBounds(), false);
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        updateRectsAndShaders(bounds, true);
    }

    private void updateRectsAndShaders(Rect bounds, boolean rebuildShaders) {
        int w = bounds.width();
        int h = bounds.height();
        if (w <= 0 || h <= 0) return;

        float inset = strokeWidthPx * 0.5f;
        float left = bounds.left + inset;
        float top = bounds.top + inset;
        float bottom = bounds.bottom - inset;
        float fullRight = bounds.right - inset;
        float curRight = Math.max(left + radiusPx * 2f, fullRight - rightInsetPx);

        rect.set(left, top, curRight, bottom);
        sheenRect.set(left + inset, top + inset, curRight - inset,
                top + Math.min(rect.height() * 0.45f, radiusPx * 1.4f));

        if (rebuildShaders || fillShader == null || baseWidth <= 0f) {
            baseWidth = Math.max(1f, fullRight - left);
            fillShader = new LinearGradient(
                    left, top, fullRight, bottom,
                    fillTop, fillBottom, Shader.TileMode.CLAMP);
            sheenShader = new LinearGradient(
                    left, sheenRect.top, left, sheenRect.bottom,
                    sheenTop, 0x00FFFFFF, Shader.TileMode.CLAMP);
            rimShader = new LinearGradient(
                    left, top, fullRight, bottom,
                    new int[]{rimStart, rimMid, rimEnd},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP);
            fillPaint.setShader(fillShader);
            sheenPaint.setShader(sheenShader);
            rimPaint.setShader(rimShader);
        }

        float scaleX = Math.max(0.05f, rect.width() / baseWidth);
        shaderMatrix.reset();
        shaderMatrix.setScale(scaleX, 1f, left, top);
        fillShader.setLocalMatrix(shaderMatrix);
        rimShader.setLocalMatrix(shaderMatrix);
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
