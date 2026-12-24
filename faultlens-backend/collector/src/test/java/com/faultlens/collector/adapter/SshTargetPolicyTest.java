package com.faultlens.collector.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.collector.support.PermittedWorkspaces;
import com.faultlens.common.exception.CollectorException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SshTargetPolicyTest {
    private static final Long WORKSPACE = 4L;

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
        SshTargetPolicy policy = new SshTargetPolicy(new CollectorProperties(), PermittedWorkspaces.of(WORKSPACE));

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed(target, WORKSPACE))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"postgres", "redis", "kafka", "internal.corp"})
    void rejectsHostnamesThatResolveToPrivateAddresses(String hostname) {
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                PermittedWorkspaces.of(WORKSPACE),
                host -> new InetAddress[] {InetAddress.getByName("172.18.0.5")});

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed(hostname, WORKSPACE))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void rejectsHostnameWhenAnyResolvedAddressIsPrivate() {
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                PermittedWorkspaces.of(WORKSPACE),
                host -> new InetAddress[] {
                        InetAddress.getByName("93.184.216.34"),
                        InetAddress.getByName("169.254.169.254")
                });

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed("dual.example.com", WORKSPACE))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    @Test
    void rejectsUnresolvableHostnameWhenPrivateTargetsDisallowed() {
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                PermittedWorkspaces.of(WORKSPACE),
                host -> {
                    throw new UnknownHostException(host);
                });

        assertThatThrownBy(() -> policy.resolveAndRequireAllowed("nonexistent.invalid", WORKSPACE))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
    }

    /** Otherwise the answer tells which internal names exist. */
    @Test
    void theAnswerDoesNotSayWhyATargetIsRefused() {
        SshTargetPolicy policy = new SshTargetPolicy(new CollectorProperties(), PermittedWorkspaces.none(), host -> {
            return switch (host) {
                case "internal.corp" -> new InetAddress[] {InetAddress.getByName("10.0.0.5")};
                case "empty.corp" -> new InetAddress[0];
                default -> throw new UnknownHostException(host);
            };
        });
        Set<String> messages = new HashSet<>();

        for (String target : List.of("internal.corp", "empty.corp", "missing.corp", "localhost")) {
            assertThatThrownBy(() -> policy.resolveAndRequireAllowed(target, WORKSPACE))
                    .isInstanceOfSatisfying(CollectorException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
                        assertThat(ex).hasNoCause();
                        messages.add(ex.getMessage());
                    });
        }

        assertThat(messages).hasSize(1);
        assertThat(SshAdapter.genericHealthMessage(SshTargetPolicy.CODE_TARGET_NOT_ALLOWED))
                .as("source health").endsWith(messages.iterator().next());
    }

    @Test
    void resolvesPublicHostnameOnceAndReturnsCheckedAddress() {
        AtomicInteger lookups = new AtomicInteger();
        SshTargetPolicy policy = new SshTargetPolicy(
                new CollectorProperties(),
                PermittedWorkspaces.of(WORKSPACE),
                host -> {
                    lookups.incrementAndGet();
                    return new InetAddress[] {InetAddress.getByName("93.184.216.34")};
                });

        InetAddress resolved = policy.resolveAndRequireAllowed("logs.example.com", WORKSPACE);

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
        SshTargetPolicy policy = new SshTargetPolicy(new CollectorProperties(), PermittedWorkspaces.of(WORKSPACE));

        InetAddress resolved = policy.resolveAndRequireAllowed(target, WORKSPACE);

        assertThat(resolved).isNotNull();
    }

    @Test
    void allowsPrivateTargetsWhenTheInstallationAndTheWorkspaceAllowThem() {
        SshTargetPolicy policy = new SshTargetPolicy(privateTargetsEnabled(), PermittedWorkspaces.of(WORKSPACE));

        assertThat(policy.resolveAndRequireAllowed("127.0.0.1", WORKSPACE)).isNull();
        assertThat(policy.resolveAndRequireAllowed("10.0.0.5", WORKSPACE)).isNull();
        assertThat(policy.resolveAndRequireAllowed("169.254.169.254", WORKSPACE)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.0.0.5", "169.254.169.254", "::1", "localhost"})
    void theInstallationsFlagAloneDoesNotOpenTheInternalNetwork(String target) {
        SshTargetPolicy policy = new SshTargetPolicy(privateTargetsEnabled(), PermittedWorkspaces.of(WORKSPACE));

        for (Long other : new Long[] {5L, null}) {
            assertThatThrownBy(() -> policy.resolveAndRequireAllowed(target, other))
                    .isInstanceOf(CollectorException.class)
                    .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
        }
    }

    /** With the flag on, too, such a workspace gets the address that was checked to connect to. */
    @Test
    void aWorkspaceWithoutThePermissionStillReachesPublicTargetsByTheCheckedAddress() {
        SshTargetPolicy policy = new SshTargetPolicy(privateTargetsEnabled(), PermittedWorkspaces.none(),
                host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")});

        assertThat(policy.resolveAndRequireAllowed("logs.example.com", WORKSPACE).getHostAddress())
                .isEqualTo("93.184.216.34");
    }

    private static CollectorProperties privateTargetsEnabled() {
        CollectorProperties props = new CollectorProperties();
        props.getSsh().setAllowPrivateTargets(true);
        return props;
    }
}
