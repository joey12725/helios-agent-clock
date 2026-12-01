package io.github.joey12725.helios.agent.wake;

import org.junit.Test;
import static org.junit.Assert.*;

public class PrerollRingTest {
    private static short[] seq(int from, int n) { short[] s = new short[n]; for (int i = 0; i < n; i++) s[i] = (short) (from + i); return s; }

    @Test public void partialFillReturnsOnlyWritten() {
        PrerollRing r = new PrerollRing(10);
        r.write(seq(1, 4), 0, 4);
        assertArrayEquals(seq(1, 4), r.snapshot());
    }

    @Test public void wrapKeepsNewestInOrder() {
        PrerollRing r = new PrerollRing(10);
        for (int i = 0; i < 7; i++) r.write(seq(i * 3, 3), 0, 3); // 21 samples: 0..20
        assertArrayEquals(seq(11, 10), r.snapshot());
    }

    @Test public void oversizedWriteKeepsTail() {
        PrerollRing r = new PrerollRing(10);
        r.write(seq(0, 3), 0, 3);
        r.write(seq(100, 25), 0, 25);
        assertArrayEquals(seq(115, 10), r.snapshot());
        r.write(seq(200, 2), 0, 2);
        short[] s = r.snapshot();
        assertEquals(10, s.length);
        assertEquals(117, s[0]);
        assertEquals(201, s[9]);
    }

    @Test public void twoSecondsAt16kWithFrames() {
        PrerollRing r = new PrerollRing(32000);
        short[] f = new short[160];
        for (int k = 0; k < 500; k++) { java.util.Arrays.fill(f, (short) k); r.write(f, 0, 160); } // 5 s
        short[] s = r.snapshot();
        assertEquals(32000, s.length);
        assertEquals(300, s[0]);       // frames 300..499 = last 2 s
        assertEquals(499, s[31999]);
        r.clear();
        assertEquals(0, r.snapshot().length);
    }
}
