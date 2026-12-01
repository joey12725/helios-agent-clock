package io.github.joey12725.helios.agent.home;

import static org.junit.Assert.*;

import java.lang.reflect.Method;
import org.junit.Test;

public class AgentUxLayoutTest {

    @Test public void homeScreenHasNoAvatarSlotWhileCallScreenOwnsIt() throws Exception {
        for (Method m : AgentHomeView.class.getDeclaredMethods()) {
            assertNotEquals("AgentHomeView must not expose an avatar slot", "getAvatarSlot", m.getName());
        }
        assertNotNull(AgentCallScreen.class.getMethod("getAvatarSlot"));
    }

    @Test public void buttonRowFitsOneToSixButtonsWithoutOverlapOrNegativeGap() {
        float[] widths = {728f, 600f, 520f, 440f, 320f};
        for (float colW : widths) {
            for (int n = 1; n <= AgentHomeConfig.MAX_BUTTONS; n++) {
                AgentHomeView.ButtonRow row = AgentHomeView.computeButtonRow(n, colW);
                assertTrue("n=" + n + " colW=" + colW + " size=" + row.size, row.size > 0f);
                assertTrue("n=" + n + " colW=" + colW + " gap=" + row.gap, row.gap >= 0f);
                assertTrue("n=" + n + " colW=" + colW + " width=" + row.width, row.width <= colW + 0.01f);
                assertEquals(n * row.size + (n - 1) * row.gap, row.width, 0.01f);
                // Adjacent buttons never overlap
                for (int i = 0; i < n - 1; i++) {
                    float right = i * (row.size + row.gap) + row.size;
                    float nextLeft = (i + 1) * (row.size + row.gap);
                    assertTrue("overlap for n=" + n + " colW=" + colW, right <= nextLeft + 0.001f);
                }
            }
        }
        // Full 800x480 home column (728u) keeps all 1..6 buttons at full 92u size
        for (int n = 1; n <= AgentHomeConfig.MAX_BUTTONS; n++) {
            AgentHomeView.ButtonRow row = AgentHomeView.computeButtonRow(n, 728f);
            assertEquals(AgentButton.SIZE, row.size, 0.01f);
            assertTrue(row.gap >= AgentHomeView.MIN_BUTTON_GAP || n == 1);
        }
        // Narrow column shrinks buttons cleanly while keeping positive gap
        AgentHomeView.ButtonRow tight = AgentHomeView.computeButtonRow(6, 440f);
        assertTrue(tight.size < AgentButton.SIZE);
        assertTrue(tight.gap > 0f);
        assertTrue(tight.width <= 440.01f);
    }

    @Test public void callScreenAuraDecaysSmoothlyToZero() {
        assertEquals(0f, AgentCallScreen.decayLevel(0f, 16), 0f);
        assertEquals(0f, AgentCallScreen.decayLevel(AgentCallScreen.AURA_EPSILON, 16), 0f);
        assertEquals(0.9f, AgentCallScreen.decayLevel(0.9f, 0), 1e-6f);

        float level = 0.9f;
        for (int frame = 0; frame < 60; frame++) {
            float next = AgentCallScreen.decayLevel(level, 16);
            assertTrue("aura must decay monotonically", next <= level);
            level = next;
        }
        assertEquals("aura must settle to exact 0 within ~1s", 0f, level, 0f);
    }

    @Test public void callScreenGeometryFitsRightMarginAndLargerMuteButton() {
        assertTrue("mute button should be ~80px", AgentCallScreen.MUTE_SIZE >= 78f);
        float panelRight = AgentHomeView.W - AgentCallScreen.RIGHT_MARGIN;
        assertTrue("right margin leaves space before 800px edge", panelRight < AgentHomeView.W);
        float captionStart = AgentCallScreen.PANEL_X + AgentCallScreen.DOT_OFFSET;
        assertTrue("caption has generous width inside right margin", panelRight - captionStart >= 200f);
        float buttonsTotal = AgentCallScreen.MUTE_SIZE + AgentCallScreen.BTN_GAP + AgentCallScreen.HANGUP_SIZE;
        assertTrue("mute + gap + hangup fit cleanly inside right panel", buttonsTotal <= panelRight - AgentCallScreen.PANEL_X);
    }

    @Test public void mediaPillDesignHeightIsSixtyUnits() {
        assertEquals(60f, AgentMediaBar.DESIGN_H, 0.01f);
    }

    @Test public void clockShrinksOnlyWhenTheAlarmBlockWouldNotFit() {
        assertEquals(1f, AgentHomeView.clockScale(170, 60, 260), 0f);
        assertEquals(1f, AgentHomeView.clockScale(170, 60, 230), 0f);
        float s = AgentHomeView.clockScale(170, 60, 210);
        assertEquals(150f / 170f, s, 1e-4f);
        assertTrue(170 * s + 60 <= 210.001f);
        assertEquals(AgentHomeView.MIN_CLOCK_SCALE, AgentHomeView.clockScale(170, 60, 80), 0f);
        assertEquals(1f, AgentHomeView.clockScale(0, 60, 10), 0f);
    }

    @Test public void alarmSheetPillGrid() {
        assertArrayEquals(new int[]{1, 1}, AgentAlarmSheet.grid(1));
        assertArrayEquals(new int[]{2, 1}, AgentAlarmSheet.grid(2));
        assertArrayEquals(new int[]{3, 1}, AgentAlarmSheet.grid(3));
        assertArrayEquals(new int[]{2, 2}, AgentAlarmSheet.grid(4));
        assertArrayEquals(new int[]{0, 0}, AgentAlarmSheet.grid(0));
        // 3 pills of the 680-unit card stay wide enough for a long label such as "Bedroom alarm off"
        float pw = (AgentAlarmSheet.CARD_W - 2 * AgentAlarmSheet.PAD - 2 * AgentAlarmSheet.GAP) / 3;
        assertTrue(pw >= 190f);
    }
}
