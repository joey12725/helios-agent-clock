package io.github.joey12725.helios.agent.call;

/**
 * Duplex call audio as the engine sees it: 24 kHz mono s16le playback and a 16 kHz mono capture that pushes
 * 320-sample (20 ms) frames to the {@link Sink}. All methods are called on the engine thread.
 */
public interface CallAudio {
    interface Sink {
        /** One 20 ms frame of 16 kHz mono PCM, any thread. */
        void onMic(short[] frame);
        /** Capture or playback broke; the call ends with this reason. Any thread. */
        void onAudioFailed(String reason);
    }
    /** Opens playback and starts capture (capture may come up asynchronously). */
    boolean open(Sink sink);
    /** The bridge accepted the call: take audio focus and switch the audio mode now (a rejected wake never does). */
    default void commit() {}
    /** Non-blocking write of little-endian PCM; returns bytes accepted (0 when full), negative on error. */
    int write(byte[] pcm, int offset, int length);
    void play();
    /** Drops everything queued for playback and resets {@link #playedSamples()} to 0. */
    void flush();
    /** Samples actually played since the last flush. */
    long playedSamples();
    /** Stops capture and playback and gives the microphone back. Idempotent. */
    void close();
}
