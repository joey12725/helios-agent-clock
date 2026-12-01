package io.github.joey12725.helios.agent.home;

/**
 * Tap-versus-hold decision for one finger on an Agent button, with the timing the progress ring shows. Pure; times in ms.
 * A button without a hold action only ever taps. With one, releasing before HOLD_MS taps, reaching HOLD_MS fires the hold
 * once (the later release does nothing), and leaving the button cancels both.
 */
public final class HoldGesture {
    public static final long HOLD_MS = 700, RING_DELAY_MS = 120;
    public enum Outcome { NONE, TAP, HOLD, CANCEL }

    private final boolean holdEnabled;
    private long downAt = -1;
    private boolean fired, cancelled;

    public HoldGesture(boolean holdEnabled) { this.holdEnabled = holdEnabled; }

    public void down(long now) { downAt = now; fired = false; cancelled = false; }
    public boolean holdEnabled() { return holdEnabled; }
    public boolean active() { return downAt >= 0 && !fired && !cancelled; }

    /** Called every frame while the finger is down; returns HOLD exactly once when the threshold is crossed. */
    public Outcome tick(long now) {
        if (!active() || !holdEnabled) return Outcome.NONE;
        if (now - downAt >= HOLD_MS) { fired = true; return Outcome.HOLD; }
        return Outcome.NONE;
    }

    public Outcome up(long now, boolean inside) {
        if (downAt < 0) return Outcome.NONE;
        Outcome pending = tick(now); // a release exactly at the threshold still counts as a hold
        boolean wasFired = fired, wasCancelled = cancelled;
        downAt = -1;
        if (pending == Outcome.HOLD) return Outcome.HOLD;
        if (wasFired || wasCancelled) return Outcome.NONE;
        return inside ? Outcome.TAP : Outcome.CANCEL;
    }

    public void cancel() { if (downAt >= 0) cancelled = true; }

    /** 0..1 fill of the hold ring; stays 0 for the first RING_DELAY_MS so quick taps never flash it. */
    public float progress(long now) {
        if (!holdEnabled || downAt < 0) return 0;
        if (fired) return 1;
        if (cancelled) return 0;
        float p = (now - downAt - RING_DELAY_MS) / (float) (HOLD_MS - RING_DELAY_MS);
        return p < 0 ? 0 : p > 1 ? 1 : p;
    }
}
