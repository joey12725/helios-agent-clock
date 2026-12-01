package io.github.joey12725.helios.agent.avatar;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Iterator;

public class PosePackTest {
    private static final String FULL = "{\"version\":1,\"frame\":{\"w\":512,\"h\":768},"
            + "\"defaults\":{\"idle\":\"neutral\",\"listening\":\"ear\",\"thinking\":\"chin\",\"speaking\":\"neutral\","
            + "\"sleeping\":\"sleep\",\"error\":\"ghost\",\"call_connecting\":\"wave\",\"ended\":\"wave\"},"
            + "\"poses\":{"
            + "\"neutral\":{\"category\":\"hosting\",\"desc\":\"hands clasped\",\"use_when\":\"default\","
            + "  \"frames\":{\"a\":\"neutral/a.webp\",\"t\":\"neutral/t.webp\",\"b\":\"neutral/b.webp\",\"tb\":\"neutral/tb.webp\"}},"
            + "\"ear\":{\"category\":\"activity\",\"frames\":{\"a\":\"ear/a.webp\",\"b\":\"ear/b.webp\"}},"
            + "\"chin\":{\"frames\":{\"a\":\"chin/a.webp\",\"t\":\"chin/t.webp\"}},"
            + "\"sleep\":{\"frames\":{\"a\":\"sleep/a.webp\"}},"
            + "\"wave\":{\"frames\":{\"a\":\"wave/a.webp\",\"tb\":\"wave/tb.webp\"}},"
            + "\"noA\":{\"frames\":{\"t\":\"noA/t.webp\"}},"
            + "\"evil\":{\"frames\":{\"a\":\"../../secret.webp\"}},"
            + "\"noFrames\":{\"desc\":\"x\"}"
            + "}}";

    @Test
    public void parsesHeaderAndMetadata() throws Exception {
        PosePack p = PosePack.parse(FULL, null);
        assertEquals(1, p.version);
        assertEquals(512, p.frameW);
        assertEquals(768, p.frameH);
        PosePack.Pose n = p.pose("neutral");
        assertEquals("neutral", n.id);
        assertEquals("hosting", n.category);
        assertEquals("hands clasped", n.desc);
        assertEquals("default", n.useWhen);
        assertEquals("", p.pose("chin").category);
    }

    @Test
    public void dropsPosesWithoutUsableAFrame() throws Exception {
        PosePack p = PosePack.parse(FULL, null);
        assertFalse(p.hasPose("noA"));
        assertFalse(p.hasPose("evil"));
        assertFalse(p.hasPose("noFrames"));
        assertEquals(5, p.poseIds().size());
    }

    @Test
    public void frameFallbacks() throws Exception {
        PosePack p = PosePack.parse(FULL, null);
        PosePack.Pose n = p.pose("neutral");
        assertEquals("neutral/tb.webp", n.frame("tb"));
        assertTrue(n.hasTalk());
        assertTrue(n.hasBlink());

        PosePack.Pose ear = p.pose("ear"); // a + b
        assertEquals("ear/a.webp", ear.frame("t"));
        assertEquals("ear/b.webp", ear.frame("b"));
        assertEquals("ear/b.webp", ear.frame("tb"));
        assertNull(ear.declaredFrame("t"));
        assertFalse(ear.hasTalk());

        PosePack.Pose chin = p.pose("chin"); // a + t
        assertEquals("chin/t.webp", chin.frame("tb"));
        assertEquals("chin/a.webp", chin.frame("b"));

        PosePack.Pose sleep = p.pose("sleep"); // a only
        for (String k : PosePack.FRAME_KEYS) assertEquals("sleep/a.webp", sleep.frame(k));
        assertEquals("sleep/a.webp", sleep.frame("zz"));

        PosePack.Pose wave = p.pose("wave"); // a + tb
        assertEquals("wave/a.webp", wave.frame("t"));
        assertEquals("wave/tb.webp", wave.frame("tb"));
        assertTrue(wave.hasTalk());
    }

    @Test
    public void frameIndexForMouthAndEyes() {
        assertEquals(0, PosePack.frameFor(false, false));
        assertEquals(1, PosePack.frameFor(true, false));
        assertEquals(2, PosePack.frameFor(false, true));
        assertEquals(3, PosePack.frameFor(true, true));
        assertArrayEquals(new int[]{3, 1, 2, 0}, PosePack.fallbackChain(3));
        assertArrayEquals(new int[]{0}, PosePack.fallbackChain(-1));
    }

    @Test
    public void unknownIdsAndStatesFallBackToDefault() throws Exception {
        PosePack p = PosePack.parse(FULL, null);
        assertEquals("neutral", p.defaultPoseId());
        assertEquals("wave", p.resolve("wave"));
        assertEquals("neutral", p.resolve("nope"));
        assertEquals("neutral", p.resolve(null));
        assertEquals("neutral", p.pose("nope").id);
        assertEquals("ear", p.poseForState("listening"));
        assertEquals("sleep", p.poseForState("sleeping"));
        assertEquals("wave", p.poseForState("ended"));
        assertEquals("neutral", p.poseForState("error")); // "ghost" is not a pose
        assertEquals("neutral", p.poseForState("dancing"));
        assertEquals("neutral", p.poseForState(null));
    }

