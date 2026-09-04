package com.booksy.payment;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #180: a commission rule's value is validated against its type. */
class CommissionRuleValidationTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CommissionController controller = new CommissionController(jdbc);

    private static Map<String, Object> body(String type, Object value) {
        Map<String, Object> b = new HashMap<>();
        b.put("businessId", 1);
        b.put("type", type);
        b.put("value", value);
        return b;
    }

    @Test
    void percentageOver100IsRejected() {
        assertThatThrownBy(() -> controller.createRule(body("PERCENTAGE", 150)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("between 0 and 100");
    }

    @Test
    void negativeValueIsRejected() {
        assertThatThrownBy(() -> controller.createRule(body("FIXED", -5)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("must not be negative");
    }

    @Test
    void aFixedRuleOver100IsFine() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(7L);
        when(jdbc.queryForList(anyString(), eq(7L))).thenReturn(java.util.List.of(Map.of("id", 7L)));

        Map<String, Object> created = controller.createRule(body("FIXED", 250));

        assertThat(created).containsEntry("id", 7L);
    }
}
