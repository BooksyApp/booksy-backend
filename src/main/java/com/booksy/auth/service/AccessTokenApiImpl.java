package com.booksy.auth.service;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.auth.api.AccessTokenApi;

/**
 * Wires {@link AccessTokenApi} to the same token factory a real sign-in uses.
 *
 * Deliberately identical to signing in: an impersonated session that behaved differently
 * from a real one would be useless for reproducing what a user is actually seeing, which
 * is the only reason support ever needs one.
 */
@Service
@RequiredArgsConstructor
public class AccessTokenApiImpl implements AccessTokenApi {

    private final JwtService jwtService;
    private final JdbcTemplate jdbc;

    @Override
    public IssuedToken issueFor(String email) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, email, role, business_id FROM users WHERE LOWER(email) = LOWER(?)", email);
        if (rows.isEmpty()) return null;
        Map<String, Object> user = rows.get(0);

        Long userId = ((Number) user.get("id")).longValue();
        Long businessId = user.get("business_id") == null ? null : ((Number) user.get("business_id")).longValue();
        String role = String.valueOf(user.get("role"));
        String actualEmail = String.valueOf(user.get("email"));

        return new IssuedToken(
                jwtService.generateAccessToken(actualEmail, role, userId, businessId),
                actualEmail, role, userId, businessId);
    }
}
