package io.github.joey12725.helios.agent.avatar;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class LipsyncBlinkTest {
    @Test
    public void talkGateOpensAboveThresholdAndHoldsThroughShortDips() {
        TalkGate g = new TalkGate();
        g.update(0.05f, 0);
        assertFalse(g.isOpen(0)); // below open threshold
        g.update(0.2f, 20);
        assertTrue(g.isOpen(20));
        g.update(0.06f, 40); // between close and open: stays open (hysteresis)
        assertTrue(g.isOpen(40));
        g.update(0.01f, 60);
        g.update(0.01f, 80);
        assertTrue(g.isOpen(40 + TalkGate.HOLD_MS)); // last loud at 40: quiet for exactly the hold
        g.update(0.01f, 41 + TalkGate.HOLD_MS);
        assertFalse(g.isOpen(41 + TalkGate.HOLD_MS));
        g.update(0.06f, 200); // between thresholds does not reopen a closed mouth
        assertFalse(g.isOpen(200));
    }

    @Test
    public void talkGateClosesWhenLevelsStop() {
        TalkGate g = new TalkGate();
        g.update(0.5f, 1000);
        assertTrue(g.isOpen(1050));
        assertFalse(g.isOpen(1000 + TalkGate.HOLD_MS + 1));
        assertEquals(0f, g.level(1000 + TalkGate.STALE_MS + 1), 0f);
    }

    @Test
    public void talkGateThresholdAndClamp() {
        TalkGate g = new TalkGate();
        g.setThreshold(0.3f);
        g.update(0.2f, 0);
        assertFalse(g.isOpen(0));
        g.update(Float.NaN, 10);
        assertFalse(g.isOpen(10));
        g.update(5f, 20);
        assertTrue(g.isOpen(20));
        assertTrue(g.level(20) <= 1f);
        g.reset();
        assertFalse(g.isOpen(21));
    }

    @Test
    public void blinksLast120msWithJitteredGaps() {
        BlinkClock c = new BlinkClock(42);
        List<Long> starts = new ArrayList<>();
        boolean prev = false;
        long blinkStart = -1;
        for (long t = 0; t <= 120000; t += 10) {
            boolean b = c.isBlinking(t);
            if (b && !prev) {
                starts.add(t);
                blinkStart = t;
            }
            if (!b && prev) {
                assertEquals(BlinkClock.BLINK_MS, t - blinkStart, 10);
            }
            prev = b;
        }
        assertTrue("blinks in 2 min: " + starts.size(), starts.size() >= 18 && starts.size() <= 48);
        long min = Long.MAX_VALUE, max = 0;
        for (int i = 1; i < starts.size(); i++) {
            long gap = starts.get(i) - starts.get(i - 1) - BlinkClock.BLINK_MS;
            min = Math.min(min, gap);
            max = Math.max(max, gap);
        }
        assertTrue("min gap " + min, min >= BlinkClock.MIN_GAP_MS - 10);
        assertTrue("max gap " + max, max <= BlinkClock.MAX_GAP_MS + 10);
        assertTrue("gaps must vary", max - min > 500);
    }

    @Test
    public void blinkIsSeededAndReschedulesAfterLongPause() {
        BlinkClock a = new BlinkClock(7), b = new BlinkClock(7);
        a.isBlinking(0);
        b.isBlinking(0);
        assertEquals(a.nextBlinkAt(), b.nextBlinkAt());
        assertEquals(Long.MAX_VALUE, new BlinkClock(1).nextBlinkAt());
        // hidden for a minute: no instant blink on return, just a fresh schedule
        assertFalse(a.isBlinking(60000));
        assertTrue(a.nextBlinkAt() >= 60000 + BlinkClock.MIN_GAP_MS);
    }

    @Test
    public void nightToneIdentityAndDimmed() {
        float[] id = NightTone.matrix(0f);
        float[] expect = {1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0};
        for (int i = 0; i < 20; i++) assertEquals("m[" + i + "]", expect[i], id[i], 1e-5f);
        float[] n = NightTone.matrix(1f);
        // white maps to a dim warm grey: rows sum = channel gain
        float r = n[0] + n[1] + n[2], g = n[5] + n[6] + n[7], bl = n[10] + n[11] + n[12];
        assertEquals(NightTone.NIGHT_BRIGHTNESS, r, 1e-4f);
        assertTrue(g < r && bl < g);
        assertEquals(1f, n[18], 0f);
        // pure red loses saturation: green/blue rows pick some of it up
        assertTrue(n[5] > 0f && n[10] > 0f);
        assertEquals(NightTone.matrix(2f)[0], n[0], 0f); // clamped
    }
}
