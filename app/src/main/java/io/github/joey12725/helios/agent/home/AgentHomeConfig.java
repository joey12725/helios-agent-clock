package io.github.joey12725.helios.agent.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The Agent home screen document: a top-level "agent" key in the same Lovelace dashboard config Helios reads
 * (sibling of "helios"; upstream DashboardSpec only reads result.helios, so the sibling is invisible to it).
 * <pre>
 * {"version":1,
 *  "name"?:"Assistant",                                  // what the call screen and menu call the assistant
 *  "buttons":[{"id","icon":"mdi:...","accent"?:"pink|lavender|aqua|cyan|magenta|warm|holo","tap":action,"hold"?:action}],
 *  "media_players":["media_player.x", ...],            // priority order; first playing wins, else first paused
 *  "local_players"?:["media_player.x", ...],           // players in this room: the media pill shows no room label for them
 *  "volume_routes":[{"when_playing":"media_player.x","up":action,"down":action}],
 *  "night":{"lux_below":3,"lux_above":8,"entity"?:"binary_sensor.x"},
 *  "alarm"?:{"entity":"sensor.next_alarm",                  // optional: alarm line under the date + its sheet
 *            "actions":[{"id","label","icon"?:"mdi:...","tap":action,"active"?:{"attribute":"x","value":true|"str"}}]}}  // 1-4, no calls
 * </pre>
 * Validation is all-or-nothing (unknown keys reject the document) so the caller can keep the last good config.
 * "accent" is optional; without it buttons take the palette in order.
 */
public final class AgentHomeConfig {
    public static final int VERSION = 1, MAX_BUTTONS = 6, MAX_ALARM_ACTIONS = 4, MAX_BYTES = 32 * 1024;
    /** The alarm entity's attributes the home screen reads (plus every action's "active" attribute). */
    public static final List<String> ALARM_ATTRIBUTES = Collections.unmodifiableList(java.util.Arrays.asList("line", "week", "weekend", "mode", "week_type", "sleep_in"));
    /** A paused media player is only treated as active for the pill if its last_changed is within this window (or unknown). */
    public static final long PAUSED_STALE_MS = 15 * 60 * 1000L;
    public static final List<String> ACCENTS = Collections.unmodifiableList(java.util.Arrays.asList("lavender", "aqua", "warm", "holo", "pink", "cyan", "magenta"));
    private static final Pattern BUTTON_ID = Pattern.compile("[a-z0-9_-]{1,32}"), ICON = Pattern.compile("mdi:[a-z0-9-]{1,64}"),
        ATTRIBUTE = Pattern.compile("[a-z0-9_]{1,64}");
    static final int MAX_LABEL = 40, MAX_NAME = 24;
    public static final String DEFAULT_NAME = "Assistant";

    public static final class Button {
        public final String id, icon, accent;
        public final AgentAction tap, hold;
        Button(String id, String icon, String accent, AgentAction tap, AgentAction hold) {
            this.id = id; this.icon = icon; this.accent = accent; this.tap = tap; this.hold = hold;
        }
        public boolean hasHold() { return hold != null; }
    }

    public static final class VolumeRoute {
        public final String whenPlaying;
        public final AgentAction up, down;
        VolumeRoute(String whenPlaying, AgentAction up, AgentAction down) { this.whenPlaying = whenPlaying; this.up = up; this.down = down; }
    }

    public static final class Night {
        public final float luxBelow, luxAbove;
        /** Optional HA entity whose "on" state means night; when set it wins over the light sensor. */
        public final String entity;
        Night(float luxBelow, float luxAbove, String entity) { this.luxBelow = luxBelow; this.luxAbove = luxAbove; this.entity = entity; }
        /** Lux hysteresis: enter at or below lux_below, leave at or above lux_above, otherwise keep the current mode. */
        public boolean next(boolean night, float lux) {
            if (Float.isNaN(lux)) return night;
            if (!night && lux <= luxBelow) return true;
            if (night && lux >= luxAbove) return false;
            return night;
        }
    }

