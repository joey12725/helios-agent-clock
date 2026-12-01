package io.github.joey12725.helios.agent.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/** A plain round icon button (media pause/next, mic mute, hang-up): gradient disc, hairline rim, MDI glyph, press sink. */
public final class GlyphButton extends View {
    private String glyph;
    private int fillTop, fillBottom, rim, glyphColor;
    private float glyphScale = .5f, pressed;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);

    public GlyphButton(Context c, String mdiIcon) {
        super(c);
        setIcon(mdiIcon);
        text.setTypeface(AgentGlyphs.mdi(c));
        text.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        setClickable(true);
    }

    public void setIcon(String mdiIcon) { glyph = AgentGlyphs.glyph(getContext(), mdiIcon); setContentDescription(mdiIcon); invalidate(); }
    public void setColors(int fillTop, int fillBottom, int rim, int glyphColor) {
        this.fillTop = fillTop; this.fillBottom = fillBottom; this.rim = rim; this.glyphColor = glyphColor; invalidate();
    }
    /** Glyph size as a fraction of the diameter (default 0.5). */
    public void setGlyphScale(float s) { glyphScale = s; invalidate(); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) animate().scaleX(.9f).scaleY(.9f).setDuration(80).start();
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) animate().scaleX(1).scaleY(1).setDuration(200).start();
        pressed = a == MotionEvent.ACTION_DOWN ? 1 : (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) ? 0 : pressed;
        invalidate();
        return super.onTouchEvent(e);
    }

    @Override protected void onDraw(Canvas c) {
        int pl = getPaddingLeft(), pt = getPaddingTop(), pr = getPaddingRight(), pb = getPaddingBottom();
        float cw = getWidth() - pl - pr, ch = getHeight() - pt - pb;
        float d = Math.min(cw, ch);
        if (d <= 0) return;
        float cx = pl + cw / 2f, cy = pt + ch / 2f, r = d / 2f - 1;
        int top = pressed > 0 ? AgentTheme.lerp(fillTop, 0xFFFFFFFF, .12f * ((fillTop >>> 24) / 255f)) : fillTop;
        if (((fillTop | fillBottom) >>> 24) != 0) {
            fill.setShader(new LinearGradient(0, cy - r, 0, cy + r, top, fillBottom, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, fill);
        }
        if ((rim >>> 24) != 0) {
            stroke.setStrokeWidth(Math.max(1, d / 64f));
            stroke.setColor(rim);
            c.drawCircle(cx, cy, r - stroke.getStrokeWidth() / 2, stroke);
        }
        if (glyph != null) {
            text.setTextSize(d * glyphScale);
            text.setColor(glyphColor);
            Paint.FontMetrics m = text.getFontMetrics();
            c.drawText(glyph, cx, cy - (m.ascent + m.descent) / 2, text);
        }
    }
}
