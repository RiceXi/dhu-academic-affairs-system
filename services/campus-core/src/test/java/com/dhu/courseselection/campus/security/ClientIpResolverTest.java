package com.dhu.courseselection.campus.security;

import com.dhu.courseselection.campus.config.ClientIpProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    @Test
    void ignoresForwardedHeadersFromUntrustedPeers() {
        ClientIpResolver resolver = new ClientIpResolver(new ClientIpProperties(List.of("10.0.0.0/8")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.10");
        request.addHeader("X-Forwarded-For", "203.0.113.99");

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.10");
    }

    @Test
    void resolvesTheFirstUntrustedHopFromATrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver(new ClientIpProperties(List.of("10.0.0.0/8")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-For", "203.0.113.42, 10.0.0.7");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.42");
    }

    @Test
    void malformedForwardedAddressFallsBackToThePeer() {
        ClientIpResolver resolver = new ClientIpResolver(new ClientIpProperties(List.of("10.0.0.0/8")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-For", "bad:proxy");

        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.5");
    }
}
