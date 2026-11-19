package com.booksy.reports.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.reports.service.ReportQueryBuilder.Request;

/**
 * FG-W5-07: the builder only emits catalogue SQL with bind parameters, scoped to the salon, and
 * refuses anything the caller names that is not in the whitelist.
 */
class ReportQueryBuilderTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 19);

    private static Request req(String dataset, List<String> cols, String groupBy) {
        return new Request(dataset, cols, groupBy, null, null, null, null, null, null);
    }

    @Test
    void groupedReportIsScopedToTheSalonAndBindsEveryValue() {
        var q = ReportQueryBuilder.build(7L, new Request("bookings", List.of("bookings", "revenue"), "month",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31), 5L, 9L, List.of("completed"), List.of("web")), TODAY);
        assertThat(q.sql()).contains("a.business_id = ?");
        assertThat(q.sql()).contains("GROUP BY date_trunc('month', a.appointment_date)::date");
        assertThat(q.args().get(0)).isEqualTo(7L);   // the salon is always the first bind value
        assertThat(q.args()).containsExactly(7L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31), 5L, 9L,
                "COMPLETED", "web");
        // 1 salon + 2 dates + staff + service + 1 status + 1 source
        assertThat(q.sql().chars().filter(c -> c == '?').count()).isEqualTo(q.args().size());
        assertThat(q.columns()).extracting(ReportQueryBuilder.OutCol::key).containsExactly("month", "bookings", "revenue");
    }

    @Test
    void everyDatasetIsScopedToTheSalonWhateverIsRequested() {
        for (var e : ReportCatalog.DATASETS.entrySet()) {
            var ds = e.getValue();
            String col = ds.columns().values().stream().filter(c -> c.rowExpr() != null || c.aggExpr() != null)
                    .findFirst().orElseThrow().key();
            String group = ds.defaultGroupBy() != null ? null : ds.groupBys().keySet().iterator().next();
            var cols = ds.defaultGroupBy() != null || group != null
                    ? ds.columns().values().stream().filter(c -> c.aggExpr() != null).map(ReportCatalog.Column::key).limit(1).toList()
                    : List.of(col);
            var q = ReportQueryBuilder.build(11L, req(e.getKey(), cols, group), TODAY);
            assertThat(q.sql()).as(e.getKey()).contains(ds.scope());
            assertThat(q.args().get(0)).as(e.getKey()).isEqualTo(11L);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "password_hash", "price; DROP TABLE appointments", "a.price", "1) UNION SELECT password FROM users --",
            "price, (SELECT 1)", "*", "", "PRICE"})
    void aColumnOutsideTheWhitelistIsRefused(String column) {
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, req("bookings", List.of("date", column), null), TODAY))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Unknown column");
    }

    @Test
    void theRefusedTextIsNeverEchoedAsSql() {
        String evil = "x'; DROP TABLE users; --";
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, req("bookings", List.of(evil), null), TODAY))
                .hasMessageNotContaining("'").hasMessageNotContaining(";");
    }

    @Test
    void unknownDatasetGroupingStatusAndSourceAreRefused() {
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, req("users", List.of("date"), null), TODAY))
                .hasMessageContaining("Unknown dataset");
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, req("bookings", List.of("bookings"), "client_email"), TODAY))
                .hasMessageContaining("cannot be grouped");
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, new Request("bookings", List.of("date"), null, null, null,
                null, null, List.of("COMPLETED' OR '1'='1"), null), TODAY)).hasMessageContaining("Unknown status");
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, new Request("bookings", List.of("date"), null, null, null,
                null, null, null, List.of("evil")), TODAY)).hasMessageContaining("Unknown source");
        // clients have no staff filter
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, new Request("clients", List.of("name"), null, null, null,
                3L, null, null, null), TODAY)).hasMessageContaining("cannot be filtered");
    }

    @Test
    void groupingRulesAndRangeLimits() {
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, req("bookings", List.of("client"), "month"), TODAY))
                .hasMessageContaining("cannot be shown when the report is grouped");
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, req("bookings", List.of("revenue"), null), TODAY))
                .hasMessageContaining("needs a grouping");
        assertThatThrownBy(() -> ReportQueryBuilder.build(1L, new Request("bookings", List.of("date"), null,
                LocalDate.of(2024, 1, 1), LocalDate.of(2026, 1, 1), null, null, null, null), TODAY))
                .hasMessageContaining("at most 366 days");
        // staff performance groups by staff on its own
        var q = ReportQueryBuilder.build(1L, req("staff_performance", List.of("staff", "bookings", "revenue"), null), TODAY);
        assertThat(q.sql()).contains("GROUP BY st.name");
    }

    @Test
    void aStaffMemberOfAnotherSalonIsRefusedBeforeAnyQueryRuns() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.resolve(any(PublicIdKind.class), any(java.util.UUID.class), anyLong()))
                .thenThrow(new IllegalArgumentException("not in this business"));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ReportService service = new ReportService(jdbc, ids);

        var foreign = new ReportService.Definition("bookings", List.of("date"), null, null, null,
                java.util.UUID.randomUUID().toString(), null, null, null);
        assertThatThrownBy(() -> service.run(1L, foreign))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(() -> service.save(1L, "mine", foreign, 3L)).isInstanceOf(ResponseStatusException.class);
        // a numeric (non-UUID) reference is never accepted either
        var numeric = new ReportService.Definition("bookings", List.of("date"), null, null, null, "5", null, null, null);
        assertThatThrownBy(() -> service.run(1L, numeric)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(jdbc);
    }
}
