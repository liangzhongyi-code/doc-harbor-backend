package com.docharbor.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

class ClientAddressResolverTest {
    private MockHttpServletRequest request(String peer, String realIp) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        if (realIp != null) request.addHeader("X-Real-IP", realIp);
        request.addHeader("X-Forwarded-For", "198.51.100.250");
        return request;
    }
    @Test void defaultDoesNotTrustClientHeaders() {
        var actual = new ClientAddressResolver("").resolve(request("192.0.2.4", "198.51.100.8"));
        assertEquals("192.0.2.4", actual.clientIp());
        assertEquals("192.0.2.4", actual.peerIp());
    }
    @Test void configuredProxyUsesSingleRealIpAndRetainsPeer() {
        var actual = new ClientAddressResolver("192.0.2.0/24").resolve(request("192.0.2.4", "198.51.100.8"));
        assertEquals("198.51.100.8", actual.clientIp());
        assertEquals("192.0.2.4", actual.peerIp());
    }
    @Test void outsideConfiguredSubnetCannotSpoofSource() {
        var actual = new ClientAddressResolver("192.0.2.0/25").resolve(request("192.0.2.200", "198.51.100.8"));
        assertEquals("192.0.2.200", actual.clientIp());
    }
    @Test void ipv6CidrsAndExactHostsAreSupported() {
        var resolver = new ClientAddressResolver("2001:db8:42::/48,192.0.2.8/32");
        assertEquals("198.51.100.8", resolver.resolve(request("2001:db8:42::4", "198.51.100.8")).clientIp());
        assertEquals("198.51.100.9", resolver.resolve(request("192.0.2.8", "198.51.100.9")).clientIp());
        assertNotEquals("198.51.100.8", resolver.resolve(request("2001:db8:43::4", "198.51.100.8")).clientIp());
    }
    @Test void invalidOrRepeatedRealIpFallsBackAndNeverUsesXff() {
        var resolver = new ClientAddressResolver("192.0.2.0/24");
        for (String realIp : new String[]{"", "host.example", "198.51.100.8, 198.51.100.9", "198.51.100.8:80", "fe80::1%eth0"}) {
            assertEquals("192.0.2.4", resolver.resolve(request("192.0.2.4", realIp)).clientIp());
        }
        MockHttpServletRequest repeated = request("192.0.2.4", "198.51.100.8");
        repeated.addHeader("X-Real-IP", "198.51.100.9");
        assertEquals("192.0.2.4", resolver.resolve(repeated).clientIp());
        assertEquals("192.0.2.4", resolver.resolve(request("192.0.2.4", null)).clientIp());
    }
    @Test void invalidProxyConfigurationFailsClosedWithoutDnsResolution() {
        for (String cidr : new String[]{"proxy.example/24", "192.0.2.0/33", "2001:db8::/129", "*", "192.0.2.999/24", "192.0.2.1/-1", "192.0.2.1,"}) {
            assertThrows(IllegalArgumentException.class, () -> new ClientAddressResolver(cidr), cidr);
        }
    }
}
