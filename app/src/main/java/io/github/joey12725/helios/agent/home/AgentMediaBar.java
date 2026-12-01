package io.github.joey12725.helios.agent.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The now-playing pill: a small animated equaliser, optional room prefix + "Title · Artist" scrolling as a marquee,
 * and full-height pause/play + next touch targets (tapping the title area also toggles play/pause).
 * Height drives every size inside (designed at 60 units). Theme changes repaint in place without resetting marquee.
 */
public final class AgentMediaBar extends LinearLayout {
    public interface Listener { void onPlayPause(); void onNext(); }

    static final float DESIGN_H = 60f;

    private final Eq eq;
    private final TextView text;
    private final GlyphButton playPause, next;
    private AgentTheme theme = AgentTheme.DAY;
    private String room = "", title = "", artist = "";
    private boolean playing, textBuilt;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final CharacterStyle roomSpan = new DynamicColorSpan(0);
    private final CharacterStyle titleSpan = new DynamicColorSpan(1);
    private final CharacterStyle artistSpan = new DynamicColorSpan(2);

    private final class DynamicColorSpan extends CharacterStyle implements UpdateAppearance {
        private final int role; // 0=room, 1=title, 2=artist
        DynamicColorSpan(int role) { this.role = role; }
        @Override public void updateDrawState(TextPaint ds) {
            ds.setColor(role == 0 ? theme.accentAqua : role == 1 ? theme.title : theme.artist);
        }
    }

