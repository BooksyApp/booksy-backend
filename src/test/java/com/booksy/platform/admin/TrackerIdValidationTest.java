package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** FG-B-01: only the exact id shapes Meta / Google issue may be stored (they end up in script URLs). */
class TrackerIdValidationTest {

    @Test
    void pixelIdIsDigitsOnly() {
        assertThat(PlatformAdminService.isValidTrackerId("analytics.meta_pixel_id", "1234567890123")).isTrue();
        assertThat(PlatformAdminService.isValidTrackerId("analytics.meta_pixel_id", "")).isTrue();
        assertThat(PlatformAdminService.isValidTrackerId("analytics.meta_pixel_id", "123'><script>")).isFalse();
    }

    @Test
    void gaIdIsMeasurementIdShape() {
        assertThat(PlatformAdminService.isValidTrackerId("analytics.ga_measurement_id", "G-ABC123XYZ9")).isTrue();
        assertThat(PlatformAdminService.isValidTrackerId("analytics.ga_measurement_id", "UA-1234-1")).isFalse();
        assertThat(PlatformAdminService.isValidTrackerId("analytics.ga_measurement_id", "G-x\"onload=")).isFalse();
    }
}
