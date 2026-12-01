package io.github.joey12725.helios.agent;

import io.github.joey12725.helios.agent.call.AgentCallConfig;
import java.util.Iterator;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Validates a provisioning document for the Agent Call bridge (agent-call.json, pushed over ADB into the app's external
 * files dir and imported by AgentProvisionActivity or the hidden menu). The document overlays the current config:
 * <pre>{"url"?: "wss://...", "token"?: "...", "device"?: "smart-clock", "firmware"?: "...", tuning keys of AgentCallConfig?}</pre>
 * Only wss:// URLs are accepted (the token travels in a header). Unknown keys are rejected so a typo is visible.
 * Pure Java; never puts the token in an error message.
 */
public final class AgentCallProvisioning {
    public static final String FILE_NAME = "agent-call.json";
    public static final int MAX_BYTES = 8192;
    private static final Pattern DEVICE = Pattern.compile("[a-z0-9_-]{1,64}");
    private static final String[] KEYS = {"url", "token", "device", "device_name", "firmware", "echo_guard_db", "echo_guard_tail_ms",
            "connect_timeout_ms", "ready_timeout_ms", "resume_window_ms", "mic_source", "playback_usage", "communication_mode"};

    private AgentCallProvisioning() {}

    /** @throws IllegalArgumentException with a token-free message. */
    public static AgentCallConfig apply(AgentCallConfig current, String json) {
        if (json == null || json.trim().isEmpty()) throw new IllegalArgumentException("empty file");
        if (json.length() > MAX_BYTES) throw new IllegalArgumentException("file larger than " + MAX_BYTES + " bytes");
        JSONObject in;
        try { in = new JSONObject(json); } catch (JSONException e) { throw new IllegalArgumentException("not a JSON object"); }
        for (Iterator<String> it = in.keys(); it.hasNext(); ) {
            String k = it.next();
            boolean known = false;
            for (String allowed : KEYS) if (allowed.equals(k)) { known = true; break; }
            if (!known) throw new IllegalArgumentException("unknown key \"" + k + "\"");
        }
        JSONObject merged = (current == null ? new AgentCallConfig() : current).toJson();
        try {
            for (Iterator<String> it = in.keys(); it.hasNext(); ) {
                String k = it.next();
                merged.put("device_name".equals(k) ? "device" : k, in.get(k));
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("bad value");
        }
        AgentCallConfig c = AgentCallConfig.fromJson(merged);
        if (c.url == null || !c.url.startsWith("wss://") || c.url.length() < 8) throw new IllegalArgumentException("url must start with wss://");
        if (c.deviceName == null || !DEVICE.matcher(c.deviceName).matches()) throw new IllegalArgumentException("device must be 1-64 of a-z 0-9 _ -");
        if (c.token == null || c.token.isEmpty()) throw new IllegalArgumentException("token missing");
        if (c.token.length() > 512 || !c.token.trim().equals(c.token)) throw new IllegalArgumentException("token malformed");
        return c;
    }

    /** One line for the hidden menu; the token is reported as present or missing only. */
    public static String describe(AgentCallConfig c) {
        if (c == null) return "not configured";
        return "Bridge: " + c.url + "\nDevice: " + c.deviceName + "\nToken: " + (c.token == null || c.token.isEmpty() ? "missing" : "present")
                + "\nFirmware: " + c.firmware + (c.usable() ? "" : "\nCalls are off until a token is provisioned.");
    }
}
