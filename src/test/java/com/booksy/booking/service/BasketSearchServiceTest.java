package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** m-11 / B-05 / B-02: what the public basket slot answer says. */
class BasketSearchServiceTest {

    private final BasketPlanner planner = mock(BasketPlanner.class);
    private final StaffAssignmentService assignment = mock(StaffAssignmentService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ComboExpander combos = mock(ComboExpander.class);
    private final BasketSearchService search = new BasketSearchService(planner, assignment, jdbc, combos);
    private final LocalDate day = LocalDate.of(2026, 12, 2);

    private void visible(long serviceId, boolean v) {
        when(jdbc.queryForList(contains("is_visible"), eq(Boolean.class), eq(serviceId), anyLong())).thenReturn(List.of(v));
    }

    @Test
    void serviceWithOnlineBookingOffGetsAnIssueAndNoSlots() {
        List<BasketPlanner.Item> items = List.of(new BasketPlanner.Item(5, null));
        when(combos.expand(1L, items)).thenReturn(ComboExpander.Expanded.plain(items));
        visible(5, false);
        when(jdbc.queryForList(contains("allow_parallel"), eq(Boolean.class), anyLong())).thenReturn(List.of(false));

        Map<String, Object> out = search.slots(1, day, items, null, false);

        assertThat((List<?>) out.get("slots")).isEmpty();
        @SuppressWarnings("unchecked") List<Map<String, Object>> issues = (List<Map<String, Object>>) out.get("issues");
        assertThat(issues).singleElement().satisfies(i -> assertThat(i.get("code")).isEqualTo("ONLINE_BOOKING_OFF"));
    }

    @Test
    void theSalonsOwnTeamIsNotStoppedByOnlineBookingOff() {
        List<BasketPlanner.Item> items = List.of(new BasketPlanner.Item(5, null));
        when(combos.expand(1L, items)).thenReturn(ComboExpander.Expanded.plain(items));
        visible(5, false);
        when(jdbc.queryForList(contains("allow_parallel"), eq(Boolean.class), anyLong())).thenReturn(List.of(false));

        Map<String, Object> out = search.slots(1, day, items, null, true, true);

        assertThat((List<?>) out.get("issues")).isEmpty();
    }

    @Test
    void comboWithNoStepsIsAnIssueNotWrongSlots() {
        List<BasketPlanner.Item> items = List.of(new BasketPlanner.Item(100, null));
        when(combos.expand(1L, items)).thenReturn(new ComboExpander.Expanded(List.of(), List.of(),
                List.of(new ComboExpander.Problem(0, 100, "COMBO_NO_STEPS"))));
        visible(100, true);
        when(jdbc.queryForList(contains("allow_parallel"), eq(Boolean.class), anyLong())).thenReturn(List.of(false));

        Map<String, Object> out = search.slots(1, day, items, null, false);

        assertThat((List<?>) out.get("slots")).isEmpty();
        @SuppressWarnings("unchecked") List<Map<String, Object>> issues = (List<Map<String, Object>>) out.get("issues");
        assertThat(issues).extracting(i -> i.get("code")).containsExactly("COMBO_NO_STEPS");
    }

    @Test
    void slotItemsCarryThePriceOfTheAssignedMasterAndTheComboGrouping() {
        List<BasketPlanner.Item> asked = List.of(new BasketPlanner.Item(100, null));
        List<BasketPlanner.Item> steps = List.of(new BasketPlanner.Item(11, null), new BasketPlanner.Item(12, 5L, false));
        when(combos.expand(1L, asked)).thenReturn(new ComboExpander.Expanded(steps,
                List.of(new ComboExpander.Origin(0, 100L, "Dəst", 0), new ComboExpander.Origin(0, 100L, "Dəst", 1)),
                List.of()));
        visible(100, true);
        when(jdbc.queryForList(contains("allow_parallel"), eq(Boolean.class), anyLong())).thenReturn(List.of(false));
        when(planner.issues(any(), any())).thenReturn(List.of());
        when(planner.plans(any(), any(), anyInt(), any(), eq(true))).thenReturn(List.of(new BasketPlanner.Plan(List.of(
                new BasketPlanner.Segment(0, 11, 4, true, LocalTime.of(9, 0), LocalTime.of(9, 45)),
                new BasketPlanner.Segment(1, 12, 5, false, LocalTime.of(9, 45), LocalTime.of(10, 45))),
                LocalTime.of(9, 0), LocalTime.of(10, 45), false)));
        // service 11 for master 4: own price 30; service 12 for master 5: the service price 40 (no override)
        when(jdbc.queryForList(contains("ssa.price AS own"), eq(4L), eq(11L)))
                .thenReturn(List.of(Map.of("own", new BigDecimal("30"), "price", new BigDecimal("50"), "price_type", "FIXED")));
        when(jdbc.queryForList(contains("ssa.price AS own"), eq(5L), eq(12L)))
                .thenReturn(List.of(Map.of("price", new BigDecimal("40"), "price_type", "FROM")));
        when(jdbc.queryForList(anyString(), eq(String.class), anyLong())).thenReturn(List.of("Name"));

        Map<String, Object> out = search.slots(1, day, asked, null, false);

        @SuppressWarnings("unchecked") List<Map<String, Object>> slots = (List<Map<String, Object>>) out.get("slots");
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) slots.get(0).get("items");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("price")).isEqualTo(new BigDecimal("30"));
        assertThat(rows.get(0).get("priceType")).isEqualTo("FIXED");
        assertThat(rows.get(1).get("price")).isEqualTo(new BigDecimal("40"));
        assertThat(rows.get(1).get("priceType")).isEqualTo("FROM");
        assertThat(slots.get(0)).containsEntry("reordered", false);
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.get("packageId")).isEqualTo(100L);
            assertThat(r.get("packageName")).isEqualTo("Dəst");
        });
    }

    @Test
    void aSlotRunInAnotherOrderThanAskedIsFlaggedAndListsItsItemsInRunningOrder() {
        // M-14: asked Hair(1) then Nails(2); the planner found a start only with Nails first.
        List<BasketPlanner.Item> asked = List.of(new BasketPlanner.Item(1, null), new BasketPlanner.Item(2, null));
        when(combos.expand(1L, asked)).thenReturn(ComboExpander.Expanded.plain(asked));
        visible(1, true);
        visible(2, true);
        when(jdbc.queryForList(contains("allow_parallel"), eq(Boolean.class), anyLong())).thenReturn(List.of(false));
        when(planner.issues(any(), any())).thenReturn(List.of());
        when(planner.plans(any(), any(), anyInt(), any(), eq(true))).thenReturn(List.of(new BasketPlanner.Plan(List.of(
                new BasketPlanner.Segment(1, 2, 8, true, LocalTime.of(9, 0), LocalTime.of(9, 30)),
                new BasketPlanner.Segment(0, 1, 7, true, LocalTime.of(9, 30), LocalTime.of(10, 30))),
                LocalTime.of(9, 0), LocalTime.of(10, 30), false)));
        when(jdbc.queryForList(anyString(), eq(String.class), anyLong())).thenReturn(List.of("Name"));

        Map<String, Object> out = search.slots(1, day, asked, null, false);

        @SuppressWarnings("unchecked") List<Map<String, Object>> slots = (List<Map<String, Object>>) out.get("slots");
        assertThat(slots.get(0)).containsEntry("reordered", true);
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) slots.get(0).get("items");
        assertThat(rows).extracting(r -> r.get("serviceId")).containsExactly(2L, 1L);
    }
}
