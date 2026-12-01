package io.github.joey12725.helios.agent.home;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The alarm sheet: a glass card over a dimmed Agent home, opened by tapping the alarm line under the date.
 * <pre>
 *   +------------------------------------------------------------+
 *   |            Alarm tomorrow 7:00 · Weekend off           (x) |
 *   |                 This week: 4-day (7:00)                    |
 *   |                  Weekend: no alarm                         |
 *   |   ( alarm 7:00 week )  ( alarm 8:30 week )  (  gentle  )     |   1-3 pills in a row, 4 as 2x2
 *   |                 [error text on failure]                    |
 *   +------------------------------------------------------------+
 * </pre>
 * The owner (AgentHomeView) fills it and runs the actions; this class only draws, reports taps and dismisses itself on a
 * tap outside the card, the close control, or IDLE_MS without a touch (never while an action is pending).
 * Sizes are design units of the 800x480 grid, like the rest of the home screen.
 */
final class AgentAlarmSheet extends ViewGroup {
    interface Listener {
        void onAction(int index);
        void onDismissed();
    }

    static final long IDLE_MS = 20_000;
    static final float CARD_W = 680, PAD = 26, GAP = 12, PILL_H = 58, CLOSE = 48, RADIUS = 28;

    /** Pill grid for n actions: columns and rows (1-3 in one row, 4 as 2x2). Pure so it is unit-tested. */
    static int[] grid(int n) {
        if (n <= 0) return new int[]{0, 0};
        if (n == 4) return new int[]{2, 2};
        return new int[]{Math.min(n, 3), (n + 2) / 3};
    }

    private final Listener listener;
    private final TextView title, week, weekend, error;
    private final GlyphButton close;
    private final List<Pill> pills = new ArrayList<>();
    private AgentTheme theme = AgentTheme.DAY;
    private float unit = 1;
    private final RectF card = new RectF();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean open;
    private ValueAnimator fade;

    private final Runnable idle = new Runnable() {
        @Override public void run() {
            if (!open) return;
            for (Pill p : pills) if (p.pending) { bump(); return; } // never close under a running action
            dismiss();
        }
    };