    public AgentMediaBar(Context c, final Listener l) {
        super(c);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setWillNotDraw(false);
        rim.setStyle(Paint.Style.STROKE);
        OnClickListener togglePlay = new OnClickListener() { @Override public void onClick(View v) { if (l != null) l.onPlayPause(); } };
        setOnClickListener(togglePlay);
        eq = new Eq(c);
        eq.setOnClickListener(togglePlay);
        text = new TextView(c);
        text.setSingleLine(true);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        text.setMarqueeRepeatLimit(-1);
        text.setHorizontallyScrolling(true);
        text.setSelected(true); // marquee runs without focus
        text.setIncludeFontPadding(false);
        text.setTypeface(AgentGlyphs.geist(c, 450));
        text.setOnClickListener(togglePlay);
        playPause = new GlyphButton(c, "mdi:pause");
        next = new GlyphButton(c, "mdi:skip-next");
        playPause.setOnClickListener(togglePlay);
        next.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (l != null) l.onNext(); } });
        addView(eq);
        addView(text);
        addView(playPause);
        addView(next);
        setTheme(theme);
    }

    public void setContent(String title, String artist, boolean playing) {
        setContent("", title, artist, playing);
    }

    public void setContent(String roomLabel, String title, String artist, boolean playing) {
        String r = roomLabel == null ? "" : roomLabel.trim();
        String t = title == null ? "" : title.trim();
        String a = artist == null ? "" : artist.trim();
        // Avoid "Living Room · Living Room TV" when title fell back to the player's friendly name.
        if (!r.isEmpty() && t.toLowerCase(java.util.Locale.ROOT).startsWith(r.toLowerCase(java.util.Locale.ROOT))) r = "";
        boolean textChanged = !textBuilt || !r.equals(this.room) || !t.equals(this.title) || !a.equals(this.artist);
        this.room = r;
        this.title = t;
        this.artist = a;
        this.playing = playing;
        playPause.setIcon(playing ? "mdi:pause" : "mdi:play");
        playPause.setContentDescription(playing ? "pause" : "play");
        eq.setPlaying(playing);
        if (textChanged) {
            textBuilt = true;
            renderText();
        }
    }

    public void setTheme(AgentTheme t) {
        theme = t;
        int btnTop = AgentTheme.withAlpha(t.glassTop, 1.1f), rimC = t.pillStroke;
        playPause.setColors(btnTop, t.glassBottom, rimC, t.title);
        next.setColors(0, 0, 0, t.artist);
        eq.invalidate();
        // Repaint existing DynamicColorSpans in place: never call text.setText() here so marquee & layout don't reset.
        text.invalidate();
        invalidate();
    }

    private void renderText() {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (!room.isEmpty()) {
            sb.append(room);
            sb.setSpan(roomSpan, 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int sep = sb.length();
            sb.append("  ·  ");
            sb.setSpan(artistSpan, sep, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int titleStart = sb.length();
        sb.append(title.isEmpty() ? "Now playing" : title);
        sb.setSpan(titleSpan, titleStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!artist.isEmpty()) {
            int s = sb.length();
            sb.append("  ·  ").append(artist);
            sb.setSpan(artistSpan, s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        text.setText(sb);
        text.setSelected(true);
    }

    private int sizedFor = -1;

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int h = MeasureSpec.getSize(hSpec);
        if (h != sizedFor) { sizedFor = h; size(h); }
        super.onMeasure(wSpec, hSpec);
    }

    /** All inner sizes from the pill height (60 units); runs once per height. Full pill height for touch targets. */
    private void size(int h) {
        float u = h / DESIGN_H;
        int inset = Math.round(7 * u);
        setPadding(Math.round(20 * u), 0, Math.round(4 * u), 0);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18 * u);
        eq.setLayoutParams(lp(Math.round(18 * u), Math.round(22 * u), 0, Math.round(14 * u), 0));
        text.setLayoutParams(lp(0, LayoutParams.MATCH_PARENT, 1, 0, Math.round(6 * u)));
        // Full pill height (60x60) hit area; visual disc inset by padding so it breathes inside the pill.
        playPause.setPadding(inset, inset, inset, inset);
        playPause.setLayoutParams(lp(h, h, 0, 0, 0));
        playPause.setGlyphScale(.54f);
        next.setPadding(inset, inset, inset, inset);
        next.setLayoutParams(lp(h, h, 0, 0, 0));
        next.setGlyphScale(.56f);
    }

    private static LayoutParams lp(int w, int h, float weight, int right, int rightGap) {
        LayoutParams p = new LayoutParams(w, h, weight);
        p.rightMargin = right + rightGap;
        return p;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = h / 2;
        rect.set(.5f, .5f, w - .5f, h - .5f);
        if (((theme.pillTop | theme.pillBottom) >>> 24) != 0) {
            bg.setShader(new LinearGradient(0, 0, 0, h, theme.pillTop, theme.pillBottom, Shader.TileMode.CLAMP));
            c.drawRoundRect(rect, r, r, bg);
            // a faint holographic sheen along the top edge
            bg.setShader(new LinearGradient(0, 0, w, 0, new int[]{AgentTheme.withAlpha(AgentTheme.PINK, .16f), AgentTheme.withAlpha(AgentTheme.LAVENDER, .10f), AgentTheme.withAlpha(AgentTheme.AQUA, .16f)},
                null, Shader.TileMode.CLAMP));
            c.drawRoundRect(rect, r, r, bg);
        }
        rim.setStrokeWidth(Math.max(1, h / DESIGN_H));
        rim.setColor(theme.pillStroke);
        c.drawRoundRect(rect, r, r, rim);
    }

    /** Three rounded bars bouncing at ~15 fps while playing; resting low when paused. Colours: pink, lavender, aqua. */
    private final class Eq extends View {
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bar = new RectF();
        private final Runnable tick = new Runnable() { @Override public void run() { invalidate(); if (on && isAttachedToWindow() && isShown()) postDelayed(this, 66); } };
        Eq(Context c) { super(c); }
        void setPlaying(boolean p) { if (on == p) return; on = p; removeCallbacks(tick); if (p && isShown()) post(tick); else invalidate(); }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (on && isShown()) post(tick); }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick); }
        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            removeCallbacks(tick);
            if (on && isAttachedToWindow() && isShown()) post(tick);
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), bw = w / 5f;
            double t = android.os.SystemClock.uptimeMillis() / 1000.0;
            int[] colors = {theme.accentPink, theme.accentLavender, theme.accentAqua};
            for (int i = 0; i < 3; i++) {
                float f = on ? (float) (.35 + .65 * Math.abs(Math.sin(t * (2.1 + i * .7) + i * 1.3))) : .28f;
                float x = i * 2 * bw, bh = h * f;
                bar.set(x, h - bh, x + bw, h);
                p.setColor(colors[i]);
                c.drawRoundRect(bar, bw / 2, bw / 2, p);
            }
        }
    }
}
