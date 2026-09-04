package com.booksy.growth;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.GiftCardService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #301: gift-card redemption guards. */
class GiftCardServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final GiftCardService cards = new GiftCardService(jdbc);

    private static Map<String, Object> card(String status, String balance) {
        Map<String, Object> m = new HashMap<>();
        m.put("business_id", 1L);
        m.put("status", status);
        m.put("balance", new BigDecimal(balance));
        m.put("expires_at", null);
        return m;
    }

    @Test
    void redeemDecrementsBalanceAndClosesAtZero() {
        when(jdbc.queryForMap(contains("FROM gift_cards WHERE code"), eq("ABC"))).thenReturn(card("ACTIVE", "50.00"));

        cards.redeem("ABC", new BigDecimal("50.00"));

        verify(jdbc).update(contains("SET balance = ?, status = ?"), eq(new BigDecimal("0.00")), eq("REDEEMED"), eq("ABC"));
    }

    @Test
    void redeemRejectsOverspend() {
        when(jdbc.queryForMap(contains("FROM gift_cards WHERE code"), eq("ABC"))).thenReturn(card("ACTIVE", "10.00"));

        assertThatThrownBy(() -> cards.redeem("ABC", new BigDecimal("25.00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("less than");
    }

    @Test
    void redeemRejectsNonActiveCard() {
        when(jdbc.queryForMap(contains("FROM gift_cards WHERE code"), eq("ABC"))).thenReturn(card("VOID", "10.00"));

        assertThatThrownBy(() -> cards.redeem("ABC", new BigDecimal("5.00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("VOID");
    }

    @Test
    void issueRejectsNonPositiveAmount() {
        assertThatThrownBy(() -> cards.issue(1L, BigDecimal.ZERO, null, null))
                .isInstanceOf(ResponseStatusException.class);
    }
}
