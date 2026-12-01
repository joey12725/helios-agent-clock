package io.github.joey12725.helios.agent.call;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

/** The Agent Call protocol state machine against a fake socket, fake audio and a manual clock (JVM only). */
public class AgentCallEngineTest {
    static final class FakeSocket implements CallSocket {
        final String url; final Map<String, String> headers; final Listener listener;
        final List<String> texts = new ArrayList<>();
        final List<byte[]> binaries = new ArrayList<>();
        boolean open = true, closed;
        FakeSocket(String url, Map<String, String> headers, Listener l) { this.url = url; this.headers = headers; this.listener = l; }
        @Override public boolean text(String v) { if (!open) return false; texts.add(v); return true; }
        @Override public boolean binary(byte[] v) { if (!open) return false; binaries.add(v); return true; }
        @Override public void close() { closed = true; open = false; }
        JSONObject json(int i) throws Exception { return new JSONObject(texts.get(i)); }
        List<String> types() throws Exception { List<String> t = new ArrayList<>(); for (String s : texts) t.add(new JSONObject(s).getString("type")); return t; }
        JSONObject last(String type) throws Exception {
            for (int i = texts.size() - 1; i >= 0; i--) if (json(i).getString("type").equals(type)) return json(i);
            return null;
        }
    }

    static final class FakeAudio implements CallAudio {
        boolean opened, closed, playing, openResult = true;
        int commits;
        @Override public void commit() { commits++; }
        long played, flushes;
        int capacity = Integer.MAX_VALUE; // bytes accepted per write
        long writtenBytes;
        Sink sink;
        @Override public boolean open(Sink s) { opened = true; sink = s; return openResult; }
        @Override public int write(byte[] pcm, int off, int len) { int n = Math.min(len, capacity); writtenBytes += n; return n; }
        @Override public void play() { playing = true; }
        @Override public void flush() { played = 0; playing = false; flushes++; }
        @Override public long playedSamples() { return played; }
        @Override public void close() { closed = true; }
    }

    static class Rec implements AgentCallClient.Listener, AgentCallEngine.Extras {
        final List<String> events = new ArrayList<>();
        final List<Float> levels = new ArrayList<>();
        String ended, fallback;
        int endedCount;
        @Override public void onState(String s) { events.add("state:" + s); }
        @Override public void onPose(String id, String text) { events.add("pose:" + id + ":" + text); }
        @Override public void onAgent(String state, String tool) { events.add("agent:" + state + ":" + tool); }
        @Override public void onOutputLevel(float v) { levels.add(v); }
        @Override public void onEnded(String reason) { ended = reason; endedCount++; events.add("ended:" + reason); }
        @Override public void onFallback(String why) { fallback = why; events.add("fallback:" + why); }
        @Override public void onTranscript(String role, String text, boolean f) { events.add("transcript:" + role + ":" + text); }
        @Override public void onCallId(String id, boolean resumed) { events.add("call:" + id + ":" + resumed); }
    }

    long now;
    AgentCallConfig cfg;
    FakeAudio audio;
    Rec rec;
    List<FakeSocket> sockets;
    AgentCallEngine engine;

    @Before public void setUp() {
        now = 1_000;
        cfg = new AgentCallConfig();
        cfg.token = "test-token";
        cfg.url = "wss://bridge.example.com/v1/agent-voice/speakers/call";
        cfg.wakeWord = "hey_computer";
        cfg.deviceName = "clock-test";
        cfg.firmware = "helios-agent/0.21.50";
        audio = new FakeAudio();
        rec = new Rec();
        sockets = new ArrayList<>();
        engine = newEngine();
    }

    AgentCallEngine newEngine() {
        CallSocket.Factory f = (url, headers, timeout, l) -> { FakeSocket s = new FakeSocket(url, headers, l); sockets.add(s); return s; };
        return new AgentCallEngine(cfg, f, audio, () -> now, rec, null);
    }

    FakeSocket sock() { return sockets.get(sockets.size() - 1); }
    void advance(long ms) { for (long t = 0; t < ms; t += 10) { now += 10; engine.tick(); } }
    void open() { engine.onOpen(engine.generation()); }
    void text(String json) { engine.onText(engine.generation(), json); }
    void closeSocket(String why) { sock().open = false; engine.onClosed(engine.generation(), why); }
    short[] frame(int value) { short[] f = new short[320]; java.util.Arrays.fill(f, (short) value); return f; }
    byte[] down(int value) { byte[] b = new byte[960]; for (int i = 0; i < 480; i++) { b[2 * i] = (byte) value; b[2 * i + 1] = (byte) (value >> 8); } return b; }

