package com.releaseguard.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class SourceAddressTest {

    private static String of(String trusted, String peer, String... forwarded) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        for (String value : forwarded) {
            request.addHeader("X-Forwarded-For", value);
        }
        return new SourceAddress(trusted).of(request);
    }

    @Test
    void onlyOurOwnProxyMaySayWhoTheVisitorIs() {
        assertThat(of("10.0.0.9", "10.0.0.9", "203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(of("10.0.0.9", "10.0.0.8", "203.0.113.7")).isEqualTo("10.0.0.8");
        assertThat(of("", "10.0.0.9", "203.0.113.7")).isEqualTo("10.0.0.9");
        assertThat(of("no-such-host.invalid", "10.0.0.9", "203.0.113.7")).isEqualTo("10.0.0.9");
        assertThat(of("localhost", "127.0.0.1", "203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(of("10.0.0.9", "10.0.0.9")).isEqualTo("10.0.0.9");
    }

    @Test
    void differentSpellingsOfOneAddressAreOneVisitor() {
        assertThat(of("10.0.0.9", "10.0.0.9", "2001:db8::1")).isEqualTo(of("10.0.0.9", "10.0.0.9", "2001:0DB8:0:0::1"));
        assertThat(of("10.0.0.9", "10.0.0.9", "::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "unknown", "example.com", "dead.beef", "203.0.113.7, 198.51.100.1", "203.0.113.7:80",
            "999.1.1.1", "1.2.3", "2130706433", ":::::", "203.0.113.7\r\nDEL x", "[2001:db8::1]"})
    void anythingButOnePlainAddressIsIgnored(String value) {
        assertThat(of("10.0.0.9", "10.0.0.9", value)).isEqualTo("10.0.0.9");
    }

    @Test
    void twoHeadersAreIgnored() {
        assertThat(of("10.0.0.9", "10.0.0.9", "203.0.113.7", "198.51.100.1")).isEqualTo("10.0.0.9");
    }
}
