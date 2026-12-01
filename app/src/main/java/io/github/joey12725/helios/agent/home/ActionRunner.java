package io.github.joey12725.helios.agent.home;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs an AgentAction's steps in order through AgentHomeView.Actions. Each service step waits for its result before the next
 * one starts (so "lights off, then call" keeps its order); a failed step is remembered but does not stop later steps,
 * so a failing light script never blocks the goodnight call. Thread-agnostic: results may arrive on any thread.
 */
public final class ActionRunner {
    public interface Done { void done(boolean ok, String error); }

    private final AgentHomeView.Actions actions;

    public ActionRunner(AgentHomeView.Actions actions) { this.actions = actions; }

    public void run(AgentAction action, Done done) { step(action.steps, 0, true, null, done); }

    private void step(final List<AgentAction.Step> steps, final int i, final boolean okSoFar, final String firstError, final Done done) {
        if (i >= steps.size()) { if (done != null) done.done(okSoFar, firstError); return; }
        AgentAction.Step s = steps.get(i);
        if (s.isCall()) {
            boolean ok = true; String err = null;
            try { actions.startCall(s.opening()); } catch (RuntimeException e) { ok = false; err = "call: " + e.getMessage(); }
            step(steps, i + 1, okSoFar && ok, firstError != null ? firstError : err, done);
            return;
        }
        final AtomicBoolean once = new AtomicBoolean();
        final String label = s.toString();
        AgentHomeView.Result result = new AgentHomeView.Result() {
            @Override public void done(boolean ok, String error) {
                if (!once.compareAndSet(false, true)) return; // late duplicates (timeout + real answer) are ignored
                String err = ok ? null : label + ": " + (error == null ? "failed" : error);
                step(steps, i + 1, okSoFar && ok, firstError != null ? firstError : err, done);
            }
        };
        try {
            actions.callService(s.domain, s.service, s.entityId, s.data, result);
        } catch (RuntimeException e) {
            result.done(false, e.getMessage());
        }
    }
}
