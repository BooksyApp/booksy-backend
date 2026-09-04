package com.booksy.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.dto.CommissionRuleRequest;

/** #180: a commission rule's value is validated against its type. */
class CommissionRuleValidationTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CommissionService service = new CommissionService(jdbc);

    private static CommissionRuleRequest rule(String type, Object value) {
        return new CommissionRuleRequest(1L, null, null, null, type,
                value == null ? null : new BigDecimal(value.toString()), null, null);
    }

    @Test
    void percentageOver100IsRejected() {
        assertThatThrownBy(() -> service.createRule(rule("PERCENTAGE", 150)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("between 0 and 100");
    }

    @Test
    void negativeValueIsRejected() {
        assertThatThrownBy(() -> service.createRule(rule("FIXED", -5)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("must not be negative");
    }

    @Test
    void aFixedRuleOver100IsFine() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(7L);
        when(jdbc.queryForList(anyString(), eq(7L))).thenReturn(List.of(Map.of("id", 7L)));

        Map<String, Object> created = service.createRule(rule("FIXED", 250));

        assertThat(created).containsEntry("id", 7L);
    }
}
