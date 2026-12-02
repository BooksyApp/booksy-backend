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

    @Test
    void aRangeWithoutAnUpperEndIsRefusedWhenThePriceIsSet() {
        assertThatThrownBy(() -> ServiceCatalogService.priceMaxOf("RANGE", d("30"), null, false, true))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("priceMax is required");
        // a legacy RANGE row edited for something other than its price is left alone
        assertThat(ServiceCatalogService.priceMaxOf("RANGE", d("30"), null, false, false)).isNull();
        assertThat(ServiceCatalogService.priceMaxOf("FROM", d("30"), null, false, true)).isNull();
        assertThat(ServiceCatalogService.priceMaxOf("FIXED", d("0"), null, true, true)).isNull();
    }

    @Test
    void onlyKnownPriceTypesAreStored() {
        assertThat(ServiceCatalogService.priceTypeOf("from")).isEqualTo("FROM");
        assertThat(ServiceCatalogService.priceTypeOf(" RANGE ")).isEqualTo("RANGE");
        assertThatThrownBy(() -> ServiceCatalogService.priceTypeOf("VARIES"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> ServiceCatalogService.priceTypeOf("FREE"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void anAddonHasNoRange() {
        assertThat(ServiceCatalogService.addonPriceTypeOf("FROM")).isEqualTo("FROM");
        assertThatThrownBy(() -> ServiceCatalogService.addonPriceTypeOf("RANGE"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}
