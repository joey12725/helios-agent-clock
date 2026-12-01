package io.github.joey12725.helios.agent.home;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * One round glass button of the Agent home row. The view is square; the glass disc leaves a margin (PAD of 92 units) for
 * the hold ring and the glow. States, all drawn here:
 * - pressed: the disc sinks 6% and brightens;
 * - hold (only when the button has a hold action): after 120 ms a pink-lavender-aqua ring fills clockwise and, at 700 ms,
 *   fires once with a soft system click (the clock has no vibrator);
 * - tap/hold confirmation: an accent glow pulse;
 * - pending: a short arc orbits while HA answers; then a success (mint) or failure (rose + shake) ring fades out.
 * At night the theme's glass fills are transparent, so only a faint rose outline and icon remain.
 */
public final class AgentButton extends View {
    public interface Listener { void onTap(AgentButton b); void onHold(AgentButton b); }

    static final float SIZE = 92, PAD = 10;
    public final String id;
    private final String glyph, accentName;
    private final HoldGesture gesture;
    private Listener listener;
    private AgentTheme theme = AgentTheme.DAY;

    private float press, glow, result, holdFlash, pendingAngle;
    private boolean resultOk, pending, inside;
    private ValueAnimator pressAnim, glowAnim, resultAnim, flashAnim;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
        icon = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Path clip = new Path();
    private final Matrix rot = new Matrix();

    public AgentButton(Context c, String id, String mdiIcon, String accentName, boolean hasHold) {
        super(c);
        this.id = id; this.accentName = accentName; this.gesture = new HoldGesture(hasHold);
        this.glyph = AgentGlyphs.glyph(c, mdiIcon);
        icon.setTypeface(AgentGlyphs.mdi(c));
        icon.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        setClickable(true);
        setContentDescription(id.replace('_', ' '));
        setSoundEffectsEnabled(false); // only the hold threshold ticks; taps are silent like the rest of Helios
    }

    public void setListener(Listener l) { listener = l; }
    public void setTheme(AgentTheme t) { theme = t; invalidate(); }

    /** Tap confirmation: the accent glow swells out and fades. */
    public void pulse() { glowAnim = run(glowAnim, 1f, 0f, 520, new Setter() { public void set(float v) { glow = v; } }); }

    /** While HA is executing the action: a short arc orbits the disc. */
    public void setPending(boolean p) {
        if (pending == p) return;
        pending = p;
        if (p) postOnAnimation(orbit);
        invalidate();
    }

    /** Final feedback for the last action: a mint ring for success; a rose ring and a small shake for failure. */
    public void showResult(boolean ok) {
        resultOk = ok;
        resultAnim = run(resultAnim, 1f, 0f, ok ? 900 : 1400, new Setter() { public void set(float v) { result = v; } });
        if (!ok) {
            float u = getWidth() / SIZE;
            ObjectAnimator s = ObjectAnimator.ofFloat(this, "translationX", 0, -5 * u, 5 * u, -3.5f * u, 3.5f * u, -1.5f * u, 0);
            s.setDuration(420);
            s.start();
        }
    }

