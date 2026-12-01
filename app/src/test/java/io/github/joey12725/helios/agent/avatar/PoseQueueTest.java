package io.github.joey12725.helios.agent.avatar;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PoseQueueTest {
    private static final long D = PoseQueue.MIN_DWELL_MS;

    @Test
    public void firstPoseShowsImmediately() {
        PoseQueue q = new PoseQueue();
        assertEquals("a", q.onPose("a", 0));
        assertEquals("a", q.current());
        assertFalse(q.currentIsSoft());
    }

    @Test
    public void explicitPoseDwellsBeforeTheNext() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        assertNull(q.onPose("b", 300));
        assertEquals(D, q.nextDueAt());
        assertNull(q.poll(D - 1));
        assertEquals("b", q.poll(D));
        assertEquals(0, q.pendingSize());
        assertEquals(Long.MAX_VALUE, q.nextDueAt());
    }

    @Test
    public void afterDwellANewPoseShowsAtOnce() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        assertEquals("b", q.onPose("b", D + 5));
    }

    @Test
    public void burstIsCoalescedToNewestTwo() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        q.onPose("b", 100);
        q.onPose("c", 200);
        q.onPose("d", 300);
        q.onPose("e", 400);
        assertArrayEquals(new String[]{"d", "e"}, q.pendingIds());
        assertEquals("d", q.poll(D));
        assertNull(q.poll(D + 100));
        assertEquals("e", q.poll(2 * D));
        assertNull(q.poll(10 * D));
    }

    @Test
    public void duplicatesAreIgnored() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        assertNull(q.onPose("a", 50));
        assertEquals(0, q.pendingSize());
        q.onPose("b", 60);
        q.onPose("b", 70);
        assertEquals(1, q.pendingSize());
        // the same pose as the one on screen right after a different one queues normally
        q.onPose("a", 80);
        assertArrayEquals(new String[]{"b", "a"}, q.pendingIds());
    }

    @Test
    public void queuedPoseEqualToCurrentIsSkipped() {
        PoseQueue q = new PoseQueue(D, 2);
        q.onPose("a", 0);
        q.onPose("b", 10);
        q.onPose("a", 20);
        q.onPose("c", 30); // overflow drops "b": queue is [a, c] while "a" is on screen
        assertArrayEquals(new String[]{"a", "c"}, q.pendingIds());
        assertEquals("c", q.poll(D));
    }

    @Test
    public void stateDefaultIsPreemptedByExplicitPose() {
        PoseQueue q = new PoseQueue();
        assertEquals("talk", q.onState("speaking", "talk", 0));
        assertTrue(q.currentIsSoft());
        assertEquals("heart", q.onPose("heart", 100)); // no dwell behind a default
        assertNull(q.onPose("wink", 200)); // but explicit poses dwell
        assertEquals("wink", q.poll(100 + D));
    }

    @Test
    public void speakingKeepsAnExplicitPoseOfThisTurn() {
        PoseQueue q = new PoseQueue();
        q.onState("listening", "ear", 0);
        q.onPose("heart", 100);
        assertNull(q.onState("speaking", "talk", 150));
        assertEquals("heart", q.current());
        assertEquals(0, q.pendingSize());
    }

    @Test
    public void lifecycleStatesSwitchAtOnceAndClearTheQueue() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        q.onPose("b", 10);
        q.onPose("c", 20);
        assertEquals("ear", q.onState("listening", "ear", 30));
        assertEquals(0, q.pendingSize());
        assertEquals("sleep", q.onState("sleeping", "sleep", 40));
        assertNull(q.onState("sleeping", "sleep", 50));
        // a new turn: speaking default shows again because no explicit pose arrived since listening
        assertEquals("talk", q.onState("speaking", "talk", 60));
    }

    @Test
    public void thinkingWaitsForTheDwellButNeverFlashesBeforeAnExplicitPose() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        assertNull(q.onState("thinking", "chin", 100));
        assertArrayEquals(new String[]{"chin"}, q.pendingIds());
        q.onPose("b", 200); // explicit supersedes the waiting default
        assertArrayEquals(new String[]{"b"}, q.pendingIds());
        assertEquals("b", q.poll(D));
    }

    @Test
    public void newerDefaultReplacesWaitingDefault() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        q.onState("thinking", "chin", 100);
        q.onState("speaking", "talk", 200); // explicit flag reset by thinking
        assertArrayEquals(new String[]{"talk"}, q.pendingIds());
        assertEquals("talk", q.poll(D));
        assertTrue(q.currentIsSoft());
    }

    @Test
    public void explicitRepeatPinsASoftPose() {
        PoseQueue q = new PoseQueue();
        q.onState("speaking", "talk", 0);
        assertNull(q.onPose("talk", 10));
        assertFalse(q.currentIsSoft());
        assertNull(q.onPose("b", 20)); // now it dwells
        assertEquals(D, q.nextDueAt()); // dwell counts from when "talk" appeared
    }

    @Test
    public void softCurrentMakesQueueDueImmediately() {
        PoseQueue q = new PoseQueue();
        q.onPose("a", 0);
        q.onPose("b", 10);
        q.onState("thinking", "chin", 20); // queued behind b
        assertEquals("b", q.poll(D));
        assertNull(q.poll(D + 1)); // b is explicit: it dwells too
        assertEquals("chin", q.poll(2 * D));
        assertTrue(q.currentIsSoft());
        assertEquals("x", q.onPose("x", 2 * D + 1)); // a default never blocks
    }

    @Test
    public void nullsAreIgnored() {
        PoseQueue q = new PoseQueue();
        assertNull(q.onPose(null, 0));
        assertNull(q.onState("speaking", null, 0));
        assertNull(q.current());
        q.onPose("a", 0);
        q.clear();
        assertNull(q.current());
        assertEquals("b", q.onPose("b", 1));
    }
}
