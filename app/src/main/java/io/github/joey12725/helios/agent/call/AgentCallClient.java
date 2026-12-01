package io.github.joey12725.helios.agent.call;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Agent Call client for the clock: a full-duplex voice call with your agent over the bridge's WebSocket
 * (the provisioned {@link AgentCallConfig#url}; protocol in docs/call-protocol.md).
 *
 * Usage: create once, {@link #start} per call, {@link #hangup} to end, {@link #release} on destroy. All methods may be
 * called from any thread. Every {@link Listener} callback runs on the main thread; for each start() the last callback is
 * exactly one {@link Listener#onEnded}, preceded by {@link Listener#onFallback} when the bridge failed before `ready`
 * (the caller should then run HA Assist). The microphone is already released when those two arrive.
 *
 * Microphone sharing: Helios's wake-word listener holds its own AudioRecord. Pass a {@link MicArbiter} so the call can
 * stop it before capture starts and restart it afterwards (both run on the main thread).
 */
public final class AgentCallClient {
    public interface Listener {
        /** connecting | ready | listening | agent_speaking | thinking | ending ("connecting" again while resuming). */
        void onState(String s);
        void onPose(String poseId, String text);
        void onAgent(String state, String tool);
        /** 0..1 talk level of the audio being heard right now, about every 20 ms while the assistant's audio plays, then one 0. */
        void onOutputLevel(float rms0to1);
        void onEnded(String reason);
        /** The bridge failed before `ready`: serve the request through HA Assist instead. */
        void onFallback(String why);
    }

    /** Hands the microphone over between the wake-word listener and a call. Both methods run on the main thread. */
    public interface MicArbiter {
        /**
         * Stop the wake listener and wait (briefly) until its AudioRecord is released. Returns the 16 kHz mono audio it
         * kept recording after a detection (sent as the first live frames of a wake call), or null.
         */
        short[] acquire();
        /** The call no longer needs the microphone: restart the wake listener. */
        void release();
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "agent-call");
        t.setPriority(Thread.MAX_PRIORITY - 1);
        return t;
    });
    private volatile AgentCallConfig cfg;
    private volatile MicArbiter arbiter;
    private volatile AgentCallEngine engine;
    private ScheduledFuture<?> ticker;
    private volatile boolean released, muted;
    private final CallSocket.Factory sockets = new JavaWebSocketFactory();

    public AgentCallClient(Context ctx, AgentCallConfig cfg, Listener l) {
        this.context = ctx.getApplicationContext();
        this.cfg = cfg;
        this.listener = l;
    }

    public void setMicArbiter(MicArbiter a) { arbiter = a; }

    /** Applies to the next call (a JSON pushed from HA, for example). */
    public void setConfig(AgentCallConfig c) { cfg = c; }

    /** trigger: wake | button | service. preroll16k: the wake word's 16 kHz pre-roll, or null. opening: null or "goodnight". */
    public void start(final String trigger, final short[] preroll16k, final String opening) {
        if (released) return;
        exec.execute(() -> {
            if (engine != null && engine.isActive()) return;
            muted = false;
            final AndroidCallAudio audio = new AndroidCallAudio(context, cfg, arbiter, main);
            final AgentCallEngine[] holder = new AgentCallEngine[1];
            CallAudio.Sink sink = new CallAudio.Sink() {
                @Override public void onMic(short[] frame) {
                    if (muted) java.util.Arrays.fill(frame, (short) 0); // keep the uplink's timing; send silence
                    post(() -> { if (engine == holder[0]) holder[0].onMic(frame); });
                }
                @Override public void onAudioFailed(String reason) { post(() -> { if (engine == holder[0]) holder[0].onAudioFailed(reason); }); }
            };
            AgentCallEngine e = new AgentCallEngine(cfg, sockets, audio, SystemClock::elapsedRealtime, new MainListener(), sink);
            holder[0] = e;
            e.setPoster(r -> post(() -> { if (engine == holder[0]) r.run(); }));
            engine = e;
            e.start(trigger, preroll16k, opening);
            if (e.isActive()) startTicker();
        });
    }

    public void hangup(final String reason) {
        exec.execute(() -> { AgentCallEngine e = engine; if (e != null) e.hangup(reason == null ? "button" : reason); stopTickerIfIdle(); });
    }

    /** Mute the microphone for the current call: frames keep flowing (the bridge's timing stays intact) as silence. */
    public void setMuted(boolean on) { muted = on; }

    public boolean isMuted() { return muted; }

    public boolean isActive() { AgentCallEngine e = engine; return e != null && e.isActive(); }

    public void release() {
        if (released) return;
        released = true;
        exec.execute(() -> { AgentCallEngine e = engine; if (e != null) e.hangup("release"); stopTickerIfIdle(); });
        exec.shutdown();
    }

    private void post(Runnable r) {
        try { exec.execute(r); } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    private void startTicker() {
        if (ticker != null) ticker.cancel(false);
        ticker = exec.scheduleAtFixedRate(() -> {
            AgentCallEngine e = engine;
            if (e != null) e.tick();
            stopTickerIfIdle();
        }, 10, 10, TimeUnit.MILLISECONDS);
    }

    private void stopTickerIfIdle() {
        AgentCallEngine e = engine;
        if ((e == null || !e.isActive()) && ticker != null) { ticker.cancel(false); ticker = null; }
    }

    /** Moves engine callbacks to the main thread. */
    private final class MainListener implements Listener, AgentCallEngine.Extras {
        @Override public void onState(String s) { main.post(() -> listener.onState(s)); }
        @Override public void onPose(String poseId, String text) { main.post(() -> listener.onPose(poseId, text)); }
        @Override public void onAgent(String state, String tool) { main.post(() -> listener.onAgent(state, tool)); }
        @Override public void onOutputLevel(float v) { main.post(() -> listener.onOutputLevel(v)); }
        @Override public void onEnded(String reason) { main.post(() -> listener.onEnded(reason)); }
        @Override public void onFallback(String why) { main.post(() -> listener.onFallback(why)); }
        @Override public void onTranscript(String role, String text, boolean isFinal) {
            if (listener instanceof AgentCallEngine.Extras) main.post(() -> ((AgentCallEngine.Extras) listener).onTranscript(role, text, isFinal));
        }
        @Override public void onCallId(String id, boolean resumed) {
            if (listener instanceof AgentCallEngine.Extras) main.post(() -> ((AgentCallEngine.Extras) listener).onCallId(id, resumed));
        }
    }
}
