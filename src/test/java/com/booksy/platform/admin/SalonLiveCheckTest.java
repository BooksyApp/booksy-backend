package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** LR-17: the admin "is it really live" card and the İlk 100 cohort guard. */
class SalonLiveCheckTest {

    @Test
    void liveNeedsTheRequiredStepsAndTheIlk100Bar() {
        Map<String, Object> ok = SalonLiveCheck.build(List.of(), false, 5, 6, 2, 2, true, 3);
        assertThat(ok.get("bookable")).isEqualTo(true);
        assertThat(ok.get("live")).isEqualTo(true);

        Map<String, Object> thin = SalonLiveCheck.build(List.of(), false, 4, 6, 2, 1, true, 0);
        assertThat(thin.get("bookable")).isEqualTo(true);
        assertThat(thin.get("live")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> checks = (List<Map<String, Object>>) thin.get("checks");
        assertThat(checks).filteredOn(c -> Boolean.FALSE.equals(c.get("ok")))
                .extracting(c -> c.get("key")).containsExactly("services", "staffHours");
    }

    @Test
    void aMissingRequiredStepOrSuspensionIsNotBookable() {
        Map<String, Object> r = SalonLiveCheck.build(List.of("hours"), true, 9, 9, 1, 1, true, 5);
        assertThat(r.get("bookable")).isEqualTo(false);
        assertThat(r.get("live")).isEqualTo(false);
        assertThat(r.get("missing")).isEqualTo(List.of("hours", "suspended"));
    }

    @Test
    void ilk100RejectsAnUnknownStatusAndAnOutOfRangeSeat() {
        PlatformAdminService svc = mock(PlatformAdminService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        assertThatThrownBy(() -> svc.setIlk100("a", 1, "vip", null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> svc.setIlk100("a", 1, "accepted", 101, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> svc.setIlk100("a", 1, "accepted", 3, "18/11/2026"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}