    void startReady() throws Exception {
        engine.start("button", null, null);
        open();
        text("{\"type\":\"accepted\"}");
        text("{\"type\":\"ready\"}");
        text("{\"type\":\"call\",\"id\":\"c-1\",\"resumed\":false}");
    }

    @Test public void wakeCallSendsHeadersHelloCallStartAndPreroll() throws Exception {
        short[] preroll = new short[32000 + 100]; // 2 s plus a partial frame that is dropped
        engine.start("wake", preroll, null);
        assertEquals(1, sockets.size());
        FakeSocket s = sock();
        assertEquals(cfg.url, s.url);
        assertEquals("Bearer test-token", s.headers.get("Authorization"));
        assertEquals("clock-test", s.headers.get("X-Agent-Device"));
        assertEquals("helios-agent/0.21.50", s.headers.get("X-Agent-Firmware"));
        assertTrue(audio.opened);
        engine.onMic(frame(7)); // live audio before the socket opens queues behind the pre-roll
        assertTrue(s.texts.isEmpty());
        open();
        JSONObject hello = s.json(0);
        assertEquals("hello", hello.getString("type"));
        assertEquals("helios-agent/0.21.50", hello.getString("fw"));
        String caps = hello.getJSONArray("caps").toString();
        for (String c : new String[]{"agent", "resume", "session", "pose", "opening"}) assertTrue(caps, caps.contains("\"" + c + "\""));
        assertFalse(caps, caps.contains("transcript")); // no captions on the clock yet
        JSONObject start = s.json(1);
        assertEquals("call_start", start.getString("type"));
        assertEquals("wake", start.getString("trigger"));
        assertEquals("hey_computer", start.getString("wake_word"));
        assertEquals(2000, start.getInt("preroll_ms"));
        assertFalse(start.has("opening"));
        assertFalse(start.has("resume"));
        assertEquals(101, s.binaries.size()); // 100 pre-roll frames + 1 live
        for (byte[] b : s.binaries) assertEquals(640, b.length);
        assertEquals(7, s.binaries.get(100)[0]);
        engine.onMic(frame(1)); // CONNECTING after call_start: live audio streams at once
        assertEquals(102, s.binaries.size());
        assertEquals(java.util.Collections.singletonList("state:connecting"), rec.events);
    }

    @Test public void goodnightOpeningAndButtonTrigger() throws Exception {
        engine.start("button", null, "goodnight");
        open();
        JSONObject start = sock().last("call_start");
        assertEquals("button", start.getString("trigger"));
        assertEquals("goodnight", start.getString("opening"));
        assertEquals(0, start.getInt("preroll_ms"));
        assertFalse(start.has("wake_word"));
    }

    @Test public void readyMovesToCallAndForwardsStatePoseAgentTranscript() throws Exception {
        startReady();
        assertTrue(engine.isActive());
        text("{\"type\":\"state\",\"value\":\"agent_speaking\"}");
        text("{\"type\":\"state\",\"value\":\"thinking\"}");
        text("{\"type\":\"pose\",\"id\":\"laugh\",\"text\":\"Ha, fair.\"}");
        text("{\"type\":\"agent\",\"state\":\"tool\",\"tool\":\"homeassistant\"}");
        text("{\"type\":\"transcript\",\"role\":\"agent\",\"text\":\"Hi\"}");
        text("{\"type\":\"something_new\"}");
        text("not json");
        assertEquals(java.util.Arrays.asList("state:connecting", "state:ready", "state:listening", "call:c-1:false",
                "state:agent_speaking", "state:thinking", "pose:laugh:Ha, fair.", "agent:tool:homeassistant", "transcript:agent:Hi"), rec.events);
        engine.onMic(frame(3));
        assertEquals(1, sock().binaries.size());
    }

