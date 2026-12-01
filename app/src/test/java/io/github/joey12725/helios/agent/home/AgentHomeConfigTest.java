package io.github.joey12725.helios.agent.home;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

public class AgentHomeConfigTest {
    static final String MIN = "{\"version\":1,\"buttons\":[{\"id\":\"a\",\"icon\":\"mdi:phone\",\"tap\":{\"call\":\"normal\"}}]}";

    static String doc(String buttons, String extra) {
        return "{\"version\":1,\"buttons\":[" + buttons + "]" + (extra == null ? "" : "," + extra) + "}";
    }

    static void rejects(String json, String fragment) {
        try { AgentHomeConfig.parse(json); fail("accepted: " + json); }
        catch (IllegalArgumentException e) { assertTrue(e.getMessage(), e.getMessage().contains(fragment)); }
    }

    @Test public void defaultsParseAsTheExampleLayout() {
        AgentHomeConfig c = AgentHomeConfig.defaults();
        assertEquals("Assistant", c.name);
        assertEquals(5, c.buttons.size());
        assertEquals("lights-off", c.buttons.get(0).id);
        assertEquals("script.agent_clock_lights_off", c.buttons.get(0).tap.steps.get(0).entityId);
        assertTrue(c.buttons.get(0).hasHold());
        assertEquals(2, c.buttons.get(0).hold.steps.size());
        assertEquals("script", c.buttons.get(0).hold.steps.get(0).domain);
        assertEquals("script.agent_clock_lights_off", c.buttons.get(0).hold.steps.get(0).entityId);
        assertEquals("goodnight", c.buttons.get(0).hold.steps.get(1).opening());
        assertNull(c.button("call-agent").tap.steps.get(0).opening());
        assertTrue(c.button("call-agent").tap.steps.get(0).isCall());
        assertFalse(c.button("warm-white").hasHold());
        assertEquals("script.agent_clock_warm_white", c.button("warm-white").tap.steps.get(0).entityId);
        assertEquals("script.agent_clock_colorful", c.button("colorful").tap.steps.get(0).entityId);
        assertEquals("mdi:music", c.button("music").icon);
        assertEquals("script.agent_clock_play_music", c.button("music").tap.steps.get(0).entityId);
        assertEquals("[lavender, aqua, warm, holo, pink]", accents(c));
        assertEquals("[media_player.bedroom_tv, media_player.living_room_tv, media_player.smart_clock]", c.mediaPlayers.toString());
        assertEquals("[media_player.bedroom_tv, media_player.smart_clock]", c.localPlayers.toString());
        assertEquals(1, c.volumeRoutes.size());
        assertEquals("media_player.bedroom_tv", c.volumeRoutes.get(0).whenPlaying);
        assertEquals("media_player.volume_up", c.volumeRoutes.get(0).up.steps.get(0).domain + "." + c.volumeRoutes.get(0).up.steps.get(0).service);
        assertEquals(3f, c.night.luxBelow, 0);
        assertNull(c.night.entity);
    }

    private static String accents(AgentHomeConfig c) {
        java.util.List<String> l = new java.util.ArrayList<>();
        for (AgentHomeConfig.Button b : c.buttons) l.add(b.accent);
        return l.toString();
    }

    static String exampleJson() throws Exception {
        java.io.InputStream in = AgentHomeConfigTest.class.getClassLoader().getResourceAsStream("agent/example-agent.json");
        assertNotNull("agent/example-agent.json missing (uv run tools/check_examples.py --write)", in);
        try (java.util.Scanner s = new java.util.Scanner(in, "UTF-8").useDelimiter("\\A")) { return s.hasNext() ? s.next() : ""; }
    }

