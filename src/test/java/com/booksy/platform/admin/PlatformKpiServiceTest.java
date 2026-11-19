package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.platform.security.AdminAccess;

/** The page counters: read-only SQL, one section per page, and a broken query never fails the strip. */
class PlatformKpiServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformKpiService service = new PlatformKpiService(jdbc);

    @Test
    void everySectionIsPresentAndAFailedQueryBecomesAnEmptySectionNotAnError() {
        when(jdbc.queryForMap(contains("FROM businesses"))).thenReturn(Map.of("total", 5L));
        when(jdbc.queryForMap(contains("FROM users"))).thenThrow(new IllegalStateException("boom"));

        Map<String, Object> out = service.all();

        assertThat(out).containsKeys("salons", "customers", "bookings", "reviews", "support");
        assertThat(out.get("salons")).isEqualTo(Map.of("total", 5L));
        assertThat(out.get("customers")).isEqualTo(Map.of());
    }

    @Test
    void noCounterSqlWrites() {
        // The strip is a GET for every admin level, so none of its statements may change data.
        var queries = new java.util.ArrayList<String>();
        when(jdbc.queryForMap(org.mockito.ArgumentMatchers.anyString())).thenAnswer(inv -> {
            queries.add(inv.getArgument(0));
            return Map.of();
        });
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.anyString())).thenAnswer(inv -> {
            queries.add(inv.getArgument(0));
            return java.util.List.of();
        });
        service.all();
        assertThat(queries).hasSize(6).allSatisfy(q -> assertThat(q.trim().toUpperCase()).startsWith("SELECT"));
    }

    @Test
    void billingIsGroupedByCurrencySoAznAndPlnAreNeverAdded() {
        when(jdbc.queryForList(contains("FROM billing_invoices"))).thenReturn(java.util.List.of(
                Map.of("currency", "AZN", "paid_30d", 10), Map.of("currency", "PLN", "paid_30d", 5)));
        assertThat(service.billing()).hasSize(2);
        org.mockito.Mockito.verify(jdbc).queryForList(contains("GROUP BY currency"));
    }

    @Test
    void theKpiEndpointIsAGetSoEveryAdminLevelMayRead() {
        for (String level : new String[] {AdminAccess.FULL, AdminAccess.OPERATOR, AdminAccess.SUPPORT}) {
            assertThat(AdminAccess.allowed(level, "GET", "/api/admin/kpis")).as(level).isTrue();
        }
    }
}
