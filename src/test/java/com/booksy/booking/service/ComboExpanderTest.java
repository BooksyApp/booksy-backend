package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** B-05 / M-04: a combo is planned as its steps in order, never as one long service. */
class ComboExpanderTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PackagePlanner packages = mock(PackagePlanner.class);
    private final ComboExpander expander = new ComboExpander(jdbc, packages);

    private void combo(long serviceId, boolean is) {
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("visit_packages"), eq(Boolean.class),
                eq(serviceId), anyLong())).thenReturn(is);
    }

    @Test
    void comboBecomesItsStepsInOrderEachWithItsOwnMaster() {
        combo(100, true);
        combo(7, false);
        when(packages.load(1L, 100L)).thenReturn(Optional.of(new PackagePlanner.Def(100, 1, "Dəst", 1, 15, List.of(
                new PackagePlanner.Step(0, 11, "Manikür", null, false, 45, 0, BigDecimal.TEN),
                new PackagePlanner.Step(1, 12, "Pedikür", 5L, false, 60, 45, BigDecimal.TEN)), 105)));

        ComboExpander.Expanded ex = expander.expand(1, List.of(new BasketPlanner.Item(7, 3L), new BasketPlanner.Item(100, null)));

        assertThat(ex.problems()).isEmpty();
        assertThat(ex.items()).extracting(BasketPlanner.Item::serviceId).containsExactly(7L, 11L, 12L);
        assertThat(ex.items().get(1).staffId()).isNull();          // anyone who can do the manicure
        assertThat(ex.items().get(1).auto()).isTrue();
        assertThat(ex.items().get(2).staffId()).isEqualTo(5L);     // the package's required specialist
        assertThat(ex.items().get(2).auto()).isFalse();
        assertThat(ex.origins().get(0).packageId()).isNull();
        assertThat(ex.origins().get(1).packageId()).isEqualTo(100L);
        assertThat(ex.origins().get(2).packageName()).isEqualTo("Dəst");
        assertThat(ex.origins().get(2).index()).isEqualTo(1);       // the requested item it came from
        assertThat(ex.hasCombo()).isTrue();
    }

    @Test
    void comboWithoutStepsIsReportedAndNotOffered() {
        combo(100, true);
        when(packages.load(1L, 100L)).thenReturn(Optional.empty());

        ComboExpander.Expanded ex = expander.expand(1, List.of(new BasketPlanner.Item(100, null)));

        assertThat(ex.items()).isEmpty();
        assertThat(ex.problems()).singleElement().satisfies(p -> {
            assertThat(p.code()).isEqualTo("COMBO_NO_STEPS");
            assertThat(p.index()).isZero();
        });
    }

    @Test
    void ordinaryBasketPassesThroughUnchanged() {
        combo(7, false);
        ComboExpander.Expanded ex = expander.expand(1, List.of(new BasketPlanner.Item(7, 3L)));
        assertThat(ex.items()).containsExactly(new BasketPlanner.Item(7, 3L));
        assertThat(ex.hasCombo()).isFalse();
    }
}