    /** One pill in the alarm sheet. activeValue is a Boolean or a String (null when the action has no "active"). */
    public static final class AlarmAction {
        public final String id, label, icon, activeAttribute;
        public final Object activeValue;
        public final AgentAction tap;
        AlarmAction(String id, String label, String icon, AgentAction tap, String activeAttribute, Object activeValue) {
            this.id = id; this.label = label; this.icon = icon; this.tap = tap; this.activeAttribute = activeAttribute; this.activeValue = activeValue;
        }
        /**
         * True when the alarm entity's attribute equals the configured value. Attributes may arrive as JSON values or (from
         * the shared HA subscription) as their String.valueOf form, so both sides are compared in that form: true == "true".
         */
        public boolean isActive(LiveStates states, String entity) {
            if (activeAttribute == null || states == null) return false;
            Object v = states.attrs(entity).opt(activeAttribute);
            if (v == null || v == JSONObject.NULL) return false;
            return String.valueOf(activeValue).equals(String.valueOf(v));
        }
    }

    /** The optional "alarm" section: an entity (state + attributes line/week/weekend) and 1-4 actions for its sheet. */
    public static final class Alarm {
        public final String entity;
        public final List<AlarmAction> actions;
        Alarm(String entity, List<AlarmAction> actions) { this.entity = entity; this.actions = Collections.unmodifiableList(actions); }

        /** Attributes to request from HA for the entity. */
        public Set<String> attributes() {
            Set<String> s = new LinkedHashSet<>(ALARM_ATTRIBUTES);
            for (AlarmAction a : actions) if (a.activeAttribute != null) s.add(a.activeAttribute);
            return s;
        }

        /** The home-screen line: attributes.line, else the state; null (hidden) when the entity is missing, unknown or unavailable. */
        public String line(LiveStates states) {
            String st = states == null ? null : states.state(entity);
            if (st == null || st.trim().isEmpty() || "unavailable".equals(st) || "unknown".equals(st)) return null;
            String line = text(states, "line");
            return line != null ? line : st.trim();
        }

        /** A non-empty string attribute (week, weekend, ...) or null. */
        public String text(LiveStates states, String attribute) {
            if (states == null) return null;
            Object v = states.attrs(entity).opt(attribute);
            if (v == null || v == JSONObject.NULL) return null;
            String s = String.valueOf(v).trim();
            return s.isEmpty() || "null".equals(s) ? null : s;
        }
    }

    public final int version;
    /** Display name of the assistant ("Calling Name…", "Name is speaking"). */
    public final String name;
    public final List<Button> buttons;
    public final List<String> mediaPlayers;
    /** Players in the clock's own room (no room label on the media pill). */
    public final List<String> localPlayers;
    public final List<VolumeRoute> volumeRoutes;
    public final Night night;
    /** null when the document has no "alarm" key. */
    public final Alarm alarm;

    private AgentHomeConfig(String name, List<Button> buttons, List<String> mediaPlayers, List<String> localPlayers,
                            List<VolumeRoute> volumeRoutes, Night night, Alarm alarm) {
        this.version = VERSION;
        this.name = name;
        this.buttons = Collections.unmodifiableList(buttons);
        this.mediaPlayers = Collections.unmodifiableList(mediaPlayers);
        this.localPlayers = Collections.unmodifiableList(localPlayers);
        this.volumeRoutes = Collections.unmodifiableList(volumeRoutes);
        this.night = night;
        this.alarm = alarm;
    }

    /** Reads result.agent from a lovelace/config response; null when the dashboard has no "agent" key. */
    public static AgentHomeConfig fromLovelace(JSONObject lovelaceConfig) {
        if (lovelaceConfig == null || !lovelaceConfig.has("agent")) return null;
        Object agent = lovelaceConfig.opt("agent");
        if (!(agent instanceof JSONObject)) throw new IllegalArgumentException("agent: must be an object");
        return parse((JSONObject) agent);
    }

    public static AgentHomeConfig parse(String json) {
        if (json == null) throw new IllegalArgumentException("agent: missing");
        if (json.length() > MAX_BYTES) throw new IllegalArgumentException("agent: larger than " + MAX_BYTES + " bytes");
        try { return parse(new JSONObject(json)); } catch (org.json.JSONException e) { throw new IllegalArgumentException("agent: " + e.getMessage()); }
    }

