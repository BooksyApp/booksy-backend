package com.booksy.business.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.business.api.BusinessClosureApi;

/** The owner's own closure, through the same columns the admin suspension sets. */
@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessClosureApiImpl implements BusinessClosureApi {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public List<OwnedBusiness> ownedBy(long userId) {
        return jdbc.query("SELECT id, name FROM businesses WHERE owner_id = ? ORDER BY id",
                (rs, i) -> new OwnedBusiness(rs.getLong("id"), rs.getString("name")), userId);
    }

    @Override
    @Transactional
    public boolean closeByOwner(long businessId, String reason) {
        String said = reason == null ? null : reason.substring(0, Math.min(reason.length(), 255));
        int rows = jdbc.update("UPDATE businesses SET suspended_at = COALESCE(suspended_at, now()), "
                + "suspended_reason = COALESCE(suspended_reason, ?), online_booking_enabled = false "
                + "WHERE id = ?", said, businessId);
        if (rows > 0) log.info("Business {} closed by its owner", businessId);
        return rows > 0;
    }
}
