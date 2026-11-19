package com.booksy.growth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.LoyaltyApi;

/** One code, two sign-ups: what the invited person signed up as decides the type. */
class PlatformReferralServiceTest {

    private static final String INSERT = "INSERT INTO platform_referrals";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SalonReferralService salons = mock(SalonReferralService.class);
    private final PlatformReferralService service = new PlatformReferralService(jdbc, mock(LoyaltyApi.class), salons);

    private void codeBelongsTo(String code, long userId) {
        when(jdbc.queryForList(argThat((String q) -> q != null && q.contains("referral_aliases")), eq(Long.class),
                eq(code), eq(code), eq(code))).thenReturn(List.of(userId));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM platform_referrals WHERE referred_user_id"),
                eq(Integer.class), any())).thenReturn(0);
    }

    @Test
    void codeUsedAtSalonSignupIsRecordedAsSalon() {
        codeBelongsTo("BQ1", 5L);
        service.recordSignup(10L, "bq1", true, 77L);
        verify(jdbc).update(startsWith(INSERT), eq(5L), eq(10L), eq("BQ1"), eq("SALON"), eq(77L));
        verify(salons).recordUsage(5L, 77L, 10L);   // the FREE_MONTH usage, as before
    }

    @Test
    void sameCodeAtCustomerSignupIsRecordedAsCustomer() {
        codeBelongsTo("BQ1", 5L);
        service.recordSignup(11L, "BQ1", false, null);
        verify(jdbc).update(startsWith(INSERT), eq(5L), eq(11L), eq("BQ1"), eq("CUSTOMER"), eq((Long) null));
        verify(salons, never()).recordUsage(anyLong(), anyLong(), anyLong());
    }

    @Test
    void retiredCodeStillResolvesThroughItsAlias() {
        codeBelongsTo("BQOLD", 5L);
        assertThat(service.resolveReferrer(" bqold ")).isEqualTo(5L);
        assertThat(service.resolveReferrer("NOPE")).isNull();
    }

    @Test
    void selfReferralIsRefusedAndNothingIsWritten() {
        codeBelongsTo("BQ1", 10L);
        assertThatThrownBy(() -> service.record(10L, "BQ1", "SALON", 77L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("own code");
        service.recordSignup(10L, "BQ1", true, 77L);   // sign-up path swallows it
        verify(jdbc, never()).update(startsWith(INSERT), any(), any(), any(), any(), any());
    }

    @Test
    void aUserCanBeReferredOnlyOnce() {
        codeBelongsTo("BQ1", 5L);
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM platform_referrals WHERE referred_user_id"),
                eq(Integer.class), any())).thenReturn(1);
        assertThatThrownBy(() -> service.record(11L, "BQ1", "CUSTOMER", null))
                .hasMessageContaining("already used");
        verify(jdbc, never()).update(startsWith(INSERT), any(), any(), any(), any(), any());
    }
}
