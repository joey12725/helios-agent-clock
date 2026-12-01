package io.github.joey12725.helios.agent.home;

import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/** Last known HA state, attributes, and last_changed (epoch ms) per entity id. Thread-safe; pure Java. */
public final class LiveStates {
    private final Map<String, String> states = new HashMap<>();
    private final Map<String, JSONObject> attrs = new HashMap<>();
    private final Map<String, Long> changedAt = new HashMap<>();

    public void put(String entityId, String state, JSONObject attributes) {
        put(entityId, state, attributes, 0L);
    }

    public synchronized void put(String entityId, String state, JSONObject attributes, long lastChangedMs) {
        if (entityId == null) return;
        if (state == null) {
            states.remove(entityId);
            attrs.remove(entityId);
            changedAt.remove(entityId);
            return;
        }
        states.put(entityId, state);
        attrs.put(entityId, attributes == null ? new JSONObject() : attributes);
        changedAt.put(entityId, Math.max(0L, lastChangedMs));
    }

    /** null when the entity was never seen (or was removed). */
    public synchronized String state(String entityId) { return states.get(entityId); }

    /** Never null: an empty object for unknown entities. */
    public synchronized JSONObject attrs(String entityId) {
        JSONObject a = attrs.get(entityId);
        return a == null ? new JSONObject() : a;
    }

    /** HA last_changed in epoch ms, or 0 when unknown/not provided. */
    public synchronized long lastChanged(String entityId) {
        Long t = changedAt.get(entityId);
        return t == null ? 0L : t;
    }

    public boolean is(String entityId, String state) { return state != null && state.equals(state(entityId)); }
}
