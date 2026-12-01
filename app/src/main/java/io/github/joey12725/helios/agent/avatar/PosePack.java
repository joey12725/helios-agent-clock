package io.github.joey12725.helios.agent.avatar;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * An avatar pose pack: {@code assets/poses/manifest.json} plus per-pose a/t/b/tb frames.
 *
 * <pre>
 * {"version":1,"frame":{"w":W,"h":H},
 *  "defaults":{"idle":"..","listening":"..","thinking":"..","speaking":"..","sleeping":"..","error":"..",
 *              "call_connecting":"..","ended":".."},
 *  "poses":{"&lt;id&gt;":{"category":"..","desc":"..","use_when":"..",
 *            "frames":{"a":"&lt;id&gt;/a.webp","t":"..","b":"..","tb":".."}}}}
 * </pre>
 *
 * Frames t/b/tb are optional and fall back (tb -> t -> b -> a, t -> a, b -> a). A pose without an "a" frame is
 * dropped. An optional per-pose "scale" (0 &lt; scale &lt;= 2) shrinks or grows that pose, anchored at the bottom, so
 * poses drawn at different framings keep the same apparent size. See docs/pose-packs.md. Parsing is pure Java (org.json) so it is unit-tested on the JVM; bitmap decoding lives in AvatarView.
 */
public final class PosePack {
    public static final String ASSET_ROOT = "poses";
    public static final String MANIFEST = "manifest.json";

    public static final String FRAME_IDLE = "a";
    public static final String FRAME_TALK = "t";
    public static final String FRAME_BLINK = "b";
    public static final String FRAME_TALK_BLINK = "tb";
    /** Frame keys in storage order (index used by AvatarView's decoded frame arrays). */
    public static final String[] FRAME_KEYS = {FRAME_IDLE, FRAME_TALK, FRAME_BLINK, FRAME_TALK_BLINK};

    /** The voice states the manifest's "defaults" block may map. */
    public static final String[] STATES = {
            "idle", "listening", "thinking", "speaking", "sleeping", "error", "call_connecting", "ended"};

    /** Opens a frame by its manifest-relative path. */
    public interface FrameSource {
        InputStream open(String relPath) throws IOException;
    }

    /** Folder under the app's external files dir that overrides the bundled pack when it holds a manifest.json. */
    public static final String USER_DIR = "poses";

    /** One pose of the pack. Frame paths are relative to the pack root. */
    public static final class Pose {
        public final String id;
        public final String category;
        public final String desc;
        public final String useWhen;
        /** Bottom-anchored framing scale: 1.0 unless the manifest sets "scale" (0 &lt; scale &lt;= 2) for this pose. */
        public final float scale;
        private final String[] frames = new String[FRAME_KEYS.length];

        Pose(String id, String category, String desc, String useWhen, float scale) {
            this.id = id;
            this.category = category;
            this.desc = desc;
            this.useWhen = useWhen;
            this.scale = scale;
        }

        /** The path declared for this exact frame key, or null when the manifest leaves it out. */
        public String declaredFrame(String key) {
            int i = frameIndex(key);
            return i < 0 ? null : frames[i];
        }

        /** The path to draw for this key after the optional-frame fallback chain; never null. */
        public String frame(String key) {
            int[] chain = fallbackChain(frameIndex(key));
            for (int i : chain) {
                if (frames[i] != null) return frames[i];
            }
            return frames[0];
        }

        public boolean hasTalk() {
            return frames[1] != null || frames[3] != null;
        }

        public boolean hasBlink() {
            return frames[2] != null || frames[3] != null;
        }
    }

    public final int version;
    public final int frameW;
    public final int frameH;
    private final Map<String, Pose> poses;
    private final Map<String, String> defaults;
    private final String defaultPoseId;
    private final FrameSource source;

    private PosePack(int version, int frameW, int frameH, Map<String, Pose> poses, Map<String, String> defaults,
                     String defaultPoseId, FrameSource source) {
        this.version = version;
        this.frameW = frameW;
        this.frameH = frameH;
        this.poses = poses;
        this.defaults = defaults;
        this.defaultPoseId = defaultPoseId;
        this.source = source;
    }

    /**
     * The user's pack when {@code <external files dir>/poses/manifest.json} exists (pushed over ADB), else the bundled
     * {@code assets/poses}. A user pack that fails to parse falls back to the bundled one. Call off the UI thread
     * if the manifest is large.
     */
    public static PosePack load(Context ctx) throws IOException, JSONException {
        java.io.File ext = ctx.getApplicationContext().getExternalFilesDir(null);
        java.io.File dir = ext == null ? null : new java.io.File(ext, USER_DIR);
        if (dir != null && new java.io.File(dir, MANIFEST).isFile()) {
            try { return fromDirectory(dir); } catch (IOException | JSONException | RuntimeException ignored) { }
        }
        return fromAssets(ctx);
    }

    /** Loads {@code assets/poses/manifest.json}. Call off the UI thread if the manifest is large. */
    public static PosePack fromAssets(Context ctx) throws IOException, JSONException {
        return fromAssets(ctx.getApplicationContext().getAssets(), ASSET_ROOT);
    }

    /** Loads {@code dir/manifest.json}; frame paths resolve inside dir (no "..", no absolute paths). */
    public static PosePack fromDirectory(final java.io.File dir) throws IOException, JSONException {
        String json;
        InputStream in = new java.io.FileInputStream(new java.io.File(dir, MANIFEST));
        try {
            json = readUtf8(in);
        } finally {
            in.close();
        }
        return parse(json, new FrameSource() {
            @Override
            public InputStream open(String relPath) throws IOException {
                if (!isSafePath(relPath)) throw new IOException("unsafe frame path " + relPath);
                return new java.io.FileInputStream(new java.io.File(dir, relPath));
            }
        });
    }