    @Test public void readyTimeoutFallsBackAndHangsUp() throws Exception {
        engine.start("wake", null, null);
        open();
        advance(1490);
        assertTrue(engine.isActive());
        advance(20);
        assertFalse(engine.isActive());
        assertEquals("ready_timeout", rec.fallback);
        assertEquals("fallback", rec.ended);
        assertEquals("error", sock().last("hangup").getString("reason")); // protocol reasons only
        assertTrue(sock().closed);
        assertTrue(audio.closed);
        int i = rec.events.indexOf("fallback:ready_timeout");
        assertEquals("ended:fallback", rec.events.get(i + 1)); // onFallback precedes onEnded
    }

    @Test public void acceptedExtendsReadyWindow() throws Exception {
        engine.start("wake", null, null);
        open();
        advance(1000);
        text("{\"type\":\"accepted\"}");
        advance(1000);
        assertTrue(engine.isActive());
        text("{\"type\":\"ready\"}");
        advance(5000);
        assertTrue(engine.isActive());
    }

    @Test public void socketConnectTimeoutFallsBack() {
        engine.start("button", null, null);
        advance(cfg.connectTimeoutMs + 10);
        assertEquals("connect_timeout", rec.fallback);
        assertEquals(1, rec.endedCount);
    }

    @Test public void socketLossBeforeReadyFallsBack() {
        engine.start("button", null, null);
        open();
        closeSocket("closed 1006");
        assertEquals("socket: closed 1006", rec.fallback);
        assertFalse(engine.isActive());
    }

    @Test public void bridgeRefusalBeforeReadyFallsBackButWakeRejectedDoesNot() {
        engine.start("button", null, null);
        open();
        text("{\"type\":\"hangup\",\"reason\":\"error\"}");
        assertEquals("bridge: error", rec.fallback);

        rec = new Rec(); sockets.clear(); engine = newEngine();
        engine.start("wake", new short[32000], null);
        open();
        text("{\"type\":\"hangup\",\"reason\":\"wake_rejected\"}");
        assertNull(rec.fallback);
        assertEquals("wake_rejected", rec.ended);
    }

    @Test public void notConfiguredFallsBackWithoutDialing() {
        cfg.token = "";
        engine.start("wake", null, null);
        assertTrue(sockets.isEmpty());
        assertFalse(audio.opened);
        assertEquals("not_configured", rec.fallback);
    }

    @Test public void audioUnavailableEndsWithoutFallback() {
        audio.openResult = false;
        engine.start("button", null, null);
        assertTrue(sockets.isEmpty());
        assertNull(rec.fallback);
        assertEquals("audio_unavailable", rec.ended);
    }

    @Test public void downlinkIsBufferedPlayedDrainedWithLevels() throws Exception {
        startReady();
        engine.onBinary(engine.generation(), down(4000));
        engine.onBinary(engine.generation(), down(4000));
        engine.tick();
        assertFalse(audio.playing); // under START_FRAMES and START_DELAY_MS
        engine.onBinary(engine.generation(), down(4000));
        engine.onBinary(engine.generation(), down(0));
        engine.tick();
        assertTrue(audio.playing);
        assertEquals(4 * 960, audio.writtenBytes);
        assertTrue(rec.levels.get(rec.levels.size() - 1) > 0.5f); // 4000/32768 ≈ -18 dBFS
        audio.played = 3 * 480 + 10; // into the silent frame
        engine.tick();
        assertEquals(0f, rec.levels.get(rec.levels.size() - 1), 0f);
        assertNull(sock().last("drained"));
        audio.played = 4 * 480;
        engine.tick();
        assertNotNull(sock().last("drained"));
        assertTrue(audio.flushes >= 1);
    }

    @Test public void partialWritesResumeAtOffset() throws Exception {
        startReady();
        audio.capacity = 500;
        for (int i = 0; i < 4; i++) engine.onBinary(engine.generation(), down(100));
        engine.tick();
        engine.tick();
        audio.capacity = Integer.MAX_VALUE;
        engine.tick();
        assertEquals(4 * 960, audio.writtenBytes);
    }

    @Test public void clearFlushesPlayback() throws Exception {
        startReady();
        for (int i = 0; i < 6; i++) engine.onBinary(engine.generation(), down(5000));
        engine.tick();
        long flushes = audio.flushes;
        text("{\"type\":\"clear\"}");
        assertEquals(flushes + 1, audio.flushes);
        assertFalse(audio.playing);
        assertEquals(0f, rec.levels.get(rec.levels.size() - 1), 0f);
        engine.tick();
        assertNull(sock().last("drained"));
    }

