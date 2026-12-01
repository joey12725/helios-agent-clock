package io.github.joey12725.helios.agent.home;

import static org.junit.Assert.*;
import static io.github.joey12725.helios.agent.home.HoldGesture.Outcome.*;

import org.junit.Test;

public class HoldGestureTest {
    @Test public void quickReleaseIsATap() {
        HoldGesture g = new HoldGesture(true);
        g.down(1000);
        assertEquals(NONE, g.tick(1300));
        assertEquals(TAP, g.up(1400, true));
    }

    @Test public void reachingThresholdFiresHoldOnceAndReleaseDoesNothing() {
        HoldGesture g = new HoldGesture(true);
        g.down(0);
        assertEquals(NONE, g.tick(699));
        assertEquals(HOLD, g.tick(700));
        assertEquals(NONE, g.tick(900));
        assertEquals(1f, g.progress(900), 0);
        assertEquals(NONE, g.up(1200, true));
    }

    @Test public void releaseExactlyAtThresholdBeforeAFrameIsAHold() {
        HoldGesture g = new HoldGesture(true);
        g.down(0);
        assertEquals(HOLD, g.up(700, true));
    }

    @Test public void withoutHoldActionALongPressIsStillATap() {
        HoldGesture g = new HoldGesture(false);
        g.down(0);
        assertEquals(NONE, g.tick(5000));
        assertEquals(0f, g.progress(5000), 0);
        assertEquals(TAP, g.up(5000, true));
    }

    @Test public void slidingOffCancels() {
        HoldGesture g = new HoldGesture(true);
        g.down(0);
        assertEquals(CANCEL, g.up(300, false));
        g.down(0);
        g.cancel();
        assertEquals(NONE, g.tick(800));
        assertEquals(NONE, g.up(900, true));
    }

    @Test public void ringStaysHiddenForQuickTapsThenFills() {
        HoldGesture g = new HoldGesture(true);
        g.down(0);
        assertEquals(0f, g.progress(HoldGesture.RING_DELAY_MS), 0);
        assertEquals(.5f, g.progress((HoldGesture.RING_DELAY_MS + HoldGesture.HOLD_MS) / 2), .01f);
        assertEquals(1f, g.progress(HoldGesture.HOLD_MS), 0);
    }
}
