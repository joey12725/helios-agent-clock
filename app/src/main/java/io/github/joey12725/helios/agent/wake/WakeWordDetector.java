package io.github.joey12725.helios.agent.wake;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.homeassistant.companion.android.microwakeword.MicroWakeWord;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import org.json.JSONObject;
import pl.mateusz.helios.AdaptiveDecimator;

/**
 * On-device wake-word detector: the HA companion microWakeWord engine (libmicrowakeword.so, same JNI as upstream
 * WakeWordListener) running a microWakeWord v2 model, plus a 2.0 s 16 kHz preroll ring that is sent to the call bridge
 * (which may verify the wake word again). The bundled default is Okay Nabu (assets/wakeword/default.json); a model of
 * your own goes in the app's external files dir as wakeword/wakeword.json + its .tflite (see {@link Config#load}).
 *
 * <p>Lifecycle: the microphone is held while listening. A detection delivers {@link Listener#onWake} with the pre-roll
 * but keeps recording (up to {@link #TAIL_MAX_MS}) into a post-detection buffer, so the words right after the wake word
 * survive until the call opens its own AudioRecord: {@link #handOver(long)} stops the worker, waits for the mic to be
 * released and returns that audio. Call {@link #start()} again once the call or Assist session is over. A new worker
 * never opens the mic or the engine before the previous one has finished.
 *
 * <pre>
 * WakeWordDetector wake = new WakeWordDetector(ctx, WakeWordDetector.Config.load(ctx),
 *     preroll -> callClient.start("wake", preroll, null));
 * wake.start();   // onResume / after a call ends
 * wake.stop();    // onPause / before a button-started call opens the mic
 * </pre>
 *
 * Errors (mic busy, permission, engine) retry with backoff 2 s .. 30 s until {@link #stop()}.
 */
public final class WakeWordDetector {
    public static final int SAMPLE_RATE = 16000;

    public interface Listener {
        /** The wake word fired. preroll = the last {@link Config#prerollMs} of 16 kHz mono PCM16, oldest first, ending at the detection. The mic is already released. */
        void onWake(short[] preroll);
        /** The mic is open and the engine is fed (the engine itself ignores the first ~3 s: 100 slices of 30 ms). */
        default void onListening() {}
        /** A session failed; retrying=false only when stop() raced it. */
        default void onError(String error, boolean retrying) {}
        /** Every ~15 s while listening: rms/peak/frames/decimation, same fields as upstream "wake_level". Runs on the audio thread. */
        default void onDiagnostics(String line) {}
    }

    /** Engine parameters. Defaults = the bundled Okay Nabu model (upstream Helios's cutoff). */
    public static final class Config {
        public static final String DEFAULT_ASSET = "wakeword/okay_nabu.tflite";
        /** Folder under the app's external files dir that holds a user model (wakeword.json + the .tflite it names). */
        public static final String USER_DIR = "wakeword", USER_MANIFEST = "wakeword.json";
        public String modelAsset = DEFAULT_ASSET;
        /** Absolute path of a user model; when set it wins over {@link #modelAsset}. */
        public String modelFile;
        /** What the user says ("wake_word" in the manifest), shown in the setup dialog. */
        public String phrase = "Okay Nabu";
        /** Model id (the model file name without .tflite), sent to the bridge as call_start.wake_word. */
        public String id = "okay_nabu";
        /** Probability cutoff 0..1. The engine quantizes to (int)(cutoff*255) and fires when the window sum exceeds cutoff_u8*window. Lower it when the bridge re-verifies the wake word with the preroll. */
        public float cutoff = 0.85f;
        /** Sliding window size in model slices. */
        public int window = 5;
        /** Feature step in ms (microWakeWord feature_step_size). */
        public int featureStepMs = 10;
        public int prerollMs = 2000;
        /** Deliver Listener callbacks (except onDiagnostics) on the main looper; false = on the audio thread. */
        public boolean mainThreadCallbacks = true;

        public static Config defaults() { return new Config(); }

