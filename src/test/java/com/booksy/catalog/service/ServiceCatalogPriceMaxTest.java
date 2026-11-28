package com.booksy.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** M-02: the upper end of a RANGE price. */
class ServiceCatalogPriceMaxTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void rangeKeepsAMaxAtOrAboveThePrice() {
        assertThat(ServiceCatalogService.priceMaxOf("RANGE", d("80"), d("120"), true)).isEqualByComparingTo("120");
        assertThat(ServiceCatalogService.priceMaxOf("RANGE", d("80"), d("80"), true)).isEqualByComparingTo("80");
    }

    @Test
    void aMaxBelowThePriceIsRefused() {
        assertThatThrownBy(() -> ServiceCatalogService.priceMaxOf("RANGE", d("80"), d("70"), true))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void aMaxSentWithAnotherPriceTypeIsRefusedButAStaleOneIsDroppedQuietly() {
        assertThatThrownBy(() -> ServiceCatalogService.priceMaxOf("FIXED", d("80"), d("120"), true))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        // the type was changed away from RANGE and the stored max is left over: it simply goes
        assertThat(ServiceCatalogService.priceMaxOf("FROM", d("80"), d("120"), false)).isNull();
    }

    @Test
    void noMaxStaysNull() {
        assertThat(ServiceCatalogService.priceMaxOf("RANGE", d("80"), null, false)).isNull();
        assertThat(ServiceCatalogService.priceMaxOf("FIXED", d("80"), null, false)).isNull();
    }
}
