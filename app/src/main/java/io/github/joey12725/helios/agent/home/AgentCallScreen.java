package io.github.joey12725.helios.agent.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * Full-screen Agent call (and Assist fallback), on the same 800x480 unit grid as AgentHomeView:
 * <pre>
 * +--------------------------------------------+---------------------------+
 * |        (aura that breathes with the         |  ASSISTANT                |
 * |         voice level)                        |  * Listening              |
 * |        avatar slot (getAvatarSlot(),        |  03:12                    |
 * |        x 16..496, full height)              |                           |
 * |                                             |     (mic)   (( hang up )) |
 * +--------------------------------------------+---------------------------+
 * </pre>
 * Drive it with setState(AgentCallClient state), setOutputLevel(rms) and setMuted; it reports onHangup/onMuteChanged.
 */
public final class AgentCallScreen extends FrameLayout {
    public interface Listener { void onHangup(); void onMuteChanged(boolean muted); }

    static final float AURA_EPSILON = 0.005f;
    static final float PANEL_X = 524f, RIGHT_MARGIN = 24f, DOT_OFFSET = 22f;
    static final float MUTE_SIZE = 80f, HANGUP_SIZE = 92f, BTN_GAP = 28f;

    /** Exponential decay for the speaking aura so it returns smoothly to 0 when output stops. Pure Java for tests. */
    static float decayLevel(float current, long elapsedMs) {
        if (current <= AURA_EPSILON) return 0f;
        if (elapsedMs <= 0L) return current;
        float next = current * (float) Math.exp(-elapsedMs / 150.0);
        return next <= AURA_EPSILON ? 0f : next;
    }

    private final Listener listener;
    private final AgentBackdrop backdrop;
    private final Aura aura;
    private final FrameLayout avatarSlot;
    private final TextView name, caption, timer;
    private final Dot dot;
    private final GlyphButton mute, hangup;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private AgentTheme theme = AgentTheme.DAY;
    private boolean night, muted, ended, assistMode;
    private String state = "connecting";
    private long startedAt = -1, lastLevelMs;
    private float level, unit = 1;