        /**
         * Accepts a microWakeWord manifest ({"model","micro":{probability_cutoff,sliding_window_size,feature_step_size}},
         * optionally overridden by a "helios_agent" block) or a flat object
         * {"model_asset","cutoff","window","feature_step_ms","preroll_ms"} (e.g. pushed from HA). Missing keys keep defaults.
         */
        public static Config fromJson(JSONObject o) {
            Config c = new Config();
            if (o == null) return c;
            String model = o.optString("model_asset", o.optString("model", ""));
            if (!model.isEmpty()) {
                c.modelAsset = model.contains("/") ? model : "wakeword/" + model;
                String base = model.substring(model.lastIndexOf('/') + 1);
                c.id = base.endsWith(".tflite") ? base.substring(0, base.length() - 7) : base;
            }
            String phrase = o.optString("wake_word", "").trim();
            if (!phrase.isEmpty()) c.phrase = phrase;
            JSONObject micro = o.optJSONObject("micro");
            if (micro != null) c.apply(micro);
            JSONObject clock = o.optJSONObject("helios_agent");
            if (clock != null) c.apply(clock);
            c.apply(o);
            return c;
        }

        /**
         * The user's model when {@code <external files dir>/wakeword/wakeword.json} exists and names a .tflite file in
         * the same folder, else the bundled {@code assets/wakeword/default.json}.
         */
        public static Config load(Context context) {
            java.io.File ext = context.getApplicationContext().getExternalFilesDir(null);
            java.io.File dir = ext == null ? null : new java.io.File(ext, USER_DIR);
            java.io.File manifest = dir == null ? null : new java.io.File(dir, USER_MANIFEST);
            if (manifest != null && manifest.isFile()) {
                try (InputStream in = new java.io.FileInputStream(manifest)) {
                    JSONObject o = new JSONObject(new String(readAll(in), "UTF-8"));
                    Config c = fromJson(o);
                    String name = o.optString("model", "");
                    if (name.matches("[A-Za-z0-9_.-]{1,64}\\.tflite") && new java.io.File(dir, name).isFile()) {
                        c.modelFile = new java.io.File(dir, name).getAbsolutePath();
                        return c;
                    }
                } catch (Exception ignored) {
                    // fall through to the bundled model
                }
            }
            return fromAsset(context, "wakeword/default.json");
        }

        /** fromJson on a JSON asset; falls back to defaults when the asset is missing or malformed. */
        public static Config fromAsset(Context context, String jsonAsset) {
            try (InputStream in = context.getAssets().open(jsonAsset)) {
                return fromJson(new JSONObject(new String(readAll(in), "UTF-8")));
            } catch (Exception e) {
                return defaults();
            }
        }

        private void apply(JSONObject o) {
            cutoff = (float) o.optDouble("probability_cutoff", o.optDouble("cutoff", cutoff));
            window = o.optInt("sliding_window_size", o.optInt("window", window));
            featureStepMs = o.optInt("feature_step_size", o.optInt("feature_step_ms", featureStepMs));
            prerollMs = o.optInt("preroll_ms", prerollMs);
        }

        /** Clamped copy so a bad pushed config cannot wedge the engine. */
        Config sane() {
            Config c = new Config();
            c.modelAsset = modelAsset == null || modelAsset.isEmpty() ? DEFAULT_ASSET : modelAsset;
            c.modelFile = modelFile;
            c.phrase = phrase;
            c.id = id;
            c.cutoff = Float.isNaN(cutoff) ? 0.85f : Math.max(0.05f, Math.min(0.99f, cutoff));
            c.window = Math.max(1, Math.min(50, window));
            c.featureStepMs = Math.max(5, Math.min(40, featureStepMs));
            c.prerollMs = Math.max(250, Math.min(10000, prerollMs));
            c.mainThreadCallbacks = mainThreadCallbacks;
            return c;
        }

        @Override public String toString() {
            return "model=" + (modelFile != null ? modelFile : modelAsset) + " cutoff=" + cutoff + " window=" + window + " step=" + featureStepMs + " preroll_ms=" + prerollMs;
        }
    }

    private static final int FRAME = 160; // 10 ms at 16 kHz, what upstream feeds nativeProcessAudio
    /** After a detection the mic is kept (recording into the tail) at most this long if nobody takes it over. */
    public static final int TAIL_MAX_MS = 3000;
    /** A new worker waits this long for the previous one to release the mic and its native engine. */
    private static final long PREVIOUS_WAIT_MS = 3000;
    private static final long BACKOFF_MIN_MS = 2000, BACKOFF_MAX_MS = 30000;
    private static volatile boolean libraryLoaded;

