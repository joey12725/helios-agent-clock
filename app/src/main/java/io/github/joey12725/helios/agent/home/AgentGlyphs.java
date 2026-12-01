package io.github.joey12725.helios.agent.home;

import android.content.Context;
import android.graphics.Typeface;
import android.util.SparseArray;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Fonts for the Agent screens: the bundled MDI webfont (same assets upstream IconView uses; upstream MdiIcons is package
 * private, so the codepoint list is read again here) and Geist at any weight through its variable 'wght' axis.
 */
public final class AgentGlyphs {
    private static Typeface mdi;
    private static Map<String, Integer> codepoints;
    private static final SparseArray<Typeface> geist = new SparseArray<>(), mono = new SparseArray<>();

    private AgentGlyphs() {}

    public static synchronized Typeface mdi(Context c) {
        if (mdi == null) mdi = Typeface.createFromAsset(c.getAssets(), "materialdesignicons-webfont.ttf");
        return mdi;
    }

    /** "mdi:phone" -> the glyph string, or null when the name is not in the bundled font. */
    public static synchronized String glyph(Context c, String icon) {
        if (icon == null) return null;
        String name = icon.startsWith("mdi:") ? icon.substring(4) : icon;
        if (codepoints == null) {
            Map<String, Integer> m = new HashMap<>(16384);
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("mdi-codepoints.txt"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int sp = line.indexOf(' ');
                    if (sp > 0) m.put(line.substring(0, sp), Integer.parseInt(line.substring(sp + 1).trim(), 16));
                }
            } catch (IOException | NumberFormatException e) {
                // A broken asset leaves every icon on its fallback glyph instead of crashing the home screen.
            }
            codepoints = m;
        }
        Integer cp = codepoints.get(name);
        return cp == null ? null : new String(Character.toChars(cp));
    }

    /** Geist at a CSS weight (100-900); variable font, so thin clock digits cost no extra asset. */
    public static synchronized Typeface geist(Context c, int weight) { return variable(c, "Geist.ttf", geist, weight); }
    public static synchronized Typeface geistMono(Context c, int weight) { return variable(c, "GeistMono.ttf", mono, weight); }

    private static Typeface variable(Context c, String asset, SparseArray<Typeface> cache, int weight) {
        Typeface t = cache.get(weight);
        if (t != null) return t;
        try {
            t = new Typeface.Builder(c.getAssets(), asset).setFontVariationSettings("'wght' " + weight).setWeight(weight).build();
        } catch (RuntimeException e) {
            t = null;
        }
        if (t == null) t = Typeface.createFromAsset(c.getAssets(), asset);
        cache.put(weight, t);
        return t;
    }
}