    AgentAlarmSheet(Context c, Listener l) {
        super(c);
        this.listener = l;
        setWillNotDraw(false);
        setVisibility(GONE);
        setClickable(true);
        rim.setStyle(Paint.Style.STROKE);
        title = text(c, 500, 2);
        week = text(c, 400, 1);
        weekend = text(c, 400, 1);
        error = text(c, 400, 2);
        error.setVisibility(GONE);
        close = new GlyphButton(c, "mdi:close");
        close.setContentDescription("Close");
        close.setGlyphScale(.46f);
        close.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { dismiss(); } });
        addView(title); addView(week); addView(weekend); addView(error); addView(close);
        setTheme(theme);
    }

    private static TextView text(Context c, int weight, int lines) {
        TextView t = new TextView(c);
        t.setTypeface(AgentGlyphs.geist(c, weight));
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setMaxLines(lines);
        t.setSingleLine(lines == 1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    // ------------------------------------------------------------------ owner API

    boolean isOpen() { return open; }

    /** Replaces the pills (one per action label/icon); keeps the sheet open. */
    void setActions(List<AgentHomeConfig.AlarmAction> actions) {
        for (Pill p : pills) removeView(p);
        pills.clear();
        for (int i = 0; i < actions.size(); i++) {
            final int index = i;
            AgentHomeConfig.AlarmAction a = actions.get(i);
            Pill p = new Pill(getContext(), a.label, a.icon);
            p.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { if (!((Pill) v).pending && listener != null) listener.onAction(index); }
            });
            p.setTheme(theme);
            addView(p);
            pills.add(p);
        }
        requestLayout();
    }

    Pill pill(int i) { return i >= 0 && i < pills.size() ? pills.get(i) : null; }

    /** Live content; null week/weekend lines are hidden. */
    void setContent(String titleText, String weekText, String weekendText, boolean[] active) {
        setText(title, titleText);
        setText(week, weekText);
        setText(weekend, weekendText);
        for (int i = 0; i < pills.size(); i++) pills.get(i).setActive(active != null && i < active.length && active[i]);
    }

    void setError(String text) {
        setText(error, text);
    }

    private void setText(TextView t, String s) {
        boolean show = s != null && !s.trim().isEmpty();
        String now = show ? s.trim() : "";
        if (!now.contentEquals(t.getText())) { t.setText(now); requestLayout(); }
        int v = show ? VISIBLE : GONE;
        if (t.getVisibility() != v) { t.setVisibility(v); requestLayout(); }
    }

    void setTheme(AgentTheme t) {
        theme = t;
        title.setTextColor(t.title);
        week.setTextColor(t.date);
        weekend.setTextColor(t.date);
        error.setTextColor(t.failure);
        close.setColors(AgentTheme.withAlpha(t.glassTop, 1.1f), t.glassBottom, t.pillStroke, t.artist);
        for (Pill p : pills) p.setTheme(t);
        invalidate();
    }

    void show() {
        if (open) { bump(); return; }
        open = true;
        setError(null);
        setVisibility(VISIBLE);
        animateTo(1, 200);
        bump();
        announceForAccessibility(title.getText());
    }

    void dismiss() {
        if (!open) return;
        open = false;
        removeCallbacks(idle);
        animateTo(0, 160);
        if (listener != null) listener.onDismissed();
    }

    /** Closes without animation (detach, config without an alarm). */
    void dismissNow() {
        boolean was = open;
        open = false;
        removeCallbacks(idle);
        if (fade != null) fade.cancel();
        setAlpha(0);
        setVisibility(GONE);
        if (was && listener != null) listener.onDismissed();
    }

    private void bump() {
        removeCallbacks(idle);
        if (open) postDelayed(idle, IDLE_MS);
    }

    private void animateTo(final float to, long ms) {
        if (fade != null) fade.cancel();
        fade = ValueAnimator.ofFloat(getAlpha(), to);
        fade.setDuration(ms);
        fade.setInterpolator(new DecelerateInterpolator(1.4f));
        fade.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float f = (Float) a.getAnimatedValue();
                setAlpha(f);
                float lift = (1 - f) * 16 * unit;
                for (int i = 0; i < getChildCount(); i++) getChildAt(i).setTranslationY(lift);
                cardLift = lift;
                invalidate();
                if (f == 0 && to == 0) setVisibility(GONE);
            }
        });
        fade.start();
    }

    private float cardLift;

    // ------------------------------------------------------------------ touch: modal

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (!open) return false;
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            bump();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true); // no page swipe under the sheet
        }
        super.dispatchTouchEvent(e);
        return true; // modal: nothing reaches the home screen underneath
    }

    private boolean downOutside;

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        boolean outside = !card.contains(e.getX(), e.getY());
        if (a == MotionEvent.ACTION_DOWN) downOutside = outside;
        else if (a == MotionEvent.ACTION_UP && downOutside && outside) dismiss();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(idle);
        if (fade != null) fade.cancel();
    }

    // ------------------------------------------------------------------ layout

    private float titleW() { return cardW() - 2 * PAD - 2 * (CLOSE - 6); }
    private float cardW() { return Math.min(CARD_W, getMeasuredWidth() / unit - 48); }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        unit = Math.max(.01f, Math.min(w, h) / 480f);
        float u = unit, inner = cardW() - 2 * PAD;
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 23 * u);
        week.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18 * u);
        weekend.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18 * u);
        error.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16 * u);
        wrap(title, Math.round(titleW() * u));
        wrap(week, Math.round(inner * u));
        wrap(weekend, Math.round(inner * u));
        wrap(error, Math.round(inner * u));
        int cs = Math.round(CLOSE * u);
        close.measure(MeasureSpec.makeMeasureSpec(cs, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(cs, MeasureSpec.EXACTLY));
        int[] g = grid(pills.size());
        if (g[0] > 0) {
            float pw = (inner - (g[0] - 1) * GAP) / g[0];
            for (Pill p : pills) p.measure(MeasureSpec.makeMeasureSpec(Math.round(pw * u), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.round(PILL_H * u), MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        float u = unit, wu = (r - l) / u, hu = (b - t) / u, cw = cardW(), inner = cw - 2 * PAD;
        int[] g = grid(pills.size());
        float th = title.getMeasuredHeight() / u;
        float h = PAD + Math.max(th, 8);
        if (week.getVisibility() == VISIBLE) h += 8 + week.getMeasuredHeight() / u;
        if (weekend.getVisibility() == VISIBLE) h += 4 + weekend.getMeasuredHeight() / u;
        h += 22 + g[1] * PILL_H + Math.max(0, g[1] - 1) * GAP;
        if (error.getVisibility() == VISIBLE) h += 12 + error.getMeasuredHeight() / u;
        h += PAD;
        float cx = (wu - cw) / 2f, cy = Math.max(12, (hu - h) / 2f);
        card.set(cx * u, cy * u, (cx + cw) * u, (cy + h) * u);

        float y = cy + PAD;
        center(title, wu, y); y += Math.max(th, 8);
        if (week.getVisibility() == VISIBLE) { y += 8; center(week, wu, y); y += week.getMeasuredHeight() / u; }
        if (weekend.getVisibility() == VISIBLE) { y += 4; center(weekend, wu, y); y += weekend.getMeasuredHeight() / u; }
        y += 22;
        if (g[0] > 0) {
            float pw = (inner - (g[0] - 1) * GAP) / g[0];
            for (int i = 0; i < pills.size(); i++) {
                int row = i / g[0], col = i % g[0];
                int inRow = Math.min(g[0], pills.size() - row * g[0]);
                float rowW = inRow * pw + (inRow - 1) * GAP, x0 = cx + PAD + (inner - rowW) / 2f;
                place(pills.get(i), x0 + col * (pw + GAP), y + row * (PILL_H + GAP), u);
            }
            y += g[1] * PILL_H + (g[1] - 1) * GAP;
        }
        if (error.getVisibility() == VISIBLE) { y += 12; center(error, wu, y); }
        place(close, cx + cw - CLOSE - 10, cy + 10, u);
    }

    private void center(View v, float wu, float y) { place(v, (wu * unit - v.getMeasuredWidth()) / 2f / unit, y, unit); }
    private static void place(View v, float x, float y, float u) {
        int px = Math.round(x * u), py = Math.round(y * u);
        v.layout(px, py, px + v.getMeasuredWidth(), py + v.getMeasuredHeight());
    }
    private static void wrap(View v, int maxW) {
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, maxW), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas c) {
        float day = day(theme);
        // scrim: darker at night so the dim rose clock behind does not compete
        c.drawColor(AgentTheme.withAlpha(0xFF000000, .58f + .22f * (1 - day)));
        c.save();
        c.translate(0, cardLift);
        float r = RADIUS * unit;
        // opaque-enough body from the backdrop colours, then the frosted glass of the pill/buttons on top
        fill.setShader(new LinearGradient(0, card.top, 0, card.bottom, AgentTheme.withAlpha(AgentTheme.lerp(theme.bgTop, 0xFF2A1F4A, .5f * day), .97f),
            AgentTheme.withAlpha(theme.bgBottom, .97f), Shader.TileMode.CLAMP));
        c.drawRoundRect(card, r, r, fill);
        if (day > 0) {
            fill.setShader(new LinearGradient(0, card.top, 0, card.bottom, theme.pillTop, theme.pillBottom, Shader.TileMode.CLAMP));
            c.drawRoundRect(card, r, r, fill);
            fill.setShader(new LinearGradient(card.left, 0, card.right, 0, new int[]{AgentTheme.withAlpha(AgentTheme.PINK, .14f * day),
                AgentTheme.withAlpha(AgentTheme.LAVENDER, .08f * day), AgentTheme.withAlpha(AgentTheme.AQUA, .14f * day)}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(card, r, r, fill);
        }
        fill.setShader(null);
        rim.setStrokeWidth(Math.max(1, 1.2f * unit));
        rim.setColor(day > 0 ? theme.pillStroke : theme.glassStroke);
        c.drawRoundRect(card, r, r, rim);
        c.restore();
    }

    /** How "day" a theme is (night glass is fully transparent), as AgentButton computes it. */
    static float day(AgentTheme t) { return Math.min(1f, (t.glassTop >>> 24) / 46f); }

    // ------------------------------------------------------------------ pill

    /**
     * One action pill: glass like the media pill, MDI icon + label, a pink wash and rim while "active", a pulsing rim while
     * HA answers, then a mint (ok) or rose (fail + shake) rim that fades, like AgentButton.
     */
    static final class Pill extends View {
        private final String label, glyph;
        private AgentTheme theme = AgentTheme.DAY;
        private boolean active;
        boolean pending;
        private boolean resultOk;
        private float press, result;
        private long pendingSince;
        private ValueAnimator pressAnim, resultAnim;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG), icon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        Pill(Context c, String label, String mdiIcon) {
            super(c);
            this.label = label;
            this.glyph = mdiIcon == null ? null : AgentGlyphs.glyph(c, mdiIcon);
            icon.setTypeface(AgentGlyphs.mdi(c));
            text.setTypeface(AgentGlyphs.geist(c, 500));
            rim.setStyle(Paint.Style.STROKE);
            setClickable(true);
            setSoundEffectsEnabled(false);
            describe();
        }

        void setTheme(AgentTheme t) { theme = t; invalidate(); }
        void setActive(boolean a) { if (active == a) return; active = a; describe(); invalidate(); }
        boolean isActive() { return active; }

        private void describe() { setContentDescription(label + (active ? ", on" : "")); }

        void setPending(boolean p) {
            if (pending == p) return;
            pending = p;
            pendingSince = SystemClock.uptimeMillis();
            if (p) postOnAnimation(pulse);
            invalidate();
        }

        void showResult(boolean ok) {
            resultOk = ok;
            if (resultAnim != null) resultAnim.cancel();
            resultAnim = ValueAnimator.ofFloat(1f, 0f);
            resultAnim.setDuration(ok ? 900 : 1400);
            resultAnim.setInterpolator(new DecelerateInterpolator());
            resultAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) { result = (Float) a.getAnimatedValue(); invalidate(); }
            });
            resultAnim.start();
            if (!ok) {
                float u = getHeight() / PILL_H;
                ObjectAnimator s = ObjectAnimator.ofFloat(this, "translationX", 0, -5 * u, 5 * u, -3.5f * u, 3.5f * u, -1.5f * u, 0);
                s.setDuration(420);
                s.start();
            }
        }

        private final Runnable pulse = new Runnable() {
            @Override public void run() { if (!pending || !isAttachedToWindow()) return; invalidate(); postOnAnimation(this); }
        };

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) animatePress(1);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) animatePress(0);
            return super.onTouchEvent(e);
        }

        @Override public boolean performClick() { return super.performClick(); }

        private void animatePress(float to) {
            if (pressAnim != null) pressAnim.cancel();
            pressAnim = ValueAnimator.ofFloat(press, to);
            pressAnim.setDuration(to > 0 ? 90 : 220);
            pressAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator va) { press = (Float) va.getAnimatedValue(); invalidate(); }
            });
            pressAnim.start();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float u = h / PILL_H, day = day(theme), r = h / 2;
            int accent = theme.accentPink;
            c.save();
            float s = 1 - .04f * press;
            c.scale(s, s, w / 2, h / 2);
            rect.set(1, 1, w - 1, h - 1);

            if (((theme.pillTop | theme.pillBottom) >>> 24) != 0) {
                fill.setShader(new LinearGradient(0, 0, 0, h, theme.pillTop, theme.pillBottom, Shader.TileMode.CLAMP));
                c.drawRoundRect(rect, r, r, fill);
            }
            float wash = (active ? .30f * day + .16f * (1 - day) : 0) + press * (.10f * day + .10f * (1 - day));
            if (wash > 0) {
                fill.setShader(new LinearGradient(0, 0, 0, h, AgentTheme.withAlpha(accent, wash * 1.2f), AgentTheme.withAlpha(accent, wash * .6f), Shader.TileMode.CLAMP));
                c.drawRoundRect(rect, r, r, fill);
            }
            fill.setShader(null);

            int rimColor = active ? AgentTheme.withAlpha(accent, .9f) : theme.pillStroke;
            float rimW = (active ? 2f : 1.2f) * u;
            if (pending) {
                float t = (SystemClock.uptimeMillis() - pendingSince) / 1000f;
                float a = .35f + .65f * (float) Math.abs(Math.sin(t * Math.PI * 1.4));
                rimColor = AgentTheme.withAlpha(accent, a);
                rimW = 2.4f * u;
            }
            if (result > 0) {
                rimColor = AgentTheme.lerp(rimColor, resultOk ? theme.success : theme.failure, result);
                rimW = Math.max(rimW, 2.6f * u);
            }
            rim.setStrokeWidth(rimW);
            rim.setColor(rimColor);
            rect.inset(rimW / 2 - .5f, rimW / 2 - .5f);
            c.drawRoundRect(rect, r - rimW / 2, r - rimW / 2, rim);

            // icon + label, centred together; the label ellipsizes in narrow pills
            int fg = active ? theme.title : theme.artist;
            if (result > 0 && !resultOk) fg = AgentTheme.lerp(fg, theme.failure, .7f * result);
            float iconSize = 24 * u, gap = glyph == null ? 0 : 8 * u, padX = 18 * u;
            text.setTextSize(17 * u);
            float avail = w - 2 * padX - (glyph == null ? 0 : iconSize + gap);
            String shown = TextUtils.ellipsize(label, text, Math.max(0, avail), TextUtils.TruncateAt.END).toString();
            float tw = text.measureText(shown), total = (glyph == null ? 0 : iconSize + gap) + tw;
            float x = (w - total) / 2, cy = h / 2;
            if (glyph != null) {
                icon.setTextSize(iconSize);
                icon.setColor(active ? AgentTheme.lerp(theme.title, accent, .55f * day + .3f * (1 - day)) : fg);
                Paint.FontMetrics m = icon.getFontMetrics();
                icon.setTextAlign(Paint.Align.LEFT);
                c.drawText(glyph, x, cy - (m.ascent + m.descent) / 2, icon);
                x += iconSize + gap;
            }
            text.setColor(fg);
            Paint.FontMetrics m = text.getFontMetrics();
            c.drawText(shown, x, cy - (m.ascent + m.descent) / 2, text);
            c.restore();
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            removeCallbacks(pulse);
            if (pressAnim != null) pressAnim.cancel();
            if (resultAnim != null) resultAnim.cancel();
        }
    }
}