    @Test public void bridgeHangupDrainsThenEnds() throws Exception {
        startReady();
        for (int i = 0; i < 4; i++) engine.onBinary(engine.generation(), down(3000));
        text("{\"type\":\"hangup\",\"reason\":\"signoff\"}");
        assertTrue(rec.events.contains("state:ending"));
        int up = sock().binaries.size();
        engine.onMic(frame(9));
        assertEquals(up, sock().binaries.size()); // the uplink stops in ENDING
        closeSocket("closed 1000"); // bridge closes; we keep draining
        engine.tick();
        assertTrue(engine.isActive());
        audio.played = 4 * 480;
        engine.tick();
        assertEquals("signoff", rec.ended);
        assertNull(rec.fallback);
    }

    @Test public void bridgeHangupWithNothingBufferedEndsAfterGrace() throws Exception {
        startReady();
        text("{\"type\":\"hangup\",\"reason\":\"silence\"}");
        advance(AgentCallEngine.HANGUP_GRACE_MS - 20);
        assertTrue(engine.isActive());
        advance(30);
        assertEquals("silence", rec.ended);
    }

    @Test public void userHangupSendsHangupAndEndsAtOnce() throws Exception {
        startReady();
        engine.hangup("button");
        assertEquals("button", sock().last("hangup").getString("reason"));
        assertTrue(sock().closed);
        assertTrue(audio.closed);
        assertEquals("button", rec.ended);
        engine.hangup("button");
        assertEquals(1, rec.endedCount);
    }

    @Test public void pingEveryTwentySeconds() throws Exception {
        startReady();
        advance(19_990);
        assertNull(sock().last("ping"));
        advance(20);
        assertNotNull(sock().last("ping"));
        int pings = 0; for (String t : sock().types()) if (t.equals("ping")) pings++;
        advance(20_000);
        int after = 0; for (String t : sock().types()) if (t.equals("ping")) after++;
        assertEquals(pings + 1, after);
    }

    @Test public void socketDropAfterReadyResumesWithCallId() throws Exception {
        startReady();
        engine.onBinary(engine.generation(), down(3000));
        FakeSocket first = sock();
        int oldGen = engine.generation();
        closeSocket("closed 1006");
        assertTrue(engine.isActive());
        assertEquals("state:connecting", rec.events.get(rec.events.size() - 1));
        engine.onMic(frame(2)); // dropped while reconnecting
        engine.onText(oldGen, "{\"type\":\"hangup\",\"reason\":\"signoff\"}"); // stale socket: ignored
        assertTrue(engine.isActive());
        advance(240);
        assertEquals(1, sockets.size());
        advance(20);
        assertEquals(2, sockets.size());
        open();
        JSONObject start = sock().last("call_start");
        assertEquals("c-1", start.getString("resume"));
        assertEquals("button", start.getString("trigger"));
        assertEquals(0, start.getInt("preroll_ms"));
        assertEquals(0, sock().binaries.size());
        text("{\"type\":\"accepted\"}");
        text("{\"type\":\"ready\"}");
        assertEquals("state:listening", rec.events.get(rec.events.size() - 1));
        assertEquals(1, engine.reconnects);
        engine.onMic(frame(2));
        assertEquals(1, sock().binaries.size());
        assertNotSame(first, sock());
    }

    @Test public void resumeWindowExpiryEndsTheCall() throws Exception {
        startReady();
        closeSocket("closed 1006");
        for (int i = 0; i < 400 && engine.isActive(); i++) {
            advance(500);
            if (sock().open && !sock().closed && sockets.size() > 1) closeSocket("refused"); // every attempt fails
        }
        assertEquals("connection_lost", rec.ended);
        assertTrue(now - 1_000 >= cfg.resumeWindowMs);
        assertNull(rec.fallback);
    }

    @Test public void recoverableBridgeHangupReconnects() throws Exception {
        startReady();
        engine.onBinary(engine.generation(), down(100)); // the assistant has spoken on this link
        text("{\"type\":\"hangup\",\"reason\":\"error\"}");
        assertTrue(engine.isActive());
        assertTrue(sockets.get(0).closed);
        advance(300);
        assertEquals(2, sockets.size());
    }