    public static PosePack fromAssets(final AssetManager assets, final String root) throws IOException, JSONException {
        final String prefix = root == null || root.isEmpty() ? "" : root + "/";
        String json;
        InputStream in = assets.open(prefix + MANIFEST);
        try {
            json = readUtf8(in);
        } finally {
            in.close();
        }
        return parse(json, new FrameSource() {
            @Override
            public InputStream open(String relPath) throws IOException {
                return assets.open(prefix + relPath);
            }
        });
    }

    /** Parses a manifest. Throws when it is unusable (bad version, no pose with an "a" frame). */
    public static PosePack parse(String json, FrameSource source) throws JSONException {
        JSONObject root = new JSONObject(json);
        int version = root.optInt("version", 0);
        if (version < 1) throw new JSONException("pose manifest: unsupported version " + version);
        JSONObject frame = root.optJSONObject("frame");
        int w = frame == null ? 0 : Math.max(0, frame.optInt("w", 0));
        int h = frame == null ? 0 : Math.max(0, frame.optInt("h", 0));

        Map<String, Pose> poses = new LinkedHashMap<>();
        JSONObject posesJson = root.optJSONObject("poses");
        if (posesJson != null) {
            Iterator<String> ids = posesJson.keys();
            while (ids.hasNext()) {
                String id = ids.next();
                JSONObject p = posesJson.optJSONObject(id);
                if (p == null || id.trim().isEmpty()) continue;
                JSONObject fr = p.optJSONObject("frames");
                if (fr == null) continue;
                String category = p.optString("category", "");
                float scale = 1f;
                if (p.has("scale")) {
                    double raw = p.optDouble("scale", Double.NaN);
                    if (!Double.isNaN(raw) && raw > 0.0 && raw <= 2.0) scale = (float) raw;
                }
                Pose pose = new Pose(id, category, p.optString("desc", ""),
                        p.optString("use_when", ""), scale);
                for (int i = 0; i < FRAME_KEYS.length; i++) {
                    String path = fr.optString(FRAME_KEYS[i], "").trim();
                    if (!path.isEmpty() && isSafePath(path)) pose.frames[i] = path;
                }
                if (pose.frames[0] == null) continue; // "a" is required
                poses.put(id, pose);
            }
        }
        if (poses.isEmpty()) throw new JSONException("pose manifest: no pose with an \"a\" frame");

        Map<String, String> defaults = new HashMap<>();
        JSONObject defs = root.optJSONObject("defaults");
        if (defs != null) {
            Iterator<String> keys = defs.keys();
            while (keys.hasNext()) {
                String state = keys.next();
                String id = defs.optString(state, "");
                if (poses.containsKey(id)) defaults.put(state, id);
            }
        }
        String fallback = defaults.get("idle");
        if (fallback == null) fallback = poses.keySet().iterator().next();
        return new PosePack(version, w, h, Collections.unmodifiableMap(poses),
                Collections.unmodifiableMap(defaults), fallback, source);
    }

    /** The pack default: defaults.idle, else some pose of the pack (org.json does not keep key order everywhere). */
    public String defaultPoseId() {
        return defaultPoseId;
    }

    public boolean hasPose(String id) {
        return id != null && poses.containsKey(id);
    }

    /** The id itself when known, else the pack default. */
    public String resolve(String id) {
        return hasPose(id) ? id : defaultPoseId;
    }

    public Pose pose(String id) {
        return poses.get(resolve(id));
    }

    /** The pose for a voice state from manifest.defaults; unknown or unmapped states get the pack default. */
    public String poseForState(String state) {
        String id = state == null ? null : defaults.get(state);
        return id != null ? id : defaultPoseId;
    }

    public Set<String> poseIds() {
        return poses.keySet();
    }

    public InputStream open(String relPath) throws IOException {
        if (source == null) throw new IOException("pose pack has no frame source");
        return source.open(relPath);
    }

    /** Index of a frame key in {@link #FRAME_KEYS}, or -1. */
    public static int frameIndex(String key) {
        for (int i = 0; i < FRAME_KEYS.length; i++) {
            if (FRAME_KEYS[i].equals(key)) return i;
        }
        return -1;
    }

    private static final int[][] CHAINS = {{0}, {1, 0}, {2, 0}, {3, 1, 2, 0}};

    /** Which frame indices to try, in order, for a wanted frame index (unknown -> "a"). */
    public static int[] fallbackChain(int frameIndex) {
        return frameIndex < 0 || frameIndex >= CHAINS.length ? CHAINS[0] : CHAINS[frameIndex];
    }

    /** Frame index for the current mouth/eye state. */
    public static int frameFor(boolean talking, boolean blinking) {
        return talking ? (blinking ? 3 : 1) : (blinking ? 2 : 0);
    }

    /** Largest power-of-two inSampleSize that keeps the decoded height at or above the target. */
    public static int sampleSize(int srcH, int targetH) {
        int sample = 1;
        if (srcH <= 0 || targetH <= 0) return sample;
        while (srcH / (sample * 2) >= targetH) sample *= 2;
        return sample;
    }

    static boolean isSafePath(String p) {
        return !p.startsWith("/") && !p.contains("..") && !p.contains("\\") && !p.contains(":");
    }

    private static String readUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), Charset.forName("UTF-8"));
    }
}
