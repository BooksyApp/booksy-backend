package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BookingSourcesTest {

    @Test
    void allowlistAcceptsAppValuesAndFallsBackToWeb() {
        assertThat(BookingSources.customer("app_ios")).isEqualTo("app_ios");
        assertThat(BookingSources.customer(" APP_ANDROID ")).isEqualTo("app_android");
        assertThat(BookingSources.customer("app_symbian")).isEqualTo("web");
        assertThat(BookingSources.customer("qr")).isEqualTo("qr");
        assertThat(BookingSources.customer(null)).isEqualTo("web");
    }
}
