package com.faultlens.api.account;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Resolves the client IP address for rate limiting (P11 / 13).
 *
 * <p>{@code X-Forwarded-For} is honoured <strong>only</strong> when the direct TCP peer
 * ({@link HttpServletRequest#getRemoteAddr()}) matches one of the configured
 * {@code faultlens.auth.trusted-proxies} CIDRs. Otherwise the header is ignored completely so
 * clients cannot forge arbitrary IPs to bypass rate limits.
 *
 * <p>When the peer is trusted, {@code X-Forwarded-For} is walked right-to-left (closest hop first),
 * skipping trusted proxies and returning the first untrusted valid IP literal — preventing
 * spoofing via client-prepended entries when a proxy appends with {@code $proxy_add_x_forwarded_for}.
 */
@Slf4j
@Component
public class ClientIpResolver {
    private final AuthProperties properties;

    public ClientIpResolver(AuthProperties properties) {
        this.properties = properties;
    }

    /** At most one "untrusted X-Forwarded-For" warning per interval (the header is attacker-controlled). */
    private static final long UNTRUSTED_WARN_INTERVAL_MILLIS = Duration.ofMinutes(10).toMillis();

    private final AtomicLong lastUntrustedWarnMillis = new AtomicLong(Long.MIN_VALUE);

    @PostConstruct
    void warnIfRegistrationEnabledWithoutTrustedProxies() {
        trustedProxies(); // parse once at startup so invalid entries are reported immediately
        if (properties.isRegistrationEnabled() && trustedProxies().isEmpty()) {
            log.warn("Self-registration is enabled (REGISTRATION_ENABLED=true) but TRUSTED_PROXIES is empty; "
                    + "X-Forwarded-For headers will be ignored and all clients behind a reverse proxy will share "
                    + "one per-IP rate-limit bucket");
        }
    }

    /**
     * Logs (rate limited, peer address only, never the header value) that a forwarded-for header
     * arrived from a peer that is not a trusted proxy and was therefore ignored: either somebody is
     * spoofing it or {@code TRUSTED_PROXIES} does not name the real reverse proxy (so every client
     * would share one rate-limit bucket).
     */
    private void warnUntrustedForwardedFor(InetAddress peer) {
        long now = System.currentTimeMillis();
        long last = lastUntrustedWarnMillis.get();
        if ((last == Long.MIN_VALUE || now - last >= UNTRUSTED_WARN_INTERVAL_MILLIS)
                && lastUntrustedWarnMillis.compareAndSet(last, now)) {
            log.warn("Ignoring X-Forwarded-For from untrusted peer {}; if this is your reverse proxy, "
                    + "set TRUSTED_PROXIES to its address (Docker bridge gateway when containerized)",
                    peer.getHostAddress());
        }
    }

    /**
     * Converts a resolved client IP into its rate-limit bucket key: IPv4 stays {@code /32}
     * (exact address) while IPv6 is truncated to its {@code /64} network prefix so an attacker
     * rotating interface identifiers within a single /64 allocation cannot bypass per-IP limits.
     */
    public static String rateLimitBucket(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return "unknown";
        }
        Optional<InetAddress> parsed = parseLiteral(clientIp);
        if (parsed.isEmpty()) {
            return clientIp.trim();
        }
        InetAddress address = parsed.get();
        if (address instanceof Inet6Address) {
            byte[] masked = Arrays.copyOf(address.getAddress(), 16);
            Arrays.fill(masked, 8, 16, (byte) 0);
            try {
                return InetAddress.getByAddress(masked).getHostAddress() + "/64";
            } catch (UnknownHostException ex) {
                throw new IllegalStateException("Fixed 16-byte IPv6 prefix failed to construct", ex);
            }
        }
        return address.getHostAddress();
    }

    public String resolve(HttpServletRequest request) {
        return resolve(request.getRemoteAddr(), request.getHeader("X-Forwarded-For"));
    }

    public String resolve(String remoteAddr, String xForwardedFor) {
        Optional<InetAddress> peer = parseLiteral(remoteAddr);
        if (peer.isEmpty()) {
            return remoteAddr == null || remoteAddr.isBlank() ? "unknown" : remoteAddr.trim();
        }
        List<Cidr> trusted = trustedProxies();
        if (trusted.isEmpty() || !isTrusted(peer.get(), trusted)) {
            if (xForwardedFor != null && !xForwardedFor.isBlank()) {
                warnUntrustedForwardedFor(peer.get());
            }
            return peer.get().getHostAddress();
        }
        if (xForwardedFor == null || xForwardedFor.isBlank()) {
            return peer.get().getHostAddress();
        }

        String[] hops = xForwardedFor.split(",");
        InetAddress lastValid = peer.get();
        for (int i = hops.length - 1; i >= 0; i--) {
            String candidate = hops[i].trim();
            if (candidate.isEmpty()) {
                continue;
            }
            Optional<InetAddress> hop = parseLiteral(candidate);
            if (hop.isEmpty()) {
                // Malformed entry injected before our trusted proxy; stop walking and keep last valid hop.
                return lastValid.getHostAddress();
            }
            lastValid = hop.get();
            if (!isTrusted(hop.get(), trusted)) {
                return hop.get().getHostAddress();
            }
        }
        return lastValid.getHostAddress();
    }

    /** The configured value the cached parse belongs to, and the parsed CIDRs (never re-parsed per request). */
    private record ParsedProxies(List<String> source, List<Cidr> cidrs) {
    }

    private volatile ParsedProxies parsedProxies;

    /**
     * Trusted proxy CIDRs, parsed once per configured value (at startup, or again only if the
     * property list itself changes); invalid entries are warned about once, when parsed.
     */
    private List<Cidr> trustedProxies() {
        List<String> configured = properties.getTrustedProxies();
        ParsedProxies cached = parsedProxies;
        if (cached == null || !cached.source().equals(configured)) {
            cached = new ParsedProxies(
                    configured == null ? List.of() : List.copyOf(configured), parseCidrs(configured));
            parsedProxies = cached;
        }
        return cached.cidrs();
    }

    private static boolean isTrusted(InetAddress address, List<Cidr> trusted) {
        for (Cidr cidr : trusted) {
            if (cidr.matches(address)) {
                return true;
            }
        }
        return false;
    }

    private static List<Cidr> parseCidrs(List<String> rawEntries) {
        if (rawEntries == null || rawEntries.isEmpty()) {
            return List.of();
        }
        List<Cidr> result = new ArrayList<>();
        for (String entry : rawEntries) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            // Support comma-separated values within a single list element as well as YAML lists.
            for (String token : entry.split(",")) {
                String trimmed = token.trim();
                if (trimmed.isEmpty() || "none".equalsIgnoreCase(trimmed)) {
                    // "none" is the explicit way to trust no proxy (an empty value falls back to the
                    // compose default).
                    continue;
                }
                Cidr.parse(trimmed).ifPresentOrElse(
                        result::add,
                        () -> log.warn("Ignoring invalid trusted proxy CIDR '{}'", trimmed));
            }
        }
        return result;
    }

    /** Parses an IPv4 or IPv6 literal without ever triggering a DNS lookup. */
    static Optional<InetAddress> parseLiteral(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String trimmed = raw.trim();
        // Strip IPv6 zone identifier (e.g. fe80::1%eth0) or brackets if present.
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        int zone = trimmed.indexOf('%');
        if (zone >= 0) {
            trimmed = trimmed.substring(0, zone);
        }
        try {
            return Optional.of(InetAddress.ofLiteral(trimmed));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private record Cidr(byte[] networkBytes, int prefixLength) {
        static Optional<Cidr> parse(String spec) {
            int slash = spec.indexOf('/');
            String ipPart = slash >= 0 ? spec.substring(0, slash).trim() : spec.trim();
            Optional<InetAddress> addr = parseLiteral(ipPart);
            if (addr.isEmpty()) {
                return Optional.empty();
            }
            byte[] bytes = addr.get().getAddress();
            int maxBits = bytes.length * 8;
            int prefix;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(spec.substring(slash + 1).trim());
                } catch (NumberFormatException ex) {
                    return Optional.empty();
                }
                if (prefix < 0 || prefix > maxBits) {
                    return Optional.empty();
                }
            } else {
                prefix = maxBits;
            }
            return Optional.of(new Cidr(bytes, prefix));
        }

        boolean matches(InetAddress candidate) {
            byte[] target = candidate.getAddress();
            if (target.length != networkBytes.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            int remainderBits = prefixLength % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (target[i] != networkBytes[i]) {
                    return false;
                }
            }
            if (remainderBits > 0) {
                int mask = (0xFF << (8 - remainderBits)) & 0xFF;
                return (target[fullBytes] & mask) == (networkBytes[fullBytes] & mask);
            }
            return true;
        }
    }
}
