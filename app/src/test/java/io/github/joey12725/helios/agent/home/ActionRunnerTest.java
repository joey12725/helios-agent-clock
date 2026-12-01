package io.github.joey12725.helios.agent.home;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;

public class ActionRunnerTest {
    /** Records calls; results are released by hand so ordering can be checked. */
    static final class Fake implements AgentHomeView.Actions {
        final List<String> log = new ArrayList<>();
        final List<AgentHomeView.Result> pending = new ArrayList<>();
        @Override public void callService(String d, String s, String e, JSONObject data) { fail("4-arg form must not be used"); }
        @Override public void callService(String d, String s, String e, JSONObject data, AgentHomeView.Result r) {
            log.add(d + "." + s + (e == null ? "" : ":" + e)); pending.add(r);
        }
        @Override public void startCall(String opening) { log.add("call:" + opening); }
        @Override public void hangup() { log.add("hangup"); }
    }

    final boolean[] doneOk = new boolean[1];
    final String[] doneErr = new String[1];
    final int[] doneCount = new int[1];
    final ActionRunner.Done done = new ActionRunner.Done() {
        @Override public void done(boolean ok, String error) { doneOk[0] = ok; doneErr[0] = error; doneCount[0]++; }
    };

    static AgentAction hold() { return AgentHomeConfig.defaults().button("lights-off").hold; }

    @Test public void serviceThenCallRunsInOrderAndWaits() {
        Fake f = new Fake();
        new ActionRunner(f).run(hold(), done);
        assertEquals("[script.turn_on:script.agent_clock_lights_off]", f.log.toString()); // call waits for the lights result
        assertEquals(0, doneCount[0]);
        f.pending.get(0).done(true, null);
        assertEquals("[script.turn_on:script.agent_clock_lights_off, call:goodnight]", f.log.toString());
        assertEquals(1, doneCount[0]);
        assertTrue(doneOk[0]);
    }

    @Test public void failedStepStillRunsTheRestButReportsFailure() {
        Fake f = new Fake();
        new ActionRunner(f).run(hold(), done);
        f.pending.get(0).done(false, "timeout");
        assertTrue(f.log.contains("call:goodnight"));
        assertFalse(doneOk[0]);
        assertTrue(doneErr[0].contains("timeout"));
        f.pending.get(0).done(true, null); // a duplicate late answer is ignored
        assertEquals(1, doneCount[0]);
    }

    @Test public void plainCallUsesNullOpening() {
        Fake f = new Fake();
        new ActionRunner(f).run(AgentHomeConfig.defaults().button("call-agent").tap, done);
        assertEquals("[call:null]", f.log.toString());
        assertTrue(doneOk[0]);
    }

    @Test public void defaultResultFormReportsSuccess() throws Exception {
        final List<String> log = new ArrayList<>();
        AgentHomeView.Actions a = new AgentHomeView.Actions() {
            @Override public void callService(String d, String s, String e, JSONObject data) { log.add(d + "." + s + ":" + e + ":" + data.optString("operation")); }
            @Override public void startCall(String opening) {}
            @Override public void hangup() {}
        };
        new ActionRunner(a).run(AgentAction.parse(new JSONObject("{\"service\":\"script.agent_palette_control\",\"data\":{\"operation\":\"welcome_colors\"}}"), "t"), done);
        assertEquals("[script.agent_palette_control:null:welcome_colors]", log.toString());
        assertTrue(doneOk[0]);
    }

    @Test public void throwingActionsCountAsFailure() {
        AgentHomeView.Actions a = new AgentHomeView.Actions() {
            @Override public void callService(String d, String s, String e, JSONObject data) { throw new IllegalStateException("offline"); }
            @Override public void startCall(String opening) {}
            @Override public void hangup() {}
        };
        new ActionRunner(a).run(AgentHomeConfig.defaults().button("warm-white").tap, done);
        assertFalse(doneOk[0]);
        assertTrue(doneErr[0].contains("offline"));
    }
}
