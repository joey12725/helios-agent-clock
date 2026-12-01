package io.github.joey12725.helios.agent.call;

/** Little PCM helpers shared by the engine and the Android audio glue (pure Java, unit-tested). */
final class Pcm {
    private Pcm() {}

    static byte[] toBytes(short[] samples, int offset, int count) {
        byte[] out = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            short s = samples[offset + i];
            out[2 * i] = (byte) s;
            out[2 * i + 1] = (byte) (s >> 8);
        }
        return out;
    }

    /** Scales in place by gain (0..1). */
    static void scale(short[] samples, float gain) {
        for (int i = 0; i < samples.length; i++) samples[i] = (short) Math.round(samples[i] * gain);
    }

    /** RMS of little-endian s16 PCM, in raw sample units (0..32768). */
    static double rms(byte[] pcm, int offset, int length) {
        int n = length / 2;
        if (n <= 0) return 0;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            int s = (short) ((pcm[offset + 2 * i] & 0xff) | (pcm[offset + 2 * i + 1] << 8));
            sum += (double) s * s;
        }
        return Math.sqrt(sum / n);
    }

    /** Maps RMS to a 0..1 talk level on a dB scale: -50 dBFS and below is 0, -6 dBFS and above is 1. */
    static float level(double rms) {
        if (rms <= 0) return 0f;
        double db = 20 * Math.log10(rms / 32768.0);
        double v = (db + 50) / 44;
        return (float) Math.max(0, Math.min(1, v));
    }

    static float dbToGain(float db) {
        return (float) Math.pow(10, -Math.abs(db) / 20.0);
    }
}
