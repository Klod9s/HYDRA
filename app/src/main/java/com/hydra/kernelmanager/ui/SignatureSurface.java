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
    private final int top, bottom, accent, outline;
    private final float radius;
    private final boolean page;

    SignatureSurface(Context context, int radiusPx) {
        page = radiusPx == 0;
        radius = radiusPx;
        top = context.getColor(page ? R.color.hydra_signature_surface : R.color.hydra_signature_card);
        bottom = context.getColor(page ? R.color.hydra_signature_page_bottom : R.color.hydra_signature_card_bottom);
        accent = context.getColor(R.color.hydra_signature_primary);
        outline = context.getColor(R.color.hydra_signature_outline);
        if (!page) {
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(context.getResources().getDisplayMetrics().density);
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
        glow.setShader(new RadialGradient(b.left + w * .92f, b.top + h * (page ? .12f : .95f),
                w * .88f, tint(page ? 26 : 18), tint(0), CLAMP));
        if (page) {
            rim.setShader(new RadialGradient(b.left, b.top + h * .65f, w, tint(14), tint(0), CLAMP));
        } else {
            edge.set(area);
            float inset = rim.getStrokeWidth() / 2;
            edge.inset(inset, inset);
            rim.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    new int[]{tint(130), outline, tint(96)}, null, CLAMP));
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
