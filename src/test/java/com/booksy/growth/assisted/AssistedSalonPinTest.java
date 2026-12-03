package com.booksy.growth.assisted;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class AssistedSalonPinTest {

    @Test
    void noPinIsAllowed() {
        assertThat(AssistedSalonService.validatePin(null, null)).isNull();
    }

    @Test
    void bakuPinIsAccepted() {
        assertThat(AssistedSalonService.validatePin(40.4093, 49.8671)).containsExactly(40.4093, 49.8671);
    }

    @Test
    void halfAPinIsRejected() {
        assertThatThrownBy(() -> AssistedSalonService.validatePin(40.4, null)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode().value()).isEqualTo(400);
        assertThatThrownBy(() -> AssistedSalonService.validatePin(null, 49.8)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void worldRangeAndNonFiniteAreRejected() {
        assertThatThrownBy(() -> AssistedSalonService.validatePin(91.0, 49.0)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AssistedSalonService.validatePin(40.0, 181.0)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AssistedSalonService.validatePin(Double.NaN, 49.0)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void outsideAzerbaijanIsRejectedWithMessage() {
        assertThatThrownBy(() -> AssistedSalonService.validatePin(52.23, 21.01))   // Warsaw
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getReason()).isEqualTo("Nöqtə Azərbaycan hüdudlarından kənardadır");
        assertThatThrownBy(() -> AssistedSalonService.validatePin(49.8, 40.4))   // swapped
                .isInstanceOf(ResponseStatusException.class);
    }
}