    public static AgentHomeConfig parse(JSONObject o) {
        AgentAction.only(o, "agent", "version", "name", "buttons", "media_players", "local_players", "volume_routes", "night", "alarm");
        if (o.optInt("version", -1) != VERSION || !(o.opt("version") instanceof Integer))
            throw new IllegalArgumentException("agent.version: must be " + VERSION);
        String name = DEFAULT_NAME;
        if (o.has("name")) {
            name = string(o, "name", "agent").trim();
            if (name.isEmpty() || name.length() > MAX_NAME) throw new IllegalArgumentException("agent.name: 1-" + MAX_NAME + " characters");
        }

        JSONArray b = array(o, "buttons", true);
        if (b.length() < 1 || b.length() > MAX_BUTTONS) throw new IllegalArgumentException("agent.buttons: 1-" + MAX_BUTTONS + " buttons");
        List<Button> buttons = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < b.length(); i++) {
            String p = "agent.buttons[" + i + "]";
            JSONObject bo = object(b.opt(i), p);
            AgentAction.only(bo, p, "id", "icon", "accent", "tap", "hold");
            String id = string(bo, "id", p);
            if (!BUTTON_ID.matcher(id).matches()) throw new IllegalArgumentException(p + ".id: 1-32 of a-z 0-9 _ -");
            if (!ids.add(id)) throw new IllegalArgumentException(p + ".id: duplicate \"" + id + "\"");
            String icon = string(bo, "icon", p);
            if (!ICON.matcher(icon).matches()) throw new IllegalArgumentException(p + ".icon: must be mdi:<name>");
            String accent = bo.has("accent") ? string(bo, "accent", p) : ACCENTS.get(i % 5);
            if (!ACCENTS.contains(accent)) throw new IllegalArgumentException(p + ".accent: one of " + ACCENTS);
            if (!bo.has("tap")) throw new IllegalArgumentException(p + ".tap: required");
            AgentAction tap = AgentAction.parse(bo.opt("tap"), p + ".tap");
            AgentAction hold = bo.has("hold") ? AgentAction.parse(bo.opt("hold"), p + ".hold") : null;
            buttons.add(new Button(id, icon, accent, tap, hold));
        }

        List<String> players = new ArrayList<>();
        JSONArray mp = array(o, "media_players", false);
        if (mp != null) for (int i = 0; i < mp.length(); i++) {
            String p = "agent.media_players[" + i + "]";
            Object v = mp.opt(i);
            if (!(v instanceof String)) throw new IllegalArgumentException(p + ": must be a string");
            String id = mediaPlayer((String) v, p);
            if (players.contains(id)) throw new IllegalArgumentException(p + ": duplicate " + id);
            players.add(id);
        }

        List<String> local = new ArrayList<>();
        JSONArray lp = array(o, "local_players", false);
        if (lp != null) for (int i = 0; i < lp.length(); i++) {
            String p = "agent.local_players[" + i + "]";
            Object v = lp.opt(i);
            if (!(v instanceof String)) throw new IllegalArgumentException(p + ": must be a string");
            String id = mediaPlayer((String) v, p);
            if (!local.contains(id)) local.add(id);
        }

        List<VolumeRoute> routes = new ArrayList<>();
        JSONArray vr = array(o, "volume_routes", false);
        if (vr != null) for (int i = 0; i < vr.length(); i++) {
            String p = "agent.volume_routes[" + i + "]";
            JSONObject ro = object(vr.opt(i), p);
            AgentAction.only(ro, p, "when_playing", "up", "down");
            String when = mediaPlayer(string(ro, "when_playing", p), p + ".when_playing");
            if (!ro.has("up") || !ro.has("down")) throw new IllegalArgumentException(p + ": needs \"up\" and \"down\"");
            AgentAction up = AgentAction.parse(ro.opt("up"), p + ".up"), down = AgentAction.parse(ro.opt("down"), p + ".down");
            if (up.hasCall() || down.hasCall()) throw new IllegalArgumentException(p + ": volume actions cannot start a call");
            routes.add(new VolumeRoute(when, up, down));
        }

