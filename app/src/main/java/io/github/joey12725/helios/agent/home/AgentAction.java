package io.github.joey12725.helios.agent.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One button/volume action from the "agent" config, flattened to an ordered list of steps.
 * <pre>
 * action = {"service":"domain.service","entity_id"?: "x.y" | ["x.y",...],"data"?:{...}}
 *        | {"call":"goodnight"|"normal"}
 *        | [action, ...]          (nested lists are flattened, max 16 steps)
 * </pre>
 * Unknown keys are rejected, like upstream DashboardSpec, so a typo never silently does nothing.
 */
public final class AgentAction {
    public static final int MAX_STEPS = 16;
    static final Pattern ID = Pattern.compile("[a-z0-9_]+\\.[a-z0-9_]+");

    /** A single HA service call or an Agent call start. */
    public static final class Step {
        /** Non-null for a service step. */
        public final String domain, service;
        /** Single target entity (null when none or when several are listed in data.entity_id). */
        public final String entityId;
        /** service_data; may carry "entity_id" as an array for multi-entity targets. Never null for service steps. */
        public final JSONObject data;
        /** Non-null for a call step: "goodnight" or "normal". */
        public final String call;

        private Step(String domain, String service, String entityId, JSONObject data, String call) {
            this.domain = domain; this.service = service; this.entityId = entityId; this.data = data; this.call = call;
        }
        public boolean isCall() { return call != null; }
        /** The AgentCallClient opening for this call step: "goodnight" or null for a plain call. */
        public String opening() { return "goodnight".equals(call) ? "goodnight" : null; }
        @Override public String toString() { return isCall() ? "call:" + call : domain + "." + service + (entityId == null ? "" : "(" + entityId + ")"); }
    }

    public final List<Step> steps;

    private AgentAction(List<Step> steps) { this.steps = Collections.unmodifiableList(steps); }

    public boolean hasCall() { for (Step s : steps) if (s.isCall()) return true; return false; }
    public static AgentAction service(String domainService, String entityId, JSONObject data) {
        List<Step> l = new ArrayList<>(); l.add(serviceStep(domainService, entityId, data, "service")); return new AgentAction(l);
    }
    public static AgentAction call(String kind) { List<Step> l = new ArrayList<>(); l.add(callStep(kind, "call")); return new AgentAction(l); }
    public static AgentAction of(AgentAction... parts) {
        List<Step> l = new ArrayList<>(); for (AgentAction a : parts) l.addAll(a.steps);
        if (l.isEmpty() || l.size() > MAX_STEPS) throw new IllegalArgumentException("action: 1-" + MAX_STEPS + " steps");
        return new AgentAction(l);
    }

    /** Parses an action (object or array). @throws IllegalArgumentException with the JSON path on any problem. */
    public static AgentAction parse(Object json, String path) {
        List<Step> out = new ArrayList<>();
        collect(json, path, out, 0);
        if (out.isEmpty()) throw new IllegalArgumentException(path + ": empty action");
        return new AgentAction(out);
    }

    private static void collect(Object json, String path, List<Step> out, int depth) {
        if (depth > 4) throw new IllegalArgumentException(path + ": actions nested too deep");
        if (json instanceof JSONArray) {
            JSONArray a = (JSONArray) json;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), path + "[" + i + "]", out, depth + 1);
            return;
        }
        if (!(json instanceof JSONObject)) throw new IllegalArgumentException(path + ": action must be an object or a list");
        JSONObject o = (JSONObject) json;
        if (out.size() >= MAX_STEPS) throw new IllegalArgumentException(path + ": more than " + MAX_STEPS + " steps");
        if (o.has("call")) {
            only(o, path, "call");
            out.add(callStep(o.opt("call"), path + ".call"));
            return;
        }
        if (!o.has("service")) throw new IllegalArgumentException(path + ": needs \"service\" or \"call\"");
        only(o, path, "service", "entity_id", "data");
        Object data = o.opt("data");
        if (data != null && !(data instanceof JSONObject)) throw new IllegalArgumentException(path + ".data: must be an object");
        JSONObject d = copy((JSONObject) data);
        String entity = null;
        Object e = o.opt("entity_id");
        if (e instanceof String) {
            entity = entityId((String) e, path + ".entity_id");
        } else if (e instanceof JSONArray) {
            JSONArray ids = (JSONArray) e, clean = new JSONArray();
            if (ids.length() == 0) throw new IllegalArgumentException(path + ".entity_id: empty list");
            for (int i = 0; i < ids.length(); i++) {
                Object id = ids.opt(i);
                if (!(id instanceof String)) throw new IllegalArgumentException(path + ".entity_id[" + i + "]: must be a string");
                clean.put(entityId((String) id, path + ".entity_id[" + i + "]"));
            }
            if (clean.length() == 1) entity = clean.optString(0);
            else put(d, "entity_id", clean);
        } else if (e != null) {
            throw new IllegalArgumentException(path + ".entity_id: must be a string or a list");
        }
        Object svc = o.opt("service");
        if (!(svc instanceof String)) throw new IllegalArgumentException(path + ".service: must be \"domain.service\"");
        out.add(serviceStep((String) svc, entity, d, path + ".service"));
    }

    private static Step serviceStep(String domainService, String entityId, JSONObject data, String path) {
        if (domainService == null || !ID.matcher(domainService).matches())
            throw new IllegalArgumentException(path + ": must be \"domain.service\", got " + domainService);
        int dot = domainService.indexOf('.');
        return new Step(domainService.substring(0, dot), domainService.substring(dot + 1), entityId, data == null ? new JSONObject() : data, null);
    }

    private static Step callStep(Object kind, String path) {
        if (!"goodnight".equals(kind) && !"normal".equals(kind))
            throw new IllegalArgumentException(path + ": must be \"goodnight\" or \"normal\"");
        return new Step(null, null, null, null, (String) kind);
    }

    static String entityId(String id, String path) {
        if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException(path + ": not an entity id: " + id);
        return id;
    }

    static void only(JSONObject o, String path, String... allowed) {
        Iterator<String> keys = o.keys();
        outer:
        while (keys.hasNext()) {
            String k = keys.next();
            for (String a : allowed) if (a.equals(k)) continue outer;
            throw new IllegalArgumentException(path + ": unknown key \"" + k + "\"");
        }
    }

    private static JSONObject copy(JSONObject o) {
        if (o == null) return new JSONObject();
        try { return new JSONObject(o.toString()); } catch (org.json.JSONException ex) { throw new IllegalArgumentException(ex.getMessage()); }
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (org.json.JSONException ex) { throw new IllegalArgumentException(ex.getMessage()); }
    }
}
