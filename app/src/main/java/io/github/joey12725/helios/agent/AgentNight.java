package io.github.joey12725.helios.agent;

/**
 * Decides the Agent night skin (dark theme + tinted, sleeping avatar). Three inputs, any of which turns it on:
 * <ul>
 *   <li>the upstream screensaver is active ("asleep": ScreensaverPolicy says the night clock is due; the panel is also
 *       dimmed in DARK mode and the first touch only wakes it);</li>
 *   <li>the light sensor, with the agent.night lux hysteresis (enter at or below lux_below, leave at or above lux_above);</li>
 *   <li>agent.night.entity in HA reading "on" (e.g. binary_sensor.climate_night).</li>
 * </ul>
 * The skin never blocks touches by itself; only "asleep" swallows the waking touch (MainActivity). Pure Java.
 */
public final class AgentNight {
    private float luxBelow = 3, luxAbove = 8;
    private String entity;
    private boolean luxNight, entityOn, asleep;
    private float lastLux = Float.NaN;

    /** agent.night thresholds and optional entity; re-latches the last lux reading. */
    public synchronized void configure(float luxBelow, float luxAbove, String entity) {
        if (!(luxBelow >= 0) || !(luxAbove > luxBelow)) return;
        this.luxBelow = luxBelow; this.luxAbove = luxAbove;
        if (entity == null || !entity.equals(this.entity)) entityOn = false;
        this.entity = entity;
        if (!Float.isNaN(lastLux)) relatch(lastLux);
    }

    public synchronized String entity() { return entity; }

    /** A light sensor reading (lux). NaN or a negative value means "unknown" and keeps the current decision. */
    public synchronized void lux(float lux) {
        if (Float.isNaN(lux) || lux < 0) return;
        lastLux = lux;
        relatch(lux);
    }

    /** The activity came back: an old reading says nothing about the room now. */
    public synchronized void forgetLux() { lastLux = Float.NaN; luxNight = false; }

    private void relatch(float lux) {
        if (!luxNight && lux <= luxBelow) luxNight = true;
        else if (luxNight && lux >= luxAbove) luxNight = false;
    }

    /** HA state of agent.night.entity; other entities are ignored. */
    public synchronized void entityState(String entityId, String state) {
        if (entityId != null && entityId.equals(entity)) entityOn = "on".equals(state);
    }

    public synchronized void asleep(boolean on) { asleep = on; }
    public synchronized boolean isAsleep() { return asleep; }

    /** The skin to show now. */
    public synchronized boolean night() { return asleep || luxNight || entityOn; }

    /** For the setup/diagnostics line. */
    public synchronized String describe() {
        return "night=" + night() + " asleep=" + asleep + " lux=" + (Float.isNaN(lastLux) ? "?" : String.valueOf(Math.round(lastLux)))
                + " (<=" + luxBelow + "/>=" + luxAbove + ")" + (entity == null ? "" : " " + entity + "=" + (entityOn ? "on" : "off"));
    }
}
