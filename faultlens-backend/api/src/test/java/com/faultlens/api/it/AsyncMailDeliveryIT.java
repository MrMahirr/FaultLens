package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Proves that outbound account e-mails are genuinely asynchronous (P11 / 14).
 *
 * <p>Uses a dedicated Spring test context pointing {@code spring.mail.*} at a local blackhole
 * {@link ServerSocket} that accepts TCP connections and never sends an SMTP greeting banner (forcing
 * a 3-second SMTP read timeout), without mutating any shared {@code JavaMailSenderImpl} bean.
 * Because the HTTP response returns in well under 1 second while the background worker holds open
 * the TCP connection until the 3-second timeout fires, this proves SMTP never blocks the HTTP path.
 */
class AsyncMailDeliveryIT extends AbstractIntegrationTest {
    private static final int SMTP_TIMEOUT_MS = 3000;

    private static final ServerSocket BLACKHOLE;
    private static final List<Socket> ACCEPTED_SOCKETS = Collections.synchronizedList(new ArrayList<>());
    private static final AtomicInteger ACCEPTED_COUNT = new AtomicInteger();

    static {
        try {
            BLACKHOLE = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
            Thread acceptor = new Thread(() -> {
                while (!BLACKHOLE.isClosed()) {
                    try {
                        Socket client = BLACKHOLE.accept();
                        ACCEPTED_SOCKETS.add(client);
                        ACCEPTED_COUNT.incrementAndGet();
                        // Intentionally never write an SMTP banner and never close until teardown.
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }, "smtp-blackhole-acceptor");
            acceptor.setDaemon(true);
            acceptor.start();
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void blackholeSmtpProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", BLACKHOLE::getLocalPort);
        registry.add("spring.mail.properties.mail.smtp.auth", () -> "false");
        registry.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
        registry.add("spring.mail.properties.mail.smtp.connectiontimeout", () -> Integer.toString(SMTP_TIMEOUT_MS));
        registry.add("spring.mail.properties.mail.smtp.timeout", () -> Integer.toString(SMTP_TIMEOUT_MS));
        registry.add("spring.mail.properties.mail.smtp.writetimeout", () -> Integer.toString(SMTP_TIMEOUT_MS));
        registry.add("faultlens.auth.password-reset-enabled", () -> "true");
    }

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private StringRedisTemplate redis;

    private final JdbcTemplate owner = ownerJdbc();
    private final List<Long> createdUsers = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        createdUsers.forEach(id -> owner.update("DELETE FROM users WHERE id = ?", id));
        createdUsers.clear();
        for (String pattern : List.of("faultlens:auth-rate:*")) {
            Set<String> keys = redis.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        }
    }

    @AfterAll
    static void closeBlackhole() {
        synchronized (ACCEPTED_SOCKETS) {
            for (Socket socket : ACCEPTED_SOCKETS) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // best effort
                }
            }
            ACCEPTED_SOCKETS.clear();
        }
        try {
            BLACKHOLE.close();
        } catch (IOException ignored) {
            // best effort
        }
    }

    @Test
    void forgotPasswordReturnsImmediatelyWhileBackgroundWorkerHangsOnUnresponsiveSmtpServer() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "hang." + suffix + "@example.test";
        long userId = owner.queryForObject(
                """
                INSERT INTO users (username, password, email, role, platform_admin, must_change_password,
                                   created_at, activated_at, email_verified_at, locale, managed_by_workspace_id)
                VALUES (?, ?, ?, 'VIEWER', FALSE, FALSE, now(), now(), now(), 'en', NULL)
                RETURNING id
                """,
                Long.class, "hang-" + suffix, passwordEncoder.encode("Strong-Pass-1!"), email);
        createdUsers.add(userId);

        int acceptedBefore = ACCEPTED_COUNT.get();
        double failedBefore = meterRegistry.counter("faultlens.mail.failed", "kind", "reset_password").count();

        long startNanos = System.nanoTime();
        ResponseEntity<JsonNode> response = exchange(
                HttpMethod.POST, "/api/v1/auth/forgot-password", null, Map.of("email", email));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        // 1. HTTP response returned well before the 3-second SMTP timeout.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().at("/data/status").asText()).isEqualTo("RESET_EMAIL_SENT");
        assertThat(elapsedMs)
                .as("HTTP response (%dms) must return well before the %dms SMTP read timeout", elapsedMs, SMTP_TIMEOUT_MS)
                .isLessThan(SMTP_TIMEOUT_MS / 2L);

        // 2. Async worker actually connected to the blackhole socket and eventually timed out.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(ACCEPTED_COUNT.get()).isGreaterThan(acceptedBefore));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(meterRegistry.counter("faultlens.mail.failed", "kind", "reset_password").count())
                        .isGreaterThan(failedBefore));
    }
}
