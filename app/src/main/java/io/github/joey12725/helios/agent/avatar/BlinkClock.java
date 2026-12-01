package io.github.joey12725.helios.agent.avatar;

import java.util.Random;

/**
 * Blink schedule: a {@link #BLINK_MS} blink every {@link #MIN_GAP_MS}..{@link #MAX_GAP_MS} (jittered, seeded so a
 * test or a second avatar can reproduce it). After a long pause (view hidden) it reschedules from "now" instead of
 * blinking at once. Pure Java, UI thread only.
 */
public final class BlinkClock {
    public static final long MIN_GAP_MS = 2500L;
    public static final long MAX_GAP_MS = 6000L;
    public static final long BLINK_MS = 120L;

    private final Random random;
    private long nextAt = Long.MIN_VALUE;

    public BlinkClock(long seed) {
        random = new Random(seed);
    }

    public boolean isBlinking(long now) {
        if (nextAt == Long.MIN_VALUE || now - nextAt > MAX_GAP_MS + BLINK_MS || nextAt - now > MAX_GAP_MS) {
            nextAt = now + gap();
            return false;
        }
        while (now >= nextAt + BLINK_MS) nextAt += BLINK_MS + gap();
        return now >= nextAt;
    }

    /** Start time of the next (or current) blink; Long.MAX_VALUE before the first call to isBlinking. */
    public long nextBlinkAt() {
        return nextAt == Long.MIN_VALUE ? Long.MAX_VALUE : nextAt;
    }

    /** Postpones blinking (e.g. while a sleeping pose with closed eyes is up). */
    public void reset() {
        nextAt = Long.MIN_VALUE;
    }

    long gap() {
        // Mean of two uniforms: a soft triangle peaking mid-range, which looks less mechanical than flat jitter.
        double u = (random.nextDouble() + random.nextDouble()) / 2.0;
        return MIN_GAP_MS + Math.round(u * (MAX_GAP_MS - MIN_GAP_MS));
    }
}
