package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.common.exception.CollectorException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SshTargetPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "127.0.0.1",
            "127.1.2.3",
            "0.0.0.0",
            "0.1.2.3",
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.1.100",
            "169.254.169.254",
            "169.254.0.1",
            "100.64.0.1",
            "100.127.255.254",
            "224.0.0.1",
            "239.255.255.250",
            "240.0.0.1",
            "255.255.255.255",
            "::1",
            "[::1]",
            "::",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "ff02::1",
            "::ffff:127.0.0.1",
            "::ffff:169.254.169.254",
            "::ffff:10.0.0.5",
            "::ffff:100.64.0.1",
            "localhost",
            "api.localhost"
    })
    void rejectsDisallowedPrivateAndSpecialTargetsByDefault(String target) {
        SshTargetPolicy policy = new SshTargetPolicy(new CollectorProperties());

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed(target))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"postgres", "redis", "kafka", "internal.corp"})
    void rejectsHostnamesThatResolveToPrivateAddresses(String hostname) {
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                host -> new InetAddress[] {InetAddress.getByName("172.18.0.5")});

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed(hostname))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void rejectsHostnameWhenAnyResolvedAddressIsPrivate() {
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                host -> new InetAddress[] {
                        InetAddress.getByName("93.184.216.34"),
                        InetAddress.getByName("169.254.169.254")
                });

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed("dual.example.com"))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void rejectsUnresolvableHostnameWhenPrivateTargetsDisallowed() {
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                host -> {
                    throw new UnknownHostException(host);
                });

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed("nonexistent.invalid"))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void resolvesPublicHostnameOnceAndReturnsCheckedAddress() {
        AtomicInteger lookups = new AtomicInteger();
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                host -> {
                    lookups.incrementAndGet();
                    return new InetAddress[] {InetAddress.getByName("93.184.216.34")};
                });

        InetAddress resolved = policy.resolveAndRequireAllowed("logs.example.com");

        assertThat(resolved).isNotNull();
        assertThat(resolved.getHostAddress()).isEqualTo("93.184.216.34");
        assertThat(lookups.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "93.184.216.34",
            "100.63.255.254",
            "100.128.0.1",
            "172.15.0.1",
            "172.32.0.1",
            "2606:2800:220:1:248:1893:25c8:1946",
            "[2606:2800:220:1:248:1893:25c8:1946]"
    })
    void allowsPublicAddresses(String target) {
        SshTargetPolicy policy = new SshTargetPolicy(new CollectorProperties());

        InetAddress resolved = policy.resolveAndRequireAllowed(target);

        assertThat(resolved).isNotNull();
    }

    @Test
    void allowsPrivateTargetsWhenExplicitlyEnabled() {
        CollectorProperties props = new CollectorProperties();
        props.getSsh().setAllowPrivateTargets(true);
        SshTargetPolicy policy = new SshTargetPolicy(props);

        assertThat(policy.resolveAndRequireAllowed("127.0.0.1")).isNull();
        assertThat(policy.resolveAndRequireAllowed("10.0.0.5")).isNull();
        assertThat(policy.resolveAndRequireAllowed("169.254.169.254")).isNull();
    }
}
