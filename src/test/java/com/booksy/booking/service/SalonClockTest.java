package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.booksy.booking.dto.BookingConflict;
import com.booksy.business.api.BusinessBookingRulesApi;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.timeoff.api.TimeOffApi;

/** LR-09: "now" is the salon's wall clock, not the UTC server clock. */
class SalonClockTest {

    private static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    /** 03:00 UTC on 16 Nov = 07:00 in Baku (UTC+4). */
    private static final Clock EARLY_BAKU = Clock.fixed(Instant.parse("2026-11-16T03:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate DAY = LocalDate.of(2026, 11, 16);

    @Test
    @DisplayName("07:00 in Baku: 05:00 the same morning is already past (UTC would say 2h ahead)")
    void earlyMorningBakuSlotIsPast() {
        assertThat(SalonClock.now(BAKU, EARLY_BAKU)).isEqualTo(LocalDateTime.of(DAY, LocalTime.of(7, 0)));
        assertThat(SalonClock.isPast(DAY, LocalTime.of(5, 0), BAKU, EARLY_BAKU)).isTrue();
        assertThat(SalonClock.isPast(DAY, LocalTime.of(6, 59), BAKU, EARLY_BAKU)).isTrue();
        assertThat(SalonClock.isPast(DAY, LocalTime.of(7, 30), BAKU, EARLY_BAKU)).isFalse();
        // The old server-clock check: 05:00 compared with 03:00 UTC looked like the future.
        assertThat(SalonClock.isPast(DAY, LocalTime.of(5, 0), ZoneOffset.UTC, EARLY_BAKU)).isFalse();
    }

    @Test
    @DisplayName("just after midnight in Baku the salon is already on the next day")
    void bakuDateRollsOverBeforeUtc() {
        Clock lateUtc = Clock.fixed(Instant.parse("2026-11-15T21:30:00Z"), ZoneOffset.UTC); // 01:30 Baku, 16 Nov
        assertThat(SalonClock.now(BAKU, lateUtc).toLocalDate()).isEqualTo(DAY);
        assertThat(SalonClock.isPast(LocalDate.of(2026, 11, 15), LocalTime.of(23, 0), BAKU, lateUtc)).isTrue();
    }

    @Test
    @DisplayName("24h reminder window is measured in Baku time: 07:00 today -> 07:00..07:15 tomorrow")
    void reminderWindowInSalonZone() {
        LocalDateTime[] w = SalonClock.reminderWindow(BAKU, EARLY_BAKU, 24, 15);
        assertThat(w[0]).isEqualTo(LocalDateTime.of(DAY.plusDays(1), LocalTime.of(7, 0)));
        assertThat(w[1]).isEqualTo(LocalDateTime.of(DAY.plusDays(1), LocalTime.of(7, 15)));
    }

    @Test
    @DisplayName("late-cancellation notice counts hours on the salon clock")
    void hoursUntilInSalonZone() {
        // 10:00 Baku is 3 hours away at 07:00 Baku (UTC would have said 7).
        assertThat(SalonClock.hoursUntil(DAY, LocalTime.of(10, 0), BAKU, EARLY_BAKU)).isEqualTo(3);
    }

    @Test
    @DisplayName("missing or unknown zone falls back to the market zone (Asia/Baku), never UTC")
    void parseZoneFallsBackToMarket() {
        assertThat(SalonClock.parseZone(null)).isEqualTo(BAKU);
        assertThat(SalonClock.parseZone(" ")).isEqualTo(BAKU);
        assertThat(SalonClock.parseZone("Not/AZone")).isEqualTo(BAKU);
        assertThat(SalonClock.parseZone("Europe/Warsaw")).isEqualTo(ZoneId.of("Europe/Warsaw"));
    }

    @Test
    @DisplayName("hub lead-time rule at 07:00 Baku: a 07:30 slot breaks a 60-minute notice")
    void validatorLeadTimeUsesSalonZone() {
        BusinessBookingRulesApi rules = mock(BusinessBookingRulesApi.class);
        when(rules.rules(anyLong())).thenReturn(new BusinessBookingRulesApi.BookingRules(60, 365, true, false));
        when(rules.zone(anyLong())).thenReturn(BAKU);
        BookingScheduleValidator v = new BookingScheduleValidator(mock(BusinessHoursApi.class),
                mock(StaffDirectoryApi.class), mock(TimeOffApi.class), mock(ServiceCatalogApi.class), rules);
        v.clock = EARLY_BAKU;

        assertThat(v.collect(1L, 7L, DAY, LocalTime.of(7, 30), LocalTime.of(8, 0)))
                .extracting(BookingConflict::type).contains("MIN_LEAD_TIME");
        assertThat(v.collect(1L, 7L, DAY, LocalTime.of(9, 0), LocalTime.of(10, 0)))
                .extracting(BookingConflict::type).doesNotContain("MIN_LEAD_TIME");
    }

    @Test
    @DisplayName("01:30 in Baku (21:30 UTC the day before): earlier slots today are gone, later ones stay")
    void availabilityTodayIsTheSalonsDate() {
        Clock lateUtc = Clock.fixed(Instant.parse("2026-11-15T21:30:00Z"), ZoneOffset.UTC);
        LocalDateTime salonNow = SalonClock.now(BAKU, lateUtc);
        assertThat(AvailabilityCalculationService.slotAlreadyStarted(DAY, LocalTime.of(1, 0), salonNow)).isTrue();
        assertThat(AvailabilityCalculationService.slotAlreadyStarted(DAY, LocalTime.of(2, 0), salonNow)).isFalse();
        // Yesterday's date (the UTC one) is not "today" for the salon any more.
        assertThat(AvailabilityCalculationService.slotAlreadyStarted(DAY.minusDays(1), LocalTime.of(1, 0), salonNow))
                .isFalse();
        // The old server-date check: UTC date 15 Nov, so 16 Nov 01:00 was never filtered.
        assertThat(LocalDate.now(lateUtc)).isEqualTo(DAY.minusDays(1));
    }
}
