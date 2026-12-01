package io.github.joey12725.helios.agent.wake;

/**
 * Fixed-size ring of the most recent PCM16 samples. Thread-safe: the capture thread writes, any thread may snapshot.
 * Pure Java (no Android types) so it is unit-testable on the JVM.
 */
public final class PrerollRing {
    private final short[] buf;
    private int head; // next write position
    private int size; // valid samples, <= buf.length

    public PrerollRing(int capacitySamples) {
        if (capacitySamples <= 0) throw new IllegalArgumentException("capacity must be > 0");
        buf = new short[capacitySamples];
    }

    public int capacity() { return buf.length; }

    public synchronized int size() { return size; }

    /** Appends samples[off..off+n); when n exceeds the capacity only the newest capacity() samples are kept. */
    public synchronized void write(short[] samples, int off, int n) {
        if (n <= 0) return;
        if (n >= buf.length) {
            System.arraycopy(samples, off + n - buf.length, buf, 0, buf.length);
            head = 0;
            size = buf.length;
            return;
        }
        int first = Math.min(n, buf.length - head);
        System.arraycopy(samples, off, buf, head, first);
        if (n > first) System.arraycopy(samples, off + first, buf, 0, n - first);
        head = (head + n) % buf.length;
        size = Math.min(buf.length, size + n);
    }

    /** Oldest-to-newest copy of what is buffered (shorter than capacity() until the ring has filled once). */
    public synchronized short[] snapshot() {
        short[] out = new short[size];
        int start = (head - size + buf.length) % buf.length;
        int first = Math.min(size, buf.length - start);
        System.arraycopy(buf, start, out, 0, first);
        if (size > first) System.arraycopy(buf, 0, out, first, size - first);
        return out;
    }

    public synchronized void clear() { head = 0; size = 0; }
}
