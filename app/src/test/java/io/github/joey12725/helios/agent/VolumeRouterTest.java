package io.github.joey12725.helios.agent;

import static org.junit.Assert.*;

import io.github.joey12725.helios.agent.home.AgentHomeConfig;
import io.github.joey12725.helios.agent.home.AgentHomeView;
import io.github.joey12725.helios.agent.home.LiveStates;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

public class VolumeRouterTest {
    static final int UP = VolumeRouter.KEYCODE_VOLUME_UP, DOWN = VolumeRouter.KEYCODE_VOLUME_DOWN;
    final List<String> log = new ArrayList<>();
    final LiveStates states = new LiveStates();
    final long[] now = {10_000};
    VolumeRouter router;

    @Before public void setUp() {
        AgentHomeConfig cfg = AgentHomeConfig.parse("{\"version\":1,\"buttons\":[{\"id\":\"a\",\"icon\":\"mdi:a\",\"tap\":{\"call\":\"normal\"}}],"
            + "\"volume_routes\":["
            + "{\"when_playing\":\"media_player.bedroom_tv\",\"up\":{\"service\":\"script.tv_remote_key\",\"data\":{\"key\":\"vol_up\"}},\"down\":{\"service\":\"script.tv_remote_key\",\"data\":{\"key\":\"vol_down\"}}},"
            + "{\"when_playing\":\"media_player.living_room_tv\",\"up\":{\"service\":\"media_player.volume_up\",\"entity_id\":\"media_player.living_room_tv\"},\"down\":{\"service\":\"media_player.volume_down\",\"entity_id\":\"media_player.living_room_tv\"}}]}");
        router = new VolumeRouter(cfg, states, new AgentHomeView.Actions() {
            @Override public void callService(String d, String s, String e, JSONObject data) { log.add(d + "." + s + (e == null ? "" : ":" + e) + (data.has("key") ? ":" + data.optString("key") : "")); }
            @Override public void startCall(String opening) { fail(); }
            @Override public void hangup() { fail(); }
        });
        router.setClock(new VolumeRouter.Clock() { @Override public long now() { return now[0]; } });
    }

    @Test public void nothingPlayingLeavesKeysToTheClock() {
        assertFalse(router.onKey(UP, true));
        assertFalse(router.onKey(UP, false));
        states.put("media_player.bedroom_tv", "paused", null);
        assertFalse(router.onKey(DOWN, true));
        assertTrue(log.isEmpty());
    }

    @Test public void otherKeysAreIgnored() {
        states.put("media_player.bedroom_tv", "playing", null);
        assertFalse(router.onKey(4, true)); // KEYCODE_BACK
    }

    @Test public void playingRoutesToThatPlayersActionsAndConsumesTheUp() {
        states.put("media_player.living_room_tv", "playing", null);
        assertTrue(router.onKey(UP, true));
        assertTrue(router.onKey(UP, false));
        now[0] += 500;
        assertTrue(router.onKey(DOWN, true));
        assertEquals("[media_player.volume_up:media_player.living_room_tv, media_player.volume_down:media_player.living_room_tv]", log.toString());
    }

    @Test public void firstPlayingRouteInConfigOrderWins() {
        states.put("media_player.living_room_tv", "playing", null);
        states.put("media_player.bedroom_tv", "playing", null);
        assertEquals("media_player.bedroom_tv", router.activeRoute().whenPlaying);
        assertTrue(router.onKey(UP, true));
        assertEquals("[script.tv_remote_key:vol_up]", log.toString());
    }

    @Test public void autoRepeatIsThrottledButStillConsumed() {
        states.put("media_player.bedroom_tv", "playing", null);
        assertTrue(router.onKey(UP, true));
        now[0] += 50;
        assertTrue(router.onKey(UP, true));
        now[0] += VolumeRouter.REPEAT_MS;
        assertTrue(router.onKey(UP, true));
        assertEquals(2, log.size());
    }

    @Test public void upAfterPlaybackStopsIsStillConsumedOnce() {
        states.put("media_player.bedroom_tv", "playing", null);
        assertTrue(router.onKey(DOWN, true));
        states.put("media_player.bedroom_tv", "paused", null);
        assertTrue(router.onKey(DOWN, false)); // the matching up of a consumed down
        assertFalse(router.onKey(DOWN, false));
        assertFalse(router.onKey(DOWN, true));
    }

    @Test public void listenerHearsTheResult() {
        final List<String> heard = new ArrayList<>();
        router.setListener(new VolumeRouter.Listener() { @Override public void onRouted(String p, boolean up, boolean ok) { heard.add(p + ":" + up + ":" + ok); } });
        states.put("media_player.bedroom_tv", "playing", null);
        router.onKey(DOWN, true);
        assertEquals("[media_player.bedroom_tv:false:true]", heard.toString());
    }
}
