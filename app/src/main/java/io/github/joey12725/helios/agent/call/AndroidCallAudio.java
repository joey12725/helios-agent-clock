package io.github.joey12725.helios.agent.call;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import pl.mateusz.helios.AdaptiveDecimator;

/**
 * Android side of a call .
 *
 * Playback: AudioTrack 24 kHz mono s16, USAGE_VOICE_COMMUNICATION (config: "media"), stream mode, non-blocking writes.
 * Capture: AudioRecord 16 kHz mono, VOICE_RECOGNITION by default (config mic_source "voice_communication" opts into
 * the platform AEC chain): the MT8167 HAL can deliver ~6x the requested rate while the factory Google shells hold the
 * microphone, and upstream found VOICE_COMMUNICATION makes that flood jitter (86-95 k/s), which
 * breaks the AdaptiveDecimator's factor calibration. The explicit AcousticEchoCanceler / NoiseSuppressor effects are
 * attached when the device offers them (AGC is turned off so it doesn't pump the echo guard).
 * Wake handover: the arbiter's acquire() returns the audio the wake listener kept recording after the detection; it is
 * sent as the first live frames, so the words right after the wake word are not lost while this recorder opens.
 * Focus: AUDIOFOCUS_GAIN_TRANSIENT and the optional MODE_IN_COMMUNICATION are taken at {@link #commit()} (the bridge
 * accepted the call), so a rejected false wake never pauses the music; both are restored at close.
 */
final class AndroidCallAudio implements CallAudio {
    private static final String TAG = "AgentCall";
    private static final int FRAME = AgentCallEngine.UP_FRAME_SAMPLES;
    /** The wake listener polls every 5 ms and releases its recorder in a finally block; give it this long. */
    private static final long MIC_HANDOVER_MS = 1500;

    private final Context context;
    private final AgentCallConfig cfg;
    private final AgentCallClient.MicArbiter arbiter;
    private final Handler main;
    private final AudioManager manager;
    private AudioTrack track;
    private AudioFocusRequest focus;
    private AudioAttributes attrs;
    private int previousMode = AudioManager.MODE_NORMAL;
    private boolean modeChanged;
    private long lastHead, wraps;
    private Thread captureThread;
    private volatile boolean capturing;
    private boolean closed;

