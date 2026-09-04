package com.booksy.business.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.business.api.BusinessProvisioningApi;

/** #230: create-a-business-on-owner-signup, behind {@link BusinessProvisioningApi}. */
@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessProvisioningApiImpl implements BusinessProvisioningApi {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional
    public long provisionForOwner(long ownerId, String businessName) {
        Long existing = jdbc.query(
                "SELECT id FROM businesses WHERE owner_id = ? ORDER BY id LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, ownerId);
        if (existing != null) {
            return existing;
        }

        String name = businessName != null && !businessName.isBlank() ? businessName.trim() : "My Business";
        Long id = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, status, onboarding_step, onboarding_completed) "
                        + "VALUES (?, ?, 'ACTIVE', 'PROFILE', FALSE) RETURNING id",
                Long.class, name, ownerId);

        jdbc.update("UPDATE users SET business_id = ? WHERE id = ? AND business_id IS NULL", id, ownerId);
        log.info("Provisioned business id={} for owner userId={}", id, ownerId);
        return id;
    }
}
