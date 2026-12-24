package com.faultlens.common.net;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Inet6Address;
import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublicAddressGuardTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0", "0.1.2.3", // unspecified, "this" network
            "127.0.0.1", "127.1.2.3",
            "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.10",
            "100.64.0.1", "100.127.255.254", // carrier-grade NAT
            "169.254.169.254", // cloud metadata
            "192.0.0.1", // IETF protocol assignments
            "198.18.0.1", "198.19.255.254", // benchmarking
            "224.0.0.1", "239.255.255.250", // multicast
            "240.0.0.1", "255.255.255.255"}) // reserved, broadcast
    void internalIpv4IsNotPublic(String ip) throws Exception {
        assertThat(PublicAddressGuard.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "::", "::1",
            "fc00::1", "fd12:3456:789a::1", // unique local
            "fe80::1", "fec0::1", "feff::1", // link-local, old site-local
            "ff02::1", // multicast
            "100::1", // discard-only
            "64:ff9b:2::1", "4000::1", "5f00::1", "e000::1", // outside global unicast 2000::/3
            "2001::1", "2001:0:808:808::1"}) // Teredo, whatever is inside
    void internalIpv6IsNotPublic(String ip) throws Exception {
        assertThat(PublicAddressGuard.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "::ffff:127.0.0.1", "::ffff:169.254.169.254", // IPv4-mapped
            "::10.0.0.5", "::169.254.169.254", // IPv4-compatible
            "64:ff9b::10.0.0.5", "64:ff9b::169.254.169.254", // NAT64
            "::ffff:0:10.0.0.5", "::ffff:0:169.254.169.254", // SIIT
            "2606:2800::5efe:10.0.0.5", "2606:2800::200:5efe:169.254.169.254", // ISATAP
            "2002:808:808::5efe:10.0.0.5", // 6to4 of a public address, ISATAP of an internal one
            "2002:a00:5::1", "2002:7f00:1::", "2002:a9fe:a9fe::1", "2002:c0a8:10a::1", // 6to4
            "64:ff9b:1::8.8.8.8", "64:ff9b:1:ffff::1"}) // NAT64 of a local network, whatever is inside
    void ipv6FormsOfInternalIpv4AreNotPublic(String ip) throws Exception {
        assertThat(PublicAddressGuard.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    /** Java turns a mapped address into an Inet4Address; one built by hand must not slip through. */
    @Test
    void aMappedAddressThatStayedIpv6IsCheckedByItsIpv4Address() throws Exception {
        assertThat(PublicAddressGuard.isPublic(mapped(10, 0, 0, 5))).isFalse();
        assertThat(PublicAddressGuard.isPublic(mapped(8, 8, 8, 8))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "8.8.8.8", "1.1.1.1", "93.184.216.34",
            "100.63.255.254", "100.128.0.1", "172.15.0.1", "172.32.0.1", "192.0.1.1", "198.17.0.1", "198.20.0.1",
            "223.255.255.254", // last before multicast
            "198.51.100.10", // documentation range, not blocked
            "2606:2800:220:1:248:1893:25c8:1946",
            "2001:db8::1", // documentation range, not blocked
            "64:ff9b::8.8.8.8", "::ffff:0:8.8.8.8", "2002:808:808::1", "2606:2800::5efe:8.8.8.8",
            "2001:4860:4860::8888", // next to Teredo
            "2000::1", "3fff:ffff::1"}) // first and last of global unicast
    void publicAddressesArePublic(String ip) throws Exception {
        assertThat(PublicAddressGuard.isPublic(InetAddress.getByName(ip))).as(ip).isTrue();
    }

    @Test
    void noAddressIsNotPublic() {
        assertThat(PublicAddressGuard.isPublic(null)).isFalse();
    }

    private static InetAddress mapped(int... ipv4) throws Exception {
        byte[] bytes = new byte[16];
        bytes[10] = (byte) 0xff;
        bytes[11] = (byte) 0xff;
        for (int i = 0; i < 4; i++) {
            bytes[12 + i] = (byte) ipv4[i];
        }
        return Inet6Address.getByAddress(null, bytes, -1);
    }
}
