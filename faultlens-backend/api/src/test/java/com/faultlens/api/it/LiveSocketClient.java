package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import com.faultlens.api.it.TenantFixture.User;
import com.faultlens.api.service.InAppNotificationService;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.common.text.LocalizedText;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/**
 * Shared WebSocket test client for live-stream isolation ITs (reused by {@link RealtimeIsolationIT}
 * and {@link TenantIsolationIT}).
 */
final class LiveSocketClient implements AutoCloseable {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final int port;
    private final InAppNotificationService inApp;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<LiveSocket> sockets = new ArrayList<>();

    LiveSocketClient(int port, InAppNotificationService inApp) {
        this.port = port;
        this.inApp = inApp;
    }

    /** Connects and waits until the server delivers to the session: the handshake ends slightly earlier. */
    LiveSocket connect(User user, TenantScope target) throws Exception {
        return open(user, "?project=" + target.projectId());
    }

    /** The same for a session that shows no project (settings pages). */
    LiveSocket connectWithoutProject(User user) throws Exception {
        return open(user, "");
    }

    private LiveSocket open(User user, String query) throws Exception {
        LiveSocket socket = new LiveSocket();
        socket.client = handshake(user, query, socket).get(10, TimeUnit.SECONDS);
        sockets.add(socket);
        String ready = "ready-" + UUID.randomUUID();
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            inApp.sendTest(user.id(), new LocalizedText(ready, null), new LocalizedText(ready, null));
            return socket.received(ready);
        });
        return socket;
    }

    int handshakeStatus(User user, String query) {
        Throwable refused = catchThrowable(() -> handshake(user, query, new LiveSocket()).get(10, TimeUnit.SECONDS));
        assertThat(refused).as("handshake with '%s'", query).isNotNull()
                .hasCauseInstanceOf(WebSocketHandshakeException.class);
        return ((WebSocketHandshakeException) refused.getCause()).getResponse().statusCode();
    }

    private CompletableFuture<WebSocket> handshake(User user, String query, WebSocket.Listener listener) {
        return http.newWebSocketBuilder()
                .header("Origin", "http://localhost:3000")
                .subprotocols("bearer", user.token())
                .buildAsync(URI.create("ws://localhost:" + port + "/ws/logs" + query), listener);
    }

    @Override
    public void close() {
        sockets.forEach(LiveSocket::abort);
        http.close();
    }

    /** A dashboard socket: collects text messages and the server close code. */
    static final class LiveSocket implements WebSocket.Listener {
        private final Queue<String> messages = new ConcurrentLinkedQueue<>();
        final CompletableFuture<Integer> closeCode = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();
        private WebSocket client;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                messages.add(partial.toString());
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closeCode.complete(statusCode);
            return null;
        }

        boolean received(String text) {
            return messages.stream().anyMatch(message -> message.contains(text));
        }

        void awaitMessage(String text) {
            await().atMost(TIMEOUT).until(() -> received(text));
        }

        void abort() {
            if (client != null) {
                client.abort();
            }
        }
    }
}