    AndroidCallAudio(Context context, AgentCallConfig cfg, AgentCallClient.MicArbiter arbiter, Handler main) {
        this.context = context;
        this.cfg = cfg;
        this.arbiter = arbiter;
        this.main = main;
        this.manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    @Override public boolean open(Sink sink) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        boolean voice = !"media".equals(cfg.playbackUsage);
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(voice ? AudioAttributes.USAGE_VOICE_COMMUNICATION : AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        this.attrs = attrs;
        try {
            int min = AudioTrack.getMinBufferSize(AgentCallEngine.SPK_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder().setAudioAttributes(attrs)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(AgentCallEngine.SPK_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(960 * 8, min))
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) { close(); return false; }
        } catch (Exception e) {
            Log.w(TAG, "AudioTrack failed: " + e);
            close();
            return false;
        }
        final CountDownLatch handedOver = new CountDownLatch(1);
        final short[][] tail = new short[1][];
        final AgentCallClient.MicArbiter a = arbiter;
        if (a != null) main.post(() -> { try { tail[0] = a.acquire(); } finally { handedOver.countDown(); } });
        else handedOver.countDown();
        capturing = true;
        captureThread = new Thread(() -> capture(sink, handedOver, tail), "agent-call-mic");
        captureThread.setPriority(Thread.MAX_PRIORITY);
        captureThread.start();
        return true;
    }

    private void capture(Sink sink, CountDownLatch handedOver, short[][] tail) {
        AudioRecord rec = null;
        AcousticEchoCanceler aec = null;
        NoiseSuppressor ns = null;
        AutomaticGainControl agc = null;
        try {
            try { handedOver.await(1, TimeUnit.SECONDS); } catch (InterruptedException e) { return; }
            short[] frame = new short[FRAME];
            int filled = 0;
            short[] handed = tail[0]; // read after the latch: the main thread wrote it before counting down
            if (handed != null) { // the wake listener's post-detection audio goes out first, as live frames
                for (int i = 0; i < handed.length && capturing; ) {
                    int m = Math.min(FRAME - filled, handed.length - i);
                    System.arraycopy(handed, i, frame, filled, m);
                    filled += m;
                    i += m;
                    if (filled == FRAME) { sink.onMic(frame.clone()); filled = 0; }
                }
                Log.i(TAG, "wake handover: " + handed.length / 16 + " ms after the detection");
            }
            int source = "voice_recognition".equals(cfg.micSource) ? MediaRecorder.AudioSource.VOICE_RECOGNITION
                    : MediaRecorder.AudioSource.VOICE_COMMUNICATION;
            int min = AudioRecord.getMinBufferSize(AgentCallEngine.MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) { sink.onAudioFailed("mic format"); return; }
            if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                sink.onAudioFailed("mic permission"); return;
            }
            long until = SystemClock.elapsedRealtime() + MIC_HANDOVER_MS;
            while (capturing) { // the wake listener may still be letting go of the microphone
                rec = new AudioRecord(source, AgentCallEngine.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 4, 8192));
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording();
                    if (rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) break;
                }
                rec.release();
                rec = null;
                if (SystemClock.elapsedRealtime() >= until) { sink.onAudioFailed("mic unavailable"); return; }
                SystemClock.sleep(50);
            }
            if (rec == null) return;
            int session = rec.getAudioSessionId();
            if (AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(session); if (aec != null) aec.setEnabled(true); }
            if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(session); if (ns != null) ns.setEnabled(true); }
            if (AutomaticGainControl.isAvailable()) { agc = AutomaticGainControl.create(session); if (agc != null) agc.setEnabled(false); }
            Log.i(TAG, "capture source=" + source + " aec=" + (aec != null) + " ns=" + (ns != null) + " session=" + session);
            AdaptiveDecimator decimator = new AdaptiveDecimator(AgentCallEngine.MIC_RATE, 750);
            short[] raw = new short[1920];
            int lastFactor = 1;
            while (capturing) {
                int n = rec.read(raw, 0, raw.length, AudioRecord.READ_NON_BLOCKING);
                if (n < 0) { sink.onAudioFailed("mic read " + n); return; }
                if (n > 0) decimator.push(raw, n, SystemClock.elapsedRealtime());
                if (decimator.factor() != lastFactor) {
                    Log.i(TAG, "decimation " + lastFactor + "->" + decimator.factor() + " rate=" + Math.round(decimator.measuredRate()));
                    lastFactor = decimator.factor();
                }
                int m;
                boolean emitted = false;
                while ((m = decimator.poll(frame, filled, FRAME - filled)) > 0) {
                    filled += m;
                    if (filled == FRAME) {
                        sink.onMic(frame.clone());
                        filled = 0;
                        emitted = true;
                    }
                }
                if (!emitted && n == 0) SystemClock.sleep(5);
            }
        } catch (Exception e) {
            if (capturing) sink.onAudioFailed("mic " + e.getClass().getSimpleName());
        } finally {
            if (aec != null) aec.release();
            if (ns != null) ns.release();
            if (agc != null) agc.release();
            if (rec != null) { try { rec.stop(); } catch (Exception ignored) {} rec.release(); }
        }
    }

    @Override public void commit() {
        if (closed || focus != null || attrs == null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(change -> { /* the clock is the call: keep going */ }, main).build();
        manager.requestAudioFocus(focus); // not fatal if denied (Sendspin keeps playing, merely un-ducked)
        if (cfg.communicationMode && !modeChanged) {
            try {
                previousMode = manager.getMode();
                manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                manager.setSpeakerphoneOn(true);
                modeChanged = true;
            } catch (Exception e) {
                Log.w(TAG, "communication mode unavailable: " + e);
            }
        }
    }

    @Override public int write(byte[] pcm, int offset, int length) {
        AudioTrack t = track;
        return t == null ? -1 : t.write(pcm, offset, length, AudioTrack.WRITE_NON_BLOCKING);
    }

    @Override public void play() { AudioTrack t = track; if (t != null) t.play(); }

    @Override public void flush() {
        AudioTrack t = track;
        if (t != null) { try { t.pause(); t.flush(); } catch (Exception ignored) {} }
        lastHead = 0;
        wraps = 0;
    }

    @Override public long playedSamples() {
        AudioTrack t = track;
        long head = (t == null ? 0 : t.getPlaybackHeadPosition()) & 0xffffffffL;
        if (head < lastHead) wraps += 1L << 32;
        lastHead = head;
        return wraps + head;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        capturing = false;
        Thread t = captureThread;
        if (t != null) { try { t.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }
        AudioTrack tr = track;
        track = null;
        if (tr != null) { try { tr.pause(); tr.flush(); } catch (Exception ignored) {} tr.release(); }
        if (modeChanged) {
            try { manager.setSpeakerphoneOn(false); manager.setMode(previousMode); } catch (Exception ignored) {}
            modeChanged = false;
        }
        if (focus != null) { try { manager.abandonAudioFocusRequest(focus); } catch (Exception ignored) {} focus = null; }
        final AgentCallClient.MicArbiter a = arbiter;
        if (a != null && captureThread != null) main.post(a::release);
    }
}
