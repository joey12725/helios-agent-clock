package io.github.joey12725.helios.agent.home;

import static org.junit.Assert.*;

import org.junit.Test;

public class AgentThemeTest {
    @Test public void dayClockIsHighContrast() {
        assertTrue(AgentTheme.contrast(AgentTheme.DAY.timeTop, AgentTheme.DAY.bgTop) >= 12);
        assertTrue(AgentTheme.contrast(AgentTheme.DAY.date, AgentTheme.DAY.bgTop) >= 7);
        assertTrue(AgentTheme.contrast(AgentTheme.DAY.onHangup, AgentTheme.DAY.hangupBottom) >= 3); // WCAG 1.4.11 non-text graphic
    }

    @Test public void dayHasNoPureWhiteText() {
        assertNotEquals(0xFFFFFFFF, AgentTheme.DAY.timeTop);
        assertNotEquals(0xFFFFFFFF, AgentTheme.DAY.title);
    }

    @Test public void nightHasNoBrightColoursAndOutlineOnlyGlass() {
        for (int c : AgentTheme.NIGHT.all()) {
            if ((c >>> 24) == 0) continue;
            assertTrue(Integer.toHexString(c), AgentTheme.luminance(c) < .12);
            assertTrue("R <= 0x80: " + Integer.toHexString(c), ((c >> 16) & 255) <= 0x80);
            assertTrue("G <= 0x80: " + Integer.toHexString(c), ((c >> 8) & 255) <= 0x80);
            assertTrue("B <= 0x80: " + Integer.toHexString(c), (c & 255) <= 0x80);
        }
        assertEquals(0, AgentTheme.NIGHT.glassTop >>> 24);
        assertEquals(0, AgentTheme.NIGHT.glassBottom >>> 24);
        assertTrue((AgentTheme.NIGHT.glassStroke >>> 24) > 0);
        // still readable in the dark, but dim
        double c = AgentTheme.contrast(AgentTheme.NIGHT.timeTop, AgentTheme.NIGHT.bgTop);
        assertTrue(c > 2 && c < 4.5);
        assertTrue("night date contrast >= 1.9", AgentTheme.contrast(AgentTheme.NIGHT.date, AgentTheme.NIGHT.bgTop) >= 1.9);
        assertTrue("night artist contrast >= 1.9", AgentTheme.contrast(AgentTheme.NIGHT.artist, AgentTheme.NIGHT.bgTop) >= 1.9);
        assertTrue("night captionMuted contrast >= 1.9", AgentTheme.contrast(AgentTheme.NIGHT.captionMuted, AgentTheme.NIGHT.bgTop) >= 1.9);
    }

    @Test public void mixEndpointsAndMidpoint() {
        assertSame(AgentTheme.DAY, AgentTheme.mix(AgentTheme.DAY, AgentTheme.NIGHT, 0));
        assertSame(AgentTheme.NIGHT, AgentTheme.mix(AgentTheme.DAY, AgentTheme.NIGHT, 1));
        assertEquals(0xFF808080, AgentTheme.lerp(0xFF000000, 0xFFFFFFFF, .5f));
        assertEquals(0x80, AgentTheme.lerp(0x00000000, 0xFF000000, .5f) >>> 24);
        AgentTheme mid = AgentTheme.mix(AgentTheme.DAY, AgentTheme.NIGHT, .5f);
        assertEquals(AgentTheme.lerp(AgentTheme.DAY.timeTop, AgentTheme.NIGHT.timeTop, .5f), mid.timeTop);
    }

    @Test public void accentsResolve() {
        assertEquals(AgentTheme.AQUA, AgentTheme.DAY.accent("aqua"));
        assertEquals(AgentTheme.WARM, AgentTheme.DAY.accent("warm"));
        assertEquals(AgentTheme.LAVENDER, AgentTheme.DAY.accent("nonsense"));
    }

    @Test public void cssExportCoversEveryToken() {
        assertEquals(40, AgentTheme.DAY.css().size());
        assertEquals("rgba(254,149,232,1.000)", AgentTheme.DAY.css().get("--agent-accent-pink"));
    }
}
