// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import androidx.core.graphics.ColorUtils;
import com.hydra.kernelmanager.R;

/** Static glass lighting, following ONYX and ION. Build shaders only when bounds change. */
final class SignatureSurface extends Drawable {
    private static final Shader.TileMode CLAMP = Shader.TileMode.CLAMP;
    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final RectF area = new RectF(), edge = new RectF();
    private final int top, bottom, accent, outline, light, haze;
    private final float radius;
    private final boolean page;
    private final Integer borderColor;

    SignatureSurface(Context context, int radiusPx) {
        this(context, radiusPx, false);
    }

    SignatureSurface(Context context, int radiusPx, boolean translucent) {
        this(context,radiusPx,translucent,null);
    }

    SignatureSurface(Context context,int radiusPx,boolean translucent,Integer borderColor) {
        this.borderColor=borderColor;
        page = radiusPx == 0;
        radius = radiusPx;
        int alpha = translucent ? 235 : 255;
        top = page ? context.getColor(R.color.hydra_signature_surface)
                : ColorUtils.setAlphaComponent(context.getColor(R.color.hydra_signature_card), alpha);
        bottom = page ? context.getColor(R.color.hydra_signature_page_bottom)
                : ColorUtils.setAlphaComponent(context.getColor(R.color.hydra_signature_card_bottom), alpha);
        light = context.getColor(R.color.hydra_signature_page_light);
        haze = context.getColor(R.color.hydra_signature_page_haze);
        accent = context.getColor(R.color.hydra_signature_primary);
        outline = context.getColor(R.color.hydra_signature_outline);
        if (!page) {
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(context.getResources().getDisplayMetrics().density*(borderColor==null?1f:1.5f));
        }
    }

    private int tint(int alpha) {
        return ColorUtils.setAlphaComponent(accent, alpha);
    }

    @Override protected void onBoundsChange(Rect b) {
        area.set(b);
        if (b.isEmpty()) return;
        float w = b.width(), h = b.height();
        body.setShader(new LinearGradient(0, b.top, 0, b.bottom, top, bottom, CLAMP));
        if (page) {
            glow.setShader(new RadialGradient(b.left + w * .95f, b.top + h * .12f,
                    w * .86f, light, ColorUtils.setAlphaComponent(light, 0), CLAMP));
            rim.setShader(new RadialGradient(b.left + w * .05f, b.top + h * .62f,
                    w * .9f, haze, ColorUtils.setAlphaComponent(haze, 0), CLAMP));
        } else {
            glow.setShader(new RadialGradient(b.left + w * .88f, b.bottom,
                    Math.max(w, h) * .8f, tint(10), tint(0), CLAMP));
            edge.set(area);
            float inset = rim.getStrokeWidth() / 2;
            edge.inset(inset, inset);
            if(borderColor!=null){rim.setShader(null);rim.setColor(borderColor);return;}
            rim.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    new int[]{ColorUtils.setAlphaComponent(light, 98),
                            ColorUtils.setAlphaComponent(outline, 165), tint(64)},
                    new float[]{0f, .55f, 1f}, CLAMP));
        }
    }

    @Override public void draw(Canvas canvas) {
        if (area.isEmpty()) return;
        canvas.drawRoundRect(area, radius, radius, body);
        canvas.drawRoundRect(area, radius, radius, glow);
        if (page) canvas.drawRect(area, rim);
        else {
            float r = Math.max(0, radius - rim.getStrokeWidth() / 2);
            canvas.drawRoundRect(edge, r, r, rim);
        }
    }

    @Override public void getOutline(Outline outline) {
        outline.setRoundRect(getBounds(), radius);
    }

    @Override public void setAlpha(int alpha) {
        body.setAlpha(alpha);
        glow.setAlpha(alpha);
        rim.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public int getAlpha() { return body.getAlpha(); }

    @Override public void setColorFilter(ColorFilter filter) {
        body.setColorFilter(filter);
        glow.setColorFilter(filter);
        rim.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