    @Test public void echoGuardAttenuatesUplinkWhileAgentPlays() throws Exception {
        cfg.echoGuardDb = 20f;
        startReady();
        engine.onMic(frame(1000));
        assertEquals(1000, le(sock().binaries.get(0)));
        for (int i = 0; i < 4; i++) engine.onBinary(engine.generation(), down(3000));
        engine.tick();
        engine.onMic(frame(1000));
        assertEquals(100, le(sock().binaries.get(1)));
        audio.played = 4 * 480;
        engine.tick(); // drained
        advance(cfg.echoGuardTailMs + 10);
        engine.onMic(frame(1000));
        assertEquals(1000, le(sock().binaries.get(sock().binaries.size() - 1)));
    }

    @Test public void echoGuardOffByDefault() throws Exception {
        startReady();
        for (int i = 0; i < 4; i++) engine.onBinary(engine.generation(), down(3000));
        engine.tick();
        engine.onMic(frame(1000));
        assertEquals(1000, le(sock().binaries.get(0)));
    }

    @Test public void audioFailureMidCallEndsWithError() throws Exception {
        startReady();
        engine.onAudioFailed("mic read -3");
        assertEquals("error", rec.ended);
        assertEquals("error", sock().last("hangup").getString("reason"));
        assertNull(rec.fallback);
    }

    @Test public void startIsSingleUse() {
        engine.start("button", null, null);
        engine.start("button", null, null);
        assertEquals(1, sockets.size());
    }

    @Test public void levelMapping() {
        assertEquals(0f, Pcm.level(0), 0f);
        assertEquals(1f, Pcm.level(32767), 0f);
        assertEquals(0f, Pcm.level(10), 0f);
        assertEquals(0.1f, Pcm.dbToGain(20f), 1e-6f);
    }

    @Test public void configJsonRoundTripAndMaskedToString() throws Exception {
        cfg.echoGuardDb = 12f;
        AgentCallConfig back = AgentCallConfig.fromJson(new JSONObject(cfg.toJson().toString()));
        assertEquals(cfg.token, back.token);
        assertEquals("clock-test", back.deviceName);
        assertEquals(12f, back.echoGuardDb, 0f);
        assertFalse(back.toString().contains("test-token"));
        assertFalse(new AgentCallConfig().usable());
        assertTrue(back.usable());
    }

    @Test public void bridgeErrorBeforeAnyAudioFallsBackInsteadOfResuming() throws Exception {
        startReady(); // the bridge readies before its voice backend is up
        advance(8_000);
        text("{\"type\":\"hangup\",\"reason\":\"error\"}");
        assertFalse(engine.isActive());
        assertEquals("bridge: error before audio", rec.fallback);
        assertEquals("fallback", rec.ended);
        assertEquals(1, sockets.size());
    }

    /** The review's loop: every resume readies, then errors with no audio. It must end, not run forever. */
    @Test public void resumesThatNeverCarryAudioEnd() throws Exception {
        startReady();
        engine.onBinary(engine.generation(), down(100)); // a real call first, so the first error resumes
        for (int cycle = 0; cycle < 40 && engine.isActive(); cycle++) {
            advance(8_000);
            text("{\"type\":\"hangup\",\"reason\":\"error\"}");
            advance(2_000);
            if (!engine.isActive()) break;
            open();
            text("{\"type\":\"accepted\"}");
            text("{\"type\":\"ready\"}");
        }
        assertFalse(engine.isActive());
        assertEquals("error", rec.ended);
        assertNull(rec.fallback);
        assertTrue("sockets=" + sockets.size(), sockets.size() <= 1 + AgentCallEngine.MAX_EMPTY_RESUMES);
        assertTrue(now - 1_000 < 60_000);
    }

    @Test public void resumeWindowOnlyRestartsAfterAudio() throws Exception {
        startReady();
        engine.onBinary(engine.generation(), down(100));
        closeSocket("closed 1006");
        long firstDrop = now;
        advance(300);
        open();
        text("{\"type\":\"ready\"}"); // resumed, but nothing is said
        advance(cfg.resumeWindowMs - 2_000);
        closeSocket("closed 1006"); // drops again: the window still counts from the first drop
        for (int i = 0; i < 100 && engine.isActive(); i++) advance(100);
        assertEquals("connection_lost", rec.ended);
        assertTrue(now - firstDrop < cfg.resumeWindowMs + 1_000);
    }

