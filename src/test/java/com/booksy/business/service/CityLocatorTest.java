package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CityLocatorTest {

    @Test
    void namesTheCityFromCoordinatesNotFromTheMessyAddress() {
        assertThat(CityLocator.cityOf(40.3777, 49.8920)).isEqualTo("Bakı");      // a Yasamal/Xətai street
        assertThat(CityLocator.cityOf(52.2319, 21.0222)).isEqualTo("Warszawa");
        assertThat(CityLocator.cityOf(50.0614, 19.9383)).isEqualTo("Kraków");
    }

    @Test
    void farFromAnyKnownCityIsNull() {
        assertThat(CityLocator.cityOf(48.8566, 2.3522)).isNull();                // Paris
        assertThat(CityLocator.cityOf(null, 21.0)).isNull();
    }
}
