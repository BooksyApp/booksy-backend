package com.booksy.platform.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

class GeoServiceTest {

    private GeoService service(Map<String, String> db, boolean trustLoopback) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList("SELECT code FROM supported_countries WHERE active = true", String.class))
                .thenReturn(List.of("AZ", "PL"));
        CountryLookup lookup = ip -> Optional.ofNullable(db.get(ip));
        return new GeoService(lookup, jdbc, trustLoopback);
    }

    private MockHttpServletRequest req(String remote, String xff) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remote);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        return r;
    }

    @Test
    void localeMap() {
        assertThat(GeoService.localeFor("AZ")).isEqualTo("az");
        assertThat(GeoService.localeFor("PL")).isEqualTo("pl");
        for (String c : List.of("RU", "BY", "KZ", "KG", "UZ", "TJ", "AM", "GE", "UA", "MD"))
            assertThat(GeoService.localeFor(c)).isEqualTo("ru");
        assertThat(GeoService.localeFor("DE")).isEqualTo("en");
        assertThat(GeoService.localeFor(null)).isNull();
    }

    @Test
    void forwardedForIsBelievedFromPrivateProxyOnly() {
        var db = Map.of("5.5.5.5", "AZ", "6.6.6.6", "PL", "172.18.0.9", "DE");
        var s = service(db, false);
        // Docker-network peer (Caddy): the forwarded client wins.
        assertThat(s.resolve(req("172.18.0.9", "5.5.5.5")).country()).isEqualTo("AZ");
        // Public peer cannot forge it.
        assertThat(s.resolve(req("6.6.6.6", "5.5.5.5")).country()).isEqualTo("PL");
        // Loopback is not a proxy in prod mode.
        assertThat(s.resolve(req("127.0.0.1", "5.5.5.5")).country()).isNull();
        // ...but is in dev mode.
        assertThat(service(db, true).resolve(req("127.0.0.1", "5.5.5.5")).country()).isEqualTo("AZ");
    }

    @Test
    void garbageForwardedForFallsBackToPeer() {
        assertThat(GeoService.clientIp("172.18.0.9", "not-an-ip", false)).isEqualTo("172.18.0.9");
        assertThat(GeoService.clientIp("172.18.0.9", "1.2.3.4, 9.9.9.9", false)).isEqualTo("1.2.3.4");
    }

    @Test
    void resultCarriesLocaleAndActiveFlag() {
        var db = Map.of("1.1.1.1", "AZ", "2.2.2.2", "BY", "3.3.3.3", "US");
        var s = service(db, true);
        var az = s.resolve(req("127.0.0.1", "1.1.1.1"));
        assertThat(az.suggestedLocale()).isEqualTo("az");
        assertThat(az.active()).isTrue();
        assertThat(az.source()).isEqualTo("ip");
        var by = s.resolve(req("127.0.0.1", "2.2.2.2"));
        // BY is not an active market: English, not the CIS-wide Russian.
        assertThat(by.suggestedLocale()).isEqualTo("en");
        assertThat(by.active()).isFalse();
        assertThat(s.resolve(req("127.0.0.1", "3.3.3.3")).suggestedLocale()).isEqualTo("en");
        var none = s.resolve(req("127.0.0.1", "9.9.9.9"));
        assertThat(none.country()).isNull();
        assertThat(none.suggestedLocale()).isNull();
    }

    @Test
    void missingDatabaseFileNeverFails() {
        var lookup = new MmdbCountryLookup("/nonexistent/dbip.mmdb");
        assertThat(lookup.countryOf("5.5.5.5")).isEmpty();
        assertThat(new MmdbCountryLookup("").countryOf("5.5.5.5")).isEmpty();
    }
}