    @Test
    public void missingIdleDefaultUsesSomePose() throws Exception {
        PosePack p = PosePack.parse("{\"version\":1,\"poses\":{\"x\":{\"frames\":{\"a\":\"x/a.webp\"}}}}", null);
        assertEquals("x", p.defaultPoseId());
        assertEquals("x", p.poseForState("speaking"));
        assertEquals(0, p.frameW);
    }

    @Test
    public void rejectsUnusableManifests() {
        expectFail("{\"version\":0,\"poses\":{\"x\":{\"frames\":{\"a\":\"x/a.webp\"}}}}");
        expectFail("{\"poses\":{\"x\":{\"frames\":{\"a\":\"x/a.webp\"}}}}");
        expectFail("{\"version\":1,\"poses\":{}}");
        expectFail("{\"version\":1}");
        expectFail("not json");
    }

    @Test
    public void sampleSizeKeepsHeightAtOrAboveTarget() {
        assertEquals(1, PosePack.sampleSize(384, 480));
        assertEquals(1, PosePack.sampleSize(800, 480));
        assertEquals(2, PosePack.sampleSize(1536, 480)); // 768
        assertEquals(2, PosePack.sampleSize(1536, 768));
        assertEquals(4, PosePack.sampleSize(1536, 300)); // 384
        assertEquals(1, PosePack.sampleSize(0, 480));
        assertEquals(1, PosePack.sampleSize(1536, 0));
    }

    @Test
    public void openUsesSourceWithRelativePath() throws Exception {
        final String[] asked = new String[1];
        PosePack p = PosePack.parse(FULL, new PosePack.FrameSource() {
            @Override
            public java.io.InputStream open(String relPath) {
                asked[0] = relPath;
                return new java.io.ByteArrayInputStream(new byte[0]);
            }
        });
        p.open(p.pose("wave").frame("tb")).close();
        assertEquals("wave/tb.webp", asked[0]);
    }

    /** The pack that ships in the APK must parse and every referenced frame must exist. */
    @Test
    public void shippedManifestIsValid() throws Exception {
        File root = new File("src/main/assets/poses");
        if (!root.isDirectory()) root = new File("app/src/main/assets/poses");
        String json = new String(Files.readAllBytes(new File(root, "manifest.json").toPath()), StandardCharsets.UTF_8);
        PosePack p = PosePack.parse(json, null);
        JSONObject raw = new JSONObject(json);
        assertEquals("every pose in the manifest must be usable",
                raw.getJSONObject("poses").length(), p.poseIds().size());
        for (String state : PosePack.STATES) {
            String id = raw.getJSONObject("defaults").optString(state, null);
            assertTrue("defaults." + state + " must name a pose", p.hasPose(id));
        }
        for (String id : p.poseIds()) {
            PosePack.Pose pose = p.pose(id);
            for (String key : PosePack.FRAME_KEYS) {
                String path = pose.declaredFrame(key);
                if (path != null) assertTrue("missing " + path, new File(root, path).isFile());
            }
        }
        Iterator<String> it = raw.getJSONObject("poses").keys();
        while (it.hasNext()) assertTrue(p.hasPose(it.next()));

        for (String id : p.poseIds()) assertTrue(id, p.pose(id).scale > 0f && p.pose(id).scale <= 2f);
    }

    @Test
    public void poseScaleDefaultsToOneAndHonorsOverride() throws Exception {
        String json = "{\"version\":1,\"poses\":{"
                + "\"orig\":{\"category\":\"hosting\",\"frames\":{\"a\":\"orig/a.webp\"}},"
                + "\"clk\":{\"category\":\"clock\",\"frames\":{\"a\":\"clk/a.webp\"}},"
                + "\"custom\":{\"category\":\"clock\",\"scale\":0.9,\"frames\":{\"a\":\"custom/a.webp\"}},"
                + "\"bad\":{\"category\":\"clock\",\"scale\":-1,\"frames\":{\"a\":\"bad/a.webp\"}}"
                + "}}";
        PosePack p = PosePack.parse(json, null);
        assertEquals(1f, p.pose("orig").scale, 1e-4f);
        assertEquals(1f, p.pose("clk").scale, 1e-4f);
        assertEquals(0.9f, p.pose("custom").scale, 1e-4f);
        assertEquals(1f, p.pose("bad").scale, 1e-4f);
    }

    private static void expectFail(String json) {
        try {
            PosePack.parse(json, null);
            fail("expected failure for " + json);
        } catch (JSONException expected) {
            // ok
        }
    }
}
