package io.github.hyperos.truerotationlock;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Liquid Glass Toggle Switch inspired by FlClash / iOS 26.
 *
 * Features:
 * - Pill-shaped translucent glass track with inner depth highlight
 * - Pill-shaped thumb that morphs into a crystal-clear refractive liquid glass lens
 *   (translucent center + Fresnel specular rim + chromatic edge glow + top specular sheen)
 *   during press, drag, or toggle animation
 * - Full support for both direct thumb dragging and tap/row toggling
 */
public final class GlassSwitchView extends View {
    public interface OnCheckedChangeListener {
        void onCheckedChanged(GlassSwitchView view, boolean isChecked);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackInnerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbBodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbRefractPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbSheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbChromaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();
    private final RectF sheenRect = new RectF();

    private final float density;
    private final float touchSlop;
    private final int trackOffTop;
    private final int trackOffBottom;
    private final int trackOnTop;
    private final int trackOnBottom;
    private final int thumbSolidColor;
    private final int lensTintColor;
    private final int rimHighlightColor;
    private final int rimShadowColor;

    private boolean checked = false;
    private float slideProgress = 0f;  // 0 = off, 1 = on
    private float lensFactor = 0f;     // 0 = resting solid pill, 1 = active liquid glass lens
    private boolean dragging = false;
    private float downX;
    private float downProgress;

    private ValueAnimator slideAnim;
    private ValueAnimator lensAnim;
    private OnCheckedChangeListener listener;

    public GlassSwitchView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        trackOffTop = context.getColor(R.color.switch_track_off_top);
        trackOffBottom = context.getColor(R.color.switch_track_off_bottom);
        trackOnTop = context.getColor(R.color.switch_track_on_top);
        trackOnBottom = context.getColor(R.color.switch_track_on_bottom);
        thumbSolidColor = context.getColor(R.color.switch_thumb_solid);
        lensTintColor = context.getColor(R.color.switch_lens_tint);
        rimHighlightColor = context.getColor(R.color.glass_rim_highlight);
        rimShadowColor = context.getColor(R.color.glass_rim_shadow);

        trackInnerRimPaint.setStyle(Paint.Style.STROKE);
        trackInnerRimPaint.setStrokeWidth(1.1f * density);

        thumbRimPaint.setStyle(Paint.Style.STROKE);
        thumbChromaPaint.setStyle(Paint.Style.STROKE);

