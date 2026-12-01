package pl.mateusz.helios;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.joey12725.helios.agent.AgentCallProvisioning;
import io.github.joey12725.helios.agent.AgentGlue;
import io.github.joey12725.helios.agent.AgentNight;
import io.github.joey12725.helios.agent.AgentProvisionActivity;
import io.github.joey12725.helios.agent.TalkFlap;
import io.github.joey12725.helios.agent.avatar.AvatarView;
import io.github.joey12725.helios.agent.avatar.PosePack;
import io.github.joey12725.helios.agent.call.AgentCallClient;
import io.github.joey12725.helios.agent.call.AgentCallConfig;
import io.github.joey12725.helios.agent.home.AgentCallScreen;
import io.github.joey12725.helios.agent.home.AgentHomeConfig;
import io.github.joey12725.helios.agent.home.AgentHomeView;
import io.github.joey12725.helios.agent.wake.WakeWordDetector;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/**
 * Agent edition glue between the upstream activity and the Agent pieces. It owns the screen tree
 * <pre>
 * Root ── DashboardView (upstream Helios tile pages; reached by a left swipe from the Agent home or from the menu)
 *      ├─ AgentHomeView   (page "0": clock, date, buttons, media pill — no avatar or ambient animations)
 *      └─ AgentCallScreen (over everything while an Agent call or Assist session runs; owns the AvatarView)
 * </pre>
 * plus the wake-word detector, the Agent Call client, the night skin decision and the volume-key routing.
 * Every method runs on the main thread.
 */
final class AgentShell {
    interface Host {
        HaDashboardClient ha();
        /** Upstream HA Assist (MainActivity.startVoice, after waking the panel): the fallback when the bridge fails. */
        void startAssist();
        /** Cancel an active upstream HA Assist run (when the user taps hang-up during Assist fallback). */
        void cancelAssist();
        boolean assistBusy();
        void wakePanel();
        void event(String event, String detail);
        void showMenu();
        /** The call has ended (and the call screen is closed): the wake word may listen again. */
        void callFinished();
        /** Telemetry voice state for HA (idle | listening | processing | responding). */
        void voiceState(String state);
        /** Something that holds the panel awake changed (a call started or ended): re-run the screensaver policy. */
        void recheckScreensaver();
        /** The activity is resumed (a late wake detection must not start a call behind another app). */
        boolean resumed();
        /** An Agent call ended without falling back to Assist: what Assist's "ready" does (lifts the music's voice duck). */
        void voiceReady();
        /** (Re)start the wake word if everything it needs is in place (MainActivity.startWake). */
        void startWake();
        /** RECORD_AUDIO is missing: ask for it and run then once it is granted (and the activity is resumed). */
        void needMicrophone(Runnable then);
    }

    static final long HOME_AFTER_MS = DashboardView.HOME_AFTER_MS;

    private final Activity activity;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DashboardView dashboard;
    private final AgentHomeView home;
    private final AgentCallScreen callScreen;
    private final Root root;
    private final PosePack pack;
    private final AvatarView avatar;
    private final AgentCallClient call;
    private AgentCallConfig callConfig;
    private WakeWordDetector detector;
    private final AgentNight night = new AgentNight();

    private boolean callActive, fallbackPending, voiceActive, assistErrorPending, flapping, realLevel;
    private int callSeq;
    private long flapStart;
    private String homeRaw = "\u0000", agentIssue, issue, wakeStatus, message;
    /** A wake call is starting: the arbiter hands the detector's post-detection audio to it. */
    private boolean wakeHandover;
    /** A wake call keeps the call screen hidden until the bridge accepts it. */
    private boolean callScreenShown;
    private final Map<String, String> seen = new HashMap<>();
    private final DialogInterface.OnKeyListener keys = (d, code, event) -> onKey(event);
    private final Runnable hideAssistScreen = this::hideAssistScreenNow;

    private void hideAssistScreenNow() {
        assistErrorPending = false;
        if (!callActive && !voiceActive) callScreen.setVisibility(View.GONE);
    }

