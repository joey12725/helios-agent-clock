package io.github.joey12725.helios.agent.avatar;

/**
 * Night tint as a 4x5 ColorMatrix (android.graphics.ColorMatrix layout): desaturate, dim and warm the avatar.
 * amount 0 = identity, 1 = full night. Pure Java.
 */
public final class NightTone {
    public static final float NIGHT_SATURATION = 0.35f;
    public static final float NIGHT_BRIGHTNESS = 0.50f;
    /** Per-channel warmth at full night: less blue and a touch less green, so the clock does not glow blue. */
    private static final float[] NIGHT_TINT = {1.0f, 0.93f, 0.80f};
    private static final float LR = 0.2126f, LG = 0.7152f, LB = 0.0722f;

    private NightTone() {
    }

    public static float[] matrix(float amount) {
        float a = amount < 0f ? 0f : (amount > 1f ? 1f : amount);
        float s = 1f + (NIGHT_SATURATION - 1f) * a;
        float bright = 1f + (NIGHT_BRIGHTNESS - 1f) * a;
        float[] m = new float[20];
        float[] lum = {LR, LG, LB};
        for (int row = 0; row < 3; row++) {
            float gain = bright * (1f + (NIGHT_TINT[row] - 1f) * a);
            for (int col = 0; col < 3; col++) {
                float sat = (1f - s) * lum[col] + (row == col ? s : 0f);
                m[row * 5 + col] = sat * gain;
            }
        }
        m[18] = 1f; // alpha unchanged
        return m;
    }
}
