// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import com.hydra.kernelmanager.R;
import com.hydra.kernelmanager.settings.Appearance;

/** Signature-only header. The artwork is decoded once, independently of the activity. */
public final class HydraLogoView extends View {
    private static final class Layers {
        final Bitmap metal, glow;

        Layers(Resources resources) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            options.inSampleSize = 2;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap source = BitmapFactory.decodeResource(resources, R.drawable.hydra_signature_logo, options);
            int w = source.getWidth(), h = source.getHeight();
            int[] pixels = new int[w * h], light = new int[w * h];
            source.getPixels(pixels, 0, w, 0, 0, w, h);
            source.recycle();
            LogoMotion.split(pixels, light);
            metal = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
            glow = Bitmap.createBitmap(light, w, h, Bitmap.Config.ARGB_8888);
        }
    }

    private static volatile Layers cached;

    static synchronized void prepare(Resources resources) {
        if (cached == null) cached = new Layers(resources);
    }

    private final Paint metal = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint glow = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint band = new Paint();
    private final RectF bounds = new RectF();
    private final Matrix matrix = new Matrix();
    private LinearGradient shine;
    private boolean enabled, resumed, visible, running;
    private long phase, start;

    HydraLogoView(Context context) {
        super(context);
        setContentDescription("HYDRA");
        enabled = Appearance.animateLogo(context);
        band.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
        if (cached == null) {
            Resources resources = context.getApplicationContext().getResources();
            Handler main = new Handler(Looper.getMainLooper());
            new Thread(() -> {
                prepare(resources);
                main.post(this::fitArtwork);
            }, "HydraLogo").start();
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        fitArtwork();
    }

    private void fitArtwork() {
        Layers layers = cached;
        if (layers == null || getWidth() == 0 || getHeight() == 0) {
            bounds.setEmpty();
        } else {
            float scale = Math.min((float) getWidth() / layers.metal.getWidth(),
                    (float) getHeight() / layers.metal.getHeight());
            float dx = (getWidth() - scale * layers.metal.getWidth()) / 2;
            float dy = (getHeight() - scale * layers.metal.getHeight()) / 2;
            bounds.set(dx, dy, getWidth() - dx, getHeight() - dy);
            shine = new LinearGradient(0, 0, bounds.width() * LogoMotion.BAND_WIDTH, 0,
                    new int[]{0x00caffbf, 0x78caffbf, 0xf0f4fff1, 0x78caffbf, 0x00caffbf},
                    new float[]{0, .35f, .5f, .65f, 1}, Shader.TileMode.CLAMP);
            band.setShader(shine);
        }
        updateMotion();
        invalidate();
    }

    /** Pausing the activity must stop ticks even if its window stays visible. */
    public void setResumed(boolean value) {
        resumed = value;
        updateMotion();
    }

    public void setMotionEnabled(boolean animate) {
        enabled = animate;
        updateMotion();
        invalidate();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        updateMotion();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        updateMotion();
    }

    @Override protected void onDetachedFromWindow() {
        visible = false;
        updateMotion();
        super.onDetachedFromWindow();
    }

    private void updateMotion() {
        boolean play = LogoMotion.shouldRun(enabled, resumed, visible,
                isAttachedToWindow(), hasWindowFocus(), !bounds.isEmpty());
        if (running == play) return;
        running = play;
        if (play) {
            start = SystemClock.uptimeMillis() - phase;
            postOnAnimation(tick);
        } else {
            removeCallbacks(tick);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            phase = (SystemClock.uptimeMillis() - start) % LogoMotion.PERIOD_MS;
            invalidate();
            // The breathing glow needs fewer frames than the moving reflection.
            postDelayed(this, phase < LogoMotion.SWEEP_MS ? 32 : 80);
        }
    };

    @Override protected void onDraw(Canvas canvas) {
        Layers layers = cached;
        if (layers == null || bounds.isEmpty()) return;
        boolean sweeping = enabled && phase < LogoMotion.SWEEP_MS;
        int save = sweeping ? canvas.saveLayer(bounds, null) : 0;
        canvas.drawBitmap(layers.metal, null, bounds, metal);
        if (sweeping) {
            // SRC_ATOP on an isolated layer keeps the shine off the page and halo.
            matrix.setSkew(LogoMotion.SKEW, 0, 0, bounds.centerY());
            matrix.postTranslate(bounds.left + LogoMotion.bandLeft(phase, bounds.width(), bounds.height()), 0);
            shine.setLocalMatrix(matrix);
            canvas.drawRect(bounds, band);
            canvas.restoreToCount(save);
        }
        glow.setAlpha(enabled ? LogoMotion.glowAlpha(phase) : 142);
        canvas.drawBitmap(layers.glow, null, bounds, glow);
    }
}
