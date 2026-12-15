package com.faultlens.collector.adapter;

import com.faultlens.collector.config.CollectorProperties;
import com.faultlens.common.exception.CollectorException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * SSRF guard for SSH log source targets ({@code faultlens.collector.ssh.allow-private-targets}).
 *
 * <p>When private targets are disallowed (the default), every SSH host is resolved once and all
 * returned IP addresses are verified to be globally routable public addresses — rejecting loopback,
 * link-local (including cloud metadata {@code 169.254.169.254}), RFC 1918, CGNAT ({@code 100.64.0.0/10}),
 * IPv6 ULA ({@code fc00::/7}), unspecified ({@code 0.0.0.0} / {@code ::}), multicast, and internal
 * hostnames that resolve to any of those. The resolved {@link InetAddress} is returned so callers
 * connect directly to the checked IP and prevent DNS rebinding.
 */
@Component
public class SshTargetPolicy {
    public static final String CODE_TARGET_NOT_ALLOWED = "SSH_TARGET_NOT_ALLOWED";

    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolveAll(String host) throws UnknownHostException;
    }

    private final CollectorProperties properties;
    private final HostResolver resolver;

    @Autowired
    public SshTargetPolicy(CollectorProperties properties) {
        this(properties, InetAddress::getAllByName);
    }

    public SshTargetPolicy(CollectorProperties properties, HostResolver resolver) {
        this.properties = properties;
        this.resolver = resolver;
    }

    /**
     * Resolves {@code rawHost} once and verifies every returned address when private targets are
     * disallowed.
     *
     * @return the validated {@link InetAddress} to connect to directly when SSRF checks are active,
     *     or {@code null} when {@code allow-private-targets=true}
     * @throws CollectorException with code {@value #CODE_TARGET_NOT_ALLOWED} when the target is
     *     disallowed or cannot be resolved
     */
    public InetAddress resolveAndRequireAllowed(String rawHost) {
        String host = stripBrackets(rawHost);
        if (host == null || host.isBlank()) {
            throw new CollectorException("SSH target host is required", CODE_TARGET_NOT_ALLOWED);
        }
        if (properties.getSsh().isAllowPrivateTargets()) {
            return null;
        }

        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.equals("localhost") || lower.endsWith(".localhost")) {
            throw new CollectorException("SSH target address is not allowed", CODE_TARGET_NOT_ALLOWED);
        }

        InetAddress[] addresses;
        try {
            addresses = resolver.resolveAll(host);
        } catch (UnknownHostException ex) {
            throw new CollectorException(
                    "SSH target host could not be resolved or is not allowed",
                    CODE_TARGET_NOT_ALLOWED,
                    ex);
        }
        if (addresses == null || addresses.length == 0) {
            throw new CollectorException("SSH target address is not allowed", CODE_TARGET_NOT_ALLOWED);
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new CollectorException(
                        "SSH target address is not allowed", CODE_TARGET_NOT_ALLOWED);
            }
        }
        return addresses[0];
    }

    /**
     * Returns true when {@code address} is a globally routable public IPv4 or IPv6 address.
     */
    public static boolean isPublicAddress(InetAddress address) {
        if (address == null
                || address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            return isPublicIpv4(b);
        }
        if (address instanceof Inet6Address) {
            return isPublicIpv6(b);
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] b) {
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        int third = b[2] & 0xff;
        if (first == 0 // 0.0.0.0/8 ("this" network)
                || first == 10 // RFC 1918 10.0.0.0/8
                || first == 127 // Loopback 127.0.0.0/8
                || (first == 100 && second >= 64 && second <= 127) // CGNAT 100.64.0.0/10
                || (first == 169 && second == 254) // Link-local / cloud metadata 169.254.0.0/16
                || (first == 172 && second >= 16 && second <= 31) // RFC 1918 172.16.0.0/12
                || (first == 192 && second == 168) // RFC 1918 192.168.0.0/16
                || (first == 192 && second == 0 && third == 0) // IETF protocol assignments 192.0.0.0/24
                || (first == 198 && (second == 18 || second == 19)) // Benchmarking 198.18.0.0/15
                || first >= 224) { // Multicast (224/4), reserved & broadcast (240/4)
            return false;
        }
        return true;
    }

    private static boolean isPublicIpv6(byte[] b) {
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        // Unique local addresses (fc00::/7)
        if ((first & 0xfe) == 0xfc) {
            return false;
        }
        // Link-local unicast (fe80::/10)
        if (first == 0xfe && (second & 0xc0) == 0x80) {
            return false;
        }
        // Multicast (ff00::/8)
        if (first == 0xff) {
            return false;
        }
        // Discard-only (100::/64)
        if (first == 0x01 && second == 0 && allZero(b, 2, 8)) {
            return false;
        }
        // IPv4-mapped (::ffff:a.b.c.d)
        if (allZero(b, 0, 10) && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
            return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]});
        }
        // IPv4-compatible (::a.b.c.d)
        if (allZero(b, 0, 12)) {
            return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]});
        }
        // NAT64 well-known prefix (64:ff9b::/96)
        if (b[0] == 0x00 && b[1] == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b
                && allZero(b, 4, 12)) {
            return isPublicIpv4(new byte[] {b[12], b[13], b[14], b[15]});
        }
        return true;
    }

    private static boolean allZero(byte[] b, int fromInclusive, int toExclusive) {
        for (int i = fromInclusive; i < toExclusive; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String stripBrackets(String rawHost) {
        if (rawHost == null) {
            return null;
        }
        String trimmed = rawHost.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }
}
