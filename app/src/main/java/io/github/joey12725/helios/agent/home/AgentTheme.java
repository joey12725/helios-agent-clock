package io.github.joey12725.helios.agent.home;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The home and call screen palette as ARGB tokens, day and night, plus the blend used while the screen fades between them. Pure Java so the
 * contrast rules are unit-tested and the HTML mockup can be generated from the same numbers (see css()).
 *
 * Base swatches: pink #FE95E8, lavender #B191FC,
 * aqua #5AF8F5, deep purple #4A267A, silver #C7C4DB, holo #F1DEF6, magenta #FD54FC, cyan #07FEFD. Day text is a lavender
 * white, never pure #FFF. Night keeps everything in one dim rose family with no channel above ~0x80.
 */
public final class AgentTheme {
    // Reference swatches (opaque).
    public static final int PINK = 0xFFFE95E8, LAVENDER = 0xFFB191FC, AQUA = 0xFF5AF8F5, DEEP_PURPLE = 0xFF4A267A,
        SILVER = 0xFFC7C4DB, HOLO = 0xFFF1DEF6, MAGENTA = 0xFFFD54FC, CYAN = 0xFF07FEFD, WARM = 0xFFFFC9A0;

    public final String name;
    /** Backdrop: vertical gradient plus three soft aurora blobs (alpha carries their strength). */
    public final int bgTop, bgBottom, auroraPink, auroraAqua, auroraLavender, vignette;
    /** Clock face. timeTop/timeBottom form a subtle vertical gradient on the digits. */
    public final int timeTop, timeBottom, meridiem, date;
    /** Glass buttons: fill gradient, hairline stroke (alpha), specular highlight, icon colour mix toward white. */
    public final int glassTop, glassBottom, glassStroke, glassHighlight, iconBase, accentTint;
    /** Hold ring (sweep gradient) and its track; results. */
    public final int ring1, ring2, ring3, ringTrack, success, failure;
    /** Media pill. */
    public final int pillTop, pillBottom, pillStroke, title, artist;
    /** Call screen. */
    public final int hangupTop, hangupBottom, onHangup, caption, captionMuted, aura;
    /** Per-button accents, resolved by name. */
    public final int accentPink, accentLavender, accentAqua, accentCyan, accentMagenta, accentWarm, accentHolo;

    private AgentTheme(String name, int[] v) {
        this.name = name;
        int i = 0;
        bgTop = v[i++]; bgBottom = v[i++]; auroraPink = v[i++]; auroraAqua = v[i++]; auroraLavender = v[i++]; vignette = v[i++];
        timeTop = v[i++]; timeBottom = v[i++]; meridiem = v[i++]; date = v[i++];
        glassTop = v[i++]; glassBottom = v[i++]; glassStroke = v[i++]; glassHighlight = v[i++]; iconBase = v[i++]; accentTint = v[i++];
        ring1 = v[i++]; ring2 = v[i++]; ring3 = v[i++]; ringTrack = v[i++]; success = v[i++]; failure = v[i++];
        pillTop = v[i++]; pillBottom = v[i++]; pillStroke = v[i++]; title = v[i++]; artist = v[i++];
        hangupTop = v[i++]; hangupBottom = v[i++]; onHangup = v[i++]; caption = v[i++]; captionMuted = v[i++]; aura = v[i++];
        accentPink = v[i++]; accentLavender = v[i++]; accentAqua = v[i++]; accentCyan = v[i++]; accentMagenta = v[i++]; accentWarm = v[i++]; accentHolo = v[i++];
    }

    private int[] values() {
        return new int[]{bgTop, bgBottom, auroraPink, auroraAqua, auroraLavender, vignette,
            timeTop, timeBottom, meridiem, date,
            glassTop, glassBottom, glassStroke, glassHighlight, iconBase, accentTint,
            ring1, ring2, ring3, ringTrack, success, failure,
            pillTop, pillBottom, pillStroke, title, artist,
            hangupTop, hangupBottom, onHangup, caption, captionMuted, aura,
            accentPink, accentLavender, accentAqua, accentCyan, accentMagenta, accentWarm, accentHolo};
    }

    private static final String[] NAMES = {"bg-top", "bg-bottom", "aurora-pink", "aurora-aqua", "aurora-lavender", "vignette",
        "time-top", "time-bottom", "meridiem", "date",
        "glass-top", "glass-bottom", "glass-stroke", "glass-highlight", "icon-base", "accent-tint",
        "ring-1", "ring-2", "ring-3", "ring-track", "success", "failure",
        "pill-top", "pill-bottom", "pill-stroke", "title", "artist",
        "hangup-top", "hangup-bottom", "on-hangup", "caption", "caption-muted", "aura",
        "accent-pink", "accent-lavender", "accent-aqua", "accent-cyan", "accent-magenta", "accent-warm", "accent-holo"};

