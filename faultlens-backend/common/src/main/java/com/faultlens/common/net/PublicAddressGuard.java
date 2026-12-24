package com.faultlens.common.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/**
 * The single answer to "is this a public address?" for every connection whose target a user chooses
 * (webhooks, SSH sources).
 *
 * <ul>
 *   <li>IPv4: every address is public except those in the special-purpose ranges listed in
 *       {@link #isPublicIpv4}: private, loopback, link-local (with the cloud metadata address
 *       {@code 169.254.169.254}), carrier-grade NAT, multicast, reserved and a few more.</li>
 *   <li>IPv6: only global unicast {@code 2000::/3} is public, without Teredo.</li>
 *   <li>IPv6 addresses that carry an IPv4 address (mapped, compatible, SIIT, NAT64, 6to4, ISATAP) are
 *       not public when that IPv4 address is not.</li>
 * </ul>
 *
 * <p>The documentation ranges count as public: nothing answers there. Judges addresses only. Names are
 * resolved by the callers, which must check every address they get.
 */
public final class PublicAddressGuard {
    private PublicAddressGuard() {
    }

    /** True when {@code address} is a globally routable unicast address; {@code null} is not. */
    public static boolean isPublic(InetAddress address) {
        if (address == null
                || address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() // RFC 1918, and the old fec0::/10
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            return isPublicIpv4(b, 0);
        }
        return address instanceof Inet6Address && isPublicIpv6(b);
    }

    /** Checks the IPv4 address in the four bytes from {@code offset}, also inside an IPv6 address. */
    private static boolean isPublicIpv4(byte[] b, int offset) {
        int first = b[offset] & 0xff;
        int second = b[offset + 1] & 0xff;
        int third = b[offset + 2] & 0xff;
        return !(first == 0 // "this" network 0.0.0.0/8
                || first == 10 // RFC 1918 10.0.0.0/8
                || first == 127 // loopback 127.0.0.0/8
                || (first == 100 && second >= 64 && second <= 127) // carrier-grade NAT 100.64.0.0/10
                || (first == 169 && second == 254) // link-local, cloud metadata 169.254.0.0/16
                || (first == 172 && second >= 16 && second <= 31) // RFC 1918 172.16.0.0/12
                || (first == 192 && second == 168) // RFC 1918 192.168.0.0/16
                || (first == 192 && second == 0 && third == 0) // IETF protocol assignments 192.0.0.0/24
                || (first == 198 && (second == 18 || second == 19)) // benchmarking 198.18.0.0/15
                || first >= 224); // multicast 224.0.0.0/4, reserved and broadcast 240.0.0.0/4
    }

    private static boolean isPublicIpv6(byte[] b) {
        if (startsWith(b, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff) // IPv4-mapped ::ffff:a.b.c.d
                || startsWith(b, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) // IPv4-compatible ::a.b.c.d
                || startsWith(b, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0) // SIIT ::ffff:0:a.b.c.d
                || startsWith(b, 0x00, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0)) { // NAT64 64:ff9b::/96
            return isPublicIpv4(b, 12);
        }
        if ((b[0] & 0xe0) != 0x20) { // outside global unicast 2000::/3: unique local, local NAT64, ...
            return false;
        }
        if (startsWith(b, 0x20, 0x01, 0, 0)) { // Teredo 2001::/32: ends at an IPv4 address it hides
            return false;
        }
        if (startsWith(b, 0x20, 0x02) && !isPublicIpv4(b, 2)) { // 6to4 2002:a.b.c.d::/48
            return false;
        }
        // ISATAP: an interface id of [02]00:5efe:a.b.c.d, in any network
        boolean isatap = (b[8] & 0xfd) == 0 && b[9] == 0 && b[10] == 0x5e && (b[11] & 0xff) == 0xfe;
        return !isatap || isPublicIpv4(b, 12);
    }

    private static boolean startsWith(byte[] b, int... prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if ((b[i] & 0xff) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
