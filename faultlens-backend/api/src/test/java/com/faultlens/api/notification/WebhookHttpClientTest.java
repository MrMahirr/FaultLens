package com.faultlens.api.notification;

import com.faultlens.common.text.LocalizedText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class WebhookHttpClientTest {

    @Test
    void fakeResolverWithPublicFirstAndLoopbackSecondNeverReachesLoopbackListener() throws Exception {
        AtomicInteger acceptedConnections = new AtomicInteger();
        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (ServerSocket loopbackListener = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = loopbackListener.getLocalPort();
            serverPool.submit(() -> {
                while (!loopbackListener.isClosed()) {
                    try (Socket ignored = loopbackListener.accept()) {
                        acceptedConnections.incrementAndGet();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            AtomicInteger resolveCalls = new AtomicInteger();
            DnsResolver mixedResolver = fixedResolver(resolveCalls,
                    InetAddress.getByName("93.184.216.34"),
                    InetAddress.getByName("127.0.0.1"));

            try (WebhookHttpClient client = new WebhookHttpClient(
                    false, mixedResolver, SSLContext.getDefault(),
                    Duration.ofSeconds(1), Duration.ofSeconds(2))) {
                assertThatThrownBy(() -> client.postJson(
                        "https://rebind.test:" + port + "/hook", "{}", Map.of()))
                        .isInstanceOf(UnknownHostException.class);
            }
            assertThat(resolveCalls.get()).isEqualTo(1);
            assertThat(acceptedConnections.get()).isZero();
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    void rebindingResolverReturningPublicThenLoopbackNeverReachesLoopbackListener() throws Exception {
        AtomicInteger acceptedConnections = new AtomicInteger();
        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (ServerSocket loopbackListener = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = loopbackListener.getLocalPort();
            serverPool.submit(() -> {
                while (!loopbackListener.isClosed()) {
                    try (Socket ignored = loopbackListener.accept()) {
                        acceptedConnections.incrementAndGet();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            // Call 1 returns an RFC 5737 TEST-NET-1 documentation address (public, unroutable);
            // call 2+ rebinds to loopback.
            AtomicInteger resolveCalls = new AtomicInteger();
            DnsResolver rebindingResolver = new DnsResolver() {
                @Override
                public InetAddress[] resolve(String host) throws UnknownHostException {
                    int call = resolveCalls.incrementAndGet();
                    InetAddress addr = call == 1
                            ? InetAddress.getByName("192.0.2.1")
                            : InetAddress.getByName("127.0.0.1");
                    return new InetAddress[] {addr};
                }

                @Override
                public String resolveCanonicalHostname(String host) {
                    return host;
                }
            };

            try (WebhookHttpClient client = new WebhookHttpClient(
                    false, rebindingResolver, SSLContext.getDefault(),
                    Duration.ofMillis(200), Duration.ofMillis(600))) {
                // First call resolves once to 192.0.2.1 and fails to connect without re-resolving.
                assertThatThrownBy(() -> client.postJson(
                        "https://rebind-seq.test:" + port + "/hook", "{}", Map.of()))
                        .isInstanceOf(IOException.class);
                assertThat(resolveCalls.get()).isEqualTo(1);
                assertThat(acceptedConnections.get()).isZero();

                // Second call sees the rebound 127.0.0.1 and refuses it before any connection.
                assertThatThrownBy(() -> client.postJson(
                        "https://rebind-seq.test:" + port + "/hook", "{}", Map.of()))
                        .isInstanceOf(UnknownHostException.class);
                assertThat(resolveCalls.get()).isEqualTo(2);
                assertThat(acceptedConnections.get()).isZero();
            }
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    void loopbackIpLiteralsAreRefusedWithoutConnecting() throws Exception {
        AtomicInteger acceptedConnections = new AtomicInteger();
        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        try (ServerSocket listener = new ServerSocket(0)) {
            int port = listener.getLocalPort();
            serverPool.submit(() -> {
                while (!listener.isClosed()) {
                    try (Socket ignored = listener.accept()) {
                        acceptedConnections.incrementAndGet();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            try (WebhookHttpClient client = new WebhookHttpClient(
                    false, SystemDefaultDnsResolver.INSTANCE, SSLContext.getDefault(),
                    Duration.ofSeconds(1), Duration.ofSeconds(2))) {
                assertThatThrownBy(() -> client.postJson(
                        "https://127.0.0.1:" + port + "/hook", "{}", Map.of()))
                        .isInstanceOf(UnknownHostException.class);
                assertThatThrownBy(() -> client.postJson(
                        "https://[::ffff:127.0.0.1]:" + port + "/hook", "{}", Map.of()))
                        .isInstanceOf(UnknownHostException.class);
            }
            assertThat(acceptedConnections.get()).isZero();
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    void mixedPublicAndPrivateAnswersAreRefused() throws Exception {
        DnsResolver resolver = fixedResolver(new AtomicInteger(),
                InetAddress.getByName("93.184.216.34"),
                InetAddress.getByName("10.0.0.5"));
        try (WebhookHttpClient client = new WebhookHttpClient(
                false, resolver, SSLContext.getDefault(),
                Duration.ofSeconds(1), Duration.ofSeconds(2))) {
            assertThatThrownBy(() -> client.postJson("https://mixed.test/hook", "{}", Map.of()))
                    .isInstanceOf(UnknownHostException.class);
        }

        DnsResolver metadataResolver = fixedResolver(new AtomicInteger(),
                InetAddress.getByName("93.184.216.34"),
                InetAddress.getByName("169.254.169.254"));
        try (WebhookHttpClient client = new WebhookHttpClient(
                false, metadataResolver, SSLContext.getDefault(),
                Duration.ofSeconds(1), Duration.ofSeconds(2))) {
            assertThatThrownBy(() -> client.postJson("https://metadata.test/hook", "{}", Map.of()))
                    .isInstanceOf(UnknownHostException.class);
        }
    }

    @Test
    void serverSendingHeadersThenStallingBodyEndsPromptlyWithoutDraining() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        CountDownLatch serverSawDisconnect = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService serverPool = Executors.newSingleThreadExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    readRequestHeaders(socket);
                    OutputStream out = socket.getOutputStream();
                    // Claim a huge body and never finish sending it.
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    // Wait for client's hard close (EOF or reset on read).
                    try {
                        socket.setSoTimeout(3000);
                        while (socket.getInputStream().read() != -1) {
                            // drain any remaining request body bytes
                        }
                        serverSawDisconnect.countDown();
                    } catch (IOException ex) {
                        serverSawDisconnect.countDown();
                    }
                    releaseServer.await(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    serverSawDisconnect.countDown();
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofSeconds(3))) {
                long started = System.nanoTime();
                int status = client.postJson("https://webhook.test:" + port + "/hook", "{\"ok\":true}",
                        Map.of("User-Agent", "FaultLens-Webhook/1"));
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

                assertThat(status).isEqualTo(200);
                assertThat(elapsedMs).isLessThan(1500L);
                assertThat(serverSawDisconnect.await(2, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            releaseServer.countDown();
            serverPool.shutdownNow();
        }
    }

    @Test
    void thirtySequentialCallsToStallingServerDoNotLeakPoolConnections() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        int callCount = 30;
        AtomicInteger handledRequests = new AtomicInteger();
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService serverPool = Executors.newVirtualThreadPerTaskExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                while (!server.isClosed()) {
                    try {
                        SSLSocket socket = (SSLSocket) server.accept();
                        serverPool.submit(() -> {
                            try (SSLSocket s = socket) {
                                readRequestHeaders(s);
                                handledRequests.incrementAndGet();
                                OutputStream out = s.getOutputStream();
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n"
                                        .getBytes(StandardCharsets.US_ASCII));
                                out.flush();
                                releaseServer.await(10, TimeUnit.SECONDS);
                            } catch (Exception ignored) {
                            }
                        });
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(1), Duration.ofSeconds(2))) {
                long started = System.nanoTime();
                for (int i = 0; i < callCount; i++) {
                    int status = client.postJson(
                            "https://webhook.test:" + port + "/hook", "{\"ok\":true}", Map.of());
                    assertThat(status).isEqualTo(200);
                }
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertThat(elapsedMs).isLessThan(5_000L);
            }
            assertThat(handledRequests.get()).isEqualTo(callCount);
        } finally {
            releaseServer.countDown();
            serverPool.shutdownNow();
        }
    }

    @Test
    void thirtyConcurrentStalledCallsToSameHostDoNotStarveAnotherCall() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        int stalledCount = 30;
        CountDownLatch stalledReady = new CountDownLatch(stalledCount);
        CountDownLatch releaseStalled = new CountDownLatch(1);
        ExecutorService serverPool = Executors.newVirtualThreadPerTaskExecutor();
        ExecutorService clientPool = Executors.newVirtualThreadPerTaskExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 100, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                while (!server.isClosed()) {
                    try {
                        SSLSocket socket = (SSLSocket) server.accept();
                        serverPool.submit(() -> {
                            try (SSLSocket s = socket) {
                                List<String> lines = readRequestHeaders(s);
                                String requestLine = lines.isEmpty() ? "" : lines.getFirst();
                                if (requestLine.contains("/fast")) {
                                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"
                                            .getBytes(StandardCharsets.US_ASCII));
                                    s.getOutputStream().flush();
                                } else {
                                    stalledReady.countDown();
                                    releaseStalled.await(15, TimeUnit.SECONDS);
                                }
                            } catch (Exception ignored) {
                            }
                        });
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(5), Duration.ofSeconds(10))) {
                List<Future<?>> stalledFutures = new ArrayList<>(stalledCount);
                for (int i = 0; i < stalledCount; i++) {
                    stalledFutures.add(clientPool.submit(() -> {
                        try {
                            client.postJson("https://webhook.test:" + port + "/stall", "{}", Map.of());
                        } catch (Exception ignored) {
                        }
                    }));
                }
                assertThat(stalledReady.await(5, TimeUnit.SECONDS)).isTrue();

                long started = System.nanoTime();
                int status = client.postJson("https://webhook.test:" + port + "/fast", "{}", Map.of());
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

                assertThat(status).isEqualTo(200);
                assertThat(elapsedMs).isLessThan(2_000L);
                releaseStalled.countDown();
                for (Future<?> f : stalledFutures) {
                    f.cancel(true);
                }
            }
        } finally {
            releaseStalled.countDown();
            clientPool.shutdownNow();
            serverPool.shutdownNow();
        }
    }

    @Test
    void serverNeverSendingHeadersAbortsWithinInjectedDeadline() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService serverPool = Executors.newSingleThreadExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    readRequestHeaders(socket);
                    // Never send headers.
                    releaseServer.await(10, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofMillis(600))) {
                long started = System.nanoTime();
                assertThatThrownBy(() -> client.postJson(
                        "https://webhook.test:" + port + "/hook", "{\"ok\":true}", Map.of()))
                        .isInstanceOf(IOException.class);
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertThat(elapsedMs).isBetween(450L, 2500L);
            }
        } finally {
            releaseServer.countDown();
            serverPool.shutdownNow();
        }
    }

    @Test
    void serverDripFeedingHeadersAbortsAtTotalDeadline() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService serverPool = Executors.newSingleThreadExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    readRequestHeaders(socket);
                    OutputStream out = socket.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nX-Slow: ".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    // Keep the socket active (one byte every 200 ms) so socket timeout cannot fire.
                    while (!releaseServer.await(200, TimeUnit.MILLISECONDS)) {
                        out.write('a');
                        out.flush();
                    }
                } catch (Exception ignored) {
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofMillis(700))) {
                long started = System.nanoTime();
                assertThatThrownBy(() -> client.postJson(
                        "https://webhook.test:" + port + "/hook", "{\"ok\":true}", Map.of()))
                        .isInstanceOf(IOException.class)
                        .hasMessageContaining("total deadline");
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertThat(elapsedMs).isBetween(550L, 2000L);
            }
        } finally {
            releaseServer.countDown();
            serverPool.shutdownNow();
        }
    }

    @Test
    void uninterruptibleBlockingResolverAbortsAtTotalDeadline() throws Exception {
        CountDownLatch releaseResolver = new CountDownLatch(1);
        DnsResolver blockingResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                long endNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (System.nanoTime() < endNanos) {
                    long remainingNanos = endNanos - System.nanoTime();
                    if (remainingNanos <= 0) {
                        break;
                    }
                    try {
                        if (releaseResolver.await(remainingNanos, TimeUnit.NANOSECONDS)) {
                            break;
                        }
                    } catch (InterruptedException ignored) {
                        // Simulate an uninterruptible native resolver call.
                    }
                }
                return new InetAddress[] {InetAddress.getByName("127.0.0.1")};
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };

        try (WebhookHttpClient client = new WebhookHttpClient(
                true, blockingResolver, SSLContext.getDefault(),
                Duration.ofSeconds(2), Duration.ofMillis(500))) {
            long started = System.nanoTime();
            assertThatThrownBy(() -> client.postJson(
                    "https://slow-dns.test/hook", "{}", Map.of()))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("total deadline");
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(elapsedMs).isBetween(400L, 1800L);
        } finally {
            releaseResolver.countDown();
        }
    }

    @Test
    void redirectIsNotFollowed() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        AtomicInteger requests = new AtomicInteger();
        ExecutorService serverPool = Executors.newSingleThreadExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                while (!server.isClosed()) {
                    try (SSLSocket socket = (SSLSocket) server.accept()) {
                        requests.incrementAndGet();
                        readRequestHeaders(socket);
                        String resp = "HTTP/1.1 302 Found\r\nLocation: https://webhook.test:" + port
                                + "/other\r\nContent-Length: 0\r\n\r\n";
                        socket.getOutputStream().write(resp.getBytes(StandardCharsets.US_ASCII));
                        socket.getOutputStream().flush();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofSeconds(3))) {
                WebhookChannel channel = new WebhookChannel(new ObjectMapper(), true, "https://app.test", client);
                assertThat(channel.post("https://webhook.test:" + port + "/hook", Notification.of(new LocalizedText("t", null), new LocalizedText("m", null)), "tr"))
                        .isFalse();
            }
            assertThat(requests.get()).isEqualTo(1);
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    void hostHeaderAndSniCarryOriginalHostName() throws Exception {
        KeyMaterial cert = generateSelfSignedCert("webhook.test");
        SSLContext ssl = sslContextFor(cert, cert.cert());
        AtomicReference<String> observedSni = new AtomicReference<>();
        AtomicReference<String> observedHost = new AtomicReference<>();
        AtomicReference<String> observedUserAgent = new AtomicReference<>();
        ExecutorService serverPool = Executors.newSingleThreadExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    socket.startHandshake();
                    if (socket.getSession() instanceof ExtendedSSLSession ext) {
                        for (SNIServerName name : ext.getRequestedServerNames()) {
                            if (name instanceof SNIHostName hostName) {
                                observedSni.set(hostName.getAsciiName());
                            }
                        }
                    }
                    List<String> lines = readRequestHeaders(socket);
                    for (String line : lines) {
                        if (line.regionMatches(true, 0, "Host:", 0, 5)) {
                            observedHost.set(line.substring(5).trim());
                        } else if (line.regionMatches(true, 0, "User-Agent:", 0, 11)) {
                            observedUserAgent.set(line.substring(11).trim());
                        }
                    }
                    socket.getOutputStream().write("HTTP/1.1 204 No Content\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Exception ignored) {
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofSeconds(3))) {
                WebhookChannel channel = new WebhookChannel(new ObjectMapper(), true, "https://app.test", client);
                assertThat(channel.post("https://webhook.test:" + port + "/hook", Notification.of(new LocalizedText("t", null), new LocalizedText("m", null)), "tr"))
                        .isTrue();
            }

            assertThat(observedSni.get()).isEqualTo("webhook.test");
            assertThat(observedHost.get()).isEqualTo("webhook.test:" + port);
            assertThat(observedUserAgent.get()).isEqualTo("FaultLens-Webhook/1");
        } finally {
            serverPool.shutdownNow();
        }
    }

    @Test
    void wrongCertificateHostNameIsRefused() throws Exception {
        // Trusted certificate issued for a DIFFERENT hostname -> hostname verification must refuse.
        KeyMaterial wrongCert = generateSelfSignedCert("other.test");
        SSLContext ssl = sslContextFor(wrongCert, wrongCert.cert());
        ExecutorService serverPool = Executors.newSingleThreadExecutor();

        try (SSLServerSocket server = (SSLServerSocket) ssl.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int port = server.getLocalPort();
            serverPool.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    socket.startHandshake();
                    readRequestHeaders(socket);
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Exception ignored) {
                }
            });

            DnsResolver loopback = fixedResolver(new AtomicInteger(), InetAddress.getByName("127.0.0.1"));
            try (WebhookHttpClient client = new WebhookHttpClient(
                    true, loopback, ssl, Duration.ofSeconds(2), Duration.ofSeconds(3))) {
                assertThatThrownBy(() -> client.postJson(
                        "https://webhook.test:" + port + "/hook", "{}", Map.of()))
                        .isInstanceOf(SSLException.class);
            }
        } finally {
            serverPool.shutdownNow();
        }
    }

    private static DnsResolver fixedResolver(AtomicInteger calls, InetAddress... addresses) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) {
                calls.incrementAndGet();
                return addresses;
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
    }

    private static List<String> readRequestHeaders(SSLSocket socket) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        List<String> lines = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            lines.add(line);
        }
        return lines;
    }

    /* ── Pure-JDK self-signed X.509v3 certificate helper (with dNSName SAN) ── */

    record KeyMaterial(PrivateKey privateKey, X509Certificate cert) {
    }

    static KeyMaterial generateSelfSignedCert(String dnsName) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = gen.generateKeyPair();

        // OID 1.2.840.10045.4.3.2 (ecdsa-with-SHA256), no parameters per RFC 5758
        byte[] ecdsaSha256 = derSeq(derOid(new byte[] {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x04, 0x03, 0x02}));
        // Subject & Issuer: CN=<dnsName> (OID 2.5.4.3)
        byte[] name = derSeq(derSet(derSeq(derOid(new byte[] {0x55, 0x04, 0x03}), derUtf8(dnsName))));
        byte[] validity = derSeq(derUtcTime("250101000000Z"), derUtcTime("350101000000Z"));
        // SubjectAlternativeName (OID 2.5.29.17) -> SEQUENCE { [2] IMPLICIT IA5String dnsName }
        byte[] sanValue = derSeq(derTag(0x82, dnsName.getBytes(StandardCharsets.US_ASCII)));
        byte[] sanExt = derSeq(derOid(new byte[] {0x55, 0x1d, 0x11}), derOctetString(sanValue));
        byte[] extensions = derTag(0xa3, derSeq(sanExt));
        byte[] version = derTag(0xa0, derInteger(BigInteger.valueOf(2)));
        byte[] serial = derInteger(BigInteger.valueOf((System.nanoTime() & 0x7fff_ffffL) | 1L));
        byte[] spki = kp.getPublic().getEncoded();

        byte[] tbs = derSeq(version, serial, ecdsaSha256, name, validity, name, spki, extensions);

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] certDer = derSeq(tbs, ecdsaSha256, derBitString(sig.sign()));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
        return new KeyMaterial(kp.getPrivate(), cert);
    }

    static SSLContext sslContextFor(KeyMaterial serverKey, X509Certificate trustedCert) throws Exception {
        char[] password = "changeit".toCharArray();
        KeyStore serverKs = KeyStore.getInstance("PKCS12");
        serverKs.load(null, null);
        serverKs.setKeyEntry("server", serverKey.privateKey(), password, new Certificate[] {serverKey.cert()});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(serverKs, password);

        KeyStore trustKs = KeyStore.getInstance("PKCS12");
        trustKs.load(null, null);
        trustKs.setCertificateEntry("trusted", trustedCert);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustKs);

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ctx;
    }

    private static byte[] derSeq(byte[]... parts) {
        return derTag(0x30, concat(parts));
    }

    private static byte[] derSet(byte[]... parts) {
        return derTag(0x31, concat(parts));
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derTag(0x06, oidBytes);
    }

    private static byte[] derUtf8(String text) {
        return derTag(0x0c, text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derUtcTime(String text) {
        return derTag(0x17, text.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derOctetString(byte[] content) {
        return derTag(0x04, content);
    }

    private static byte[] derInteger(BigInteger value) {
        return derTag(0x02, value.toByteArray());
    }

    private static byte[] derBitString(byte[] content) {
        byte[] padded = new byte[content.length + 1];
        padded[0] = 0;
        System.arraycopy(content, 0, padded, 1, content.length);
        return derTag(0x03, padded);
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 4);
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
