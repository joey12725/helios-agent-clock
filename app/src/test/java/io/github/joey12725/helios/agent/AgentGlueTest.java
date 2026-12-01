package io.github.joey12725.helios.agent;

import static org.junit.Assert.*;

import io.github.joey12725.helios.agent.avatar.PosePack;
import java.util.Arrays;
import org.junit.Test;

public class AgentGlueTest {
    @Test public void callStatesMapToAvatarStates() {
        assertEquals("call_connecting", AgentGlue.avatarStateForCall("connecting"));
        assertEquals("listening", AgentGlue.avatarStateForCall("ready"));
        assertEquals("listening", AgentGlue.avatarStateForCall("listening"));
        assertEquals("thinking", AgentGlue.avatarStateForCall("thinking"));
        assertEquals("speaking", AgentGlue.avatarStateForCall("agent_speaking"));
        assertEquals("ended", AgentGlue.avatarStateForCall("ending"));
        assertNull(AgentGlue.avatarStateForCall("something_new"));
        assertNull(AgentGlue.avatarStateForCall(null));
    }

    @Test public void assistVoiceStatesMapToAvatarStates() {
        assertEquals("listening", AgentGlue.avatarStateForVoice("listening"));
        assertEquals("thinking", AgentGlue.avatarStateForVoice("processing"));
        assertEquals("speaking", AgentGlue.avatarStateForVoice("responding"));
        assertEquals("error", AgentGlue.avatarStateForVoice("error"));
        assertEquals("idle", AgentGlue.avatarStateForVoice("idle"));
        assertNull(AgentGlue.avatarStateForVoice(null));
    }

    @Test public void assistVoiceStatesMapToCallScreenStates() {
        assertEquals("listening", AgentGlue.callStateForVoice("listening"));
        assertEquals("thinking", AgentGlue.callStateForVoice("processing"));
        assertEquals("agent_speaking", AgentGlue.callStateForVoice("responding"));
        assertEquals("error", AgentGlue.callStateForVoice("error"));
        assertNull(AgentGlue.callStateForVoice("idle"));
        assertNull(AgentGlue.callStateForVoice(null));
    }

    /** Every state the glue can produce must be one the pose pack knows, or the avatar silently falls back to idle. */
    @Test public void everyMappedStateIsAPosePackState() {
        String[] call = {"connecting", "ready", "listening", "thinking", "agent_speaking", "ending"};
        String[] voice = {"listening", "processing", "responding", "error", "idle"};
        for (String s : call) assertTrue(s, Arrays.asList(PosePack.STATES).contains(AgentGlue.avatarStateForCall(s)));
        for (String s : voice) assertTrue(s, Arrays.asList(PosePack.STATES).contains(AgentGlue.avatarStateForVoice(s)));
        assertTrue(Arrays.asList(PosePack.STATES).contains(AgentGlue.restingState(true)));
        assertTrue(Arrays.asList(PosePack.STATES).contains(AgentGlue.restingState(false)));
    }

    @Test public void restingStateFollowsNight() {
        assertEquals("sleeping", AgentGlue.restingState(true));
        assertEquals("idle", AgentGlue.restingState(false));
    }

    @Test public void talkFlapStaysInRangeAndMoves() {
        float min = 1, max = 0;
        for (long t = 0; t < 4000; t += 40) {
            float v = TalkFlap.level(t);
            assertTrue(v >= 0 && v <= 1);
            min = Math.min(min, v); max = Math.max(max, v);
        }
        assertTrue("mouth must close sometimes", min < 0.05f);
        assertTrue("mouth must open past the lipsync threshold", max > 0.5f);
        assertEquals(0f, TalkFlap.level(-5), 0);
    }

    @Test public void visualizerMillibelsUseTheCallScale() {
        assertEquals(0f, TalkFlap.fromMillibels(-9600), 0);
        assertEquals(0f, TalkFlap.fromMillibels(-5000), 1e-6);
        assertEquals(1f, TalkFlap.fromMillibels(-600), 1e-6);
        assertEquals(1f, TalkFlap.fromMillibels(0), 0);
        assertEquals(0.5f, TalkFlap.fromMillibels(-2800), 1e-6);
    }
}
