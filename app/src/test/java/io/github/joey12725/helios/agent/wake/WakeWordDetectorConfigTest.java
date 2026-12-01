package io.github.joey12725.helios.agent.wake;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class WakeWordDetectorConfigTest {
    @Test public void defaultsAreTheBundledOkayNabu() {
        WakeWordDetector.Config c = WakeWordDetector.Config.defaults();
        assertEquals("wakeword/okay_nabu.tflite", c.modelAsset);
        assertNull(c.modelFile);
        assertEquals("okay_nabu", c.id);
        assertEquals("Okay Nabu", c.phrase);
        assertEquals(0.85f, c.cutoff, 1e-6);
        assertEquals(5, c.window);
        assertEquals(10, c.featureStepMs);
        assertEquals(2000, c.prerollMs);
    }

    @Test public void microManifestThenClockOverride() throws Exception {
        JSONObject m = new JSONObject("{\"type\":\"micro\",\"wake_word\":\"Hey Computer\",\"model\":\"hey_computer.tflite\","
                + "\"micro\":{\"probability_cutoff\":0.62,\"sliding_window_size\":5,\"feature_step_size\":10},"
                + "\"helios_agent\":{\"probability_cutoff\":0.45}}");
        WakeWordDetector.Config c = WakeWordDetector.Config.fromJson(m);
        assertEquals("wakeword/hey_computer.tflite", c.modelAsset);
        assertEquals("hey_computer", c.id);
        assertEquals("Hey Computer", c.phrase);
        assertEquals(0.45f, c.cutoff, 1e-6);
        m.remove("helios_agent");
        assertEquals(0.62f, WakeWordDetector.Config.fromJson(m).cutoff, 1e-6);
    }

    @Test public void flatPushedConfigAndClamping() throws Exception {
        WakeWordDetector.Config c = WakeWordDetector.Config.fromJson(new JSONObject(
                "{\"model_asset\":\"wakeword/okay_nabu.tflite\",\"cutoff\":1.7,\"window\":0,\"preroll_ms\":1500}")).sane();
        assertEquals("wakeword/okay_nabu.tflite", c.modelAsset);
        assertEquals(0.99f, c.cutoff, 1e-6);
        assertEquals(1, c.window);
        assertEquals(1500, c.prerollMs);
    }

    @Test public void shippedDefaultManifestParsesAndItsModelExists() throws Exception {
        java.io.File dir = new java.io.File("src/main/assets/wakeword");
        if (!dir.isDirectory()) dir = new java.io.File("app/src/main/assets/wakeword");
        java.io.File f = new java.io.File(dir, "default.json");
        WakeWordDetector.Config c = WakeWordDetector.Config.fromJson(new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8")));
        assertEquals("wakeword/okay_nabu.tflite", c.modelAsset);
        assertEquals("Okay Nabu", c.phrase);
        assertEquals(0.85f, c.cutoff, 1e-6);
        assertEquals(5, c.window);
        assertTrue(new java.io.File(dir, "okay_nabu.tflite").isFile());
    }
}
