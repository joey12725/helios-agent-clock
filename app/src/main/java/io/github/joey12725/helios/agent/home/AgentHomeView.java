package io.github.joey12725.helios.agent.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.MetricAffectingSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;
import io.github.joey12725.helios.agent.VolumeRouter;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * The agent home screen, laid out on the 800x480 design grid (1 unit = min(w,h)/480 px):
 * <pre>
 * +-----------------------------------------------------------------------+
 * |                         [status line, up to 2 lines]       [TV chip]  |
 * |                                                                       |
 * |                          10:42 pm             (Geist 200/300, tnum)   |
 * |                       Monday · November 30                            |
 * |                 (alarm) Alarm tomorrow 7:00 · Weekend off             |  &lt;- optional agent.alarm line; tap opens AgentAlarmSheet
 * |                                                                       |
 * |          [eq   Room · Title · Artist (marquee)    (||)  >>]           |  &lt;- 60px media pill while playing/recent pause
 * |                 ( )    ( )    ( )    ( )    ( )                       |  &lt;- 1-6 glass buttons from AgentHomeConfig
 * +-----------------------------------------------------------------------+
 * </pre>
 * No avatar or ambient animations live on the home screen (day or night); the avatar only appears on AgentCallScreen
 * during active voice calls / Assist sessions. Feed HA states with setEntityState (it picks the media player itself)
 * or drive media directly with setMedia. Night is decided outside (io.github.joey12725.helios.agent.AgentNight) and applied with
 * setNight. All public methods must be called on the UI thread.
 */
public final class AgentHomeView extends FrameLayout {
    /** Outcome of one HA service call. */
    public interface Result { void done(boolean ok, String error); }

    public interface Actions {
        void callService(String domain, String service, String entityId, JSONObject data);
        void startCall(String opening);
        void hangup();
        /**
         * The form the home screen actually calls. Override it to report the real HA result (e.g. from
         * HaDashboardClient.callService's callback); the default fires the 4-argument call and reports success.
         */
        default void callService(String domain, String service, String entityId, JSONObject data, Result result) {
            callService(domain, service, entityId, data);
            result.done(true, null);
        }
    }

    /** Computed button-row geometry in design units (pure Java so 1-6 button sizing is unit-tested). */
    static final class ButtonRow {
        final float size, gap, width;
        ButtonRow(float size, float gap, float width) { this.size = size; this.gap = gap; this.width = width; }
    }

    static final float W = 800, H = 480, MEDIA_H = 60, MAX_BUTTON_GAP = 28, MIN_BUTTON_GAP = 8;
    static final long RESULT_TIMEOUT_MS = 10_000, NIGHT_FADE_MS = 900, ERROR_BANNER_MS = 4_500;
    static final float ALARM_GAP = 8, ALARM_TEXT = 19, MIN_CLOCK_SCALE = .7f;

    /**
     * Scale for the clock digits so the time/date/alarm block fits {@code avail} units: 1 when it already fits, never below
     * MIN_CLOCK_SCALE. {@code th} is the digits' height, {@code rest} the date/alarm lines and gaps under them.
     */
    static float clockScale(float th, float rest, float avail) {
        if (th <= 0 || th + rest <= avail) return 1f;
        return Math.max(MIN_CLOCK_SCALE, Math.min(1f, (avail - rest) / th));
    }

    /**
     * Lays out 1..6 buttons across {@code colW} design units without overlapping or going off-screen: gap is never
     * negative and button size shrinks cleanly when the column is narrower than the full-size row.
     */
    static ButtonRow computeButtonRow(int count, float colW) {
        float avail = Math.max(0f, colW);
        if (count <= 0) return new ButtonRow(AgentButton.SIZE, 0f, 0f);
        if (count == 1) {
            float bs = Math.min(AgentButton.SIZE, Math.max(1f, avail));
            return new ButtonRow(bs, 0f, bs);
        }
        float bs = AgentButton.SIZE;
        float gap = Math.min(MAX_BUTTON_GAP, (avail - count * bs) / (count - 1));
        if (gap < MIN_BUTTON_GAP) {
            gap = Math.max(0f, Math.min(MIN_BUTTON_GAP, avail / (count * 6f)));
            bs = Math.max(1f, (avail - (count - 1) * gap) / count);
        }
        float rowW = count * bs + (count - 1) * gap;
        return new ButtonRow(bs, gap, rowW);
    }

