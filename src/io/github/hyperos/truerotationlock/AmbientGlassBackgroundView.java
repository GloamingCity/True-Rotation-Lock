package io.github.hyperos.truerotationlock;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.view.View;

/**
 * Ambient blurred mesh glow background inspired by FlClash glassmorphism.
 * Automatically adapts to system Light / Dark mode via DayNight color resources.
 */
public final class AmbientGlassBackgroundView extends View {
    private final Paint orbPaint1 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbPaint2 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbPaint3 = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int baseColor;
    private int glowPrimary;
    private int glowSecondary;
    private int glowAccent;

    public AmbientGlassBackgroundView(Context context) {
        super(context);
        baseColor = context.getColor(R.color.bg_base);
        glowPrimary = context.getColor(R.color.glow_primary);
        glowSecondary = context.getColor(R.color.glow_secondary);
        glowAccent = context.getColor(R.color.glow_accent);
        setRenderEffect(RenderEffect.createBlurEffect(96f, 96f, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;

        float r1 = Math.max(w, h) * 0.48f;
        orbPaint1.setShader(new RadialGradient(
                w * 0.14f, h * 0.08f, r1,
                new int[]{glowPrimary, 0x00000000},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));

        float r2 = Math.max(w, h) * 0.44f;
        orbPaint2.setShader(new RadialGradient(
                w * 0.90f, h * 0.24f, r2,
                new int[]{glowSecondary, 0x00000000},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));

        float r3 = Math.max(w, h) * 0.50f;
        orbPaint3.setShader(new RadialGradient(
                w * 0.42f, h * 0.88f, r3,
                new int[]{glowAccent, 0x00000000},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(baseColor);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float maxDim = Math.max(w, h);
        canvas.drawCircle(w * 0.14f, h * 0.08f, maxDim * 0.48f, orbPaint1);
        canvas.drawCircle(w * 0.90f, h * 0.24f, maxDim * 0.44f, orbPaint2);
        canvas.drawCircle(w * 0.42f, h * 0.88f, maxDim * 0.50f, orbPaint3);
    }
}
