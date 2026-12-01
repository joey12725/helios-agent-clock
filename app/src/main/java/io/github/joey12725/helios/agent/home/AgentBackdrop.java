package io.github.joey12725.helios.agent.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/**
 * Full-screen background: a deep violet vertical gradient, three soft aurora blobs in the theme colours and a vignette.
 * Day and night bitmaps are rendered once per size and cached, so the 900 ms day<->night fade crossfades two half-res
 * bitmaps instead of re-rendering five gradients per frame; nothing animates on its own.
 */
public final class AgentBackdrop extends View {
    private final boolean call;
    private float nightAmount;
    private AgentTheme customTheme;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG), blit = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Bitmap dayCache, nightCache, customCache;
    private AgentTheme cachedCustomFor;

    public AgentBackdrop(Context c, boolean call) { super(c); this.call = call; }

    /** Preferred for day<->night transitions: crossfades the cached day and night bitmaps with zero gradient work. */
    public void setNightAmount(float amount) {
        float clamped = Math.max(0f, Math.min(1f, amount));
        if (customTheme == null && clamped == nightAmount) return;
        customTheme = null;
        nightAmount = clamped;
        invalidate();
    }

    public void setTheme(AgentTheme t) {
        if (t == AgentTheme.DAY) { setNightAmount(0f); return; }
        if (t == AgentTheme.NIGHT) { setNightAmount(1f); return; }
        if (t != customTheme) { customTheme = t; invalidate(); }
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        // Half resolution is plenty for gradients this soft and keeps the night cross-fade cheap.
        int bw = Math.max(1, w / 2), bh = Math.max(1, h / 2);
        c.save();
        c.scale(w / (float) bw, h / (float) bh);
        if (customTheme != null) {
            if (customCache == null || customCache.getWidth() != bw || customCache.getHeight() != bh) {
                customCache = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                cachedCustomFor = null;
            }
            if (cachedCustomFor != customTheme) {
                render(new Canvas(customCache), bw, bh, customTheme);
                cachedCustomFor = customTheme;
            }
            blit.setAlpha(255);
            c.drawBitmap(customCache, 0, 0, blit);
        } else if (nightAmount <= 0f) {
            blit.setAlpha(255);
            c.drawBitmap(ensureDay(bw, bh), 0, 0, blit);
        } else if (nightAmount >= 1f) {
            blit.setAlpha(255);
            c.drawBitmap(ensureNight(bw, bh), 0, 0, blit);
        } else {
            blit.setAlpha(255);
            c.drawBitmap(ensureDay(bw, bh), 0, 0, blit);
            blit.setAlpha(Math.round(255 * nightAmount));
            c.drawBitmap(ensureNight(bw, bh), 0, 0, blit);
            blit.setAlpha(255);
        }
        c.restore();
    }

    private Bitmap ensureDay(int bw, int bh) {
        if (dayCache == null || dayCache.getWidth() != bw || dayCache.getHeight() != bh) {
            dayCache = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            render(new Canvas(dayCache), bw, bh, AgentTheme.DAY);
        }
        return dayCache;
    }

    private Bitmap ensureNight(int bw, int bh) {
        if (nightCache == null || nightCache.getWidth() != bw || nightCache.getHeight() != bh) {
            nightCache = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            render(new Canvas(nightCache), bw, bh, AgentTheme.NIGHT);
        }
        return nightCache;
    }

    private void render(Canvas c, int w, int h, AgentTheme t) {
        paint.setShader(new LinearGradient(0, 0, 0, h, t.bgTop, t.bgBottom, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);
        float u = Math.max(w, h);
        if (call) {
            blob(c, w * .33f, h * .52f, u * .44f, t.auroraPink);
            blob(c, w * .14f, h * .12f, u * .30f, t.auroraAqua);
            blob(c, w * .60f, h * 1.05f, u * .45f, t.auroraLavender);
        } else {
            blob(c, w * .18f, h * .28f, u * .44f, t.auroraPink);
            blob(c, w * .86f, h * .14f, u * .38f, t.auroraAqua);
            blob(c, w * .50f, h * 1.08f, u * .52f, t.auroraLavender);
        }
        paint.setShader(new RadialGradient(w / 2f, h / 2f, u * .62f, new int[]{0x00000000, 0x00000000, t.vignette},
            new float[]{0f, .55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
    }

    private void blob(Canvas c, float x, float y, float r, int color) {
        if ((color >>> 24) == 0) return;
        paint.setShader(new RadialGradient(x, y, r, new int[]{color, AgentTheme.withAlpha(color, .45f), color & 0xFFFFFF},
            new float[]{0f, .45f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, paint);
    }
}
