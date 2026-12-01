package io.github.joey12725.helios.agent;

import static org.junit.Assert.*;

import org.junit.Test;

public class AgentNightTest {
    @Test public void dayByDefault() {
        assertFalse(new AgentNight().night());
    }

    @Test public void luxHysteresis() {
        AgentNight n = new AgentNight();
        n.configure(3, 8, null);
        n.lux(5); assertFalse(n.night());
        n.lux(3); assertTrue("enters at lux_below", n.night());
        n.lux(7); assertTrue("stays inside the gap", n.night());
        n.lux(8); assertFalse("leaves at lux_above", n.night());
        n.lux(Float.NaN); assertFalse(n.night());
        n.lux(-1); assertFalse("unknown readings change nothing", n.night());
    }

    @Test public void entityOnForcesNightAndOtherEntitiesAreIgnored() {
        AgentNight n = new AgentNight();
        n.configure(3, 8, "binary_sensor.night_mode");
        n.lux(200);
        n.entityState("binary_sensor.other", "on");
        assertFalse(n.night());
        n.entityState("binary_sensor.night_mode", "on");
        assertTrue(n.night());
        n.entityState("binary_sensor.night_mode", "unavailable");
        assertFalse(n.night());
    }

    @Test public void screensaverAsleepAlwaysMeansNight() {
        AgentNight n = new AgentNight();
        n.lux(500);
        n.asleep(true);
        assertTrue(n.night());
        assertTrue(n.isAsleep());
        n.asleep(false);
        assertFalse(n.night());
    }

    @Test public void newThresholdsRelatchTheLastReading() {
        AgentNight n = new AgentNight();
        n.configure(3, 8, null);
        n.lux(10);
        assertFalse(n.night());
        n.configure(12, 20, null);
        assertTrue(n.night());
    }

    @Test public void changingTheEntityDropsItsOldState() {
        AgentNight n = new AgentNight();
        n.configure(3, 8, "binary_sensor.a");
        n.entityState("binary_sensor.a", "on");
        assertTrue(n.night());
        n.configure(3, 8, "binary_sensor.b");
        assertFalse(n.night());
    }

    @Test public void forgetLuxClearsTheRoomReading() {
        AgentNight n = new AgentNight();
        n.lux(0);
        assertTrue(n.night());
        n.forgetLux();
        assertFalse(n.night());
    }

    @Test public void invalidThresholdsAreIgnored() {
        AgentNight n = new AgentNight();
        n.configure(8, 3, null);
        n.lux(3);
        assertTrue("defaults (3/8) still apply", n.night());
    }
}
