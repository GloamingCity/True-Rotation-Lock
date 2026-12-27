package io.github.hyperos.truerotationlock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.View;

/**
 * Ambient soft mesh glow background inspired by FlClash glassmorphism.
 * Pre-renders the ambient glow onto a lightweight downscaled bitmap once on size change
 * (hardware bilinear upscaling yields buttery-smooth blur with near-zero GPU cost at 120Hz+).
 */
public final class AmbientGlassBackgroundView extends View {
    private static final int DOWNSCALE = 6;

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect dstRect = new Rect();

    private final int baseColor;
    private final int glowPrimary;
    private final int glowSecondary;
    private final int glowAccent;

    private Bitmap cachedBitmap;

    public AmbientGlassBackgroundView(Context context) {
        super(context);
        baseColor = context.getColor(R.color.bg_base);
        glowPrimary = context.getColor(R.color.glow_primary);
        glowSecondary = context.getColor(R.color.glow_secondary);
        glowAccent = context.getColor(R.color.glow_accent);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        dstRect.set(0, 0, w, h);
        rebuildCachedBitmap(w, h);
    }

    private void rebuildCachedBitmap(int viewW, int viewH) {
        if (cachedBitmap != null && !cachedBitmap.isRecycled()) {
            cachedBitmap.recycle();
        }
        int bw = Math.max(64, viewW / DOWNSCALE);
        int bh = Math.max(64, viewH / DOWNSCALE);
        cachedBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);

        Canvas c = new Canvas(cachedBitmap);
        c.drawColor(baseColor);

        float maxDim = Math.max(bw, bh);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

        float r1 = maxDim * 0.52f;
        p.setShader(new RadialGradient(
                bw * 0.14f, bh * 0.08f, r1,
                new int[]{glowPrimary, 0x00000000},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(bw * 0.14f, bh * 0.08f, r1, p);

        float r2 = maxDim * 0.48f;
        p.setShader(new RadialGradient(
                bw * 0.90f, bh * 0.24f, r2,
                new int[]{glowSecondary, 0x00000000},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(bw * 0.90f, bh * 0.24f, r2, p);

        float r3 = maxDim * 0.54f;
        p.setShader(new RadialGradient(
                bw * 0.42f, bh * 0.88f, r3,
                new int[]{glowAccent, 0x00000000},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(bw * 0.42f, bh * 0.88f, r3, p);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (cachedBitmap != null && !cachedBitmap.isRecycled()) {
            canvas.drawBitmap(cachedBitmap, null, dstRect, bitmapPaint);
        } else {
            canvas.drawColor(baseColor);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (cachedBitmap != null && !cachedBitmap.isRecycled()) {
            cachedBitmap.recycle();
            cachedBitmap = null;
        }
    }
}