    public AgentCallScreen(Context c, Listener l) {
        super(c);
        listener = l;
        backdrop = new AgentBackdrop(c, true);
        addView(backdrop);
        aura = new Aura(c);
        addView(aura);
        avatarSlot = new FrameLayout(c);
        avatarSlot.setClipChildren(false);
        addView(avatarSlot);
        name = text(c, 600, .18f);
        name.setText(AgentHomeConfig.DEFAULT_NAME.toUpperCase(java.util.Locale.ROOT));
        caption = text(c, 400, .01f);
        timer = text(c, 300, .02f);
        timer.setTypeface(AgentGlyphs.geistMono(c, 300));
        timer.setFontFeatureSettings("tnum");
        dot = new Dot(c);
        addView(dot);
        mute = new GlyphButton(c, "mdi:microphone");
        mute.setContentDescription("mute");
        mute.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { setMuted(!muted); if (listener != null) listener.onMuteChanged(muted); }
        });
        addView(mute);
        hangup = new GlyphButton(c, "mdi:phone-hangup");
        hangup.setContentDescription("hang up");
        hangup.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                if (ended) return;
                setState("ending");
                if (listener != null) listener.onHangup();
            }
        });
        addView(hangup);
        applyTheme();
        setState("connecting");
    }

    private TextView text(Context c, int weight, float spacing) {
        TextView t = new TextView(c);
        t.setTypeface(AgentGlyphs.geist(c, weight));
        t.setIncludeFontPadding(false);
        t.setLetterSpacing(spacing);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        addView(t);
        return t;
    }

    public FrameLayout getAvatarSlot() { return avatarSlot; }

    /** Back to a fresh "connecting" screen for the next call. */
    public void reset() {
        ended = false;
        startedAt = -1;
        muted = false;
        level = 0f;
        lastLevelMs = 0L;
        assistMode = false;
        mute.setVisibility(VISIBLE);
        hangup.setEnabled(true);
        setMuted(false);
        setState("connecting");
        aura.invalidate();
    }

    private String assistantName = AgentHomeConfig.DEFAULT_NAME;

    /** The display name from the HA "agent" document (agent.name). */
    public void setAssistantName(String name) {
        assistantName = name == null || name.trim().isEmpty() ? AgentHomeConfig.DEFAULT_NAME : name.trim();
        this.name.setText(assistantName.toUpperCase(java.util.Locale.ROOT));
    }

    /** Assist fallback has no live mic mute; hide the mute button and center hangup. */
    public void setAssistMode(boolean on) {
        if (assistMode == on) return;
        assistMode = on;
        mute.setVisibility(on ? GONE : VISIBLE);
        requestLayout();
    }

    /** AgentCallClient states: connecting|ready|listening|agent_speaking|thinking|ending|error. Unknown states keep the caption. */
    public void setState(String s) {
        if (s == null) return;
        state = s;
        String text; int color; boolean live = true;
        switch (s) {
            case "connecting": text = "Calling " + assistantName + "…"; color = theme.accentLavender; break;
            case "ready": case "listening": text = "Listening"; color = theme.accentAqua; break;
            case "agent_speaking": text = assistantName + " is speaking"; color = theme.accentPink; break;
            case "thinking": text = "Thinking…"; color = theme.accentLavender; break;
            case "ending": text = "Call ended"; color = theme.captionMuted; live = false; break;
            case "error": text = "Something went wrong"; color = theme.failure; live = false; break;
            default: return;
        }
        if (muted && ("ready".equals(s) || "listening".equals(s))) text = "Muted";
        caption.setText(text);
        dot.set(color, live && isShown());
        if (!"agent_speaking".equals(s) && level != 0f) {
            level = 0f;
            lastLevelMs = 0L;
            aura.invalidate();
        }
        if (startedAt < 0 && !"connecting".equals(s) && !"ending".equals(s) && !"error".equals(s)) {
            startedAt = SystemClock.elapsedRealtime();
            if (isShown()) ui.post(clock);
        }
        if ("ending".equals(s) || "error".equals(s)) {
            ended = true;
            hangup.setEnabled(false);
            hangup.setAlpha(.5f);
            ui.removeCallbacks(clock);
        } else {
            hangup.setAlpha(1);
        }
        timer.setVisibility(startedAt < 0 ? INVISIBLE : VISIBLE);
    }

    /** The assistant's output RMS 0..1 (~every 20 ms): fast attack, slow release, drives the aura and backdrop swell. */
    public void setOutputLevel(float rms) {
        float v = Math.max(0, Math.min(1, rms * 2.2f));
        level = v > level ? v : level * .9f + v * .1f;
        if (level <= AURA_EPSILON) level = 0f;
        lastLevelMs = SystemClock.uptimeMillis();
        aura.invalidate();
    }

    public void setMuted(boolean m) {
        muted = m;
        mute.setIcon(m ? "mdi:microphone-off" : "mdi:microphone");
        mute.setContentDescription(m ? "unmute" : "mute");
        applyButtons();
        setState(state);
    }

    public void setNight(boolean on) {
        if (night == on) return;
        night = on;
        applyTheme();
    }

    private void applyTheme() {
        theme = night ? AgentTheme.NIGHT : AgentTheme.DAY;
        backdrop.setNightAmount(night ? 1f : 0f);
        name.setTextColor(theme.accentLavender);
        caption.setTextColor(theme.caption);
        timer.setTextColor(theme.captionMuted);
        applyButtons();
        aura.invalidate();
        setState(state);
    }

    private void applyButtons() {
        if (muted) mute.setColors(AgentTheme.withAlpha(theme.caption, night ? .25f : .9f), AgentTheme.withAlpha(theme.caption, night ? .18f : .75f), 0, theme.bgTop);
        else mute.setColors(theme.glassTop, theme.glassBottom, theme.glassStroke, theme.caption);
        hangup.setColors(theme.hangupTop, theme.hangupBottom, 0, theme.onHangup);
        hangup.setGlyphScale(.46f);
        mute.setGlyphScale(.44f);
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (startedAt < 0 || ended || !isShown()) return;
            long s = (SystemClock.elapsedRealtime() - startedAt) / 1000;
            timer.setText(s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60));
            ui.postDelayed(this, 1000 - (SystemClock.elapsedRealtime() - startedAt) % 1000);
        }
    };

    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); ui.removeCallbacks(clock); dot.stop(); }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); syncRunning(); }
    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncRunning();
    }

    private void syncRunning() {
        if (isShown() && isAttachedToWindow()) {
            if (startedAt >= 0 && !ended) { ui.removeCallbacks(clock); ui.post(clock); }
            setState(state);
        } else {
            ui.removeCallbacks(clock);
            dot.stop();
        }
    }

    // ------------------------------------------------------------------ layout

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        unit = Math.min(w, h) / 480f;
        float u = unit, wu = w / u;
        name.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18 * u);
        caption.setTextSize(TypedValue.COMPLEX_UNIT_PX, 28 * u);
        timer.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20 * u);
        measure(backdrop, w, h, true);
        measure(aura, w, h, true);
        measure(avatarSlot, Math.round(480 * u), h, true);
        float panelRight = wu - RIGHT_MARGIN;
        int namePanel = Math.round(Math.max(0f, panelRight - PANEL_X) * u);
        int captionPanel = Math.round(Math.max(0f, panelRight - (PANEL_X + DOT_OFFSET)) * u);
        measure(name, namePanel, 0, false);
        measure(caption, captionPanel, 0, false);
        measure(timer, captionPanel, 0, false);
        measure(dot, Math.round(12 * u), Math.round(12 * u), true);
        measure(mute, Math.round(MUTE_SIZE * u), Math.round(MUTE_SIZE * u), true);
        measure(hangup, Math.round(HANGUP_SIZE * u), Math.round(HANGUP_SIZE * u), true);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        float u = unit, wu = (r - l) / u, hu = (b - t) / u;
        place(backdrop, 0, 0);
        place(aura, 0, 0);
        place(avatarSlot, Math.round(16 * u), 0);
        float px = PANEL_X;
        place(name, Math.round(px * u), Math.round(118 * u));
        float cy = 118 + 18 + 16;
        place(dot, Math.round(px * u), Math.round((cy + 10) * u));
        place(caption, Math.round((px + DOT_OFFSET) * u), Math.round(cy * u));
        place(timer, Math.round((px + DOT_OFFSET) * u), Math.round((cy + 30 + 12) * u));
        float by = hu - 44 - HANGUP_SIZE;
        float avail = Math.max(0f, wu - RIGHT_MARGIN - px);
        if (assistMode) {
            float hx = px + Math.max(0f, (avail - HANGUP_SIZE) / 2f);
            place(hangup, Math.round(hx * u), Math.round(by * u));
        } else {
            float total = MUTE_SIZE + BTN_GAP + HANGUP_SIZE;
            float bx = px + Math.max(0f, (avail - total) / 2f);
            place(mute, Math.round(bx * u), Math.round((by + (HANGUP_SIZE - MUTE_SIZE) / 2f) * u));
            place(hangup, Math.round((bx + MUTE_SIZE + BTN_GAP) * u), Math.round(by * u));
        }
    }

    private static void measure(View v, int w, int h, boolean exact) {
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), exact ? MeasureSpec.EXACTLY : MeasureSpec.AT_MOST),
            exact ? MeasureSpec.makeMeasureSpec(Math.max(0, h), MeasureSpec.EXACTLY) : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
    }
    private static void place(View v, int x, int y) { v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight()); }

    /** Soft halo plus two thin rings centred behind the avatar; they swell with the assistant's voice and decay smoothly to 0. */
    private final class Aura extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        Aura(Context c) { super(c); ring.setStyle(Paint.Style.STROKE); }
        @Override protected void onDraw(Canvas c) {
            if (level > AURA_EPSILON) {
                long now = SystemClock.uptimeMillis();
                if (lastLevelMs > 0L) {
                    long dt = now - lastLevelMs;
                    if (dt > 0L) {
                        level = decayLevel(level, dt);
                        lastLevelMs = now;
                    }
                } else {
                    lastLevelMs = now;
                }
            } else {
                level = 0f;
            }
            float u = unit, cx = (16 + 240) * u, cy = getHeight() / 2f, base = 190 * u, r = base * (1 + .10f * level);
            int a = theme.aura;
            p.setShader(new RadialGradient(cx, cy, r, new int[]{AgentTheme.withAlpha(a, .30f + .30f * level), AgentTheme.withAlpha(a, .10f + .10f * level), a & 0xFFFFFF},
                new float[]{0f, .6f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, p);
            ring.setStrokeWidth(1.2f * u);
            ring.setColor(AgentTheme.withAlpha(theme.accentAqua, .18f + .35f * level));
            c.drawCircle(cx, cy, r * .92f, ring);
            ring.setColor(AgentTheme.withAlpha(theme.accentPink, .10f + .25f * level));
            c.drawCircle(cx, cy, r * 1.08f + 6 * u * level, ring);
            if (level > AURA_EPSILON && isShown()) postInvalidateOnAnimation();
        }
    }

    /** The state dot: breathes (alpha 0.35..1) while the call screen is visible and live, still when ended/hidden. */
    private final class Dot extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color;
        private ValueAnimator breathe;
        Dot(Context c) { super(c); }
        void set(int color, boolean live) {
            this.color = color;
            if (live && breathe == null) {
                breathe = ValueAnimator.ofFloat(.35f, 1f);
                breathe.setDuration(1100);
                breathe.setRepeatMode(ValueAnimator.REVERSE);
                breathe.setRepeatCount(ValueAnimator.INFINITE);
                breathe.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override public void onAnimationUpdate(ValueAnimator a) { setAlpha((Float) a.getAnimatedValue()); }
                });
                breathe.start();
            } else if (!live) { stop(); setAlpha(1); }
            invalidate();
        }
        void stop() { if (breathe != null) { breathe.cancel(); breathe = null; } }
        @Override protected void onDraw(Canvas c) { p.setColor(color); c.drawCircle(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f, p); }
    }
}
