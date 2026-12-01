package io.github.joey12725.helios.agent.call;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Agent Call settings. The four contract fields (url, token, deviceName, firmware) identify the clock to the call
 * bridge; the rest are tuning knobs with tested defaults.
 *
 * Storage: SharedPreferences "agent", key "call" holding {@link #toJson()} (written by {@link #save} or by a JSON pushed
 * from HA through {@link #fromJson}). Plain keys "url", "token", "device", "firmware" in the same file are also read,
 * so a hand-provisioned prefs file works. The token is never logged: {@link #toString()} masks it.
 */
public final class AgentCallConfig {
    public static final String PREFS = "agent";
    public static final String KEY = "call";
    /** No default bridge: calls stay off until agent-call.json names one (see docs/hermes.md). */
    public static final String DEFAULT_URL = "";
    public static final String DEFAULT_DEVICE = "smart-clock";

    public String url = DEFAULT_URL;
    public String token = "";
    public String deviceName = DEFAULT_DEVICE;
    public String firmware = "helios-agent";
    /** Id of the local wake-word model, sent as call_start.wake_word (runtime only, not stored). */
    public String wakeWord = "";

    /** Uplink attenuation in dB while the assistant's audio plays (plus {@link #echoGuardTailMs}); 0 turns the echo guard off. */
    public float echoGuardDb = 0f;
    public int echoGuardTailMs = 250;
    /** WebSocket open deadline (the clock dials per call; the speakers keep an idle socket, so they have no such step). */
    public int connectTimeoutMs = 3000;
    /** `ready` must follow call_start (or `accepted`) within this, else fall back to HA Assist . */
    public int readyTimeoutMs = 1500;
    /** A dropped call may resume this long after the drop . */
    public int resumeWindowMs = 120_000;
    /**
     * "voice_recognition" (default, as the wake listener uses) or "voice_communication" (platform AEC/NS). Upstream found
     * VOICE_COMMUNICATION makes the MT8167's 6x sample flood jitter (86-95 k/s), which can lock the decimator on the
     * wrong factor (call audio ~20% slow); only opt in after testing on the clock with the flood present.
     */
    public String micSource = "voice_recognition";
    /** "voice_communication" (default) or "media" for the AudioTrack usage. */
    public String playbackUsage = "voice_communication";
    /** Put AudioManager in MODE_IN_COMMUNICATION during calls (many HALs only run AEC in that mode). */
    public boolean communicationMode = true;

    public boolean usable() {
        return url != null && (url.startsWith("wss://") || url.startsWith("ws://")) && token != null && !token.isEmpty()
                && deviceName != null && !deviceName.isEmpty();
    }

    /** 2: mic_source defaults to voice_recognition. Stored configs without it carry the old baked-in default. */
    static final int CONFIG_VERSION = 2;

    public static AgentCallConfig fromJson(JSONObject o) {
        AgentCallConfig c = new AgentCallConfig();
        if (o == null) return c;
        c.url = o.optString("url", c.url);
        c.token = o.optString("token", c.token);
        c.deviceName = o.optString("device", o.optString("device_name", c.deviceName));
        c.firmware = o.optString("firmware", c.firmware);
        c.echoGuardDb = (float) o.optDouble("echo_guard_db", c.echoGuardDb);
        c.echoGuardTailMs = o.optInt("echo_guard_tail_ms", c.echoGuardTailMs);
        c.connectTimeoutMs = o.optInt("connect_timeout_ms", c.connectTimeoutMs);
        c.readyTimeoutMs = o.optInt("ready_timeout_ms", c.readyTimeoutMs);
        c.resumeWindowMs = o.optInt("resume_window_ms", c.resumeWindowMs);
        c.micSource = o.optString("mic_source", c.micSource);
        // Saved before version 2, "voice_communication" was the default written by toJson, not a choice: drop it.
        if (o.has("url") && o.optInt("config_version", 1) < 2 && "voice_communication".equals(c.micSource)) c.micSource = "voice_recognition";
        c.playbackUsage = o.optString("playback_usage", c.playbackUsage);
        c.communicationMode = o.optBoolean("communication_mode", c.communicationMode);
        return c;
    }

    public JSONObject toJson() {
        try {
            return new JSONObject().put("url", url).put("token", token).put("device", deviceName).put("firmware", firmware)
                    .put("echo_guard_db", (double) echoGuardDb).put("echo_guard_tail_ms", echoGuardTailMs)
                    .put("connect_timeout_ms", connectTimeoutMs).put("ready_timeout_ms", readyTimeoutMs)
                    .put("resume_window_ms", resumeWindowMs).put("mic_source", micSource)
                    .put("playback_usage", playbackUsage).put("communication_mode", communicationMode)
                    .put("config_version", CONFIG_VERSION);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads SharedPreferences "agent". The firmware string defaults to "helios-agent/&lt;versionName&gt;". */
    public static AgentCallConfig load(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        AgentCallConfig c;
        String raw = p.getString(KEY, null);
        try {
            c = raw == null ? new AgentCallConfig() : fromJson(new JSONObject(raw));
        } catch (JSONException e) {
            c = new AgentCallConfig();
        }
        c.url = p.getString("url", c.url);
        c.token = p.getString("token", c.token);
        c.deviceName = p.getString("device", c.deviceName);
        c.firmware = p.getString("firmware", c.firmware);
        if ("helios-agent".equals(c.firmware)) c.firmware = "helios-agent/" + pl.mateusz.helios.BuildConfig.VERSION_NAME;
        return c;
    }

    /** Stores this config (a JSON pushed from HA, for example) under "agent"/"call"; plain keys are cleared. */
    public void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY, toJson().toString()).remove("url").remove("token").remove("device").remove("firmware").apply();
    }

    @Override public String toString() {
        return "AgentCallConfig{url=" + url + ", device=" + deviceName + ", firmware=" + firmware
                + ", token=" + (token == null || token.isEmpty() ? "missing" : "set") + ", echoGuardDb=" + echoGuardDb + "}";
    }
}
