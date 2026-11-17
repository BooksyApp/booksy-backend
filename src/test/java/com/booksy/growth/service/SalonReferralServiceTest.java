package com.booksy.growth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

class SalonReferralServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ReferralService referrals = mock(ReferralService.class);

    private SalonReferralService service(String t0) {
        return new SalonReferralService(jdbc, referrals, t0);
    }

    private void code(String type, long referrer, long referrerOwner) {
        when(referrals.findByCode("SABC")).thenReturn(
                Map.of("id", 9L, "type", type, "status", "ACTIVE", "businessId", referrer));
        when(jdbc.query(eq("SELECT owner_id FROM businesses WHERE id = ?"), any(ResultSetExtractor.class), eq(referrer)))
                .thenReturn(referrerOwner);
    }

    private void claimant(long businessId, long owner, boolean recent) {
        when(jdbc.queryForMap(anyString(), eq(SalonReferralService.CLAIM_WINDOW_DAYS), eq(businessId)))
                .thenReturn(Map.of("owner_id", owner, "recent", recent));
    }

    @Test
    void newSalonClaimsAnotherSalonsCode() {
        code("BUSINESS_REFERRAL", 1L, 100L);
        claimant(2L, 200L, true);
        assertThat(service("").claim(2L, " sabc ".trim().toUpperCase())).containsEntry("claimed", true);
        verify(jdbc).update(org.mockito.ArgumentMatchers.startsWith("INSERT INTO referral_usages"),
                eq(9L), eq(1L), eq(200L), eq(2L));
    }

    @Test
    void ownCodeOldSalonAndClientCodesAreRefused() {
        code("BUSINESS_REFERRAL", 1L, 100L);
        claimant(3L, 100L, true);   // same owner, other salon
        assertThatThrownBy(() -> service("").claim(3L, "SABC")).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("itself");
        claimant(4L, 400L, false);  // signed up long ago
        assertThatThrownBy(() -> service("").claim(4L, "SABC")).hasMessageContaining("within");
        code("UNIVERSAL", 1L, 100L);
        assertThatThrownBy(() -> service("").claim(2L, "SABC")).hasMessageContaining("not found");
        verify(jdbc, never()).update(org.mockito.ArgumentMatchers.startsWith("INSERT INTO referral_usages"),
                any(), any(), any(), any());
    }

    @Test
    void creditsWaitForPaidPlans() {
        assertThat(service("").paidPlansStarted()).isFalse();
        assertThat(service(LocalDate.now().plusDays(1).toString()).paidPlansStarted()).isFalse();
        assertThat(service(LocalDate.now().toString()).paidPlansStarted()).isTrue();
        assertThat(service("not-a-date").paidPlansStarted()).isFalse();
        service("").settle();
        verify(referrals, never()).applySalonCredits();
    }
}
