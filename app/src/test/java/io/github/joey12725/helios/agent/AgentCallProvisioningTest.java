package io.github.joey12725.helios.agent;

import static org.junit.Assert.*;

import io.github.joey12725.helios.agent.call.AgentCallConfig;
import org.junit.Test;

public class AgentCallProvisioningTest {
    static final String SECRET = "s3cr3t-token-value";

    static final String URL = "wss://bridge.example.com/v1/agent-voice/speakers/call";

    @Test public void noBridgeUntilProvisioned() {
        assertEquals("", AgentCallConfig.DEFAULT_URL);
        assertFalse(new AgentCallConfig().usable());
        rejects("{\"token\":\"" + SECRET + "\"}", "wss://"); // a token alone names no bridge
    }

    @Test public void urlAndTokenKeepDefaultsForTheRest() {
        AgentCallConfig c = AgentCallProvisioning.apply(new AgentCallConfig(), "{\"url\":\"" + URL + "\",\"token\":\"" + SECRET + "\"}");
        assertEquals(URL, c.url);
        assertEquals("smart-clock", c.deviceName);
        assertEquals(SECRET, c.token);
        assertTrue(c.usable());
    }

    @Test public void overlaysTheCurrentConfig() {
        AgentCallConfig cur = new AgentCallConfig();
        cur.token = SECRET;
        cur.url = URL;
        cur.echoGuardDb = 6;
        AgentCallConfig c = AgentCallProvisioning.apply(cur, "{\"device_name\":\"kitchen-clock\",\"ready_timeout_ms\":2000}");
        assertEquals(SECRET, c.token);
        assertEquals("kitchen-clock", c.deviceName);
        assertEquals(2000, c.readyTimeoutMs);
        assertEquals(6f, c.echoGuardDb, 0);
    }

    @Test public void rejectsInsecureOrBrokenDocuments() {
        rejects("{\"token\":\"x\",\"url\":\"ws://bridge.example.com/x\"}", "wss://");
        rejects("{\"token\":\"x\",\"url\":\"https://bridge.example.com/x\"}", "wss://");
        rejects("{\"url\":\"wss://bridge.example.com/x\"}", "token missing");
        rejects("{\"url\":\"" + URL + "\",\"token\":\"x\",\"device\":\"Bedroom Clock\"}", "device");
        rejects("{\"token\":\"x\",\"tokn\":\"y\"}", "unknown key");
        rejects("[1]", "JSON object");
        rejects("", "empty");
        rejects("{\"url\":\"" + URL + "\",\"token\":\" padded \"}", "malformed");
    }

    @Test public void errorsAndDescriptionsNeverContainTheToken() {
        try {
            AgentCallProvisioning.apply(new AgentCallConfig(), "{\"token\":\"" + SECRET + "\",\"url\":\"http://x\"}");
            fail();
        } catch (IllegalArgumentException e) {
            assertFalse(e.getMessage().contains(SECRET));
        }
        AgentCallConfig c = AgentCallProvisioning.apply(new AgentCallConfig(), "{\"url\":\"" + URL + "\",\"token\":\"" + SECRET + "\"}");
        String d = AgentCallProvisioning.describe(c);
        assertFalse(d.contains(SECRET));
        assertTrue(d.contains("Token: present"));
        assertTrue(AgentCallProvisioning.describe(new AgentCallConfig()).contains("Token: missing"));
    }

    static void rejects(String json, String fragment) {
        try { AgentCallProvisioning.apply(new AgentCallConfig(), json); fail("accepted " + json); }
        catch (IllegalArgumentException e) { assertTrue(e.getMessage(), e.getMessage().contains(fragment)); }
    }
}
