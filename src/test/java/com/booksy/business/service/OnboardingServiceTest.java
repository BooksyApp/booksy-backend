package com.booksy.business.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.booksy.business.dto.OnboardingDto;
import com.booksy.business.dto.OnboardingUpdateRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #288: wizard step progression. */
class OnboardingServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OnboardingService svc = new OnboardingService(jdbc);

    @SuppressWarnings("unchecked")
    private void stubRead(String step, boolean completed) {
        when(jdbc.queryForObject(contains("onboarding_step"), any(RowMapper.class), anyLong()))
                .thenReturn(new OnboardingDto(1L, step, completed, OnboardingDto.STEPS));
    }

    @Test
    void finishingProfileAdvancesToHours() {
        stubRead("PROFILE", false);
        svc.update(1L, new OnboardingUpdateRequest("PROFILE", null));
        verify(jdbc).update(contains("SET onboarding_step = ?"), eq("HOURS"), eq(false), eq(1L));
    }

    @Test
    void completedFlagJumpsToDone() {
        stubRead("HOURS", false);
        svc.update(1L, new OnboardingUpdateRequest("HOURS", true));
        verify(jdbc).update(contains("SET onboarding_step = ?"), eq("DONE"), eq(true), eq(1L));
    }

    @Test
    void getReturnsCurrentStepAndTheStepList() {
        stubRead("STAFF", false);
        OnboardingDto dto = svc.get(1L);
        assertThat(dto.step()).isEqualTo("STAFF");
        assertThat(dto.steps()).containsExactly("PROFILE", "HOURS", "STAFF", "SERVICES", "DONE");
    }
}