        Night night = new Night(3, 8, null);
        if (o.has("night")) {
            JSONObject no = object(o.opt("night"), "agent.night");
            AgentAction.only(no, "agent.night", "lux_below", "lux_above", "entity");
            float below = (float) number(no, "lux_below", 3, "agent.night"), above = (float) number(no, "lux_above", 8, "agent.night");
            if (below < 0 || above > 10000 || below >= above) throw new IllegalArgumentException("agent.night: need 0 <= lux_below < lux_above");
            String entity = no.has("entity") ? AgentAction.entityId(string(no, "entity", "agent.night"), "agent.night.entity") : null;
            night = new Night(below, above, entity);
        }
        Alarm alarm = o.has("alarm") ? alarm(o.opt("alarm")) : null;
        return new AgentHomeConfig(name, buttons, players, local, routes, night, alarm);
    }

    private static Alarm alarm(Object v) {
        String p = "agent.alarm";
        JSONObject ao = object(v, p);
        AgentAction.only(ao, p, "entity", "actions");
        String entity = AgentAction.entityId(string(ao, "entity", p), p + ".entity");
        Object av = ao.opt("actions");
        if (!(av instanceof JSONArray)) throw new IllegalArgumentException(p + ".actions: must be a list");
        JSONArray a = (JSONArray) av;
        if (a.length() < 1 || a.length() > MAX_ALARM_ACTIONS) throw new IllegalArgumentException(p + ".actions: 1-" + MAX_ALARM_ACTIONS + " actions");
        List<AlarmAction> actions = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            String q = p + ".actions[" + i + "]";
            JSONObject x = object(a.opt(i), q);
            AgentAction.only(x, q, "id", "label", "icon", "tap", "active");
            String id = string(x, "id", q);
            if (!BUTTON_ID.matcher(id).matches()) throw new IllegalArgumentException(q + ".id: 1-32 of a-z 0-9 _ -");
            if (!ids.add(id)) throw new IllegalArgumentException(q + ".id: duplicate \"" + id + "\"");
            String label = string(x, "label", q).trim();
            if (label.isEmpty() || label.length() > MAX_LABEL) throw new IllegalArgumentException(q + ".label: 1-" + MAX_LABEL + " characters");
            String icon = x.has("icon") ? string(x, "icon", q) : null;
            if (icon != null && !ICON.matcher(icon).matches()) throw new IllegalArgumentException(q + ".icon: must be mdi:<name>");
            if (!x.has("tap")) throw new IllegalArgumentException(q + ".tap: required");
            AgentAction tap = AgentAction.parse(x.opt("tap"), q + ".tap");
            if (tap.hasCall()) throw new IllegalArgumentException(q + ".tap: alarm actions cannot start a call");
            String attr = null; Object value = null;
            if (x.has("active")) {
                JSONObject act = object(x.opt("active"), q + ".active");
                AgentAction.only(act, q + ".active", "attribute", "value");
                attr = string(act, "attribute", q + ".active");
                if (!ATTRIBUTE.matcher(attr).matches()) throw new IllegalArgumentException(q + ".active.attribute: 1-64 of a-z 0-9 _");
                value = act.opt("value");
                if (!(value instanceof Boolean) && !(value instanceof String))
                    throw new IllegalArgumentException(q + ".active.value: must be true, false or a string");
            }
            actions.add(new AlarmAction(id, label, icon, tap, attr, value));
        }
        return new Alarm(entity, actions);
    }

    /** Every entity the home screen needs live: media players, volume route players, the night entity, the alarm entity. */
    public Set<String> entities() {
        Set<String> s = new LinkedHashSet<>(mediaPlayers);
        for (VolumeRoute r : volumeRoutes) s.add(r.whenPlaying);
        if (night.entity != null) s.add(night.entity);
        if (alarm != null) s.add(alarm.entity);
        return s;
    }

    /** The player the media bar should show: first "playing" in priority order, else first recently "paused", else null. */
    public String selectMediaPlayer(LiveStates states) {
        return selectMediaPlayer(states, System.currentTimeMillis());
    }

    /** Testable form with explicit wall clock (epoch ms). A paused player with known lastChanged older than 15 min is ignored. */
    public String selectMediaPlayer(LiveStates states, long nowMs) {
        for (String id : mediaPlayers) if (states.is(id, "playing")) return id;
        for (String id : mediaPlayers) {
            if (!states.is(id, "paused")) continue;
            long lc = states.lastChanged(id);
            if (lc <= 0L || nowMs <= 0L || nowMs - lc <= PAUSED_STALE_MS) return id;
        }
        return null;
    }

    /** Room label for the media pill; "" for a player listed in local_players (see {@link #roomLabelForPlayer}). */
    public String roomLabel(String entityId, String friendlyName) {
        if (entityId != null && localPlayers.contains(entityId)) return "";
        return roomLabelForPlayer(entityId, friendlyName);
    }

    /**
     * Short room label/prefix for the media pill when controlling a player in another room: the friendly name (or the
     * entity slug) without a trailing "TV", "Speaker" or "Media player". Players whose id ends in "_clock" (or holds
     * "_clock_") are taken to be a clock itself and get "".
     */
    public static String roomLabelForPlayer(String entityId, String friendlyName) {
        if (entityId == null || entityId.isEmpty()) return "";
        String lower = entityId.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith("_clock") || lower.contains("_clock_")) return "";
        String label = friendlyName == null ? "" : friendlyName.trim();
        if (label.isEmpty()) {
            String slug = lower.startsWith("media_player.") ? lower.substring("media_player.".length()) : lower;
            StringBuilder sb = new StringBuilder();
            for (String part : slug.split("_+")) {
                if (part.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
            label = sb.toString();
        }
        // Strip common trailing device nouns so "Living Room TV" -> "Living Room"
        label = label.replaceFirst("(?i)\\s+(tv|speaker|media\\s+player)$", "").trim();
        return label;
    }

    /** The first route whose player is playing right now, or null (keys stay with the clock). */
    public VolumeRoute activeVolumeRoute(LiveStates states) {
        for (VolumeRoute r : volumeRoutes) if (states.is(r.whenPlaying, "playing")) return r;
        return null;
    }

    public Button button(String id) { for (Button b : buttons) if (b.id.equals(id)) return b; return null; }

    /**
     * Built-in example layout, used until HA publishes an "agent" key (or while HA is unreachable). It is the "agent"
     * section of examples/home-assistant/dashboard.yaml, whose scripts come from
     * examples/home-assistant/packages/agent_clock.yaml; AgentHomeConfigTest.defaultsMatchExampleDashboard keeps the
     * two in sync. Replace it with your own section in HA rather than editing it here.
     */
    public static AgentHomeConfig defaults() {
        return parse(DEFAULTS_JSON);
    }

    static final String DEFAULTS_JSON = "{\"version\":1,\"name\":\"Assistant\",\"buttons\":["
            + "{\"id\":\"lights-off\",\"icon\":\"mdi:lightbulb-group-off\","
            + "\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.agent_clock_lights_off\"},"
            + "\"hold\":[{\"service\":\"script.turn_on\",\"entity_id\":\"script.agent_clock_lights_off\"},{\"call\":\"goodnight\"}]},"
            + "{\"id\":\"call-agent\",\"icon\":\"mdi:phone\",\"tap\":{\"call\":\"normal\"}},"
            + "{\"id\":\"warm-white\",\"icon\":\"mdi:lightbulb-on\","
            + "\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.agent_clock_warm_white\"}},"
            + "{\"id\":\"colorful\",\"icon\":\"mdi:palette\","
            + "\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.agent_clock_colorful\"}},"
            + "{\"id\":\"music\",\"icon\":\"mdi:music\","
            + "\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.agent_clock_play_music\"}}],"
            + "\"media_players\":[\"media_player.bedroom_tv\",\"media_player.living_room_tv\",\"media_player.smart_clock\"],"
            + "\"local_players\":[\"media_player.bedroom_tv\",\"media_player.smart_clock\"],"
            + "\"volume_routes\":["
            + "{\"when_playing\":\"media_player.bedroom_tv\","
            + "\"up\":{\"service\":\"media_player.volume_up\",\"entity_id\":\"media_player.bedroom_tv\"},"
            + "\"down\":{\"service\":\"media_player.volume_down\",\"entity_id\":\"media_player.bedroom_tv\"}}],"
            + "\"night\":{\"lux_below\":3,\"lux_above\":8}}";

    private static String mediaPlayer(String id, String path) {
        AgentAction.entityId(id, path);
        if (!id.startsWith("media_player.")) throw new IllegalArgumentException(path + ": must be a media_player");
        return id;
    }
    private static JSONArray array(JSONObject o, String key, boolean required) {
        Object v = o.opt(key);
        if (v == null) { if (required) throw new IllegalArgumentException("agent." + key + ": required"); return null; }
        if (!(v instanceof JSONArray)) throw new IllegalArgumentException("agent." + key + ": must be a list");
        return (JSONArray) v;
    }
    private static JSONObject object(Object v, String path) {
        if (!(v instanceof JSONObject)) throw new IllegalArgumentException(path + ": must be an object");
        return (JSONObject) v;
    }
    private static String string(JSONObject o, String key, String path) {
        Object v = o.opt(key);
        if (!(v instanceof String) || ((String) v).isEmpty()) throw new IllegalArgumentException(path + "." + key + ": must be a non-empty string");
        return (String) v;
    }
    private static double number(JSONObject o, String key, double def, String path) {
        if (!o.has(key)) return def;
        Object v = o.opt(key);
        if (!(v instanceof Number)) throw new IllegalArgumentException(path + "." + key + ": must be a number");
        return ((Number) v).doubleValue();
    }
}
