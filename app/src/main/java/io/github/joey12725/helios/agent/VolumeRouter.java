package io.github.joey12725.helios.agent;

import io.github.joey12725.helios.agent.home.ActionRunner;
import io.github.joey12725.helios.agent.home.AgentHomeConfig;
import io.github.joey12725.helios.agent.home.AgentHomeView;
import io.github.joey12725.helios.agent.home.LiveStates;
import java.util.HashSet;
import java.util.Set;

/**
 * Hardware volume keys: while a volume route's player is "playing" (e.g. media_player.bedroom_tv), the keys run that
 * route's up/down action (the TV volume) instead of changing the clock. Call from Activity.dispatchKeyEvent (and dialog
 * key listeners) and return its answer; a consumed key-down's matching key-up is consumed too so Android never sees half
 * a press. Auto-repeat is throttled to one action per REPEAT_MS because each TV key goes over ADB.
 */
public final class VolumeRouter {
    public static final int KEYCODE_VOLUME_UP = 24, KEYCODE_VOLUME_DOWN = 25; // android.view.KeyEvent values
    public static final long REPEAT_MS = 400; // each TV step is an ADB round trip in script.helios_tv_volume (mode: queued, max 10)

    public interface Listener { void onRouted(String player, boolean up, boolean ok); }
    public interface Clock { long now(); }

    private AgentHomeConfig config;
    private final LiveStates states;
    private final ActionRunner runner;
    private final Set<Integer> consumed = new HashSet<>();
    private Listener listener;
    private Clock clock = new Clock() { @Override public long now() { return System.nanoTime() / 1_000_000L; } };
    private long lastFire = Long.MIN_VALUE / 2;

    public VolumeRouter(AgentHomeConfig config, LiveStates states, AgentHomeView.Actions actions) {
        this.config = config; this.states = states; this.runner = new ActionRunner(actions);
    }

    public synchronized void setConfig(AgentHomeConfig config) { this.config = config; }
    public synchronized void setListener(Listener l) { listener = l; }
    public synchronized void setClock(Clock c) { clock = c; }

    /** The route the keys would take right now, or null. */
    public synchronized AgentHomeConfig.VolumeRoute activeRoute() { return config == null ? null : config.activeVolumeRoute(states); }

    public synchronized boolean onKey(int keyCode, boolean down) {
        if (keyCode != KEYCODE_VOLUME_UP && keyCode != KEYCODE_VOLUME_DOWN) return false;
        if (!down) return consumed.remove(keyCode);
        final AgentHomeConfig.VolumeRoute route = activeRoute();
        if (route == null) { consumed.remove(keyCode); return false; }
        consumed.add(keyCode);
        long now = clock.now();
        if (now - lastFire < REPEAT_MS) return true;
        lastFire = now;
        final boolean up = keyCode == KEYCODE_VOLUME_UP;
        final Listener l = listener;
        runner.run(up ? route.up : route.down, new ActionRunner.Done() {
            @Override public void done(boolean ok, String error) { if (l != null) l.onRouted(route.whenPlaying, up, ok); }
        });
        return true;
    }
}
