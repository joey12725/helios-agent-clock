package io.github.joey12725.helios.agent.call;

import java.util.Map;

/** One WebSocket to the agent-voice bridge. Implementations may call the listener from any thread. */
public interface CallSocket {
    /** Queues a text frame; false when the socket is not open. */
    boolean text(String value);
    /** Queues a binary frame; false when the socket is not open. */
    boolean binary(byte[] value);
    void close();

    interface Listener {
        void opened();
        void text(String value);
        void binary(byte[] value);
        /** The socket closed or failed (also when connecting failed). Called at most once per socket. */
        void closed(String reason);
    }

    interface Factory {
        /** Starts connecting (non-blocking); the listener reports the outcome. */
        CallSocket connect(String url, Map<String, String> headers, int connectTimeoutMs, Listener listener);
    }
}
