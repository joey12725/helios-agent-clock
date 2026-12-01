package io.github.joey12725.helios.agent.avatar;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Decides which pose is on screen, so poses that arrive faster than the eye can follow are coalesced.
 *
 * <ul>
 *   <li>An explicit pose (sent by the bridge, e.g. one per sentence) stays up for at least {@link #MIN_DWELL_MS}. Poses that arrive while
 *       it dwells wait in a queue of at most {@link #MAX_QUEUE}; when it overflows the oldest waiting pose is
 *       dropped, so a burst collapses to its newest poses.</li>
 *   <li>A state default (the manifest pose for "speaking", "thinking", ...) is "soft": an explicit pose replaces it
 *       at once, without waiting for the dwell.</li>
 *   <li>Lifecycle states (idle, listening, sleeping, error, call_connecting, ended) are hard switches: they clear the
 *       queue and show their default immediately.</li>
 *   <li>"speaking" keeps an explicit pose that arrived during this turn instead of replacing it with the speaking
 *       default (the bridge may send the pose just before or just after agent_speaking).</li>
 * </ul>
 *
 * Pure Java and single-threaded (AvatarView only touches it on the UI thread); times are in ms of any monotonic
 * clock. Methods return the pose id to show now, or null when nothing changes yet.
 */
public final class PoseQueue {
    public static final long MIN_DWELL_MS = 1200L;
    public static final int MAX_QUEUE = 2;

    private static final class Entry {
        final String id;
        final boolean soft;

        Entry(String id, boolean soft) {
            this.id = id;
            this.soft = soft;
        }
    }

    private final long minDwellMs;
    private final int maxQueue;
    private final ArrayDeque<Entry> pending = new ArrayDeque<>();
    private String current;
    private boolean currentSoft = true;
    private long shownAt;
    private boolean explicitThisTurn;

    public PoseQueue() {
        this(MIN_DWELL_MS, MAX_QUEUE);
    }

    public PoseQueue(long minDwellMs, int maxQueue) {
        this.minDwellMs = Math.max(0L, minDwellMs);
        this.maxQueue = Math.max(1, maxQueue);
    }

    /** An explicit pose (from the bridge). */
    public String onPose(String id, long now) {
        if (id == null) return null;
        explicitThisTurn = true;
        return offer(id, false, now);
    }

    /** A voice-state change; {@code defaultPose} is that state's manifest default. */
    public String onState(String state, String defaultPose, long now) {
        if (defaultPose == null) return null;
        if ("speaking".equals(state)) {
            if (explicitThisTurn) return null;
            return offer(defaultPose, true, now);
        }
        explicitThisTurn = false;
        if ("thinking".equals(state)) return offer(defaultPose, true, now);
        return force(defaultPose, true, now);
    }

    /** Shows the next waiting pose once the current one has dwelt long enough. */
    public String poll(long now) {
        while (!pending.isEmpty() && due(now)) {
            Entry e = pending.removeFirst();
            if (e.id.equals(current)) {
                if (!e.soft) currentSoft = false;
                continue;
            }
            return show(e.id, e.soft, now);
        }
        return null;
    }

    /** When {@link #poll} will next have something to show; Long.MAX_VALUE when nothing waits. */
    public long nextDueAt() {
        if (pending.isEmpty()) return Long.MAX_VALUE;
        return currentSoft ? shownAt : shownAt + minDwellMs;
    }

    public String current() {
        return current;
    }

    public boolean currentIsSoft() {
        return currentSoft;
    }

    public int pendingSize() {
        return pending.size();
    }

    /** Waiting pose ids, oldest first (for tests and debugging). */
    public String[] pendingIds() {
        String[] out = new String[pending.size()];
        int i = 0;
        for (Iterator<Entry> it = pending.iterator(); it.hasNext(); ) out[i++] = it.next().id;
        return out;
    }

    public void clear() {
        pending.clear();
        current = null;
        currentSoft = true;
        explicitThisTurn = false;
    }

    private String offer(String id, boolean soft, long now) {
        // A waiting state default never outlives a newer pose: an explicit pose supersedes every waiting default,
        // and a newer default replaces a waiting one. Otherwise the default would flash for a frame first.
        for (Iterator<Entry> it = pending.iterator(); it.hasNext(); ) {
            if (it.next().soft) it.remove();
        }
        Entry tail = pending.peekLast();
        String tailId = tail != null ? tail.id : current;
        if (id.equals(tailId)) {
            // Same pose again: nothing to show, but an explicit repeat pins a soft current pose.
            if (tail == null && !soft) currentSoft = false;
            return null;
        }
        if (pending.isEmpty() && (current == null || due(now))) return show(id, soft, now);
        pending.addLast(new Entry(id, soft));
        while (pending.size() > maxQueue) pending.removeFirst();
        return null;
    }

    private String force(String id, boolean soft, long now) {
        pending.clear();
        if (id.equals(current)) {
            currentSoft = soft;
            return null;
        }
        return show(id, soft, now);
    }

    private boolean due(long now) {
        return current == null || currentSoft || now - shownAt >= minDwellMs;
    }

    private String show(String id, boolean soft, long now) {
        current = id;
        currentSoft = soft;
        shownAt = now;
        return id;
    }
}