    /** The built-in layout is the example dashboard's agent section without its alarm (tools/check_examples.py keeps the JSON copy current). */
    @Test public void defaultsMatchExampleDashboard() throws Exception {
        AgentHomeConfig example = AgentHomeConfig.parse(exampleJson());
        AgentHomeConfig c = AgentHomeConfig.defaults();
        assertEquals(example.name, c.name);
        assertEquals(example.mediaPlayers, c.mediaPlayers);
        assertEquals(example.localPlayers, c.localPlayers);
        assertEquals(example.buttons.size(), c.buttons.size());
        for (int i = 0; i < c.buttons.size(); i++) {
            AgentHomeConfig.Button a = example.buttons.get(i), b = c.buttons.get(i);
            assertEquals(a.id, b.id);
            assertEquals(a.icon, b.icon);
            assertEquals(a.tap.steps.size(), b.tap.steps.size());
            for (int j = 0; j < a.tap.steps.size(); j++) assertEquals(a.tap.steps.get(j).entityId, b.tap.steps.get(j).entityId);
            assertEquals(a.hasHold(), b.hasHold());
        }
        assertEquals(example.volumeRoutes.size(), c.volumeRoutes.size());
        assertEquals(example.night.luxBelow, c.night.luxBelow, 0);
        assertNotNull(example.alarm);
        assertEquals("sensor.agent_clock_next_alarm", example.alarm.entity);
        assertEquals(4, example.alarm.actions.size());
    }

    @Test public void nameIsOptionalAndBounded() {
        assertEquals("Assistant", AgentHomeConfig.parse(MIN).name);
        assertEquals("Nova", AgentHomeConfig.parse(doc(BTN, "\"name\":\" Nova \"")).name);
        rejects(doc(BTN, "\"name\":\"\""), "agent.name");
        rejects(doc(BTN, "\"name\":\"abcdefghijklmnopqrstuvwxyz\""), "agent.name");
    }

    @Test public void minimalDocument() {
        AgentHomeConfig c = AgentHomeConfig.parse(MIN);
        assertEquals(1, c.buttons.size());
        assertTrue(c.mediaPlayers.isEmpty());
        assertTrue(c.volumeRoutes.isEmpty());
        assertEquals(8f, c.night.luxAbove, 0);
        assertEquals("lavender", c.buttons.get(0).accent); // palette order when no accent is given
    }

    @Test public void fromLovelaceReadsSiblingOfHelios() throws Exception {
        JSONObject lovelace = new JSONObject("{\"views\":[],\"helios\":{\"version\":6},\"agent\":" + MIN + "}");
        assertEquals("a", AgentHomeConfig.fromLovelace(lovelace).buttons.get(0).id);
        assertNull(AgentHomeConfig.fromLovelace(new JSONObject("{\"helios\":{}}")));
        assertNull(AgentHomeConfig.fromLovelace(null));
    }

    @Test public void actionListsFlattenInOrder() throws Exception {
        AgentHomeConfig c = AgentHomeConfig.parse(doc("{\"id\":\"x\",\"icon\":\"mdi:phone\",\"tap\":["
            + "{\"service\":\"light.turn_off\",\"entity_id\":[\"light.a\",\"light.b\"]},"
            + "[{\"service\":\"script.turn_on\",\"entity_id\":[\"script.one\"]},{\"call\":\"goodnight\"}],"
            + "{\"service\":\"notify.x\",\"data\":{\"message\":\"hi\"}}]}", null));
        AgentAction a = c.buttons.get(0).tap;
        assertEquals(4, a.steps.size());
        AgentAction.Step multi = a.steps.get(0);
        assertNull(multi.entityId);
        assertEquals(2, multi.data.getJSONArray("entity_id").length());
        assertEquals("script.one", a.steps.get(1).entityId); // single-element list collapses to a target
        assertEquals("goodnight", a.steps.get(2).call);
        assertEquals("hi", a.steps.get(3).data.getString("message"));
        assertTrue(a.hasCall());
    }