    private AgentHomeConfig config;
    private final Actions actions;
    private final ActionRunner runner;
    private final LiveStates states = new LiveStates();
    private VolumeRouter volumeRouter;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final AgentBackdrop backdrop;
    private final TextView time, meridiem, date, status, alarm;
    private final AgentAlarmSheet sheet;
    private final int[] alarmSeq = new int[AgentHomeConfig.MAX_ALARM_ACTIONS];
    private String alarmText;
    private final AgentMediaBar media;
    private final VolumeChip chip;
    private final List<AgentButton> buttons = new ArrayList<>();

    private AgentTheme theme = AgentTheme.DAY;
    private boolean night;
    private float nightF, mediaF;
    private ValueAnimator nightAnim, mediaAnim;
    private String mediaPlayer, baseStatus, transientError;
    private float unit = 1;
    private final int[] seq = new int[AgentHomeConfig.MAX_BUTTONS];

    public AgentHomeView(Context c, AgentHomeConfig cfg, Actions a) {
        super(c);
        this.config = cfg == null ? AgentHomeConfig.defaults() : cfg;
        this.actions = a;
        this.runner = new ActionRunner(a);
        setClipChildren(false);

        backdrop = new AgentBackdrop(c, false);
        addView(backdrop);

        time = new TextView(c);
        time.setTypeface(AgentGlyphs.geist(c, 200));
        time.setIncludeFontPadding(false);
        time.setFontFeatureSettings("tnum");
        time.setLetterSpacing(-.02f);
        time.setSingleLine(true);
        addView(time);
        meridiem = new TextView(c);
        meridiem.setTypeface(AgentGlyphs.geist(c, 400));
        meridiem.setIncludeFontPadding(false);
        meridiem.setLetterSpacing(.08f);
        addView(meridiem);
        date = new TextView(c);
        date.setTypeface(AgentGlyphs.geist(c, 400));
        date.setIncludeFontPadding(false);
        date.setLetterSpacing(.03f);
        date.setSingleLine(true);
        addView(date);
        alarm = new TextView(c);
        alarm.setTypeface(AgentGlyphs.geist(c, 400));
        alarm.setIncludeFontPadding(false);
        alarm.setLetterSpacing(.02f);
        alarm.setSingleLine(true);
        alarm.setEllipsize(TextUtils.TruncateAt.END);
        alarm.setVisibility(GONE);
        alarm.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { openAlarmSheet(); } });
        alarm.setOnTouchListener(new OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) v.animate().alpha(.6f).setDuration(90).start();
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) v.animate().alpha(1f).setDuration(200).start();
                return false;
            }
        });
        addView(alarm);

        status = new TextView(c);
        status.setTypeface(AgentGlyphs.geist(c, 400));
        status.setIncludeFontPadding(false);
        status.setSingleLine(false);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.CENTER_HORIZONTAL);
        status.setVisibility(GONE);
        addView(status);

        media = new AgentMediaBar(c, new AgentMediaBar.Listener() {
            @Override public void onPlayPause() { mediaCommand("media_play_pause"); }
            @Override public void onNext() { mediaCommand("media_next_track"); }
        });
        media.setVisibility(GONE);
        media.setAlpha(0);
        addView(media);

        chip = new VolumeChip(c);
        addView(chip);

        sheet = new AgentAlarmSheet(c, new AgentAlarmSheet.Listener() {
            @Override public void onAction(int index) { triggerAlarm(index); }
            @Override public void onDismissed() { }
        });
        addView(sheet); // last: over everything on the home screen

        buildButtons();
        buildAlarm();
        applyTheme();
        tick.run();
    }

    // ------------------------------------------------------------------ public API

    public AgentHomeConfig getConfig() { return config; }

    /** A new "agent" document from HA: rebuilds the buttons and re-evaluates media and volume routing. */
    public void setConfig(AgentHomeConfig cfg) {
        if (cfg == null) return;
        config = cfg;
        if (volumeRouter != null) volumeRouter.setConfig(cfg);
        buildButtons();
        buildAlarm();
        applyTheme();
        refreshMediaFromStates();
        requestLayout();
    }

    /** Live state for one entity (from subscribe_entities). Media players are handled here; night is set by the caller. */
    public void setEntityState(String entityId, String state, JSONObject attrs) {
        setEntityState(entityId, state, attrs, 0L);
    }

    /** Live state with HA's last_changed epoch ms (used to ignore stale paused players). */
    public void setEntityState(String entityId, String state, JSONObject attrs, long lastChangedMs) {
        states.put(entityId, state, attrs, lastChangedMs);
        if (config.mediaPlayers.contains(entityId)) refreshMediaFromStates();
        if (config.alarm != null && config.alarm.entity.equals(entityId)) refreshAlarm();
    }

    /** A small status line above the clock (connection or config problems, microphone hints); null or "" hides it. */
    public void setStatus(String text) {
        baseStatus = text == null || text.trim().isEmpty() ? null : text.trim();
        updateStatusView();
    }

    private final Runnable clearButtonError = new Runnable() {
        @Override public void run() {
            transientError = null;
            updateStatusView();
        }
    };

    private void showButtonError(String error) {
        transientError = error == null || error.trim().isEmpty() ? "Action failed" : error.trim();
        ui.removeCallbacks(clearButtonError);
        ui.postDelayed(clearButtonError, ERROR_BANNER_MS);
        updateStatusView();
    }

    private void updateStatusView() {
        String shown = transientError != null ? transientError : baseStatus;
        boolean show = shown != null && !shown.isEmpty();
        status.setText(show ? shown : "");
        status.setTextColor(transientError != null ? theme.failure : theme.date);
        status.setVisibility(show ? VISIBLE : GONE);
        requestLayout();
    }

    /**
     * Long-press on the clock or date runs this (the hidden menu: the upstream HELIOS brand label is not on this screen).
     * Gives subtle press and long-press visual/click feedback without consuming swipe gestures.
     */
    public void setOnMenuHold(final Runnable action) {
        OnLongClickListener l = action == null ? null : new OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                v.playSoundEffect(SoundEffectConstants.CLICK);
                animateClockPress(false);
                action.run();
                return true;
            }
        };
        OnTouchListener t = action == null ? null : new OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) animateClockPress(true);
                else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) animateClockPress(false);
                return false;
            }
        };
        for (TextView v : new TextView[]{time, meridiem, date}) {
            v.setOnLongClickListener(l);
            v.setOnTouchListener(t);
            v.setLongClickable(l != null);
        }
        if (action == null) animateClockPress(false);
        time.setContentDescription(action == null ? null : "Clock. Touch and hold for the menu.");
    }

    private void animateClockPress(boolean down) {
        float a = down ? .78f : 1f, s = down ? .985f : 1f;
        long d = down ? 120 : 200;
        for (TextView v : new TextView[]{time, meridiem, date}) {
            v.animate().alpha(a).scaleX(s).scaleY(s).setDuration(d).start();
        }
    }

    /** The state store VolumeRouter reads; shared so the keys see exactly what the screen sees. */
    public LiveStates getStates() { return states; }

    public boolean isNight() { return night; }

    public void setNight(boolean on) {
        if (on == night) return;
        night = on;
        if (nightAnim != null) nightAnim.cancel();
        nightAnim = ValueAnimator.ofFloat(nightF, on ? 1 : 0);
        nightAnim.setDuration(NIGHT_FADE_MS);
        nightAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) { nightF = (Float) a.getAnimatedValue(); applyTheme(); }
        });
        nightAnim.start();
    }

    /**
     * Shows (player != null) or hides the now-playing pill. playing=false shows it paused (play icon).
     * Called automatically from setEntityState for the configured media_players.
     */
    public void setMedia(String playerEntityOrNull, String title, String artist, boolean playing) {
        setMedia(playerEntityOrNull, "", title, artist, playing);
    }

    public void setMedia(String playerEntityOrNull, String roomLabel, String title, String artist, boolean playing) {
        mediaPlayer = playerEntityOrNull;
        if (playerEntityOrNull != null) media.setContent(roomLabel, title, artist, playing);
        animateMedia(playerEntityOrNull != null);
    }

    /** VolumeRouter bound to this screen's config, live states and actions; flashes the TV chip when it routes. */
    public VolumeRouter getVolumeRouter() {
        if (volumeRouter == null) {
            volumeRouter = new VolumeRouter(config, states, actions);
            volumeRouter.setListener(new VolumeRouter.Listener() {
                @Override public void onRouted(String player, final boolean up, final boolean ok) {
                    ui.post(new Runnable() { @Override public void run() { chip.show(up, ok); } });
                }
            });
        }
        return volumeRouter;
    }

    // ------------------------------------------------------------------ buttons

    private void buildButtons() {
        for (AgentButton b : buttons) removeView(b);
        buttons.clear();
        for (AgentHomeConfig.Button cfg : config.buttons) {
            AgentButton b = new AgentButton(getContext(), cfg.id, cfg.icon, cfg.accent, cfg.hasHold());
            b.setListener(new AgentButton.Listener() {
                @Override public void onTap(AgentButton v) { trigger(v, false); }
                @Override public void onHold(AgentButton v) { trigger(v, true); }
            });
            addView(b, indexOfChild(media));
            buttons.add(b);
        }
    }

    private void trigger(final AgentButton b, boolean hold) {
        AgentHomeConfig.Button cfg = config.button(b.id);
        if (cfg == null) return;
        AgentAction action = hold && cfg.hold != null ? cfg.hold : cfg.tap;
        final int slot = buttons.indexOf(b);
        final int token = slot >= 0 ? ++seq[slot] : 0;
        boolean waits = false;
        for (AgentAction.Step s : action.steps) if (!s.isCall()) waits = true;
        if (waits) b.setPending(true);
        final Runnable timeout = new Runnable() {
            @Override public void run() {
                if (slot >= 0 && seq[slot] != token) return;
                b.setPending(false);
                b.showResult(false);
                showButtonError("Timed out waiting for Home Assistant");
                if (slot >= 0) seq[slot]++; // a late answer no longer counts
            }
        };
        if (waits) ui.postDelayed(timeout, RESULT_TIMEOUT_MS);
        runner.run(action, new ActionRunner.Done() {
            @Override public void done(final boolean ok, final String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (slot >= 0 && seq[slot] != token) return;
                        ui.removeCallbacks(timeout);
                        b.setPending(false);
                        b.showResult(ok);
                        if (!ok) showButtonError(error);
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ alarm line and sheet

    /** A new config: new pills for the sheet (closed when the alarm key went away), and the line re-evaluated. */
    private void buildAlarm() {
        for (int i = 0; i < alarmSeq.length; i++) alarmSeq[i]++; // answers for the old pills no longer count
        if (config.alarm == null) sheet.dismissNow();
        else sheet.setActions(config.alarm.actions);
        refreshAlarm();
    }

    /** Line under the date and, while open, the sheet: both follow the alarm entity live. */
    private void refreshAlarm() {
        AgentHomeConfig.Alarm a = config.alarm;
        String line = a == null ? null : a.line(states);
        if (line == null ? alarmText != null : !line.equals(alarmText)) {
            alarmText = line;
            alarm.setText(line == null ? "" : withGlyph(line));
            alarm.setContentDescription(line == null ? null : line + ". Tap for alarm options.");
            alarm.setVisibility(line == null ? GONE : VISIBLE);
            requestLayout();
        }
        if (!sheet.isOpen()) return;
        if (line == null) { sheet.dismiss(); return; }
        fillSheet(a, line);
    }

    private void fillSheet(AgentHomeConfig.Alarm a, String line) {
        boolean[] active = new boolean[a.actions.size()];
        for (int i = 0; i < active.length; i++) active[i] = a.actions.get(i).isActive(states, a.entity);
        sheet.setContent(line, a.text(states, "week"), a.text(states, "weekend"), active);
    }

    private void openAlarmSheet() {
        AgentHomeConfig.Alarm a = config.alarm;
        String line = a == null ? null : a.line(states);
        if (line == null) return;
        fillSheet(a, line);
        sheet.show();
    }

    /** Same path and feedback as a home button: ActionRunner -> HA result -> pending, then mint/rose; errors in the sheet. */
    private void triggerAlarm(final int i) {
        AgentHomeConfig.Alarm a = config.alarm;
        if (a == null || i < 0 || i >= a.actions.size()) return;
        final AgentAlarmSheet.Pill pill = sheet.pill(i);
        if (pill == null || pill.pending) return;
        final int token = ++alarmSeq[i];
        sheet.setError(null);
        pill.setPending(true);
        final Runnable timeout = new Runnable() {
            @Override public void run() {
                if (alarmSeq[i] != token) return;
                alarmSeq[i]++; // a late answer no longer counts
                pill.setPending(false);
                pill.showResult(false);
                sheet.setError("Timed out waiting for Home Assistant");
            }
        };
        ui.postDelayed(timeout, RESULT_TIMEOUT_MS);
        runner.run(a.actions.get(i).tap, new ActionRunner.Done() {
            @Override public void done(final boolean ok, final String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (alarmSeq[i] != token) return;
                        ui.removeCallbacks(timeout);
                        pill.setPending(false);
                        pill.showResult(ok);
                        if (!ok) sheet.setError(error == null || error.trim().isEmpty() ? "Action failed" : error.trim());
                    }
                });
            }
        });
    }

    /** "mdi:alarm" glyph (MDI font) + two spaces + the line, in one TextView so it centres and ellipsizes as one. */
    private CharSequence withGlyph(String line) {
        String g = AgentGlyphs.glyph(getContext(), "mdi:alarm");
        if (g == null) return line;
        SpannableStringBuilder sb = new SpannableStringBuilder(g);
        sb.setSpan(new GlyphSpan(AgentGlyphs.mdi(getContext())), 0, g.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append("  ").append(line);
        return sb;
    }

    /** Typeface span that works on API 27 (TypefaceSpan(Typeface) is API 28+). */
    private static final class GlyphSpan extends MetricAffectingSpan {
        private final android.graphics.Typeface face;
        GlyphSpan(android.graphics.Typeface face) { this.face = face; }
        @Override public void updateDrawState(TextPaint p) { p.setTypeface(face); }
        @Override public void updateMeasureState(TextPaint p) { p.setTypeface(face); }
    }

    // ------------------------------------------------------------------ media

    private void refreshMediaFromStates() {
        String id = config.selectMediaPlayer(states);
        if (id == null) { if (mediaPlayer != null && config.mediaPlayers.contains(mediaPlayer)) setMedia(null, null, null, null, false); return; }
        JSONObject a = states.attrs(id);
        String friendly = a.optString("friendly_name", "");
        String title = a.optString("media_title", "");
        String artist = a.optString("media_artist", a.optString("media_album_artist", ""));
        if (title.isEmpty()) title = friendly;
        String room = config.roomLabel(id, friendly);
        setMedia(id, room, title, artist, states.is(id, "playing"));
    }

    private void mediaCommand(String service) {
        if (mediaPlayer == null) return;
        runner.run(AgentAction.service("media_player." + service, mediaPlayer, null), null);
    }

    private void animateMedia(boolean show) {
        float to = show ? 1 : 0;
        if (show) media.setVisibility(VISIBLE);
        if (mediaAnim != null) mediaAnim.cancel();
        if (mediaF == to) { layoutAnimated(); if (!show) media.setVisibility(GONE); return; }
        mediaAnim = ValueAnimator.ofFloat(mediaF, to);
        mediaAnim.setDuration(show ? 420 : 300);
        mediaAnim.setInterpolator(new DecelerateInterpolator(1.6f));
        mediaAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                mediaF = (Float) a.getAnimatedValue();
                layoutAnimated();
                if (mediaF == 0) media.setVisibility(GONE);
            }
        });
        mediaAnim.start();
    }

    /** Pill fades and rises 14 units into place; the clock block lifts to make room. */
    private void layoutAnimated() {
        media.setAlpha(mediaF);
        media.setTranslationY((1 - mediaF) * 14 * unit);
        float lift = -clockLift * mediaF;
        time.setTranslationY(lift);
        meridiem.setTranslationY(lift);
        date.setTranslationY(lift);
        alarm.setTranslationY(lift);
    }

    // ------------------------------------------------------------------ clock

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Calendar now = Calendar.getInstance();
            boolean h24 = DateFormat.is24HourFormat(getContext());
            time.setText(DateFormat.format(h24 ? "HH:mm" : "h:mm", now));
            meridiem.setText(h24 ? "" : (now.get(Calendar.AM_PM) == Calendar.AM ? "am" : "pm"));
            date.setText(DateFormat.format("EEEE", now) + "  ·  " + DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMMd"), now));
            refreshMediaFromStates(); // expire stale paused players after 15 minutes even without new HA events
            requestLayout();
            ui.removeCallbacks(this);
            long ms = 60_000 - (System.currentTimeMillis() % 60_000) + 40;
            ui.postDelayed(this, ms);
        }
    };

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); tick.run(); }
    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        ui.removeCallbacks(tick);
        ui.removeCallbacks(clearButtonError);
        sheet.dismissNow();
        if (nightAnim != null) nightAnim.cancel();
        if (mediaAnim != null) mediaAnim.cancel();
    }

    // ------------------------------------------------------------------ theme

    private void applyTheme() {
        theme = AgentTheme.mix(AgentTheme.DAY, AgentTheme.NIGHT, nightF);
        backdrop.setNightAmount(nightF);
        meridiem.setTextColor(theme.meridiem);
        date.setTextColor(theme.date);
        alarm.setTextColor(theme.date);
        sheet.setTheme(theme);
        status.setTextColor(transientError != null ? theme.failure : theme.date);
        shadeTime();
        media.setTheme(theme);
        chip.setTheme(theme);
        for (AgentButton b : buttons) b.setTheme(theme);
        // Night swaps to a slightly heavier cut: hairline digits vanish at 1% backlight.
        time.setTypeface(AgentGlyphs.geist(getContext(), nightF > .5f ? 300 : 200));
    }

    private void shadeTime() {
        int h = time.getHeight();
        time.setTextColor(theme.timeTop);
        if (h > 0) time.getPaint().setShader(new LinearGradient(0, 0, 0, h, theme.timeTop, theme.timeBottom, Shader.TileMode.CLAMP));
        time.invalidate();
    }

    // ------------------------------------------------------------------ layout (800x480 units)

    private float clockLift;

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        unit = Math.min(w, h) / H;
        float u = unit, wu = w / u;
        float mx = 36f, colW = Math.max(0f, wu - 2 * mx);
        time.setTextSize(TypedValue.COMPLEX_UNIT_PX, 152 * u);
        meridiem.setTextSize(TypedValue.COMPLEX_UNIT_PX, 26 * u);
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22 * u);
        alarm.setTextSize(TypedValue.COMPLEX_UNIT_PX, ALARM_TEXT * u);
        status.setTextSize(TypedValue.COMPLEX_UNIT_PX, 18 * u);
        exact(backdrop, w, h);
        exact(sheet, w, h);
        wrap(time, Math.round(colW * u));
        wrap(meridiem, Math.round(colW * u));
        wrap(date, Math.round(colW * u));
        wrap(alarm, Math.round(Math.min(colW, 620f) * u));
        wrap(status, Math.round(Math.max(0f, wu - 2 * 116f) * u));
        float mediaW = Math.min(colW, 660f);
        exact(media, Math.round(mediaW * u), Math.round(MEDIA_H * u));
        ButtonRow row = computeButtonRow(buttons.size(), colW);
        if (alarm.getVisibility() == VISIBLE) {
            // The alarm line makes the clock block taller: when it would not fit above the media pill (e.g. under a
            // two-line status), the digits shrink just enough. Without an alarm line nothing changes.
            float hu = h / u, by = hu - 24 - row.size, mediaY = by - 14 - MEDIA_H;
            float freeTop = status.getVisibility() == VISIBLE ? Math.max(20, 14 + status.getMeasuredHeight() / u + 6) : 20;
            float rest = 8 + date.getMeasuredHeight() / u + ALARM_GAP + alarm.getMeasuredHeight() / u;
            float scale = clockScale(time.getMeasuredHeight() / u, rest, mediaY - 10 - freeTop);
            if (scale < 1f) {
                time.setTextSize(TypedValue.COMPLEX_UNIT_PX, 152 * u * scale);
                wrap(time, Math.round(colW * u));
            }
        }
        int b = Math.round(row.size * u);
        for (AgentButton v : buttons) exact(v, b, b);
        exact(chip, Math.round(78 * u), Math.round(36 * u));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int bottom) {
        int w = r - l, h = bottom - t;
        float u = unit, wu = w / u, hu = h / u;
        place(backdrop, 0, 0);
        float mx = 36f, colW = Math.max(0f, wu - 2 * mx);

        // button row centered along the bottom
        int n = buttons.size();
        ButtonRow row = computeButtonRow(n, colW);
        float bx = (wu - row.width) / 2f, by = hu - 24 - row.size;
        for (int i = 0; i < n; i++) place(buttons.get(i), Math.round((bx + i * (row.size + row.gap)) * u), Math.round(by * u));

        // media pill centered above the buttons
        float mediaY = by - 14 - MEDIA_H;
        place(media, Math.round((w - media.getMeasuredWidth()) / 2f), Math.round(mediaY * u));

        // status line top-center (clear of top-right VolumeChip)
        int statusY = Math.round(14 * u);
        place(status, Math.round((w - status.getMeasuredWidth()) / 2f), statusY);
        place(chip, Math.round((wu - 28 - 78) * u), Math.round(18 * u));

        // time + meridiem + date: centered horizontally and in the free vertical space above buttons; lifted by clockLift when media shows
        float th = time.getMeasuredHeight() / u, dh = date.getMeasuredHeight() / u, gapTD = 8;
        boolean hasAlarm = alarm.getVisibility() == VISIBLE;
        float ah = hasAlarm ? alarm.getMeasuredHeight() / u : 0;
        float block = th + gapTD + dh + (hasAlarm ? ALARM_GAP + ah : 0);
        float statusBottom = status.getVisibility() == VISIBLE ? (14 + status.getMeasuredHeight() / u + 6) : 20;
        float freeTop = Math.max(20, statusBottom), freeBottom = by - 14;
        float ty = freeTop + Math.max(0f, (freeBottom - freeTop - block) / 2f);
        float tyWithMedia = Math.min(ty, freeTop + Math.max(0f, (mediaY - 10 - freeTop - block) / 2f));
        clockLift = (ty - tyWithMedia) * u;

        boolean hasMer = meridiem.getText() != null && meridiem.getText().length() > 0;
        float groupW = time.getMeasuredWidth() + (hasMer ? 10 * u + meridiem.getMeasuredWidth() : 0);
        int tx = Math.round((w - groupW) / 2f);
        place(time, tx, Math.round(ty * u));
        int baseline = time.getTop() + time.getBaseline();
        place(meridiem, time.getRight() + Math.round(10 * u), baseline - meridiem.getBaseline());
        place(date, Math.round((w - date.getMeasuredWidth()) / 2f), Math.round((ty + th + gapTD) * u));
        if (hasAlarm) place(alarm, Math.round((w - alarm.getMeasuredWidth()) / 2f), Math.round((ty + th + gapTD + dh + ALARM_GAP) * u));
        place(sheet, 0, 0);

        layoutAnimated();
        shadeTime();
    }

    private static void exact(View v, int w, int h) {
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.max(0, h), MeasureSpec.EXACTLY));
    }
    private static void wrap(View v, int maxW) {
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, maxW), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
    }
    private static void place(View v, int x, int y) { v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight()); }
}