    private final Runnable orbit = new Runnable() {
        @Override public void run() {
            if (!pending || !isAttachedToWindow()) return;
            pendingAngle = (pendingAngle + 6) % 360;
            invalidate();
            postOnAnimation(this);
        }
    };

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!gesture.active()) { invalidate(); return; }
            if (gesture.tick(SystemClock.uptimeMillis()) == HoldGesture.Outcome.HOLD) {
                fireHold();
                return;
            }
            invalidate();
            postOnAnimation(this);
        }
    };

    private void fireHold() {
        playSoundEffect(SoundEffectConstants.CLICK);
        holdFlash = 1;
        flashAnim = run(flashAnim, 1f, 0f, 650, new Setter() { public void set(float v) { holdFlash = v; } });
        animatePress(0);
        pulse();
        if (listener != null) listener.onHold(this);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        long now = SystemClock.uptimeMillis();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                gesture.down(now);
                inside = true;
                animatePress(1);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (gesture.holdEnabled()) postOnAnimation(frame); // only hold buttons need per-frame ring updates
                return true;
            case MotionEvent.ACTION_MOVE: {
                float r = getWidth() * .62f, dx = e.getX() - getWidth() / 2f, dy = e.getY() - getHeight() / 2f;
                boolean in = dx * dx + dy * dy <= r * r;
                if (inside && !in) { gesture.cancel(); animatePress(0); }
                inside = in && inside;
                return true;
            }
            case MotionEvent.ACTION_UP: {
                HoldGesture.Outcome o = gesture.up(now, inside);
                animatePress(0);
                if (o == HoldGesture.Outcome.HOLD) fireHold();
                else if (o == HoldGesture.Outcome.TAP) {
                    performClick();
                    pulse();
                    if (listener != null) listener.onTap(this);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                gesture.cancel();
                gesture.up(now, false);
                animatePress(0);
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    private void animatePress(float to) {
        pressAnim = run(pressAnim, press, to, to > 0 ? 90 : 220, new Setter() { public void set(float v) { press = v; } });
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w == 0) return;
        float u = Math.min(w, h) / SIZE, cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - PAD * u;
        // How "day" the theme is: night glass is fully transparent, which also turns off washes and highlights.
        float day = Math.min(1f, (theme.glassTop >>> 24) / 46f);
        int accent = theme.accent(accentName);
        long now = SystemClock.uptimeMillis();
        float progress = gesture.progress(now);

        c.save();
        float s = 1 - .06f * press;
        c.scale(s, s, cx, cy);

        // 1. confirmation glow, swelling outward as it fades
        if (glow > 0) {
            float gr = r * (1.05f + .45f * (1 - glow));
            fill.setShader(new RadialGradient(cx, cy, gr, new int[]{AgentTheme.withAlpha(accent, .55f * glow), AgentTheme.withAlpha(accent, .18f * glow), accent & 0xFFFFFF},
                new float[]{.55f, .8f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, gr, fill);
        }
        // 2. soft shadow under the disc (day only)
        if (day > 0) {
            fill.setShader(new RadialGradient(cx, cy + r * .22f, r * 1.18f, new int[]{AgentTheme.withAlpha(0xFF000000, .38f * day), 0x00000000},
                new float[]{.6f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy + r * .22f, r * 1.18f, fill);
        }
        // 3. glass body: frosted vertical gradient, brighter when pressed, with an accent wash rising from below
        int top = AgentTheme.lerp(theme.glassTop, AgentTheme.withAlpha(0xFFFFFFFF, .30f * day), press * .6f);
        fill.setShader(new LinearGradient(0, cy - r, 0, cy + r, top, theme.glassBottom, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, fill);
        clip.reset();
        clip.addCircle(cx, cy, r, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        if (day > 0) {
            fill.setShader(new RadialGradient(cx, cy + r * 1.05f, r * 1.35f, new int[]{AgentTheme.withAlpha(accent, (.30f + .15f * press) * day), accent & 0xFFFFFF},
                null, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, fill);
            // specular highlight: a soft lens across the upper half
            oval.set(cx - r * .70f, cy - r * .98f, cx + r * .70f, cy - r * .02f);
            fill.setShader(new LinearGradient(0, oval.top, 0, oval.bottom, theme.glassHighlight, theme.glassHighlight & 0xFFFFFF, Shader.TileMode.CLAMP));
            c.drawOval(oval, fill);
        }
        c.restore();
        fill.setShader(null);

        // 4. hairline rim: theme stroke plus an iridescent sweep in daylight
        stroke.setShader(null);
        stroke.setStrokeWidth(1.2f * u);
        stroke.setColor(theme.glassStroke);
        c.drawCircle(cx, cy, r - .6f * u, stroke);
        if (day > 0) {
            stroke.setShader(new SweepGradient(cx, cy, new int[]{AgentTheme.withAlpha(AgentTheme.PINK, .55f * day), AgentTheme.withAlpha(AgentTheme.LAVENDER, .25f * day),
                AgentTheme.withAlpha(AgentTheme.AQUA, .55f * day), AgentTheme.withAlpha(AgentTheme.LAVENDER, .15f * day), AgentTheme.withAlpha(AgentTheme.PINK, .55f * day)}, null));
            c.drawCircle(cx, cy, r - .6f * u, stroke);
            stroke.setShader(null);
        }

        // 5. icon: accent-tinted soft white; the "holo" accent gets a diagonal pink-lavender-aqua fill
        float ts = r * .98f;
        icon.setTextSize(ts);
        int ic = day > 0 ? AgentTheme.lerp(theme.iconBase, accent, .38f * day) : theme.iconBase;
        if (result > 0) ic = AgentTheme.lerp(ic, resultOk ? theme.success : theme.failure, .75f * result);
        icon.setColor(ic);
        if ("holo".equals(accentName) && day > 0 && result <= 0) {
            icon.setShader(new LinearGradient(cx - ts / 2, cy - ts / 2, cx + ts / 2, cy + ts / 2,
                new int[]{AgentTheme.lerp(ic, AgentTheme.PINK, .8f * day), AgentTheme.lerp(ic, AgentTheme.LAVENDER, .8f * day), AgentTheme.lerp(ic, AgentTheme.AQUA, .8f * day)}, null, Shader.TileMode.CLAMP));
        } else icon.setShader(null);
        if (glyph != null) {
            Paint.FontMetrics m = icon.getFontMetrics();
            c.drawText(glyph, cx, cy - (m.ascent + m.descent) / 2, icon);
        } else {
            stroke.setColor(ic); stroke.setStrokeWidth(2 * u);
            c.drawCircle(cx, cy, r * .28f, stroke);
        }
        c.restore();

        // 6. rings live outside the press scale so they never wobble
        float rr = r + PAD * u * .55f;
        oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
        // Subtle hold-affordance cue on hold-capable buttons (short bottom arc + flanking dots when idle)
        if (gesture.holdEnabled() && progress <= 0 && holdFlash <= 0 && !pending && result <= 0) {
            ring.setShader(null);
            ring.setStrokeWidth(2.0f * u);
            int cueColor = day > 0 ? AgentTheme.withAlpha(accent, .46f * day) : AgentTheme.withAlpha(theme.glassStroke, .85f);
            ring.setColor(cueColor);
            c.drawArc(oval, 72f, 36f, false, ring);
            float dotR = 1.25f * u;
            fill.setShader(null);
            fill.setColor(cueColor);
            for (float deg : new float[]{58f, 122f}) {
                double rad = Math.toRadians(deg);
                c.drawCircle(cx + (float) (rr * Math.cos(rad)), cy + (float) (rr * Math.sin(rad)), dotR, fill);
            }
        }
        ring.setStrokeWidth(3.2f * u);
        if (progress > 0 || holdFlash > 0) {
            float p = holdFlash > 0 ? 1 : progress, a = holdFlash > 0 ? holdFlash : Math.min(1, progress * 4);
            ring.setShader(null);
            ring.setColor(AgentTheme.withAlpha(theme.ringTrack, a));
            c.drawCircle(cx, cy, rr, ring);
            SweepGradient sg = new SweepGradient(cx, cy, new int[]{theme.ring1, theme.ring2, theme.ring3, theme.ring1}, null);
            rot.setRotate(-90, cx, cy);
            sg.setLocalMatrix(rot);
            ring.setShader(sg);
            ring.setAlpha(Math.round(255 * a));
            c.drawArc(oval, -90, 360 * p, false, ring);
            ring.setShader(null);
            ring.setAlpha(255);
        }
        if (pending) {
            ring.setShader(null);
            ring.setColor(AgentTheme.withAlpha(accent, .85f));
            c.drawArc(oval, pendingAngle - 90, 46, false, ring);
        }
        if (result > 0) {
            ring.setShader(null);
            ring.setColor(AgentTheme.withAlpha(resultOk ? theme.success : theme.failure, result));
            c.drawCircle(cx, cy, rr, ring);
        }
    }

    // --- tiny animation helper ---
    interface Setter { void set(float v); }
    private ValueAnimator run(ValueAnimator old, float from, float to, long ms, final Setter setter) {
        if (old != null) old.cancel();
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setDuration(ms);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator va) { setter.set((Float) va.getAnimatedValue()); invalidate(); }
        });
        a.start();
        return a;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        for (ValueAnimator a : new ValueAnimator[]{pressAnim, glowAnim, resultAnim, flashAnim}) if (a != null) a.cancel();
        removeCallbacks(frame); removeCallbacks(orbit);
    }
}
