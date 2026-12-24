package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class ClientIpResolverTest {
    @Test
    void ignoresXForwardedForWhenNoTrustedProxiesConfigured() {
        AuthProperties props = new AuthProperties();
        ClientIpResolver resolver = new ClientIpResolver(props);

        assertThat(resolver.resolve("127.0.0.1", "203.0.113.50")).isEqualTo("127.0.0.1");
        assertThat(resolver.resolve("198.51.100.7", "203.0.113.50, 10.0.0.1")).isEqualTo("198.51.100.7");
    }

    @Test
    void ignoresXForwardedForWhenDirectPeerIsNotTrusted() {
        AuthProperties props = new AuthProperties();
        props.setTrustedProxies(List.of("10.0.0.0/8", "127.0.0.1/32"));
        ClientIpResolver resolver = new ClientIpResolver(props);

        assertThat(resolver.resolve("198.51.100.9", "203.0.113.42")).isEqualTo("198.51.100.9");
    }

    @Test
    void readsRightmostUntrustedHopWhenPeerIsTrusted() {
        AuthProperties props = new AuthProperties();
        props.setTrustedProxies(List.of("127.0.0.1/32", "172.16.0.0/12", "::1/128"));
        ClientIpResolver resolver = new ClientIpResolver(props);

        // Single edge proxy setting X-Forwarded-For: $remote_addr
        assertThat(resolver.resolve("127.0.0.1", "203.0.113.10")).isEqualTo("203.0.113.10");

        // Attacker spoofed leftmost entry, proxy appended real client IP + internal hop
        assertThat(resolver.resolve("172.18.0.1", "1.2.3.4, 203.0.113.25, 172.17.0.5"))
                .isEqualTo("203.0.113.25");

        // IPv6 trusted proxy forwarding IPv6 client
        assertThat(resolver.resolve("::1", "2001:db8::1")).isEqualTo("2001:db8:0:0:0:0:0:1");
    }

    @Test
    void fallsBackSafelyOnMalformedHeaderFromTrustedProxy() {
        AuthProperties props = new AuthProperties();
        props.setTrustedProxies(List.of("127.0.0.1/32"));
        ClientIpResolver resolver = new ClientIpResolver(props);

        assertThat(resolver.resolve("127.0.0.1", "not-an-ip")).isEqualTo("127.0.0.1");
        assertThat(resolver.resolve("127.0.0.1", "   ")).isEqualTo("127.0.0.1");
        assertThat(resolver.resolve("127.0.0.1", null)).isEqualTo("127.0.0.1");
    }

    @Test
    void rateLimitBucketKeepsIpv4ExactAndTruncatesIpv6To64Prefix() {
        assertThat(ClientIpResolver.rateLimitBucket("203.0.113.10")).isEqualTo("203.0.113.10");
        assertThat(ClientIpResolver.rateLimitBucket("203.0.113.11")).isEqualTo("203.0.113.11");
        // IPv4-mapped IPv6 resolves to its IPv4 /32 address.
        assertThat(ClientIpResolver.rateLimitBucket("::ffff:203.0.113.10")).isEqualTo("203.0.113.10");

        // Different interface IDs in the same IPv6 /64 share one bucket.
        String hostA = ClientIpResolver.rateLimitBucket("2001:db8:abcd:1234::1");
        String hostB = ClientIpResolver.rateLimitBucket("2001:db8:abcd:1234:ffff:eeee:dddd:cccc");
        String otherSubnet = ClientIpResolver.rateLimitBucket("2001:db8:abcd:1235::1");
        assertThat(hostA).isEqualTo("2001:db8:abcd:1234:0:0:0:0/64");
        assertThat(hostB).isEqualTo(hostA);
        assertThat(otherSubnet).isEqualTo("2001:db8:abcd:1235:0:0:0:0/64").isNotEqualTo(hostA);

        assertThat(ClientIpResolver.rateLimitBucket(null)).isEqualTo("unknown");
        assertThat(ClientIpResolver.rateLimitBucket("  ")).isEqualTo("unknown");
    }

    @Test
    void logsStartupWarnWhenRegistrationEnabledAndTrustedProxiesEmpty() {
        Logger logger = (Logger) LoggerFactory.getLogger(ClientIpResolver.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            AuthProperties disabled = new AuthProperties();
            disabled.setRegistrationEnabled(false);
            new ClientIpResolver(disabled).warnIfRegistrationEnabledWithoutTrustedProxies();
            assertThat(appender.list).isEmpty();

            AuthProperties enabledWithProxy = new AuthProperties();
            enabledWithProxy.setRegistrationEnabled(true);
            enabledWithProxy.setTrustedProxies(List.of("172.17.0.1/32"));
            new ClientIpResolver(enabledWithProxy).warnIfRegistrationEnabledWithoutTrustedProxies();
            assertThat(appender.list).isEmpty();

            AuthProperties enabledNoProxy = new AuthProperties();
            enabledNoProxy.setRegistrationEnabled(true);
            new ClientIpResolver(enabledNoProxy).warnIfRegistrationEnabledWithoutTrustedProxies();
            assertThat(appender.list)
                    .hasSize(1)
                    .first()
                    .satisfies(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.WARN);
                        assertThat(event.getFormattedMessage()).contains("TRUSTED_PROXIES");
                    });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void warnsOnceWhenForwardedForArrivesFromAnUntrustedPeerWithoutLoggingTheHeader() {
        Logger logger = (Logger) LoggerFactory.getLogger(ClientIpResolver.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            AuthProperties properties = new AuthProperties();
            properties.setTrustedProxies(List.of("172.30.0.1/32"));
            ClientIpResolver resolver = new ClientIpResolver(properties);

            // Trusted peer: header honoured, nothing logged.
            assertThat(resolver.resolve("172.30.0.1", "203.0.113.7")).isEqualTo("203.0.113.7");
            assertThat(appender.list).isEmpty();

            // Untrusted peer with a header: ignored, and one rate-limited WARN naming only the peer.
            assertThat(resolver.resolve("198.51.100.4", "6.6.6.6")).isEqualTo("198.51.100.4");
            assertThat(resolver.resolve("198.51.100.5", "6.6.6.7")).isEqualTo("198.51.100.5");
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getLevel()).isEqualTo(Level.WARN);
            assertThat(appender.list.getFirst().getFormattedMessage())
                    .contains("198.51.100.4").doesNotContain("6.6.6.6");

            // No header from an untrusted peer: nothing to warn about.
            resolver.resolve("198.51.100.9", null);
            assertThat(appender.list).hasSize(1);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void parsesTrustedProxiesOnceAndWarnsOnlyOnceAboutInvalidEntriesNoneIsSilent() {
        Logger logger = (Logger) LoggerFactory.getLogger(ClientIpResolver.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            AuthProperties properties = new AuthProperties();
            properties.setTrustedProxies(List.of("not-an-ip", "172.30.0.1/32", "none"));
            ClientIpResolver resolver = new ClientIpResolver(properties);

            for (int i = 0; i < 5; i++) {
                assertThat(resolver.resolve("172.30.0.1", "203.0.113.7")).isEqualTo("203.0.113.7");
            }
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getFormattedMessage()).contains("not-an-ip");
        } finally {
            logger.detachAppender(appender);
        }
    }
}
