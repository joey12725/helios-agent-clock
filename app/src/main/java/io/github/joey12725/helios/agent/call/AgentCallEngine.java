package io.github.joey12725.helios.agent.call;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The Agent Call protocol state machine for one call (single use). Pure Java: no Android classes, so it runs in JVM
 * unit tests with a fake socket, fake audio and a manual clock.
 *
 * Threading: every method must be called on one thread (the client's "agent-call" executor). Socket and audio callbacks
 * are posted there through the {@link Poster}; each socket is tagged with a generation so late events from a
 * superseded socket are ignored.
 *
 * States:
 * <pre>
 *  IDLE -start-> CONNECTING -ready-> IN_CALL -bridge hangup-> ENDING -drained/grace-> ENDED
 *                    | connect/ready timeout, socket loss, bridge hangup (not wake_rejected): FALLBACK -> ENDED
 *  IN_CALL -socket loss / recoverable hangup-> RECONNECTING -ready (resume)-> IN_CALL     (window: resumeWindowMs)
 * </pre>
 * Pre-roll and live uplink stream from call_start on (the bridge buffers them until its voice backend is up). Audio from the microphone that arrives before the socket opens is queued (bounded) behind the pre-roll.
 */
public final class AgentCallEngine {
    public interface Clock { long nowMs(); }

    /** Optional extra callbacks; a {@link AgentCallClient.Listener} that also implements this gets them. */
    public interface Extras {
        /** {"type":"transcript"} (cap "transcript"): role "agent" or "user". */
        void onTranscript(String role, String text, boolean isFinal);
        /** The bridge's call id ({"type":"call"}); resumed is true after a resume. */
        void onCallId(String id, boolean resumed);
        /** Something the user should see about this call (e.g. the bridge lacks a requested cap). */
        default void onNotice(String text) {}
    }

    /** "transcript" is not asked for: the clock has no captions yet, so the bridge would send up to 4 KB per turn for nothing. */
    public static final String[] CAPS = {"agent", "resume", "session", "pose", "opening"};
    public static final int MIC_RATE = 16000, SPK_RATE = 24000;
    public static final int UP_FRAME_SAMPLES = 320;          // 20 ms at 16 kHz = 640 bytes
    public static final long PING_MS = 20_000;
    /** Before the socket is up: at most this many 20 ms frames of pre-roll + live audio are held (10 s). */
    public static final int MAX_PENDING_UP = 500;
    /** 15 s of 20 ms downlink frames; beyond it the oldest audio is dropped down to DOWNLINK_KEEP . */
    public static final int DOWNLINK_MAX = 750, DOWNLINK_KEEP = 150;
    /** Playback starts once this much is buffered, or after START_DELAY_MS, whichever is first. */
    public static final int START_FRAMES = 4;
    public static final long START_DELAY_MS = 80;
    /** ENDING: finish this long after the bridge's hangup if nothing is buffered; never wait longer than DRAIN_TIMEOUT_MS. */
    public static final long HANGUP_GRACE_MS = 300, DRAIN_TIMEOUT_MS = 15_000;
    /** Reconnect backoff (last value repeats) and per-attempt deadline for `ready`. */
    public static final long[] RECONNECT_BACKOFF_MS = {250, 1_000, 2_000, 4_000, 8_000};
    public static final long ATTEMPT_TIMEOUT_MS = 10_000;
    /** Resumes in a row that brought no downlink audio before the link broke again; one more ends the call. */
    public static final int MAX_EMPTY_RESUMES = 3;
    /** The playback head counts as caught up when it stopped this close to the end for DRAIN_STALL_MS: Android's mixer
     *  does not play out the last partial mix period of a streaming track that is never stopped. */
    public static final long DRAIN_SLACK_SAMPLES = 1_200, DRAIN_STALL_MS = 150;
    /** Same, while the head has not moved at all yet (a reply shorter than one mix period may never start). */
    public static final long DRAIN_STALL_UNSTARTED_MS = 600;
    /** Output level updates: at most one per LEVEL_MIN_MS unless the level moved by more than LEVEL_STEP. */
    public static final long LEVEL_MIN_MS = 33;
    public static final float LEVEL_STEP = 0.02f;
    /** Bridge hang-ups after `ready` that mean "the line broke", not "the call is over". */
    static boolean recoverable(String reason) {
        return "error".equals(reason) || "busy".equals(reason) || "unavailable".equals(reason);
    }

    enum State { IDLE, CONNECTING, IN_CALL, RECONNECTING, ENDING, ENDED }

    private final AgentCallConfig cfg;
    private final CallSocket.Factory sockets;
    private final CallAudio audio;
    private final Clock clock;
    private final AgentCallClient.Listener listener;
    private final Extras extras;
    private final CallAudio.Sink sink;

    State state = State.IDLE;
    private int gen;
    private CallSocket socket;
    private boolean socketOpen;
    private boolean callStartSent;
    private boolean audioOpen;
    private String trigger = "button";
    private String opening;
    private int prerollMs;
    private final ArrayDeque<byte[]> pendingUp = new ArrayDeque<>();
    private long startedAt, connectDeadline, readyDeadline, nextPingAt;
    String callId;
    private String lastState;
    // reconnect
    private long droppedAt, nextAttemptAt, attemptStartedAt;
    private int attempts;
    int reconnects;
    // ending
    private long endingSince;
    private String pendingReason;
    // downlink
    private final ArrayDeque<byte[]> downlink = new ArrayDeque<>();
    private int offset;
    private long written;
    private boolean playing, pendingDrain;
    private long firstAudioAt;
    long droppedFrames;
    /** Output level timeline: end sample (in written-sample space) and level of each written frame. */
    private final ArrayDeque<long[]> levels = new ArrayDeque<>();
    private float lastLevel;
    private long lastLevelAt = Long.MIN_VALUE / 2;
    private long lastHead = -1, headMovedAt, lastWriteAt;
    /** Downlink frames seen when the link last became ready; resumed links in a row that broke with no audio. */
    private long framesAtReady;
    private int emptyResumes;
    private boolean committed;
    /** The bridge's hello caps (null until its hello arrives). */
    java.util.Set<String> bridgeCaps;
    private long guardUntil;
    // counters for diagnostics/tests
    long framesUp, framesDown;

    public AgentCallEngine(AgentCallConfig cfg, CallSocket.Factory sockets, CallAudio audio, Clock clock,
                         AgentCallClient.Listener listener, CallAudio.Sink sink) {
        this.cfg = cfg;
        this.sockets = sockets;
        this.audio = audio;
        this.clock = clock;
        this.listener = listener;
        this.extras = listener instanceof Extras ? (Extras) listener : null;
        this.sink = sink;
    }

    public boolean isActive() { return state != State.IDLE && state != State.ENDED; }
    public boolean ended() { return state == State.ENDED; }

    // ── commands ─────────────────────────────────────────────────────────────────────────────────

    /** Starts the call. trigger: wake|button|service; preroll16k may be null; opening null or "goodnight". */
    public void start(String trigger, short[] preroll16k, String opening) {
        if (state != State.IDLE) return;
        this.trigger = trigger == null || trigger.isEmpty() ? "button" : trigger;
        this.opening = opening == null || opening.isEmpty() || "normal".equals(opening) ? null : opening;
        startedAt = clock.nowMs();
        state = State.CONNECTING;
        emitState("connecting");
        if (cfg == null || !cfg.usable()) { finish("fallback", "not_configured"); return; }
        if (!audio.open(sink)) { finish("audio_unavailable", null); return; }
        audioOpen = true;
        if (!"wake".equals(this.trigger)) commit(); // only a wake can be rejected by the bridge's stage-2 check
        if (preroll16k != null) {
            int frames = Math.min(preroll16k.length / UP_FRAME_SAMPLES, MAX_PENDING_UP);
            int from = preroll16k.length - frames * UP_FRAME_SAMPLES; // keep the newest whole frames
            for (int i = 0; i < frames; i++) pendingUp.addLast(Pcm.toBytes(preroll16k, from + i * UP_FRAME_SAMPLES, UP_FRAME_SAMPLES));
            prerollMs = frames * 20;
        }
        connectDeadline = startedAt + cfg.connectTimeoutMs;
        connect();
    }

    /** Device-initiated end (hang-up button, release...). Ends at once. */
    public void hangup(String reason) {
        String r = specReason(reason);
        switch (state) {
            case CONNECTING:
            case IN_CALL:
            case RECONNECTING:
                send(obj("type", "hangup", "reason", r));
                finish(r, null);
                break;
            case ENDING:
                finish(r, null);
                break;
            default:
                break;
        }
    }

    /** Device hang-up reasons of the protocol (button|mute|alarm|timer|error); clock-only reasons map to "button". */
    static String specReason(String reason) {
        if (reason == null) return "button";
        switch (reason) {
            case "button": case "mute": case "alarm": case "timer": case "error": return reason;
            case "connect_timeout": return "error";
            default: return "button"; // pause, release, ...
        }
    }

    // ── socket events (call on the engine thread, with the generation from socketListener) ───────

    void onOpen(int g) {
        if (g != gen || !isActive()) return;
        socketOpen = true;
        nextPingAt = clock.nowMs() + PING_MS;
        JSONArray caps = new JSONArray();
        for (String c : CAPS) caps.put(c);
        JSONObject hello = obj("type", "hello", "device", cfg.deviceName, "fw", cfg.firmware);
        try { hello.put("caps", caps).put("mic_rate", MIC_RATE).put("spk_rate", SPK_RATE); } catch (JSONException ignored) {}
        send(hello);
        JSONObject start;
        if (state == State.RECONNECTING) {
            // A resume skips stage-2 wake verification: trigger "button", no pre-roll.
            start = obj("type", "call_start", "trigger", "button");
            try {
                start.put("preroll_ms", 0);
                if (callId != null) start.put("resume", callId); else start.put("resume", true);
            } catch (JSONException ignored) {}
        } else {
            start = obj("type", "call_start", "trigger", trigger);
            try {
                if ("wake".equals(trigger)) start.put("wake_word", cfg.wakeWord == null || cfg.wakeWord.isEmpty() ? "wake_word" : cfg.wakeWord);
                start.put("preroll_ms", prerollMs);
                if (opening != null) start.put("opening", opening);
            } catch (JSONException ignored) {}
        }
        send(start);
        if (state == State.CONNECTING) {
            callStartSent = true;
            readyDeadline = clock.nowMs() + cfg.readyTimeoutMs;
            while (!pendingUp.isEmpty() && socket != null) sendBinary(pendingUp.pollFirst());
        }
    }

    void onClosed(int g, String reason) {
        if (g != gen || !isActive()) return;
        socket = null;
        socketOpen = false;
        switch (state) {
            case CONNECTING:
                finish("fallback", "socket: " + reason);
                break;
            case IN_CALL:
            case RECONNECTING:
                lost(reason);
                break;
            case ENDING:
                // The bridge hung up and closed; keep draining what we have.
                break;
            default:
                break;
        }
    }

    void onBinary(int g, byte[] pcm) {
        if (g != gen || !isActive()) return;
        if (state != State.IN_CALL && state != State.ENDING) return;
        if (pcm == null || pcm.length == 0 || pcm.length % 2 != 0) return;
        framesDown++;
        if (downlink.size() >= DOWNLINK_MAX) {
            // A network burst or a stalled consumer: keep the newest audio, never hang up.
            while (downlink.size() > DOWNLINK_KEEP) { downlink.pollFirst(); droppedFrames++; }
            offset = 0;
        }
        if (!pendingDrain) firstAudioAt = clock.nowMs();
        pendingDrain = true;
        downlink.addLast(pcm);
    }

    void onText(int g, String raw) {
        if (g != gen || !isActive()) return;
        JSONObject m;
        try { m = new JSONObject(raw); } catch (JSONException e) { return; }
        String type = m.optString("type");
        switch (type) {
            case "hello": {
                JSONArray caps = m.optJSONArray("caps");
                java.util.Set<String> set = new java.util.HashSet<>();
                if (caps != null) for (int i = 0; i < caps.length(); i++) set.add(caps.optString(i));
                bridgeCaps = set;
                if (opening != null && state == State.CONNECTING && !set.contains("opening")) {
                    // An older bridge drops the opening silently: say so instead of a plain, silent call.
                    if (extras != null) extras.onNotice("The bridge doesn't support the " + opening + " opening yet");
                }
                break;
            }
            case "accepted":
                // The bridge committed to the call (stage-2 wake check passed): `ready` gets a fresh window.
                if (state == State.CONNECTING && callStartSent) readyDeadline = clock.nowMs() + cfg.readyTimeoutMs;
                commit();
                break;
            case "ready":
                onReady();
                break;
            case "call": {
                String id = m.optString("id", "");
                if (!id.isEmpty()) {
                    callId = id;
                    if (extras != null) extras.onCallId(id, m.optBoolean("resumed", false));
                }
                break;
            }
            case "state": {
                if (state != State.IN_CALL) break;
                String v = m.optString("value");
                if ("speaking".equals(v)) v = "agent_speaking";
                if ("listening".equals(v) || "agent_speaking".equals(v) || "thinking".equals(v)) emitState(v);
                break;
            }
            case "session":
                if (state != State.IN_CALL) break;
                if ("rotating".equals(m.optString("state"))) emitState("thinking");
                else if ("rotated".equals(m.optString("state"))) emitState("listening");
                break;
            case "agent":
                listener.onAgent(m.optString("state", ""), m.has("tool") && !m.isNull("tool") ? m.optString("tool") : null);
                break;
            case "pose": {
                String id = m.optString("id", m.optString("pose", ""));
                String caption = m.has("block") && !m.isNull("block") ? m.optString("block")
                        : m.has("text") && !m.isNull("text") ? m.optString("text") : null; // the bridge sends "block"
                if (!id.isEmpty()) listener.onPose(id, caption);
                break;
            }
            case "transcript":
                if (extras != null) extras.onTranscript(m.optString("role", "agent"), m.optString("text", ""), m.optBoolean("final", true));
                break;
            case "clear":
                flushPlayback();
                break;
            case "hangup":
                onBridgeHangup(m.optString("reason", ""));
                break;
            default:
                break; // hello, pong and anything newer: ignored, as the spec requires
        }
    }

    // ── audio events ─────────────────────────────────────────────────────────────────────────────

    /** One 20 ms frame from the microphone (16 kHz mono). */
    void onMic(short[] frame) {
        if (frame == null || frame.length == 0) return;
        long now = clock.nowMs();
        switch (state) {
            case CONNECTING:
                if (callStartSent && socket != null) sendBinary(Pcm.toBytes(frame, 0, frame.length));
                else {
                    if (pendingUp.size() >= MAX_PENDING_UP) pendingUp.pollFirst();
                    pendingUp.addLast(Pcm.toBytes(frame, 0, frame.length));
                }
                break;
            case IN_CALL:
                if (cfg.echoGuardDb > 0 && (playing || pendingDrain || now < guardUntil)) {
                    short[] copy = frame.clone();
                    Pcm.scale(copy, Pcm.dbToGain(cfg.echoGuardDb));
                    sendBinary(Pcm.toBytes(copy, 0, copy.length));
                } else sendBinary(Pcm.toBytes(frame, 0, frame.length));
                break;
            default:
                break; // reconnecting (stale for the new link), ending (the uplink stops), ended
        }
    }

    void onAudioFailed(String reason) {
        if (!isActive()) return;
        boolean beforeReady = state == State.CONNECTING;
        send(obj("type", "hangup", "reason", "error"));
        finish(beforeReady ? "fallback" : "error", beforeReady ? "audio: " + reason : null);
    }

    // ── clock ────────────────────────────────────────────────────────────────────────────────────

    /** Call every ~10 ms while active. */
    public void tick() {
        if (!isActive()) return;
        long now = clock.nowMs();
        switch (state) {
            case CONNECTING:
                if (!socketOpen && now >= connectDeadline) { finish("fallback", "connect_timeout"); return; }
                if (callStartSent && now >= readyDeadline) {
                    send(obj("type", "hangup", "reason", "error"));
                    finish("fallback", "ready_timeout");
                    return;
                }
                break;
            case RECONNECTING:
                if (now - droppedAt >= cfg.resumeWindowMs) { finish("connection_lost", null); return; }
                if (socket == null && now >= nextAttemptAt) connect();
                else if (socket != null && now - attemptStartedAt >= ATTEMPT_TIMEOUT_MS) lost("reconnect_timeout");
                break;
            case ENDING: {
                long ending = now - endingSince;
                if ((!pendingDrain && ending >= HANGUP_GRACE_MS) || ending >= DRAIN_TIMEOUT_MS) { finish(pendingReason, null); return; }
                break;
            }
            default:
                break;
        }
        if (socketOpen && now >= nextPingAt) { send(obj("type", "ping")); nextPingAt = now + PING_MS; }
        if (state == State.IN_CALL || state == State.ENDING) pump(now);
        if (!isActive()) return;
        emitLevel();
    }

    // ── internals ────────────────────────────────────────────────────────────────────────────────

    private void onReady() {
        if (state == State.CONNECTING) {
            state = State.IN_CALL;
            framesAtReady = framesDown;
            commit();
            emitState("ready");
            emitState("listening");
        } else if (state == State.RECONNECTING) {
            state = State.IN_CALL;
            reconnects++;
            framesAtReady = framesDown;
            emitState("listening");
        }
    }

    /** The bridge accepted the call: only now take audio focus / communication mode (a rejected false wake never does). */
    private void commit() {
        if (committed || !audioOpen) return;
        committed = true;
        audio.commit();
    }

    private void onBridgeHangup(String reason) {
        String r = reason == null || reason.isEmpty() ? "bridge" : reason;
        switch (state) {
            case CONNECTING:
                if ("wake_rejected".equals(r)) finish(r, null);
                else finish("fallback", "bridge: " + r); // e.g. call.enabled false: serve it through HA Assist
                break;
            case IN_CALL:
                if ("error".equals(r) && framesDown == 0 && reconnects == 0) {
                    // `ready` comes before the voice backend is up; an error before the agent said anything means it never
                    // connected. Resuming would only loop (the bridge readies, then errors again): let Assist answer.
                    finish("fallback", "bridge: error before audio");
                    break;
                }
                if (recoverable(r)) { lost(r); break; }
                pendingReason = r;
                state = State.ENDING;
                endingSince = clock.nowMs();
                emitState("ending");
                break;
            case RECONNECTING:
                finish(r, null);
                break;
            default:
                break;
        }
    }

    private void connect() {
        final int g = ++gen;
        socketOpen = false;
        attemptStartedAt = clock.nowMs();
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + cfg.token);
        headers.put("X-Agent-Device", cfg.deviceName);
        headers.put("X-Agent-Firmware", cfg.firmware);
        socket = sockets.connect(cfg.url, headers, cfg.connectTimeoutMs, listenerFor(g));
    }

    /** The link broke after `ready`: reconnect and resume within the window. */
    private void lost(String reason) {
        if (!isActive()) return;
        long now = clock.nowMs();
        if (state != State.RECONNECTING) {
            boolean audioOnThisLink = framesDown > framesAtReady;
            if (audioOnThisLink) emptyResumes = 0;
            else if (reconnects > 0) emptyResumes++;
            if (emptyResumes >= MAX_EMPTY_RESUMES) { finish("error", null); return; }
            // The resume window only starts over once the link carried the assistant's audio; otherwise a bridge that readies
            // and then fails again would keep the call (and the microphone) alive forever.
            if (droppedAt == 0 || audioOnThisLink) droppedAt = now;
            state = State.RECONNECTING;
            attempts = 0;
            emitState("connecting");
            flushPlayback(); // audio queued for the old link is stale; the bridge resends nothing
        }
        gen++; // late events from the dead socket are ignored from here on
        CallSocket s = socket;
        socket = null;
        socketOpen = false;
        if (s != null) s.close();
        nextAttemptAt = now + RECONNECT_BACKOFF_MS[Math.min(attempts, RECONNECT_BACKOFF_MS.length - 1)];
        attempts++;
    }

    private void pump(long now) {
        if (pendingDrain && (playing || now - firstAudioAt >= START_DELAY_MS || downlink.size() >= START_FRAMES)) {
            for (int i = 0; i < 8; i++) {
                byte[] frame = downlink.peekFirst();
                if (frame == null) break;
                int count = audio.write(frame, offset, frame.length - offset);
                if (count < 0 || count > frame.length - offset || count % 2 != 0) {
                    send(obj("type", "hangup", "reason", "error"));
                    finish("playback_failed", null);
                    return;
                }
                if (offset == 0 && count > 0) {
                    levels.addLast(new long[]{written + frame.length / 2, Float.floatToIntBits(Pcm.level(Pcm.rms(frame, 0, frame.length)))});
                }
                written += count / 2;
                if (count > 0) lastWriteAt = now;
                offset += count;
                if (offset == frame.length) { downlink.pollFirst(); offset = 0; }
                if (count == 0) break;
            }
            if (!playing && written > 0) { audio.play(); playing = true; }
            if (playing) guardUntil = now + cfg.echoGuardTailMs;
            long head = playing ? audio.playedSamples() : 0;
            if (head != lastHead) { lastHead = head; headMovedAt = now; }
            long still = now - Math.max(headMovedAt, lastWriteAt);
            boolean caughtUp = head >= written
                    || (written - head <= DRAIN_SLACK_SAMPLES && still >= (head > 0 ? DRAIN_STALL_MS : DRAIN_STALL_UNSTARTED_MS));
            if (playing && downlink.isEmpty() && caughtUp) {
                send(obj("type", "drained"));
                pendingDrain = false;
                audio.flush();
                written = 0;
                playing = false;
                lastHead = -1;
                levels.clear();
                if (state == State.ENDING) finish(pendingReason, null);
            }
        }
    }

    private void emitLevel() {
        float level = 0f;
        if (playing) {
            long head = audio.playedSamples();
            while (!levels.isEmpty() && levels.peekFirst()[0] <= head) levels.pollFirst();
            long[] cur = levels.peekFirst();
            level = cur == null ? 0f : Float.intBitsToFloat((int) cur[1]);
        }
        if (level == lastLevel) return;
        long now = clock.nowMs();
        // At most ~30 updates a second (the tick runs every 10 ms); a big change or the final 0 goes out at once.
        boolean edge = level == 0f || lastLevel == 0f;
        if (!edge && (Math.abs(level - lastLevel) <= LEVEL_STEP || now - lastLevelAt < LEVEL_MIN_MS)) return;
        listener.onOutputLevel(level);
        lastLevel = level;
        lastLevelAt = now;
    }

    private void flushPlayback() {
        audio.flush();
        downlink.clear();
        levels.clear();
        offset = 0;
        written = 0;
        playing = false;
        lastHead = -1;
        pendingDrain = false;
        if (lastLevel != 0f) { lastLevel = 0f; listener.onOutputLevel(0f); }
    }

    /** Ends the call once: closes the socket and audio, then onFallback (if why != null) and onEnded. */
    private void finish(String reason, String fallbackWhy) {
        if (state == State.ENDED) return;
        state = State.ENDED;
        gen++;
        CallSocket s = socket;
        socket = null;
        socketOpen = false;
        if (s != null) s.close();
        downlink.clear();
        levels.clear();
        pendingUp.clear();
        if (audioOpen) { audioOpen = false; audio.close(); }
        if (lastLevel != 0f) { lastLevel = 0f; listener.onOutputLevel(0f); }
        if (fallbackWhy != null) listener.onFallback(fallbackWhy);
        listener.onEnded(reason == null ? "ended" : reason);
    }

    private void emitState(String s) {
        if (s.equals(lastState)) return;
        lastState = s;
        listener.onState(s);
    }

    private void send(JSONObject o) {
        CallSocket s = socket;
        if (s == null || !socketOpen) return;
        if (!s.text(o.toString())) onClosed(gen, "send failed");
    }

    private void sendBinary(byte[] frame) {
        CallSocket s = socket;
        if (s == null || !socketOpen) return;
        if (s.binary(frame)) framesUp++;
        else onClosed(gen, "send failed");
    }

    private static JSONObject obj(String... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i + 1 < kv.length; i += 2) o.put(kv[i], kv[i + 1]); } catch (JSONException ignored) {}
        return o;
    }

    // ── socket plumbing ──────────────────────────────────────────────────────────────────────────

    /** Posts socket events for generation g to the engine thread. Overridden by the client; tests call on* directly. */
    interface Poster { void post(Runnable r); }
    private Poster poster = Runnable::run;
    void setPoster(Poster p) { poster = p; }

    private CallSocket.Listener listenerFor(final int g) {
        return new CallSocket.Listener() {
            @Override public void opened() { poster.post(() -> onOpen(g)); }
            @Override public void text(String value) { poster.post(() -> onText(g, value)); }
            @Override public void binary(byte[] value) { poster.post(() -> onBinary(g, value)); }
            @Override public void closed(String reason) { poster.post(() -> onClosed(g, reason)); }
        };
    }

    int generation() { return gen; }
}