    @Test public void holdIsOptionalAndSeparateFromTap() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc(
            "{\"id\":\"t\",\"icon\":\"mdi:a\",\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.a\"}},"
            + "{\"id\":\"h\",\"icon\":\"mdi:b\",\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.a\"},\"hold\":{\"call\":\"goodnight\"}}", null));
        assertFalse(c.button("t").hasHold());
        assertTrue(c.button("h").hasHold());
        assertFalse(c.button("h").tap.hasCall());
        assertTrue(c.button("h").hold.hasCall());
    }

    @Test public void rejectsBadDocuments() {
        rejects("{\"version\":2,\"buttons\":[]}", "agent.version");
        rejects("{\"version\":1}", "agent.buttons");
        rejects(doc("", null), "1-6");
        rejects("{\"version\":1,\"buttons\":[{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}],\"extra\":1}", "unknown key \"extra\"");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\"}", null), ".tap: required");
        rejects(doc("{\"id\":\"a\",\"icon\":\"phone\",\"tap\":{\"call\":\"normal\"}}", null), ".icon");
        rejects(doc("{\"id\":\"A B\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}", null), ".id");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}},{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}", null), "duplicate");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"party\"}}", null), "goodnight");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"service\":\"turn_on\"}}", null), "domain.service");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"service\":\"light.turn_on\",\"target\":{}}}", null), "unknown key \"target\"");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"service\":\"light.turn_on\",\"entity_id\":\"lamp\"}}", null), "not an entity id");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":[]}", null), "empty action");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"accent\":\"orange\",\"tap\":{\"call\":\"normal\"}}", null), ".accent");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}", "\"media_players\":[\"light.x\"]"), "media_player");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}",
            "\"volume_routes\":[{\"when_playing\":\"media_player.tv\",\"up\":{\"call\":\"normal\"},\"down\":{\"service\":\"a.b\"}}]"), "cannot start a call");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}", "\"night\":{\"lux_below\":9,\"lux_above\":8}"), "lux_below < lux_above");
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i < 17; i++) many.append(i == 0 ? "" : ",").append("{\"service\":\"a.b\"}");
        rejects(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":" + many + "]}", null), "steps");
    }

    @Test public void mediaPlayerPriorityPrefersPlayingThenPaused() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}",
            "\"media_players\":[\"media_player.bedroom_tv\",\"media_player.living_room_tv\",\"media_player.puck\"]"));
        LiveStates s = new LiveStates();
        assertNull(c.selectMediaPlayer(s));
        s.put("media_player.bedroom_tv", "idle", null);
        s.put("media_player.living_room_tv", "paused", null);
        assertEquals("media_player.living_room_tv", c.selectMediaPlayer(s));
        s.put("media_player.puck", "playing", null);
        assertEquals("media_player.puck", c.selectMediaPlayer(s)); // playing beats a higher-priority paused player
        s.put("media_player.bedroom_tv", "playing", null);
        assertEquals("media_player.bedroom_tv", c.selectMediaPlayer(s));
        s.put("media_player.bedroom_tv", "unavailable", null);
        s.put("media_player.puck", "off", null);
        assertEquals("media_player.living_room_tv", c.selectMediaPlayer(s));
    }

    @Test public void stalePausedPlayerIsIgnoredAfterFifteenMinutes() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}",
            "\"media_players\":[\"media_player.bedroom_tv\",\"media_player.living_room_tv\"]"));
        LiveStates s = new LiveStates();
        long now = 1_700_000_000_000L;
        // Paused 20 minutes ago -> stale, ignored
        s.put("media_player.bedroom_tv", "paused", null, now - 20 * 60 * 1000L);
        assertNull(c.selectMediaPlayer(s, now));
        // Secondary player paused 5 minutes ago -> selected
        s.put("media_player.living_room_tv", "paused", null, now - 5 * 60 * 1000L);
        assertEquals("media_player.living_room_tv", c.selectMediaPlayer(s, now));
        // Exactly at 15 min boundary -> still allowed; 1 ms past -> stale
        s.put("media_player.bedroom_tv", "paused", null, now - AgentHomeConfig.PAUSED_STALE_MS);
        assertEquals("media_player.bedroom_tv", c.selectMediaPlayer(s, now));
        s.put("media_player.bedroom_tv", "paused", null, now - AgentHomeConfig.PAUSED_STALE_MS - 1L);
        assertEquals("media_player.living_room_tv", c.selectMediaPlayer(s, now));
        // Playing always wins regardless of old lastChanged
        s.put("media_player.bedroom_tv", "playing", null, now - 60 * 60 * 1000L);
        assertEquals("media_player.bedroom_tv", c.selectMediaPlayer(s, now));
        // Unknown lastChanged (0) on paused is treated as recent
        s.put("media_player.bedroom_tv", "paused", null, 0L);
        assertEquals("media_player.bedroom_tv", c.selectMediaPlayer(s, now));
        assertEquals(0L, s.lastChanged("media_player.bedroom_tv"));
    }

    @Test public void roomLabelOmitsLocalPlayersAndFormatsOtherRooms() {
        AgentHomeConfig c = AgentHomeConfig.defaults();
        assertEquals("", c.roomLabel("media_player.bedroom_tv", "Bedroom TV"));
        assertEquals("", c.roomLabel("media_player.smart_clock", "Smart clock"));
        assertEquals("", AgentHomeConfig.roomLabelForPlayer("media_player.kitchen_clock", "Kitchen Clock"));
        assertEquals("", AgentHomeConfig.roomLabelForPlayer("media_player.kitchen_clock_2", "Kitchen clock"));
        assertEquals("Living Room", c.roomLabel("media_player.living_room_tv", "Living Room TV"));
        assertEquals("Living Room", AgentHomeConfig.roomLabelForPlayer("media_player.living_room_tv", ""));
        assertEquals("Kitchen", AgentHomeConfig.roomLabelForPlayer("media_player.kitchen_speaker", "Kitchen Speaker"));
        assertEquals("Office Satellite", AgentHomeConfig.roomLabelForPlayer("media_player.voice_satellite_1234", "Office Satellite"));
        assertEquals("Bedroom", AgentHomeConfig.roomLabelForPlayer("media_player.bedroom_tv", "Bedroom TV")); // not local without the config
    }

    @Test public void entitiesToSubscribe() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc("{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}",
            "\"media_players\":[\"media_player.a\"],\"volume_routes\":[{\"when_playing\":\"media_player.b\",\"up\":{\"service\":\"x.y\"},\"down\":{\"service\":\"x.z\"}}],"
            + "\"night\":{\"entity\":\"binary_sensor.agent_sleep_hold\"}"));
        assertEquals("[media_player.a, media_player.b, binary_sensor.agent_sleep_hold]", c.entities().toString());
    }

    @Test public void nightHysteresis() {
        AgentHomeConfig.Night n = AgentHomeConfig.defaults().night;
        assertFalse(n.next(false, 5));
        assertTrue(n.next(false, 3));
        assertTrue(n.next(true, 7.9f));
        assertFalse(n.next(true, 8));
        assertTrue(n.next(true, Float.NaN));
    }

    // ------------------------------------------------------------------ alarm

    static final String BTN = "{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}";
    static final String ALARM = "\"alarm\":{\"entity\":\"sensor.next_alarm\",\"actions\":["
        + "{\"id\":\"week-early\",\"label\":\"Early week\",\"icon\":\"mdi:alarm\",\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.alarm_week_early\"},\"active\":{\"attribute\":\"week_type\",\"value\":\"early\"}},"
        + "{\"id\":\"week-standard\",\"label\":\"Late week\",\"icon\":\"mdi:alarm\",\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.alarm_week_late\"},\"active\":{\"attribute\":\"week_type\",\"value\":\"standard\"}},"
        + "{\"id\":\"sleep-in\",\"label\":\"Sleep in tomorrow\",\"icon\":\"mdi:sleep\",\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.alarm_sleep_in_toggle\"},\"active\":{\"attribute\":\"sleep_in\",\"value\":true}}]}";

    static String alarm(String actions) { return "\"alarm\":{\"entity\":\"sensor.next_alarm\",\"actions\":[" + actions + "]}"; }
    static String act(String id) { return "{\"id\":\"" + id + "\",\"label\":\"L\",\"tap\":{\"service\":\"script.turn_on\",\"entity_id\":\"script.x\"}}"; }

    @Test public void alarmIsOptional() {
        assertNull(AgentHomeConfig.parse(MIN).alarm);
        assertNull(AgentHomeConfig.defaults().alarm);
        assertFalse(AgentHomeConfig.defaults().entities().contains("sensor.next_alarm"));
    }

    @Test public void alarmParses() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc(BTN, ALARM));
        assertEquals(1, c.version);
        assertEquals("sensor.next_alarm", c.alarm.entity);
        assertEquals(3, c.alarm.actions.size());
        AgentHomeConfig.AlarmAction early = c.alarm.actions.get(0), sleep = c.alarm.actions.get(2);
        assertEquals("week-early", early.id);
        assertEquals("Early week", early.label);
        assertEquals("mdi:alarm", early.icon);
        assertEquals("script.alarm_week_early", early.tap.steps.get(0).entityId);
        assertEquals("script", early.tap.steps.get(0).domain);
        assertEquals("week_type", early.activeAttribute);
        assertEquals("early", early.activeValue);
        assertEquals(Boolean.TRUE, sleep.activeValue);
        assertEquals("mdi:sleep", sleep.icon);
        // icon and active are optional
        AgentHomeConfig.AlarmAction bare = AgentHomeConfig.parse(doc(BTN, alarm(act("x")))).alarm.actions.get(0);
        assertNull(bare.icon);
        assertNull(bare.activeAttribute);
        assertFalse(bare.isActive(new LiveStates(), "sensor.next_alarm"));
        // 4 actions is the maximum
        assertEquals(4, AgentHomeConfig.parse(doc(BTN, alarm(act("a") + "," + act("b") + "," + act("c") + "," + act("d")))).alarm.actions.size());
    }

    @Test public void alarmAttributesToSubscribe() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc(BTN, alarm("{\"id\":\"x\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"custom_flag\",\"value\":\"on\"}}")));
        assertEquals("[line, week, weekend, mode, week_type, sleep_in, custom_flag]", c.alarm.attributes().toString());
    }

    @Test public void rejectsBadAlarm() {
        rejects(doc(BTN, "\"alarm\":[]"), "agent.alarm: must be an object");
        rejects(doc(BTN, "\"alarm\":{\"entity\":\"sensor.next_alarm\",\"actions\":[" + act("a") + "],\"extra\":1}"), "unknown key \"extra\"");
        rejects(doc(BTN, "\"alarm\":{\"actions\":[" + act("a") + "]}"), "agent.alarm.entity");
        rejects(doc(BTN, "\"alarm\":{\"entity\":\"next_alarm\",\"actions\":[" + act("a") + "]}"), "not an entity id");
        rejects(doc(BTN, "\"alarm\":{\"entity\":\"Sensor.Next\",\"actions\":[" + act("a") + "]}"), "not an entity id");
        rejects(doc(BTN, "\"alarm\":{\"entity\":\"sensor.next_alarm\"}"), "actions: must be a list");
        rejects(doc(BTN, alarm("")), "1-4 actions");
        rejects(doc(BTN, alarm(act("a") + "," + act("b") + "," + act("c") + "," + act("d") + "," + act("e"))), "1-4 actions");
        rejects(doc(BTN, alarm(act("a") + "," + act("a"))), "duplicate");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"call\":\"normal\"}}")), "cannot start a call");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":[{\"service\":\"a.b\"},{\"call\":\"goodnight\"}]}")), "cannot start a call");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\"}")), ".tap: required");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"tap\":{\"service\":\"a.b\"}}")), ".label");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"   \",\"tap\":{\"service\":\"a.b\"}}")), ".label");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"" + new String(new char[41]).replace('\0', 'x') + "\",\"tap\":{\"service\":\"a.b\"}}")), ".label");
        rejects(doc(BTN, alarm("{\"id\":\"A\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"}}")), ".id");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"icon\":\"alarm\",\"tap\":{\"service\":\"a.b\"}}")), ".icon");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"hold\":{\"service\":\"a.b\"}}")), "unknown key \"hold\"");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"x\"}}")), ".active.value");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"x\",\"value\":1}}")), ".active.value");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"x\",\"value\":null}}")), ".active.value");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"value\":true}}")), ".active.attribute");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"Bad Attr\",\"value\":true}}")), ".active.attribute");
        rejects(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"x\",\"value\":true,\"op\":\"eq\"}}")), "unknown key \"op\"");
    }

    @Test public void entitiesIncludeTheAlarmEntity() {
        AgentHomeConfig c = AgentHomeConfig.parse(doc(BTN, "\"media_players\":[\"media_player.a\"]," + ALARM));
        assertEquals("[media_player.a, sensor.next_alarm]", c.entities().toString());
    }

    @Test public void alarmActiveMatchesJsonAndStringifiedAttributes() throws Exception {
        AgentHomeConfig.Alarm a = AgentHomeConfig.parse(doc(BTN, ALARM)).alarm;
        AgentHomeConfig.AlarmAction early = a.actions.get(0), standard = a.actions.get(1), sleep = a.actions.get(2);
        LiveStates s = new LiveStates();
        assertFalse(early.isActive(s, a.entity)); // entity never seen
        s.put(a.entity, "Tomorrow 7:00", new JSONObject().put("week_type", "early").put("sleep_in", false));
        assertTrue(early.isActive(s, a.entity));
        assertFalse(standard.isActive(s, a.entity));
        assertFalse(sleep.isActive(s, a.entity));
        s.put(a.entity, "Tomorrow 8:30", new JSONObject().put("week_type", "standard").put("sleep_in", true));
        assertFalse(early.isActive(s, a.entity));
        assertTrue(standard.isActive(s, a.entity));
        assertTrue(sleep.isActive(s, a.entity));
        // the shared HA subscription hands attributes over as strings (EntityStates keeps String.valueOf)
        s.put(a.entity, "Tomorrow 8:30", new JSONObject().put("week_type", "off").put("sleep_in", "true"));
        assertTrue(sleep.isActive(s, a.entity));
        assertFalse(standard.isActive(s, a.entity));
        s.put(a.entity, "Tomorrow 8:30", new JSONObject().put("sleep_in", "false"));
        assertFalse(sleep.isActive(s, a.entity));
        // a string "true" in the config only matches the string/boolean "true", never "True"
        AgentHomeConfig.AlarmAction str = AgentHomeConfig.parse(doc(BTN, alarm("{\"id\":\"a\",\"label\":\"L\",\"tap\":{\"service\":\"a.b\"},\"active\":{\"attribute\":\"mode\",\"value\":\"Gentle\"}}"))).alarm.actions.get(0);
        s.put(a.entity, "x", new JSONObject().put("mode", "Gentle"));
        assertTrue(str.isActive(s, a.entity));
        s.put(a.entity, "x", new JSONObject().put("mode", "gentle"));
        assertFalse(str.isActive(s, a.entity));
        s.put(a.entity, "x", new JSONObject().put("mode", JSONObject.NULL));
        assertFalse(str.isActive(s, a.entity));
    }

    @Test public void alarmLineUsesLineAttributeThenStateAndHidesWhenUnavailable() throws Exception {
        AgentHomeConfig.Alarm a = AgentHomeConfig.parse(doc(BTN, ALARM)).alarm;
        LiveStates s = new LiveStates();
        assertNull(a.line(s));
        s.put(a.entity, "Tomorrow 7:00", new JSONObject().put("line", "Alarm tomorrow 7:00 · Weekend off").put("week", "This week: early (6:45)").put("weekend", "Weekend: no alarm"));
        assertEquals("Alarm tomorrow 7:00 · Weekend off", a.line(s));
        assertEquals("This week: early (6:45)", a.text(s, "week"));
        assertEquals("Weekend: no alarm", a.text(s, "weekend"));
        assertNull(a.text(s, "mode"));
        s.put(a.entity, "Tomorrow 7:00", new JSONObject().put("line", "  "));
        assertEquals("Tomorrow 7:00", a.line(s));
        s.put(a.entity, "Tomorrow 7:00", null);
        assertEquals("Tomorrow 7:00", a.line(s)); // no attributes: the state is the line
        s.put(a.entity, null, null); // entity removed from HA
        assertNull(a.line(s));
        s.put(a.entity, "unavailable", new JSONObject().put("line", "stale"));
        assertNull(a.line(s));
        s.put(a.entity, "unknown", new JSONObject().put("line", "stale"));
        assertNull(a.line(s));
        s.put(a.entity, "", new JSONObject());
        assertNull(a.line(s));
    }

    @Test public void fromLovelaceWithAndWithoutAlarm() throws Exception {
        JSONObject with = new JSONObject("{\"helios\":{\"version\":6},\"agent\":" + doc(BTN, ALARM) + "}");
        assertEquals("sensor.next_alarm", AgentHomeConfig.fromLovelace(with).alarm.entity);
        JSONObject without = new JSONObject("{\"helios\":{\"version\":6},\"agent\":" + AgentHomeConfig.DEFAULTS_JSON + "}");
        assertNull(AgentHomeConfig.fromLovelace(without).alarm);
    }
}