    private final Context context;
    private final Config config;
    private final Listener listener;
    private final PrerollRing preroll;
    /** Audio recorded after the last detection (oldest first), until handOver() or TAIL_MAX_MS. */
    private final PrerollRing tail = new PrerollRing(SAMPLE_RATE * TAIL_MAX_MS / 1000);
    /** The most recent worker, even after stop(): the next one waits for it to finish. */
    private Worker last;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ByteBuffer model; // strong ref: the native engine keeps the pointer
    private Worker worker;

    public WakeWordDetector(Context context, Config config, Listener listener) {
        this.context = context.getApplicationContext();
        this.config = (config == null ? Config.defaults() : config).sane();
        this.listener = listener;
        this.preroll = new PrerollRing(SAMPLE_RATE * this.config.prerollMs / 1000);
    }

    public Config config() { return config; }

    /** Starts listening on a background thread; no-op when already running. */
    public synchronized void start() {
        if (worker != null && !worker.stopped) return;
        tail.clear();
        worker = new Worker(last);
        last = worker;
        new Thread(worker, "hey-agent-wake").start();
    }

    /** Stops listening; returns at once; the audio thread releases the mic within ~10 ms. A detection that already fired is still delivered. */
    public synchronized void stop() {
        if (worker != null) { worker.stopped = true; worker = null; }
    }

