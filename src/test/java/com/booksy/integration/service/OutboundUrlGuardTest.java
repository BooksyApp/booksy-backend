package com.booksy.integration.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** FG-W5-11: SSRF guard. Webhook URLs must be https and must resolve only to public addresses. */
class OutboundUrlGuardTest {

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal);   // a literal: no DNS lookup
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Names resolve through this table, so the test never touches DNS. */
    private final OutboundUrlGuard guard = new OutboundUrlGuard(host -> {
        Map<String, String> names = Map.of(
                "hooks.example.com", "93.184.216.34",
                "rebind.example.com", "10.0.0.5",
                "metadata.example.com", "169.254.169.254");
        return new InetAddress[] {ip(names.getOrDefault(host, host))};
    });

    @Test
    void aPublicHttpsUrlIsAccepted() {
        assertThat(guard.check("https://hooks.example.com/booqi?x=1")).isNotNull();
        assertThat(guard.check("https://93.184.216.34:8443/hook")).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://hooks.example.com/hook",             // not https
            "ftp://hooks.example.com/hook",
            "//hooks.example.com/hook",
            "https://user:pass@hooks.example.com/hook",  // credentials in the URL
            "https://127.0.0.1/hook",                    // loopback
            "https://127.1.2.3/hook",
            "https://[::1]/hook",
            "https://localhost/hook",
            "https://app.localhost/hook",
            "https://10.1.2.3/hook",                     // private ranges
            "https://172.16.0.1/hook",
            "https://172.31.255.255/hook",
            "https://192.168.1.1/hook",
            "https://169.254.169.254/latest/meta-data",  // link-local / cloud metadata
            "https://[fe80::1]/hook",
            "https://[fd00::1]/hook",                    // unique-local
            "https://100.64.0.1/hook",                   // carrier-grade NAT
            "https://0.0.0.0/hook",
            "https://[::ffff:127.0.0.1]/hook",           // IPv4-mapped loopback
            "https://[::ffff:10.0.0.1]/hook",
            "https://224.0.0.1/hook",                    // multicast
            "https://2130706433/hook",                   // 127.0.0.1 as one decimal number
            "https://rebind.example.com/hook",           // a name that resolves to a private address
            "https://metadata.example.com/hook",
            "",
            "not a url"})
    void everythingElseIsRefused(String url) {
        assertThatThrownBy(() -> guard.check(url)).isInstanceOf(OutboundUrlGuard.Blocked.class);
    }

    @Test
    void aNameWithAnyPrivateAddressIsRefused() {
        OutboundUrlGuard mixed = new OutboundUrlGuard(h -> new InetAddress[] {ip("93.184.216.34"), ip("192.168.0.9")});
        assertThatThrownBy(() -> mixed.check("https://both.example.com/")).isInstanceOf(OutboundUrlGuard.Blocked.class);
    }

    @Test
    void theDispatcherSignsWithHmacSha256OverTimestampAndBody() {
        String a = WebhookDispatcher.sign("whsec_x", 1700000000L, "{\"a\":1}");
        assertThat(a).startsWith("sha256=").hasSize(7 + 64);
        assertThat(WebhookDispatcher.sign("whsec_x", 1700000000L, "{\"a\":1}")).isEqualTo(a);
        assertThat(WebhookDispatcher.sign("whsec_y", 1700000000L, "{\"a\":1}")).isNotEqualTo(a);
        assertThat(WebhookDispatcher.sign("whsec_x", 1700000001L, "{\"a\":1}")).isNotEqualTo(a);
    }
}
