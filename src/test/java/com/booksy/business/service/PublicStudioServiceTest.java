package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** #72: unit cover for the SQL/assembly moved out of PublicStudioController. */
class PublicStudioServiceTest {

    /** V-03: "Bu ay N rezerv" must not count cancelled or no-show bookings. */
    @org.junit.jupiter.api.Test
    void bookedLast30DaysExcludesCancelledAndNoShow() {
        org.assertj.core.api.Assertions.assertThat(PublicStudioService.BOOKED_30D_SQL)
                .contains("CURRENT_DATE - 30")
                .contains("a.status NOT IN ('CANCELLED', 'NO_SHOW')");
    }


    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ReviewService reviews = mock(ReviewService.class);
    private final PublicStudioService service = new PublicStudioService(jdbc, reviews,
            mock(com.booksy.growth.api.PromotionApi.class));

    @Test
    void emptyBusinessListShortCircuitsWithNoFurtherQueries() {
        when(jdbc.query(startsWith("SELECT id, name, address"), any(RowMapper.class), (Object[]) any()))
                .thenReturn(List.of());

        assertThat(service.listStudios("", null, null, null, null, null)).isEmpty();
        verify(jdbc, org.mockito.Mockito.never()).queryForList(anyString());
    }

    @Test
    void aSearchQueryAddsTheLikeClauseAndBindsBothParams() {
        when(jdbc.query(anyString(), any(RowMapper.class), (Object[]) any())).thenReturn(List.of());

        service.listStudios("  Nails ", null, null, null, null, null);

        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        // #495: the businesses table is aliased b now that the listability EXISTS
        // subqueries join services and staff, so the column references are qualified.
        assertThat(sql.getValue()).contains("LOWER(b.name) LIKE ?", "LIMIT ?");
        // #495: a studio only appears once it has a bookable service and a staff member.
        assertThat(sql.getValue()).contains("FROM services s", "FROM staff st");
        // name, address, category, the category compared with its punctuation stripped,
        // a service name, then the limit.
        //
        // The category clause was added so a customer tapping a category tile finds the
        // salons in it; the normalised comparison followed because the same trade is
        // stored as "Hair salon", "hair-salon" and "Hair Salon" depending on which signup
        // wrote it, and the service clause because someone tapping "Massage" wants a salon
        // that does one, not one that calls itself a massage salon.
        assertThat(args.getValue())
                .containsExactly("%nails%", "%nails%", "%nails%", "Nails", "nails", "Nails", "%nails%", 100);
    }

    @Test
    void aCategorySearchMatchesAnyOfTheSalonsCategoriesThroughTheLinkTable() {
        when(jdbc.query(anyString(), any(RowMapper.class), (Object[]) any())).thenReturn(List.of());

        service.listStudios("Hair salon", null, null, null, null, null);

        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        // any link of the salon counts, by slug as stored (indexed) or by the catalog name
        assertThat(sql.getValue()).contains("FROM business_category_links l", "l.business_id = b.id",
                "l.category_slug = ?");
        assertThat(args.getValue()).contains("hair-salon");
    }

    @Test
    void limitIsClampedToTheAllowedRange() {
        when(jdbc.query(anyString(), any(RowMapper.class), (Object[]) any())).thenReturn(List.of());

        service.listStudios("", null, null, null, null, 5000);

        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(anyString(), any(RowMapper.class), args.capture());
        assertThat(args.getValue()[args.getValue().length - 1]).isEqualTo(100); // out of range -> default
    }

    @Test
    void detailReturnsEmptyWhenTheBusinessRowIsMissing() {
        when(jdbc.query(startsWith("SELECT id, name, address"), any(RowMapper.class), (Object[]) any()))
                .thenReturn(List.of());

        assertThat(service.findStudio(42L)).isEqualTo(Optional.empty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listEnrichesEachStudioWithMinPriceTeamAndReviews() throws Exception {
        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
        when(rs.getLong("id")).thenReturn(7L);
        when(rs.getString("name")).thenReturn("S7");
        when(rs.getString("address")).thenReturn("A");
        when(rs.getDouble(anyString())).thenReturn(1.0);

        when(jdbc.query(startsWith("SELECT id, name, address"), any(RowMapper.class), (Object[]) any()))
                .thenAnswer(inv -> List.of(((RowMapper<Object>) inv.getArgument(1)).mapRow(rs, 0)));
        when(jdbc.queryForList(contains("FROM services s")))
                .thenReturn(List.of(Map.of("id", 1L, "business_id", 7L, "price", 30d), Map.of("id", 2L, "business_id", 7L, "price", 0d)));
        when(jdbc.queryForList(contains("FROM staff")))
                .thenReturn(List.of(Map.of("business_id", 7L)));
        when(reviews.hasReviews(7L)).thenReturn(true);

        var out = service.listStudios("", null, null, null, null, null);

        assertThat(out).hasSize(1);
        assertThat(out.get(0).minPrice()).isEqualTo(30d);   // 0-priced service ignored
        assertThat(out.get(0).hasTeam()).isTrue();
        assertThat(out.get(0).hasReviews()).isTrue();
    }

    @Test
    void dateFilterKeepsOnlySalonsWithAFreeSlotInTheWindow() {
        var open = mock(com.booksy.business.dto.PublicStudioDto.class);
        when(open.id()).thenReturn(1L);
        var full = mock(com.booksy.business.dto.PublicStudioDto.class);
        when(full.id()).thenReturn(2L);
        when(jdbc.queryForList(contains("FROM services WHERE business_id"), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> List.of(((Number) inv.getArgument(2)).longValue() * 10));

        var api = mock(com.booksy.booking.api.SlotAvailabilityApi.class);
        var day = java.time.LocalDate.of(2026, 11, 20);
        var from = java.time.LocalTime.of(12, 0);
        var to = java.time.LocalTime.of(17, 0);
        when(api.hasFreeSlot(1L, List.of(10L), day, from, to)).thenReturn(true);
        when(api.hasFreeSlot(2L, List.of(20L), day, from, to)).thenReturn(false);
        service.setSlots(api);

        assertThat(service.filterByFreeSlot(List.of(open, full), day, from, to)).containsExactly(open);
    }
}
