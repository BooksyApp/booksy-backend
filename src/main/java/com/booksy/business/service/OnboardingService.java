package com.booksy.business.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.dto.OnboardingDto;
import com.booksy.business.dto.OnboardingUpdateRequest;

/** #288: read/advance the business setup wizard state stored on {@code businesses}. */
@Service
@RequiredArgsConstructor
public class OnboardingService {

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public OnboardingDto get(long businessId) {
        try {
            return jdbc.queryForObject(
                    "SELECT onboarding_step, onboarding_completed FROM businesses WHERE id = ?",
                    (rs, n) -> new OnboardingDto(businessId, rs.getString(1), rs.getBoolean(2), OnboardingDto.STEPS),
                    businessId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
    }

    @Transactional
    public OnboardingDto update(long businessId, OnboardingUpdateRequest req) {
        get(businessId); // 404 if unknown

        boolean done = Boolean.TRUE.equals(req.completed()) || "DONE".equals(req.step());
        String step = done ? "DONE" : nextAfter(req.step());

        jdbc.update("UPDATE businesses SET onboarding_step = ?, onboarding_completed = ? WHERE id = ?",
                step, done, businessId);
        return get(businessId);
    }

    /** The step that follows the one just finished; unknown/null → leave at PROFILE. */
    private static String nextAfter(String finished) {
        if (finished == null) {
            return "PROFILE";
        }
        int i = OnboardingDto.STEPS.indexOf(finished);
        return i < 0 || i + 1 >= OnboardingDto.STEPS.size() ? "DONE" : OnboardingDto.STEPS.get(i + 1);
    }
}
