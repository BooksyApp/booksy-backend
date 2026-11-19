package com.booksy.growth.service;

import java.util.List;
import java.util.Map;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.dto.ServicePackageRequest;

/**
 * #301: prepaid session bundles ("packages" / memberships). A business defines
 * packages; a client buys one and gets {@code sessions_remaining} they can spend
 * on bookings.
 */
@Service
public class PackageService {

    private final JdbcTemplate jdbc;

    public PackageService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Map<String, Object> createPackage(long businessId, ServicePackageRequest req) {
        Long id = jdbc.queryForObject(
                "INSERT INTO service_packages (business_id, name, service_id, sessions_total, price, active) "
                + "VALUES (?, ?, ?, ?, ?, COALESCE(?, true)) RETURNING id",
                Long.class, businessId, req.name(), req.serviceId(), req.sessionsTotal(), req.price(), req.active());
        return jdbc.queryForMap("SELECT * FROM service_packages WHERE id = ?", id);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listPackages(long businessId) {
        return jdbc.queryForList(
                "SELECT * FROM service_packages WHERE business_id = ? ORDER BY created_at DESC", businessId);
    }

    /** A client buys a package — records a client_packages row with a full session count. */
    @Transactional
    public Map<String, Object> buy(long businessId, long clientId, long packageId) {
        // SEC-09: the package and the client must both be this salon's — the path's
        // businessId is the only one the tenant filter vouched for.
        Map<String, Object> pkg;
        try {
            pkg = jdbc.queryForMap("SELECT * FROM service_packages WHERE id = ? AND active = true AND business_id = ?",
                    packageId, businessId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Package not found or inactive");
        }
        Integer ownClient = jdbc.queryForObject("SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?",
                Integer.class, clientId, businessId);
        if (ownClient == null || ownClient == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        }
        int sessions = ((Number) pkg.get("sessions_total")).intValue();
        Long id = jdbc.queryForObject(
                "INSERT INTO client_packages (client_id, package_id, sessions_remaining) VALUES (?, ?, ?) RETURNING id",
                Long.class, clientId, packageId, sessions);
        return jdbc.queryForMap("SELECT * FROM client_packages WHERE id = ?", id);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listForClient(long clientId) {
        return jdbc.queryForList(
                "SELECT cp.*, sp.name AS package_name, sp.service_id "
                + "FROM client_packages cp JOIN service_packages sp ON sp.id = cp.package_id "
                + "WHERE cp.client_id = ? ORDER BY cp.purchased_at DESC", clientId);
    }

    /**
     * Spend one session from the client's oldest non-empty package for {@code serviceId}
     * (or any package when {@code serviceId} is null). Returns the client_package id
     * consumed, or empty when the client has no sessions left.
     */
    @Transactional
    public java.util.Optional<Long> consumeSession(long clientId, Long serviceId) {
        Long cpId = jdbc.query(
                "SELECT cp.id FROM client_packages cp JOIN service_packages sp ON sp.id = cp.package_id "
                + "WHERE cp.client_id = ? AND cp.sessions_remaining > 0 "
                + "  AND (cp.expires_at IS NULL OR cp.expires_at > now()) "
                + "  AND (? IS NULL OR sp.service_id IS NULL OR sp.service_id = ?) "
                + "ORDER BY cp.purchased_at ASC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, clientId, serviceId, serviceId);
        if (cpId == null) return java.util.Optional.empty();
        jdbc.update("UPDATE client_packages SET sessions_remaining = sessions_remaining - 1 WHERE id = ?", cpId);
        return java.util.Optional.of(cpId);
    }
}
