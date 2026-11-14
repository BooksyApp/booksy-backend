package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class PlatformSupportServiceStatusTest {

    @Test
    void futureVisitCannotBeCompletedOrNoShowButPastCan() {
        ZoneId zone = ZoneId.of("Europe/Warsaw");
        LocalDate tomorrow = LocalDate.now(zone).plusDays(1);
        assertThatThrownBy(() -> PlatformSupportService.assertAlreadyStarted(
                        tomorrow, LocalTime.of(10, 0), zone, "COMPLETED"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        assertThatCode(() -> PlatformSupportService.assertAlreadyStarted(
                        LocalDate.now(zone).minusDays(1), LocalTime.of(10, 0), zone, "NO_SHOW"))
                .doesNotThrowAnyException();
    }
}
