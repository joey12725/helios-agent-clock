package io.github.joey12725.helios.agent;

/**
 * Talk level for TTS whose real loudness is unknown (the upstream Assist fallback plays a URL through MediaPlayer;
 * when the Visualizer on its session is unavailable this fills in). A gentle, deterministic syllable rhythm in 0..1:
 * two incommensurate sines give ~4-6 mouth openings per second with irregular depth, and short pauses every ~1.7 s.
 * Pure Java.
 */
public final class TalkFlap {
    private TalkFlap() {}

    public static float level(long msSinceStart) {
        if (msSinceStart < 0) return 0;
        double t = msSinceStart / 1000.0;
        double syll = 0.5 + 0.5 * Math.sin(2 * Math.PI * 4.7 * t);
        double depth = 0.55 + 0.45 * Math.sin(2 * Math.PI * 1.3 * t + 0.7);
        double phrase = (t % 1.7) > 1.45 ? 0 : 1; // breath between phrases
        double v = syll * depth * phrase;
        return (float) Math.max(0, Math.min(1, v));
    }

    /** Visualizer peak/RMS in millibels (-9600..0) -> 0..1 on the call client's scale (-50 dBFS = 0, -6 dBFS = 1). */
    public static float fromMillibels(int mB) {
        double db = mB / 100.0;
        return (float) Math.max(0, Math.min(1, (db + 50) / 44.0));
    }
}