    AgentShell(Activity activity, DashboardView dashboard, Host host) {
        this.activity = activity;
        this.dashboard = dashboard;
        this.host = host;
        home = new AgentHomeView(activity, AgentHomeConfig.defaults(), actions);
        home.setOnMenuHold(host::showMenu);
        callScreen = new AgentCallScreen(activity, new AgentCallScreen.Listener() {
            @Override public void onHangup() {
                if (callActive) {
                    host.event("agent_call_hangup", "button");
                    call.hangup("button");
                } else if (voiceActive) {
                    host.event("agent_assist_cancel", "button");
                    host.cancelAssist();
                    voiceActive = false;
                    assistErrorPending = false;
                    main.removeCallbacks(hideAssistScreen);
                    stopFlap();
                    callScreen.setVisibility(View.GONE);
                }
            }
            @Override public void onMuteChanged(boolean muted) {
                if (callActive) {
                    call.setMuted(muted);
                    host.event("agent_call_mute", String.valueOf(muted));
                }
            }
        });
        callScreen.setVisibility(View.GONE);
        root = new Root(activity);
        root.addView(dashboard, new FrameLayout.LayoutParams(-1, -1));
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));
        root.addView(callScreen, new FrameLayout.LayoutParams(-1, -1));
        dashboard.setVisibility(View.GONE);
        dashboard.onSwipeBeforeFirst(this::showAgent);

        PosePack p = null;
        try { p = PosePack.load(activity); } catch (Exception e) { host.event("agent_avatar_error", e.toString()); }
        pack = p;
        avatar = pack == null ? null : new AvatarView(activity, pack);
        if (avatar != null) {
            callScreen.getAvatarSlot().addView(avatar, new FrameLayout.LayoutParams(-1, -1));
            avatar.prefetchCallPoses();
        }

        callConfig = AgentCallConfig.load(activity);
        call = new AgentCallClient(activity, callConfig, callListener);
        call.setMicArbiter(new AgentCallClient.MicArbiter() {
            @Override public short[] acquire() {
                boolean handover = wakeHandover;
                wakeHandover = false;
                if (detector == null) return null;
                short[] tail = detector.handOver(300); // waits for the wake listener's AudioRecord to be released
                return handover ? tail : null;
            }
            @Override public void release() { /* the wake word restarts from onEnded, after a fallback Assist had its turn */ }
        });
        AgentHomeConfig d = home.getConfig();
        night.configure(d.night.luxBelow, d.night.luxAbove, d.night.entity);
    }

    View root() { return root; }
    DialogInterface.OnKeyListener keys() { return keys; }
    boolean callActive() { return callActive; }
    boolean callUsable() { return callConfig != null && callConfig.usable(); }

    // ------------------------------------------------------------------ lifecycle

    void onResume() {
        callConfig = AgentCallConfig.load(activity); // the provisioning activity may have changed it while we were paused
        call.setConfig(callConfig);
        night.forgetLux();
        applyNight();
    }

    void onPause() {
        stopWake();
        if (callActive) call.hangup("pause"); // no open microphone behind another app
        main.removeCallbacks(hideAssistScreen);
        assistErrorPending = false;
        if (voiceActive) {
            voiceActive = false;
            if (!callActive) callScreen.setVisibility(View.GONE);
        }
        stopFlap();
    }

    void release() {
        stopWake();
        call.release();
        if (avatar != null) avatar.release();
    }

    // ------------------------------------------------------------------ pages

    void showAgent() {
        if (home.getVisibility() == View.VISIBLE) return;
        home.setVisibility(View.VISIBLE);
        dashboard.setVisibility(View.GONE);
        dashboard.firstPage();
        root.cancelHome();
    }

    void showHelios() {
        if (callActive) return;
        dashboard.setVisibility(View.VISIBLE);
        home.setVisibility(View.GONE);
        dashboard.touched();
        root.scheduleHome();
    }

    boolean heliosShown() { return dashboard.getVisibility() == View.VISIBLE; }

    /**
     * The touchable screen tree: left swipe on the Agent home opens the Helios pages; after two minutes without a touch
     * there, the Agent home comes back (the Helios pages themselves also return to their first page).
     */
    private final class Root extends FrameLayout {
        private float downX, downY;
        private final Runnable goHome = () -> {
            if (!activity.hasWindowFocus()) { scheduleHome(); return; }
            showAgent();
        };
        Root(Activity a) { super(a); }
        void scheduleHome() { removeCallbacks(goHome); if (heliosShown()) postDelayed(goHome, HOME_AFTER_MS); }
        void cancelHome() { removeCallbacks(goHome); }
        private boolean swipeable() { return home.getVisibility() == VISIBLE && callScreen.getVisibility() != VISIBLE && !night.isAsleep(); }
        private float scale() { return DashboardView.scale(Math.max(1, getWidth()), Math.max(1, getHeight())); }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) cancelHome();
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) scheduleHome();
            return super.dispatchTouchEvent(e);
        }
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!swipeable()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); return false;
                case MotionEvent.ACTION_MOVE: {
                    float dx = (e.getX() - downX) / scale(), dy = (e.getY() - downY) / scale();
                    return dx < 0 && PageSwipe.sideways(dx, dy);
                }
                default: return false;
            }
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!swipeable()) return super.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); return true;
                case MotionEvent.ACTION_UP:
                    if (PageSwipe.target(0, 2, (e.getX() - downX) / scale(), (e.getY() - downY) / scale()) == 1) showHelios();
                    return true;
                default: return true;
            }
        }
    }

    // ------------------------------------------------------------------ HA: config and states

    /** The "agent" document (never null; see HaDashboardClient.Listener.onAgent). */
    void onAgent(JSONObject raw, AgentHomeConfig cfg, String issue) {
        agentIssue = issue;
        if (issue != null) host.event("agent_config_error", issue);
        String key = raw == null ? "" : raw.toString();
        if (!key.equals(homeRaw)) {
            homeRaw = key;
            home.setConfig(cfg);
            callScreen.setAssistantName(cfg.name);
            night.configure(cfg.night.luxBelow, cfg.night.luxAbove, cfg.night.entity);
            seen.clear(); // a new document may list new players: re-feed them from the next snapshot
            host.event("agent_configured", "buttons=" + cfg.buttons.size() + " source=" + (raw == null ? "defaults" : "ha"));
        }
        refreshStatus();
        applyNight();
    }

    /** A states snapshot from the shared HA session: the Agent entities go to the home screen, the router and the night decision. */
    void states(Map<String, EntityStates.Entity> snapshot) {
        if (snapshot == null) return;
        for (String id : home.getConfig().entities()) {
            EntityStates.Entity e = snapshot.get(id);
            String state = e == null ? null : e.state;
            long lastChanged = e == null ? 0L : e.lastChanged;
            String sig = state == null ? "" : state + "|" + lastChanged + "|" + e.attributes;
            if (sig.equals(seen.get(id))) continue;
            seen.put(id, sig);
            JSONObject attrs = new JSONObject();
            if (e != null) for (Map.Entry<String, String> a : e.attributes.entrySet()) {
                try { attrs.put(a.getKey(), a.getValue()); } catch (Exception ignored) { }
            }
            home.setEntityState(id, state, attrs, lastChanged);
            night.entityState(id, state);
        }
        applyNight();
    }

    /** Connection or configuration problem from upstream (null when all is well). */
    void setIssue(String text) { issue = text; refreshStatus(); }

    /**
     * An upstream status message (pairing, token refused, microphone denied, Assist prompts...) that would otherwise
     * only reach the hidden Helios pages. sticky=false clears it after MESSAGE_MS; null or "" clears it now.
     */
    void setMessage(String text, boolean sticky) {
        message = text == null || text.trim().isEmpty() ? null : text.trim();
        main.removeCallbacks(clearMessage);
        if (message != null && !sticky) main.postDelayed(clearMessage, MESSAGE_MS);
        refreshStatus();
    }

    static final long MESSAGE_MS = 10_000;
    private final Runnable clearMessage = () -> { message = null; refreshStatus(); };

    private void refreshStatus() {
        String s = issue != null ? issue : message != null ? message : agentIssue != null ? agentIssue : wakeStatus;
        home.setStatus(s);
    }

    // ------------------------------------------------------------------ buttons -> HA / calls

    private final AgentHomeView.Actions actions = new AgentHomeView.Actions() {
        @Override public void callService(String domain, String service, String entityId, JSONObject data) {
            callService(domain, service, entityId, data, (ok, error) -> { });
        }
        @Override public void callService(String domain, String service, String entityId, JSONObject data, AgentHomeView.Result result) {
            HaDashboardClient client = host.ha();
            if (client == null) { result.done(false, "Not paired with Home Assistant"); return; }
            host.event("agent_service_call", domain + "." + service + (entityId == null ? "" : " " + entityId) + (data == null || data.length() == 0 ? "" : " " + data));
            client.callAgentService(domain, service, entityId, data, error -> main.post(() -> {
                if (error != null) host.event("agent_service_error", domain + "." + service + ": " + error);
                result.done(error == null, error);
            }));
        }
        @Override public void startCall(String opening) {
            if (!callUsable() && !callActive) {
                // No bridge provisioned: the call button talks to HA Assist instead, like the wake word does.
                if (host.assistBusy()) throw new IllegalStateException("Assist is busy");
                host.event("agent_call_skipped", "not provisioned: HA Assist");
                host.startAssist();
                return;
            }
            AgentShell.this.startCall("button", null, opening);
        }
        @Override public void hangup() { call.hangup("button"); }
    };

    // ------------------------------------------------------------------ volume keys

    /** Hardware volume keys: to the TV while a configured player plays (VolumeRouter); during a call they stay local. */
    boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        if (callActive) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN && e.getAction() != KeyEvent.ACTION_UP) return false;
        boolean routed = home.getVolumeRouter().onKey(code, e.getAction() == KeyEvent.ACTION_DOWN);
        if (routed && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) host.event("agent_volume_key", code == KeyEvent.KEYCODE_VOLUME_UP ? "up" : "down");
        return routed;
    }

    // ------------------------------------------------------------------ wake word

    boolean wakeRunning() { return detector != null && detector.isRunning(); }

    void startWake() {
        if (callActive) return;
        if (detector == null) {
            WakeWordDetector.Config cfg = WakeWordDetector.Config.load(activity);
            detector = new WakeWordDetector(activity, cfg, wakeListener);
        }
        if (detector.isRunning()) return;
        detector.start();
    }

    void stopWake() { if (detector != null) detector.stop(); }

    /** Stops the wake listener and waits for its microphone (a detection keeps it for the call's handover). */
    private void releaseWakeMic() { if (detector != null) detector.handOver(300); }

    private final WakeWordDetector.Listener wakeListener = new WakeWordDetector.Listener() {
        @Override public void onWake(short[] preroll) {
            host.event("wake_detected", detector.config().id + " preroll_ms=" + (preroll == null ? 0 : preroll.length / 16));
            if (!host.resumed()) { releaseWakeMic(); host.event("wake_ignored", "paused"); return; } // onPause raced the detection
            if (callActive || host.assistBusy()) { releaseWakeMic(); return; }
            showAgent();
            host.wakePanel();
            if (callUsable()) {
                wakeHandover = true; // the call's mic arbiter takes the detector's recording over
                try { startCall("wake", preroll, null); }
                catch (IllegalStateException e) { wakeHandover = false; releaseWakeMic(); host.event("agent_call_skipped", e.getMessage()); }
            } else {
                releaseWakeMic();
                host.event("wake_microphone_released", "detected");
                host.event("agent_call_skipped", "not provisioned: HA Assist");
                host.startAssist();
            }
        }
        @Override public void onListening() {
            host.event("wake_listening", detector.config().id + "; local audio only");
            wakeStatus = null;
            refreshStatus();
        }
        @Override public void onError(String error, boolean retrying) {
            host.event("wake_error", error + (retrying ? " (retrying)" : ""));
            wakeStatus = "Wake word unavailable: " + error;
            refreshStatus();
        }
        @Override public void onDiagnostics(String line) { host.event("wake_level", line); }
    };

    /** Shown while the microphone permission is missing. */
    void setWakeStatus(String text) { wakeStatus = text; refreshStatus(); }

    // ------------------------------------------------------------------ Agent calls

    /**
     * Starts an Agent call. trigger: wake | button. opening: null or "goodnight".
     * @throws IllegalStateException when a button asks for a call that cannot start (the button then shows failure)
     */
    void startCall(String trigger, short[] preroll, String opening) {
        if (callActive) { host.event("agent_call_busy", trigger); return; }
        if (host.assistBusy()) throw new IllegalStateException("Assist is busy");
        if (!callUsable()) {
            host.event("agent_call_unprovisioned", trigger);
            throw new IllegalStateException("Calls are not set up (menu: Call and avatar setup)");
        }
        if (activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            host.event("agent_call_no_microphone", trigger);
            if (!"wake".equals(trigger)) host.needMicrophone(() -> {
                try { startCall(trigger, null, opening); } catch (IllegalStateException e) { host.event("agent_call_skipped", e.getMessage()); }
            });
            throw new IllegalStateException("Allow the microphone to start a call");
        }
        callActive = true;
        fallbackPending = false;
        voiceActive = false;
        assistErrorPending = false;
        main.removeCallbacks(hideAssistScreen);
        callSeq++;
        if (!"wake".equals(trigger)) stopWake(); // a wake call: the mic arbiter stops it and takes its recording
        stopFlap();
        showAgent();
        callScreen.reset();
        callScreen.setAssistMode(false);
        callScreen.setNight(night.night());
        callScreenShown = false;
        if ("wake".equals(trigger)) {
            // A wake may still be rejected by the bridge's stage-2 check: stay on home until accepted (no home animation).
            if (avatar != null) { avatar.setTalkLevel(0); avatar.setState("listening"); }
        } else showCallScreen("call_connecting");
        host.event("agent_call_start", "trigger=" + trigger + " opening=" + opening + " " + callConfig);
        host.recheckScreensaver();
        callConfig.wakeWord = detector == null ? "" : detector.config().id;
        call.start(trigger, preroll, opening);
    }

    private void showCallScreen(String initialAvatarState) {
        if (callScreenShown) return;
        callScreenShown = true;
        callScreen.setVisibility(View.VISIBLE);
        callScreen.bringToFront();
        if (avatar != null) {
            avatar.setTalkLevel(0);
            if (initialAvatarState != null) avatar.setState(initialAvatarState);
        }
    }

    private final class CallListener implements AgentCallClient.Listener, io.github.joey12725.helios.agent.call.AgentCallEngine.Extras {
        @Override public void onState(String s) {
            if (!callActive) return;
            String a = AgentGlue.avatarStateForCall(s);
            if (!callScreenShown) {
                if ("connecting".equals(s)) { host.event("agent_call_state", s); return; } // a wake: still waiting on bridge accept
                showCallScreen(a); // the bridge accepted the wake
            } else if (avatar != null && a != null) {
                avatar.setState(a);
            }
            callScreen.setState(s);
            host.event("agent_call_state", s);
            switch (s) {
                case "ready": case "listening": host.voiceState("listening"); break;
                case "thinking": host.voiceState("processing"); break;
                case "agent_speaking": host.voiceState("responding"); break;
                default: break;
            }
        }
        @Override public void onPose(String poseId, String text) {
            if (avatar != null && callActive) avatar.setPose(poseId);
            host.event("agent_call_pose", poseId);
        }
        @Override public void onAgent(String state, String tool) { host.event("agent_call_agent", state + (tool == null ? "" : " " + tool)); }
        @Override public void onTranscript(String role, String text, boolean isFinal) { }
        @Override public void onCallId(String id, boolean resumed) { host.event("agent_call_id", id + (resumed ? " resumed" : "")); }
        @Override public void onNotice(String text) {
            host.event("agent_call_notice", text);
            setMessage(text, false);
        }
        @Override public void onOutputLevel(float level) {
            if (!callActive) return;
            if (avatar != null) avatar.setTalkLevel(level);
            callScreen.setOutputLevel(level);
        }
        @Override public void onFallback(String why) {
            fallbackPending = true;
            host.event("agent_call_fallback", why);
        }
        @Override public void onEnded(String reason) {
            host.event("agent_call_ended", reason);
            host.voiceState("idle");
            wakeHandover = false;
            final int seq = callSeq;
            if (fallbackPending) {
                fallbackPending = false;
                finishCall(seq);
                releaseWakeMic(); // a wake call that never opened its audio still holds the detector's recording
                host.startAssist(); // the bridge was unreachable: HA Assist answers instead (its "ready" lifts the duck)
                return;
            }
            host.voiceReady(); // no Assist "ready" follows an Agent call: lift a voice duck a stream started meanwhile
            if ("wake_rejected".equals(reason) || !callScreenShown) {
                // A rejected wake returns to idle silently, with no "ended" pose.
                finishCall(seq);
                host.callFinished();
                return;
            }
            callScreen.setState("ending");
            if (avatar != null) { avatar.setTalkLevel(0); avatar.setState("ended"); }
            main.postDelayed(() -> { finishCall(seq); host.callFinished(); }, AgentGlue.ENDED_HOLD_MS);
        }
    }

    private final CallListener callListener = new CallListener();

    private void finishCall(int seq) {
        if (seq != callSeq || !callActive) return;
        callActive = false;
        callScreen.setVisibility(View.GONE);
        callScreenShown = false;
        if (avatar != null) avatar.setTalkLevel(0);
        applyNight();
        host.recheckScreensaver();
    }

    // ------------------------------------------------------------------ upstream Assist drives the call screen + avatar

    /** Every AssistClient event (MainActivity.onEvent, main thread). */
    void onAssistEvent(String event) {
        String state = MainActivity.voiceState(event);
        if ("playback_started".equals(event)) startFlap();
        if ("playback_completed".equals(event) || "test_error".equals(event) || "ready".equals(event) || "test_completed".equals(event)) stopFlap();
        if (state == null || callActive) return;
        if ("wake_listening".equals(event)) return; // the wake listener's own idle says nothing about Assist
        boolean active = "listening".equals(state) || "processing".equals(state) || "responding".equals(state);
        if (active) {
            main.removeCallbacks(hideAssistScreen);
            assistErrorPending = false;
            if (!voiceActive) {
                voiceActive = true;
                callScreen.reset();
                callScreen.setAssistMode(true);
                callScreen.setNight(night.night());
                callScreen.setVisibility(View.VISIBLE);
                callScreen.bringToFront();
            }
            String cs = AgentGlue.callStateForVoice(state);
            if (cs != null) callScreen.setState(cs);
            String a = AgentGlue.avatarStateForVoice(state);
            if (avatar != null && a != null) avatar.setState(a);
        } else if ("error".equals(state)) {
            voiceActive = false;
            if (callScreen.getVisibility() == View.VISIBLE) {
                callScreen.setState("error");
                if (avatar != null) { avatar.setTalkLevel(0); avatar.setState("error"); }
                assistErrorPending = true;
                main.removeCallbacks(hideAssistScreen);
                main.postDelayed(hideAssistScreen, 2000);
            }
        } else {
            voiceActive = false;
            if (!assistErrorPending && !callActive) callScreen.setVisibility(View.GONE);
        }
    }

    /** Called when AssistClient.run() returns: ensures the call screen closes even if no final "ready" event arrived. */
    void onAssistFinished() {
        stopFlap();
        voiceActive = false;
        if (!callActive && !assistErrorPending) callScreen.setVisibility(View.GONE);
    }

    /** Measured loudness of the Assist reply (Visualizer); takes over from the synthetic flap. */
    void onAssistLevel(float level) {
        if (callActive) return;
        if (level > 0) realLevel = true;
        if (realLevel) {
            if (avatar != null) avatar.setTalkLevel(level);
            callScreen.setOutputLevel(level);
        }
    }

    private final Runnable flap = new Runnable() {
        @Override public void run() {
            if (!flapping) return;
            if (!realLevel && !callActive) {
                float lv = TalkFlap.level(SystemClock.elapsedRealtime() - flapStart);
                if (avatar != null) avatar.setTalkLevel(lv);
                callScreen.setOutputLevel(lv);
            }
            main.postDelayed(this, 40);
        }
    };

    private void startFlap() {
        flapping = true;
        realLevel = false;
        flapStart = SystemClock.elapsedRealtime();
        main.removeCallbacks(flap);
        main.postDelayed(flap, 250); // a measured level usually arrives first; the flap only fills in without one
    }

    private void stopFlap() {
        flapping = false;
        main.removeCallbacks(flap);
        if (!callActive) {
            if (avatar != null) avatar.setTalkLevel(0);
            callScreen.setOutputLevel(0);
        }
    }

    // ------------------------------------------------------------------ night

    void setLux(int lux) { night.lux(lux); applyNight(); }

    /** The upstream screensaver says the panel should sleep (or wake). Asleep shows the Agent home under the night skin. */
    void setAsleep(boolean on) {
        night.asleep(on);
        if (on) showAgent();
        applyNight();
    }

    boolean asleep() { return night.isAsleep(); }

    private void applyNight() {
        boolean n = night.night();
        home.setNight(n);
        callScreen.setNight(n);
        if (avatar != null) avatar.setNight(n);
    }

    // ------------------------------------------------------------------ hidden menu: Agent call setup

    void setupDialog() {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout column = Theme.dialogColumn(activity, 16);
        TextView title = Theme.label(activity, "Call and avatar setup", 20, false);
        column.addView(title);
        final TextView body = Theme.label(activity, "", 14, true);
        body.setPadding(0, Math.round(8 * d), 0, Math.round(8 * d));
        column.addView(body);
        final Runnable refresh = () -> body.setText(setupText());
        refresh.run();
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        column.addView(row);
        final Dialog dialog = new Dialog(activity);
        Button importButton = setupButton(row, "Import agent-call.json", d);
        importButton.setOnClickListener(v -> {
            String result = AgentProvisionActivity.importFromFile(activity);
            host.event("agent_call_provision", result.split("\n")[0]);
            callConfig = AgentCallConfig.load(activity);
            call.setConfig(callConfig);
            host.startWake(); // a clock not paired with HA had no wake word until now
            body.setText(result.split("\n")[0] + "\n\n" + setupText());
        });
        Button test = setupButton(row, "Test call", d);
        test.setOnClickListener(v -> {
            dialog.dismiss();
            try { startCall("button", null, null); } catch (IllegalStateException e) { android.widget.Toast.makeText(activity, e.getMessage(), android.widget.Toast.LENGTH_LONG).show(); }
        });
        Button close = setupButton(row, "Close", d);
        close.setOnClickListener(v -> dialog.dismiss());
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setContentView(column);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnKeyListener(keys);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            dialog.getWindow().setGravity(Gravity.CENTER);
        }
        dialog.show();
    }

    private Button setupButton(LinearLayout row, String label, float d) {
        Button b = Theme.button(activity, label, false, 15 * d, Theme.RADIUS * d);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Math.round(52 * d), 1);
        p.rightMargin = Math.round(6 * d);
        row.addView(b, p);
        return b;
    }

    private String setupText() {
        java.io.File dir = activity.getExternalFilesDir(null);
        return AgentCallProvisioning.describe(callConfig)
                + "\nWake word: " + (detector == null ? "-" : detector.config().phrase) + " (" + (wakeRunning() ? "listening" : "off") + ", cutoff "
                + (detector == null ? "-" : String.valueOf(detector.config().cutoff)) + ")"
                + "\nAvatar: " + (pack == null ? "unavailable" : pack.poseIds().size() + " poses")
                + "\nOwn files: " + (dir == null ? "/sdcard/Android/data/" + activity.getPackageName() + "/files" : dir.getAbsolutePath()) + "/{poses,wakeword}/"
                + "\nNight: " + night.describe()
                + "\n\nProvision: adb push agent-call.json " + (dir == null ? "/sdcard/Android/data/" + activity.getPackageName() + "/files" : dir.getAbsolutePath())
                + "/ then tap Import (the file is deleted after import).";
    }
}
