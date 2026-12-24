package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.collector.model.LogSource;
import com.faultlens.common.enums.LogSourceType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class DockerAdapterTest {
    private static final Duration WAIT = Duration.ofSeconds(10);

    @Test
    void newSourceReadsTheExistingLogOnce() {
        assertThat(DockerAdapter.sinceEpochSeconds(source(null))).isNull();
    }

    @Test
    void knownSourceResumesFromItsLastLineInsteadOfReplayingTheWholeLog() {
        Instant lastSeen = Instant.parse("2026-11-05T01:02:03.900Z");

        assertThat(DockerAdapter.sinceEpochSeconds(source(lastSeen))).isEqualTo((int) lastSeen.getEpochSecond());
    }

    /** Regression: the cleanup of an old stream that ends late closed the stream of the new one. */
    @Test
    void anOldStreamThatEndsLateDoesNotCloseTheNewOne() throws Exception {
        List<HttpExchange> requests = new CopyOnWriteArrayList<>();
        HttpServer docker = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ExecutorService handlers = Executors.newCachedThreadPool();
        docker.setExecutor(handlers);
        CountDownLatch endOfTest = new CountDownLatch(1);
        docker.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.docker.raw-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().flush();
            requests.add(exchange);
            try {
                endOfTest.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        docker.start();
        DockerAdapter adapter = new DockerAdapter();
        LogSource source = LogSource.builder().id(2L).name("docker").type(LogSourceType.DOCKER)
                .config("{\"containerId\":\"abc\",\"dockerHost\":\"tcp://127.0.0.1:" + docker.getAddress().getPort() + "\"}")
                .build();
        List<String> received = new CopyOnWriteArrayList<>();
        SourceSink sink = event -> received.add(event.getMessage());
        try {
            Thread old = Thread.ofPlatform().daemon().start(() -> adapter.startStreaming(source, sink));
            await().atMost(WAIT).until(() -> requests.size() == 1);
            Thread next = Thread.ofPlatform().daemon().start(() -> adapter.startStreaming(source, sink));
            await().atMost(WAIT).until(() -> requests.size() == 2);

            old.join(WAIT.toMillis());
            assertThat(old.isAlive()).as("replaced").isFalse();
            write(requests.get(1), "from the new stream");

            await().atMost(WAIT).until(() -> !received.isEmpty());
            assertThat(received).containsExactly("from the new stream");
            adapter.stopStreaming("2");
            next.join(WAIT.toMillis());
            assertThat(next.isAlive()).as("a stop still finds the new stream").isFalse();
        } finally {
            adapter.stopStreaming("2");
            endOfTest.countDown();
            docker.stop(0);
            handlers.shutdownNow();
        }
    }

    /** One stdout frame: type, three zero bytes, length, text. */
    private static void write(HttpExchange exchange, String line) throws Exception {
        byte[] text = line.getBytes(StandardCharsets.UTF_8);
        OutputStream body = exchange.getResponseBody();
        body.write(ByteBuffer.allocate(8 + text.length).put((byte) 1).position(4).putInt(text.length).put(text).array());
        body.flush();
    }

    private static LogSource source(Instant lastSeen) {
        return LogSource.builder()
                .id(2L)
                .name("docker")
                .type(LogSourceType.DOCKER)
                .config("{\"containerId\":\"abc\"}")
                .lastSeenAt(lastSeen)
                .build();
    }
}