    public static final AgentTheme DAY = new AgentTheme("day", new int[]{
        0xFF120B26, 0xFF07061A, 0x5CFE95E8, 0x3D5AF8F5, 0x52B191FC, 0x99000000,   // bg, aurora pink/aqua/lavender, vignette
        0xFFFBF7FF, 0xFFD9CCFF, 0xFFFE95E8, 0xFFB7A9D9,                           // time gradient, am/pm, date
        0x2EFFFFFF, 0x0DFFFFFF, 0x47FFFFFF, 0x38FFFFFF, 0xFFF6F0FF, 0x33000000,    // glass top/bottom/stroke/highlight, icon, tint alpha
        0xFFFE95E8, 0xFFB191FC, 0xFF5AF8F5, 0x24FFFFFF, 0xFF7CF5C8, 0xFFFF6B8B,    // ring, track, success, failure
        0x33FFFFFF, 0x14FFFFFF, 0x3DFFFFFF, 0xFFF6F0FF, 0xFFB7A9D9,                // pill, title, artist
        0xFFFF5C7A, 0xFFD92B5B, 0xFFFFF3F6, 0xFFF6F0FF, 0xFFB7A9D9, 0xFFB191FC,    // hang-up, caption, aura
        PINK, LAVENDER, AQUA, CYAN, MAGENTA, WARM, HOLO});

    /** Dark bedroom: near-black, a dim rose clock, outline-only buttons (glass fills fully transparent), no whites. */
    public static final AgentTheme NIGHT = new AgentTheme("night", new int[]{
        0xFF060308, 0xFF030205, 0x1F5A1E3A, 0x00000000, 0x0F3A1E5A, 0xCC000000,
        0xFF7A4256, 0xFF5E3245, 0xFF5E3546, 0xFF5A3242,
        0x00000000, 0x00000000, 0x4D6E3B4E, 0x00000000, 0xFF6E3B4E, 0x00000000,
        0xFF7A4256, 0xFF6A3A55, 0xFF5A3A5A, 0x1A6E3B4E, 0xFF3E5A4C, 0xFF7A3040,
        0x00000000, 0x00000000, 0x406E3B4E, 0xFF6E3B4E, 0xFF5A3242,
        0xFF6A2234, 0xFF4E1828, 0xFF7A4A56, 0xFF6E3B4E, 0xFF5A3242, 0xFF4A2836,
        0xFF6E3B4E, 0xFF6E3B4E, 0xFF6E3B4E, 0xFF6E3B4E, 0xFF6E3B4E, 0xFF6E3B4E, 0xFF6E3B4E});

    /** f=0 is a, f=1 is b; every channel (alpha included) is interpolated. */
    public static AgentTheme mix(AgentTheme a, AgentTheme b, float f) {
        if (f <= 0) return a;
        if (f >= 1) return b;
        int[] va = a.values(), vb = b.values(), out = new int[va.length];
        for (int i = 0; i < va.length; i++) out[i] = lerp(va[i], vb[i], f);
        return new AgentTheme(a.name + "~" + b.name, out);
    }

    public int accent(String name) {
        if (name == null) return accentLavender;
        switch (name) {
            case "pink": return accentPink;
            case "aqua": return accentAqua;
            case "cyan": return accentCyan;
            case "magenta": return accentMagenta;
            case "warm": return accentWarm;
            case "holo": return accentHolo;
            default: return accentLavender;
        }
    }

    public static int lerp(int a, int b, float f) {
        int aa = (a >>> 24), ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = (b >>> 24), br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return (Math.round(aa + (ba - aa) * f) << 24) | (Math.round(ar + (br - ar) * f) << 16)
            | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }

    public static int withAlpha(int color, float alpha) {
        int a = Math.round((color >>> 24) * Math.max(0, Math.min(1, alpha)));
        return (a << 24) | (color & 0xFFFFFF);
    }

    /** WCAG relative luminance of the RGB part. */
    public static double luminance(int argb) {
        return .2126 * ch((argb >> 16) & 255) + .7152 * ch((argb >> 8) & 255) + .0722 * ch(argb & 255);
    }
    private static double ch(int v) { double c = v / 255.0; return c <= .03928 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4); }
    public static double contrast(int a, int b) {
        double la = luminance(a) + .05, lb = luminance(b) + .05; return la > lb ? la / lb : lb / la;
    }

    /** Tokens as CSS custom properties (rgba) so tools/mockups mirror the app exactly. */
    public Map<String, String> css() {
        Map<String, String> m = new LinkedHashMap<>();
        int[] v = values();
        for (int i = 0; i < v.length; i++) {
            int c = v[i];
            m.put("--agent-" + NAMES[i], String.format(java.util.Locale.ROOT, "rgba(%d,%d,%d,%.3f)", (c >> 16) & 255, (c >> 8) & 255, c & 255, (c >>> 24) / 255f));
        }
        return m;
    }

    /** Opaque colours of a theme, for the "no bright whites at night" rule. */
    int[] all() { return values(); }
}