    @Test public void drainedWhenTheHeadStallsJustShortOfTheEnd() throws Exception {
        startReady();
        for (int i = 0; i < 4; i++) engine.onBinary(engine.generation(), down(3000));
        engine.tick();
        assertTrue(audio.playing);
        audio.played = 4 * 480 - 400; // the mixer keeps the last partial period
        advance(100);
        assertNull(sock().last("drained"));
        advance(100);
        assertNotNull(sock().last("drained"));
    }

    @Test public void noEarlyDrainWhileTheTrackHasNotStarted() throws Exception {
        startReady();
        for (int i = 0; i < 4; i++) engine.onBinary(engine.generation(), down(3000));
        engine.tick();
        advance(300); // head still 0 and far from the end (1920 samples written)
        assertNull(sock().last("drained"));
        audio.played = 1_000; // it started, then stopped 920 samples short (under the slack): drained after the stall
        advance(100);
        assertNull(sock().last("drained"));
        advance(100);
        assertNotNull(sock().last("drained"));
    }

    @Test public void outputLevelIsThrottled() throws Exception {
        startReady();
        for (int i = 0; i < 100; i++) engine.onBinary(engine.generation(), down(i % 2 == 0 ? 1000 : 12000));
        engine.tick();
        int before = rec.levels.size();
        for (int i = 0; i < 100; i++) { audio.played += 48; now += 10; engine.tick(); } // 1 s of ticks
        int posted = rec.levels.size() - before;
        assertTrue("posted=" + posted, posted <= 31);
    }

    @Test public void poseCaptionComesFromBlock() throws Exception {
        startReady();
        text("{\"type\":\"pose\",\"id\":\"laugh\",\"block\":\"Ha.\"}");
        assertTrue(rec.events.toString(), rec.events.contains("pose:laugh:Ha."));
    }

    @Test public void bridgeWithoutOpeningCapIsReported() throws Exception {
        final List<String> notices = new ArrayList<>();
        Rec r = new Rec() { @Override public void onNotice(String t) { notices.add(t); } };
        rec = r;
        engine = newEngine();
        engine.start("button", null, "goodnight");
        open();
        text("{\"type\":\"hello\",\"caps\":[\"agent\",\"resume\"]}");
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).contains("goodnight"));
    }

    @Test public void wakeCallTakesFocusOnlyOnceAccepted() throws Exception {
        engine.start("wake", new short[3200], null);
        open();
        assertEquals(0, audio.commits);
        text("{\"type\":\"accepted\"}");
        assertEquals(1, audio.commits);
        text("{\"type\":\"ready\"}");
        assertEquals(1, audio.commits);
    }

    @Test public void rejectedWakeNeverTakesFocusButButtonCallsDoAtOnce() throws Exception {
        engine.start("wake", new short[3200], null);
        open();
        text("{\"type\":\"hangup\",\"reason\":\"wake_rejected\"}");
        assertEquals("wake_rejected", rec.ended);
        assertEquals(0, audio.commits);
        audio = new FakeAudio();
        engine = newEngine();
        engine.start("button", null, null);
        assertEquals(1, audio.commits);
    }

    @Test public void deviceHangupReasonsFollowTheSpec() {
        assertEquals("button", AgentCallEngine.specReason("pause"));
        assertEquals("button", AgentCallEngine.specReason("release"));
        assertEquals("button", AgentCallEngine.specReason(null));
        assertEquals("error", AgentCallEngine.specReason("connect_timeout"));
        assertEquals("mute", AgentCallEngine.specReason("mute"));
    }

    @Test public void oldSavedConfigDropsTheBakedInVoiceCommunicationDefault() throws Exception {
        JSONObject old = cfg.toJson();
        old.remove("config_version");
        old.put("mic_source", "voice_communication");
        assertEquals("voice_recognition", AgentCallConfig.fromJson(old).micSource);
        JSONObject chosen = cfg.toJson().put("mic_source", "voice_communication");
        assertEquals("voice_communication", AgentCallConfig.fromJson(chosen).micSource);
        assertEquals("voice_recognition", new AgentCallConfig().micSource);
    }

    static int le(byte[] b) { return (short) ((b[0] & 0xff) | (b[1] << 8)); }
}
