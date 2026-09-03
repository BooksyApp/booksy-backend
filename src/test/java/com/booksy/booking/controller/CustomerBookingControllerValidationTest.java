package com.booksy.booking.controller;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #131: businessId/serviceId must be present and strictly positive. */
class CustomerBookingControllerValidationTest {

    private static Map<String, Object> body(Object businessId) {
        Map<String, Object> m = new HashMap<>();
        if (businessId != null) m.put("businessId", businessId);
        return m;
    }

    @Test
    void missingRequiredIdIs400() {
        assertThatThrownBy(() -> CustomerBookingController.requiredPositiveInt(body(null), "businessId"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("businessId is required");
    }

    @Test
    void zeroOrNegativeIs400() {
        assertThatThrownBy(() -> CustomerBookingController.requiredPositiveInt(body(0), "serviceId"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> CustomerBookingController.requiredPositiveInt(body(-5), "serviceId"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void nonNumericIs400() {
        assertThatThrownBy(() -> CustomerBookingController.requiredPositiveInt(body("abc"), "businessId"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void positiveValuePassesThrough() {
        assertThat(CustomerBookingController.requiredPositiveInt(body(42), "businessId")).isEqualTo(42);
        assertThat(CustomerBookingController.requiredPositiveInt(body("7"), "businessId")).isEqualTo(7);
    }

    @Test
    void optionalIntDefaultsWhenAbsentButRejectsGarbage() {
        assertThat(CustomerBookingController.optionalInt(body(null), "staffId", 0)).isZero();
        assertThat(CustomerBookingController.optionalInt(
                Map.of("staffId", "9"), "staffId", 0)).isEqualTo(9);
        assertThatThrownBy(() -> CustomerBookingController.optionalInt(
                Map.of("staffId", "x"), "staffId", 0))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}