        setClickable(true);
        setFocusable(false);
        try {
            setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);
        } catch (Throwable ignored) {}
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener listener) {
        this.listener = listener;
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean isChecked, boolean animate) {
        setCheckedInternal(isChecked, animate, false);
    }

    public void toggleWithLiquidGlass() {
        setCheckedInternal(!checked, true, true);
    }

    private void setCheckedInternal(boolean isChecked, boolean animate, boolean notifyListener) {
        boolean changed = (this.checked != isChecked);
        this.checked = isChecked;

        if (slideAnim != null) slideAnim.cancel();
        float target = isChecked ? 1f : 0f;

        if (!animate) {
            if (lensAnim != null) lensAnim.cancel();
            this.slideProgress = target;
            this.lensFactor = 0f;
            invalidate();
        } else {
            // Morph into refractive liquid glass during travel, then settle back
            animateLensTo(1f, 95L);
            slideAnim = ValueAnimator.ofFloat(slideProgress, target);
            slideAnim.setDuration(260L);
            slideAnim.setInterpolator(new OvershootInterpolator(1.05f));
            slideAnim.addUpdateListener(a -> {
                slideProgress = clamp((float) a.getAnimatedValue(), -0.06f, 1.06f);
                invalidate();
            });
            slideAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (!dragging) {
                        animateLensTo(0f, 170L);
                    }
                }
            });
            slideAnim.start();
        }

        if (notifyListener && changed && listener != null) {
            listener.onCheckedChanged(this, isChecked);
        }
    }

    private void animateLensTo(float target, long durationMs) {
        if (lensAnim != null) lensAnim.cancel();
        lensAnim = ValueAnimator.ofFloat(lensFactor, target);
        lensAnim.setDuration(durationMs);
        lensAnim.setInterpolator(new DecelerateInterpolator());
        lensAnim.addUpdateListener(a -> {
            lensFactor = (float) a.getAnimatedValue();
            invalidate();
        });
        lensAnim.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float travel = getTravelDistance();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downProgress = slideProgress;
                dragging = false;
                if (slideAnim != null) slideAnim.cancel();
                animateLensTo(1f, 110L);
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;

            case MotionEvent.ACTION_MOVE:
                float dx = event.getX() - downX;
                if (!dragging && Math.abs(dx) > touchSlop * 0.45f) {
                    dragging = true;
                }
                if (dragging && travel > 0f) {
                    slideProgress = clamp(downProgress + dx / travel, 0f, 1f);
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                if (dragging) {
                    dragging = false;
                    boolean newState = slideProgress >= 0.5f;
                    setCheckedInternal(newState, true, true);
                } else {
                    toggleWithLiquidGlass();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                dragging = false;
                setCheckedInternal(checked, true, false);
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private float getTravelDistance() {
        float w = getWidth();
        float padH = 5f * density;
        float trackW = w - 2f * padH;
        float restThumbW = 30f * density;
        return Math.max(1f, trackW - restThumbW - 6f * density);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Extra padding around track so the expanded liquid-glass lens never clips
        int w = Math.round(64f * density);
        int h = Math.round(38f * density);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float padH = 4f * density;
        float padV = 4.5f * density;
        trackRect.set(padH, padV, w - padH, h - padV);
        float trackRadius = trackRect.height() / 2f;

        float p = clamp(slideProgress, 0f, 1f);

        // 1. Track gradient fill (blends frosted gray glass -> luminous blue glass)
        int topColor = blendColor(trackOffTop, trackOnTop, p);
        int botColor = blendColor(trackOffBottom, trackOnBottom, p);
        trackPaint.setShader(new LinearGradient(
                trackRect.left, trackRect.top, trackRect.left, trackRect.bottom,
                topColor, botColor, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackPaint);

        // 2. Subtle inner luminous glow inside track when active
        if (p > 0.02f) {
            int glowAlpha = Math.round(90f * p);
            trackGlowPaint.setShader(new RadialGradient(
                    trackRect.left + trackRect.width() * (0.35f + 0.3f * p),
                    trackRect.centerY(),
                    trackRect.width() * 0.65f,
                    Color.argb(glowAlpha, 140, 210, 255),
                    0x00000000,
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackGlowPaint);
        }

        // 3. Track rim border (top slight inner shadow, bottom soft reflection)
        trackInnerRimPaint.setShader(new LinearGradient(
                trackRect.left, trackRect.top, trackRect.left, trackRect.bottom,
                rimShadowColor, rimHighlightColor, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackInnerRimPaint);

        // 4. Compute pill thumb geometry (expands & elongates into liquid glass lens)
        float restThumbW = 29f * density;
        float restThumbH = 22.5f * density;
        float lensThumbW = 35.5f * density;
        float lensThumbH = 27.5f * density;

        float thumbW = restThumbW + (lensThumbW - restThumbW) * lensFactor;
        float thumbH = restThumbH + (lensThumbH - restThumbH) * lensFactor;

        float margin = 3.2f * density;
        float minCx = trackRect.left + margin + restThumbW / 2f;
        float maxCx = trackRect.right - margin - restThumbW / 2f;
        float cx = minCx + (maxCx - minCx) * slideProgress;
        float cy = trackRect.centerY();

        thumbRect.set(cx - thumbW / 2f, cy - thumbH / 2f, cx + thumbW / 2f, cy + thumbH / 2f);
        float thumbRadius = thumbH / 2f;

        // 5. Soft drop shadow beneath thumb
        thumbShadowPaint.setColor(Color.argb(Math.round(48 + 26 * lensFactor), 8, 16, 36));
        thumbShadowPaint.setMaskFilter(null);
        RectF shadowRect = new RectF(
                thumbRect.left, thumbRect.top + 1.8f * density,
                thumbRect.right, thumbRect.bottom + 2.6f * density);
        canvas.drawRoundRect(shadowRect, thumbRadius, thumbRadius, thumbShadowPaint);

        // 6. Thumb body: morphs smoothly from glossy solid white pill -> crystal-clear liquid glass
        int solidAlpha = Math.round(Color.alpha(thumbSolidColor) * (1f - 0.80f * lensFactor));
        int bodyTop = Color.argb(
                Math.min(255, solidAlpha + Math.round(52 * lensFactor)),
                Color.red(thumbSolidColor), Color.green(thumbSolidColor), Color.blue(thumbSolidColor));
        int bodyBot = Color.argb(
                Math.max(24, solidAlpha - Math.round(18 * lensFactor)),
                Color.red(thumbSolidColor), Color.green(thumbSolidColor), Color.blue(thumbSolidColor));
        thumbBodyPaint.setShader(new LinearGradient(
                thumbRect.left, thumbRect.top, thumbRect.left, thumbRect.bottom,
                bodyTop, bodyBot, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(thumbRect, thumbRadius, thumbRadius, thumbBodyPaint);

        // 7. Liquid Glass Lens interior refraction (bright rim caustic + clear center)
        if (lensFactor > 0.01f) {
            int centerTint = Color.argb(Math.round(18 * lensFactor), 255, 255, 255);
            int edgeCaustic = Color.argb(Math.round(155 * lensFactor), 235, 248, 255);
            thumbRefractPaint.setShader(new RadialGradient(
                    cx, cy, Math.max(thumbW, thumbH) * 0.56f,
                    new int[]{centerTint, lensTintColor, edgeCaustic},
                    new float[]{0f, 0.68f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(thumbRect, thumbRadius, thumbRadius, thumbRefractPaint);

            // Subtle chromatic refraction outer ring (cyan upper-left -> warm white lower-right)
            thumbChromaPaint.setStrokeWidth(1.8f * density);
            thumbChromaPaint.setShader(new LinearGradient(
                    thumbRect.left, thumbRect.top, thumbRect.right, thumbRect.bottom,
                    new int[]{
                            Color.argb(Math.round(160 * lensFactor), 140, 230, 255),
                            Color.argb(Math.round(50 * lensFactor), 255, 255, 255),
                            Color.argb(Math.round(170 * lensFactor), 255, 232, 210)
                    },
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
            RectF chromaRect = new RectF(thumbRect);
            chromaRect.inset(0.9f * density, 0.9f * density);
            canvas.drawRoundRect(chromaRect, thumbRadius, thumbRadius, thumbChromaPaint);
        }

        // 8. Top specular sheen arc (stronger when in liquid glass lens mode)
        float sheenInsetX = 3.2f * density;
        float sheenInsetY = 1.6f * density;
        sheenRect.set(
                thumbRect.left + sheenInsetX,
                thumbRect.top + sheenInsetY,
                thumbRect.right - sheenInsetX,
                thumbRect.top + thumbH * 0.48f);
        thumbSheenPaint.setShader(new LinearGradient(
                sheenRect.left, sheenRect.top, sheenRect.left, sheenRect.bottom,
                Color.argb(Math.round(110 + 115 * lensFactor), 255, 255, 255),
                0x00FFFFFF,
                Shader.TileMode.CLAMP));
        canvas.drawRoundRect(sheenRect, sheenRect.height() / 2f, sheenRect.height() / 2f, thumbSheenPaint);

        // 9. Crisp Fresnel specular rim around the pill
        thumbRimPaint.setStrokeWidth((0.9f + 0.7f * lensFactor) * density);
        thumbRimPaint.setShader(new LinearGradient(
                thumbRect.left, thumbRect.top, thumbRect.right, thumbRect.bottom,
                new int[]{
                        Color.argb(Math.round(210 + 45 * lensFactor), 255, 255, 255),
                        Color.argb(Math.round(70 + 40 * lensFactor), 255, 255, 255),
                        Color.argb(Math.round(120 + 95 * lensFactor), 255, 255, 255)
                },
                new float[]{0f, 0.48f, 1f},
                Shader.TileMode.CLAMP));
        RectF rimRect = new RectF(thumbRect);
        float halfStroke = thumbRimPaint.getStrokeWidth() * 0.5f;
        rimRect.inset(halfStroke, halfStroke);
        canvas.drawRoundRect(rimRect, thumbRadius - halfStroke, thumbRadius - halfStroke, thumbRimPaint);
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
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