    /** stop() and wait up to timeoutMs for the microphone to be released (e.g. before opening another AudioRecord). */
    public boolean stopAndWait(long timeoutMs) {
        Worker w;
        synchronized (this) { w = last; stop(); }
        if (w == null) return true;
        w.stopped = true; // also a worker that already detected and is only filling the tail
        try { return w.done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    /**
     * Takes the microphone over: stopAndWait(timeoutMs), then returns the audio recorded since the last detection
     * (16 kHz mono, oldest first; empty when there was no detection) and clears it.
     */
    public short[] handOver(long timeoutMs) {
        stopAndWait(timeoutMs);
        short[] t = tail.snapshot();
        tail.clear();
        return t;
    }

    /** Listening for the wake word (false once it fired, even while the mic is still held for the handover). */
    public synchronized boolean isRunning() { return worker != null && !worker.stopped && !worker.detected; }

    /** The last prerollMs of 16 kHz mono PCM16 fed to the model, oldest first (shorter right after start). */
    public short[] getPreroll() { return preroll.snapshot(); }

    private synchronized boolean isCurrent(Worker w) { return worker == w && !w.stopped; }

    private final class Worker implements Runnable {
        volatile boolean stopped, detected;
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        private Worker previous;

        Worker(Worker previous) { this.previous = previous; }

        @Override public void run() {
            long backoff = BACKOFF_MIN_MS;
            try {
                Worker p = previous;
                previous = null;
                if (p != null) { // never two AudioRecords or native engines at once (upstream serialised these too)
                    try { p.done.await(PREVIOUS_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
                    catch (InterruptedException e) { return; }
                }
                while (!stopped) {
                    try {
                        if (session(this)) {
                            synchronized (WakeWordDetector.this) { if (worker == this) worker = null; }
                            stopped = true;
                            return;
                        }
                        backoff = BACKOFF_MIN_MS;
                    } catch (Exception | LinkageError e) {
                        final String error = e.toString();
                        final boolean retrying = !stopped;
                        deliverIfCurrent(this, () -> listener.onError(error, retrying));
                        long until = SystemClock.elapsedRealtime() + backoff;
                        while (!stopped && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50);
                        backoff = Math.min(BACKOFF_MAX_MS, backoff * 2);
                    }
                }
            } finally {
                done.countDown();
            }
        }
    }

    /** One mic+engine session: true on detection, false when stopped. Mirrors upstream WakeWordListener.listen. */
    private boolean session(Worker w) throws Exception {
        AudioRecord recorder = null;
        long engine = 0;
        try {
            if (!libraryLoaded) { System.loadLibrary("microwakeword"); libraryLoaded = true; }
            if (model == null) model = loadModel(config);
            engine = MicroWakeWord.nativeCreate(model, SAMPLE_RATE, config.featureStepMs, config.cutoff, config.window);
            if (engine == 0) throw new IllegalStateException("Wake-word engine unavailable for " + config.modelAsset);
            if (w.stopped) return false;
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Microphone permission required");
            int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) throw new IllegalStateException("Microphone format unavailable");
            // VOICE_RECOGNITION, not VOICE_COMMUNICATION: see upstream WakeWordListener (6x sample flood, 2026-09-15).
            recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 4, 8192));
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Microphone unavailable");
            recorder.startRecording();
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("Microphone not recording");
            preroll.clear();
            deliverIfCurrent(w, listener::onListening);

            AdaptiveDecimator decimator = new AdaptiveDecimator(SAMPLE_RATE, 1500);
            short[] raw = new short[1280];
            short[] frame = new short[FRAME];
            int offset = 0;
            double energy = 0;
            long frames = 0, peak = 0, lastReport = SystemClock.elapsedRealtime();
            while (!w.stopped) {
                int n = recorder.read(raw, 0, raw.length, AudioRecord.READ_NON_BLOCKING);
                if (n < 0) throw new IllegalStateException("Microphone read failed: " + n);
                if (n > 0) decimator.push(raw, n, SystemClock.elapsedRealtime());
                int m;
                while (!w.stopped) {
                    while (offset < FRAME && (m = decimator.poll(frame, offset, FRAME - offset)) > 0) offset += m;
                    if (offset < FRAME) break;
                    offset = 0;
                    preroll.write(frame, 0, FRAME);
                    for (short s : frame) { energy += (double) s * s; if (Math.abs(s) > peak) peak = Math.abs(s); }
                    frames++;
                    if (MicroWakeWord.nativeProcessAudio(engine, frame)) {
                        if (w.stopped) return false;
                        final short[] pre = preroll.snapshot();
                        tail.clear();
                        w.detected = true;
                        deliver(() -> listener.onWake(pre));
                        keepTail(w, recorder, decimator, raw, frame);
                        return true;
                    }
                }
                long now = SystemClock.elapsedRealtime();
                if (now - lastReport >= 15_000) {
                    try {
                        listener.onDiagnostics("rms=" + Math.round(Math.sqrt(energy / Math.max(1, frames * (long) FRAME)))
                                + " peak=" + peak + " frames=" + frames + " decim=" + decimator.factor()
                                + " measured_rate=" + Math.round(decimator.measuredRate()) + " calibrated=" + decimator.calibrated()
                                + " " + config);
                    } catch (RuntimeException ignored) { }
                    energy = 0; frames = 0; peak = 0; lastReport = now;
                }
                if (offset < FRAME) SystemClock.sleep(5);
            }
            return false;
        } finally {
            if (recorder != null) { try { recorder.stop(); } catch (Exception ignored) { } recorder.release(); }
            if (engine != 0) MicroWakeWord.nativeDestroy(engine);
        }
    }

    /** After a detection: keep reading into the tail until handOver()/stop() or TAIL_MAX_MS, then let the mic go. */
    private void keepTail(Worker w, AudioRecord recorder, AdaptiveDecimator decimator, short[] raw, short[] frame) {
        long until = SystemClock.elapsedRealtime() + TAIL_MAX_MS;
        int offset = 0, m;
        while (!w.stopped && SystemClock.elapsedRealtime() < until) {
            int n = recorder.read(raw, 0, raw.length, AudioRecord.READ_NON_BLOCKING);
            if (n < 0) return;
            if (n > 0) decimator.push(raw, n, SystemClock.elapsedRealtime());
            while ((m = decimator.poll(frame, offset, FRAME - offset)) > 0) {
                offset += m;
                if (offset == FRAME) { tail.write(frame, 0, FRAME); offset = 0; }
            }
            SystemClock.sleep(5);
        }
        if (offset > 0) tail.write(frame, 0, offset);
    }

    private ByteBuffer loadModel(Config c) throws Exception {
        try (InputStream in = c.modelFile != null ? new java.io.FileInputStream(c.modelFile) : context.getAssets().open(c.modelAsset)) {
            byte[] bytes = readAll(in);
            ByteBuffer b = ByteBuffer.allocateDirect(bytes.length);
            b.put(bytes);
            b.rewind();
            return b;
        }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) != -1) out.write(chunk, 0, n);
        return out.toByteArray();
    }

    private void deliver(Runnable r) {
        if (config.mainThreadCallbacks) main.post(r); else r.run();
    }

    private void deliverIfCurrent(Worker w, Runnable r) {
        if (config.mainThreadCallbacks) main.post(() -> { if (isCurrent(w)) r.run(); });
        else if (isCurrent(w)) r.run();
    }
}
