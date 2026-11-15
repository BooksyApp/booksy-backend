package com.booksy.growth.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** SEC-08 / SEC-09: gift cards and packages never cross from one salon to another. */
class CrossSalonStoredValueTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private Map<String, Object> card(long businessId) {
        Map<String, Object> c = new HashMap<>();
        c.put("business_id", businessId);
        c.put("status", "ACTIVE");
        c.put("balance", new BigDecimal("100.00"));
        c.put("issued_to_email", "client@x.test");
        return c;
    }

    @Test
    void sec08_anotherSalonsGiftCardCannotBeLookedUpOrSpent() {
        when(jdbc.queryForMap(contains("FROM gift_cards WHERE code = ?"), anyString())).thenReturn(card(2L));
        GiftCardService svc = new GiftCardService(jdbc);

        assertThatThrownBy(() -> svc.lookupForBusiness("ABC", 1L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not found");
        assertThatThrownBy(() -> svc.redeem("ABC", 1L, new BigDecimal("10"))).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not found");
        verify(jdbc, never()).update(contains("UPDATE gift_cards SET balance"), any(), any(), any());
    }

    @Test
    void sec09_aPackageOfAnotherSalonCannotBeSold() {
        when(jdbc.queryForMap(contains("FROM service_packages"), eq(9L), eq(1L)))
                .thenThrow(new EmptyResultDataAccessException(1));
        PackageService svc = new PackageService(jdbc);
        assertThatThrownBy(() -> svc.buy(1L, 5L, 9L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Package not found");
    }

    @Test
    void sec09_aClientOfAnotherSalonCannotBeSoldAPackage() {
        Map<String, Object> pkg = new HashMap<>();
        pkg.put("sessions_total", 5);
        when(jdbc.queryForMap(contains("FROM service_packages"), eq(9L), eq(1L))).thenReturn(pkg);
        when(jdbc.queryForObject(contains("FROM clients"), eq(Integer.class), eq(5L), eq(1L))).thenReturn(0);
        PackageService svc = new PackageService(jdbc);
        assertThatThrownBy(() -> svc.buy(1L, 5L, 9L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Client not found");
        verify(jdbc, never()).queryForObject(contains("INSERT INTO client_packages"), eq(Long.class), any(), any(), any());
    }

    @Test
    void sec21_aSalonCannotRecordAUseOfAnotherSalonsReferralCode() {
        Map<String, Object> row = new HashMap<>();
        row.put("id", 3L);
        row.put("business_id", 2L);
        row.put("status", "ACTIVE");
        when(jdbc.queryForList(contains("FROM referral_codes"), anyString())).thenReturn(java.util.List.of(row));
        ReferralService svc = new ReferralService(jdbc, null);
        Map<String, Object> body = new HashMap<>(Map.of("code", "X1", "businessId", 1L, "userId", 7L));
        assertThatThrownBy(() -> svc.use(body)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not found");
        verify(jdbc, never()).queryForObject(contains("INSERT INTO referral_usages"), eq(Long.class),
                any(), any(), any(), any(), any(), any(), any());
    }
}
