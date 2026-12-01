package io.github.joey12725.helios.agent.avatar;

/**
 * Lipsync gate: opens the mouth when the assistant's output level rises above {@link #openThreshold}, keeps it open while the
 * level stays above the lower {@link #closeThreshold}, and closes only after the level has stayed below that for
 * {@link #HOLD_MS} (or no level arrived for that long). Thread-safe: levels come from the audio thread, reads from
 * the UI thread. Pure Java; times are ms of a monotonic clock.
 */
public final class TalkGate {
    public static final float DEFAULT_OPEN = 0.08f;
    public static final float DEFAULT_CLOSE = 0.045f;
    public static final long HOLD_MS = 60L;
    /** A level older than this counts as silence for {@link #level}. */
    public static final long STALE_MS = 120L;

    private float openThreshold = DEFAULT_OPEN;
    private float closeThreshold = DEFAULT_CLOSE;
    private boolean open;
    private long lastLoud;
    private long lastUpdate = Long.MIN_VALUE / 2;
    private float smoothed;

    /** Sets the open threshold; the close threshold becomes ~56% of it (hysteresis). */
    public synchronized void setThreshold(float open) {
        openThreshold = clamp(open);
        closeThreshold = openThreshold * 0.56f;
    }

    public synchronized float openThreshold() {
        return openThreshold;
    }

    public synchronized void update(float level, long now) {
        level = clamp(level);
        smoothed = (now - lastUpdate > STALE_MS) ? level : smoothed * 0.6f + level * 0.4f;
        lastUpdate = now;
        if (!open) {
            if (level >= openThreshold) {
                open = true;
                lastLoud = now;
            }
        } else if (level >= closeThreshold) {
            lastLoud = now;
        } else if (now - lastLoud > HOLD_MS) {
            open = false;
        }
    }

    public synchronized boolean isOpen(long now) {
        if (open && now - lastLoud > HOLD_MS) open = false;
        return open;
    }

    /** Smoothed level 0..1, 0 when no level arrived recently. */
    public synchronized float level(long now) {
        return now - lastUpdate > STALE_MS ? 0f : smoothed;
    }

    public synchronized void reset() {
        open = false;
        smoothed = 0f;
        lastUpdate = Long.MIN_VALUE / 2;
    }

    private static float clamp(float v) {
        if (Float.isNaN(v) || v < 0f) return 0f;
        return v > 1f ? 1f : v;
    }
}
