package io.github.joey12725.helios.agent.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Small pill flashed top-right when the volume keys were routed to the TV: [tv icon][volume +/- icon], tinted by result. */
public final class VolumeChip extends View {
    private final String tv;
    private String arrow;
    private boolean ok = true;
    private AgentTheme theme = AgentTheme.DAY;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG), g = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Runnable hide = new Runnable() { @Override public void run() { animate().alpha(0).setDuration(350).start(); } };

    public VolumeChip(Context c) {
        super(c);
        tv = AgentGlyphs.glyph(c, "mdi:television");
        g.setTypeface(AgentGlyphs.mdi(c));
        g.setTextAlign(Paint.Align.CENTER);
        rim.setStyle(Paint.Style.STROKE);
        setAlpha(0);
    }

    public void setTheme(AgentTheme t) { theme = t; invalidate(); }

    public void show(boolean up, boolean ok) {
        this.ok = ok;
        arrow = AgentGlyphs.glyph(getContext(), up ? "mdi:volume-plus" : "mdi:volume-minus");
        removeCallbacks(hide);
        animate().alpha(1).setDuration(120).start();
        postDelayed(hide, 1300);
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        rect.set(.5f, .5f, w - .5f, h - .5f);
        bg.setColor(AgentTheme.lerp(theme.bgTop, theme.pillTop | 0xFF000000, .25f) & 0xE6FFFFFF);
        c.drawRoundRect(rect, h / 2, h / 2, bg);
        rim.setStrokeWidth(Math.max(1, h / 36f));
        rim.setColor(ok ? theme.pillStroke : theme.failure);
        c.drawRoundRect(rect, h / 2, h / 2, rim);
        g.setTextSize(h * .52f);
        Paint.FontMetrics m = g.getFontMetrics();
        float y = h / 2 - (m.ascent + m.descent) / 2;
        g.setColor(theme.artist);
        if (tv != null) c.drawText(tv, w * .32f, y, g);
        g.setColor(ok ? theme.accentAqua : theme.failure);
        if (arrow != null) c.drawText(arrow, w * .68f, y, g);
    }
}
