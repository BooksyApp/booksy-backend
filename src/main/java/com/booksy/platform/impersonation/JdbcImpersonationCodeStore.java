package com.booksy.platform.impersonation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class JdbcImpersonationCodeStore implements ImpersonationCodeStore {

    private final JdbcTemplate jdbc;

    @Override
    public void save(String codeHash, long userId, Long businessId, String actor, String reason, Instant expiresAt) {
        jdbc.update("INSERT INTO impersonation_codes (code_hash, user_id, business_id, actor, reason, expires_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)", codeHash, userId, businessId, actor, reason, Timestamp.from(expiresAt));
    }

    @Override
    public Optional<Claim> consume(String codeHash, Instant now) {
        // One statement: the row is claimed by whichever request flips used_at first.
        List<Claim> rows = jdbc.query(
                "UPDATE impersonation_codes SET used_at = ? "
                + "WHERE code_hash = ? AND used_at IS NULL AND expires_at > ? "
                + "RETURNING user_id, business_id, actor",
                (rs, n) -> new Claim(rs.getLong("user_id"),
                        rs.getObject("business_id") == null ? null : rs.getLong("business_id"),
                        rs.getString("actor")),
                Timestamp.from(now), codeHash, Timestamp.from(now));
        return rows.stream().findFirst();
    }
}
