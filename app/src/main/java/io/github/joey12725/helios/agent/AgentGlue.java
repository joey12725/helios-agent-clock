package io.github.joey12725.helios.agent;

/**
 * Pure mapping between the clock's voice paths and the avatar: Agent Call states (AgentCallClient.Listener.onState) and
 * upstream Assist voice states (MainActivity.voiceState) both become AvatarView/PosePack states. No Android here, so the
 * table is unit-tested.
 */
public final class AgentGlue {
    /** How long the "ended" pose stays up after a call before the avatar goes back to idle (or sleeping). */
    public static final long ENDED_HOLD_MS = 1500;

    private AgentGlue() {}

    /** AgentCallClient state -> avatar state; null for a state the avatar ignores. */
    public static String avatarStateForCall(String callState) {
        if (callState == null) return null;
        switch (callState) {
            case "connecting": return "call_connecting";
            case "ready":
            case "listening": return "listening";
            case "thinking": return "thinking";
            case "agent_speaking": return "speaking";
            case "ending": return "ended";
            default: return null;
        }
    }

    /** Upstream Assist voice state (idle | listening | processing | responding | error) -> avatar state; null to ignore. */
    public static String avatarStateForVoice(String voiceState) {
        if (voiceState == null) return null;
        switch (voiceState) {
            case "listening": return "listening";
            case "processing": return "thinking";
            case "responding": return "speaking";
            case "error": return "error";
            case "idle": return "idle";
            default: return null;
        }
    }

    /** Upstream Assist voice state -> AgentCallScreen state; null to ignore. */
    public static String callStateForVoice(String voiceState) {
        if (voiceState == null) return null;
        switch (voiceState) {
            case "listening": return "listening";
            case "processing": return "thinking";
            case "responding": return "agent_speaking";
            case "error": return "error";
            default: return null;
        }
    }

    /** The avatar's resting state: sleeping under the night skin, idle otherwise. */
    public static String restingState(boolean night) { return night ? "sleeping" : "idle"; }
}
