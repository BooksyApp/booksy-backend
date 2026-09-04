package com.booksy.growth;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.PromoService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #303: promo-code discount maths + window / usage guards. */
class PromoServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PromoService promos = new PromoService(jdbc);

    private static Map<String, Object> code(String type, String value, Integer maxUses, Integer uses, boolean active) {
        Map<String, Object> m = new HashMap<>();
        m.put("type", type);
        m.put("value", new BigDecimal(value));
        m.put("max_uses", maxUses);
        m.put("uses", uses);
        m.put("active", active);
        m.put("valid_from", null);
        m.put("valid_to", null);
        return m;
    }

    @Test
    void percentDiscountIsCappedAtSubtotal() {
        when(jdbc.queryForMap(contains("FROM promo_codes WHERE business_id"), eq(1L), eq("SAVE20")))
                .thenReturn(code("PERCENT", "20", null, 0, true));

        assertThat(promos.validate(1L, "save20", new BigDecimal("50.00"))).isEqualByComparingTo("10.00");
    }

    @Test
    void fixedDiscountNeverExceedsSubtotal() {
        when(jdbc.queryForMap(contains("FROM promo_codes WHERE business_id"), eq(1L), eq("TENOFF")))
                .thenReturn(code("FIXED", "10", null, 0, true));

        assertThat(promos.validate(1L, "TENOFF", new BigDecimal("6.00"))).isEqualByComparingTo("6.00");
    }

    @Test
    void inactiveCodeIsRejected() {
        when(jdbc.queryForMap(contains("FROM promo_codes WHERE business_id"), eq(1L), eq("OLD")))
                .thenReturn(code("FIXED", "5", null, 0, false));

        assertThatThrownBy(() -> promos.validate(1L, "OLD", new BigDecimal("20")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not active");
    }

    @Test
    void fullyUsedCodeIsRejected() {
        when(jdbc.queryForMap(contains("FROM promo_codes WHERE business_id"), eq(1L), eq("ONCE")))
                .thenReturn(code("FIXED", "5", 1, 1, true));

        assertThatThrownBy(() -> promos.validate(1L, "ONCE", new BigDecimal("20")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("fully used");
    }

    @Test
    void unknownCodeIs404() {
        when(jdbc.queryForMap(contains("FROM promo_codes WHERE business_id"), eq(1L), eq("NOPE")))
                .thenThrow(new org.springframework.dao.EmptyResultDataAccessException(1));

        assertThatThrownBy(() -> promos.validate(1L, "NOPE", BigDecimal.TEN))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Unknown");
    }
}
