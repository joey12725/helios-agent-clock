package io.github.joey12725.helios.agent.call;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;

/** {@link CallSocket} over Java-WebSocket (already used by Helios for HA, Assist and Music Assistant). wss uses the platform TLS. */
final class JavaWebSocketFactory implements CallSocket.Factory {
    @Override public CallSocket connect(String url, Map<String, String> headers, int connectTimeoutMs, CallSocket.Listener listener) {
        final AtomicBoolean done = new AtomicBoolean();
        final WebSocketClient ws;
        try {
            ws = new WebSocketClient(new URI(url), new Draft_6455(), headers, Math.max(1000, connectTimeoutMs)) {
                @Override public void onOpen(ServerHandshake handshake) { listener.opened(); }
                @Override public void onMessage(String message) { listener.text(message); }
                @Override public void onMessage(ByteBuffer bytes) {
                    byte[] b = new byte[bytes.remaining()];
                    bytes.get(b);
                    listener.binary(b);
                }
                @Override public void onClose(int code, String reason, boolean remote) {
                    if (done.compareAndSet(false, true)) listener.closed("closed " + code + (reason == null || reason.isEmpty() ? "" : " " + reason));
                }
                @Override public void onError(Exception e) {
                    if (done.compareAndSet(false, true)) listener.closed("error " + e.getClass().getSimpleName());
                }
            };
        } catch (Exception e) {
            listener.closed("bad url");
            return new CallSocket() {
                @Override public boolean text(String value) { return false; }
                @Override public boolean binary(byte[] value) { return false; }
                @Override public void close() {}
            };
        }
        ws.setConnectionLostTimeout(30); // WS-level ping/pong; the JSON ping runs every 20 s on top (bridge idle limit 75 s)
        ws.setTcpNoDelay(true);
        ws.connect();
        return new CallSocket() {
            @Override public boolean text(String value) {
                if (!ws.isOpen()) return false;
                try { ws.send(value); return true; } catch (Exception e) { return false; }
            }
            @Override public boolean binary(byte[] value) {
                if (!ws.isOpen()) return false;
                try { ws.send(value); return true; } catch (Exception e) { return false; }
            }
            @Override public void close() {
                done.set(true); // our own close: no callback
                try { ws.close(); } catch (Exception ignored) {}
            }
        };
    }
}
