package com.booksy.business.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessService {

    private final JdbcTemplate jdbc;

    /**
     * Creates a new business with the given details.
     * Defaults owner_id to the authenticated user if not provided.
     */
    @Transactional
    public Map<String, Object> createBusiness(Map<String, Object> body, String callerId) {
        Long ownerId = body.get("ownerId") != null
                ? Long.parseLong(body.get("ownerId").toString()) : null;

        // Never persist an ownerless business: the tenant filter treats owner_id IS NULL
        // as world-owned, so any authenticated user could then read/mutate it. Default
        // the owner to the authenticated creator when not explicitly provided.
        if (ownerId == null && callerId != null && !callerId.isBlank()) {
            try {
                ownerId = Long.parseLong(callerId.trim());
            } catch (NumberFormatException ignored) {}
        }

        String name = (String) body.getOrDefault("name", "My Business");
        String category = (String) body.getOrDefault("category", null);
        String address = (String) body.getOrDefault("address", null);
        String city = (String) body.getOrDefault("city", null);
        String country = (String) body.getOrDefault("country", null);
        String phone = (String) body.getOrDefault("phone", null);
        Double latitude = body.get("latitude") != null
                ? Double.parseDouble(body.get("latitude").toString()) : null;
        Double longitude = body.get("longitude") != null
                ? Double.parseDouble(body.get("longitude").toString()) : null;

        String fullAddress = address != null && city != null
                ? address + ", " + city + (country != null ? ", " + country : "")
                : address;

        // Use RETURNING id — PostgreSQL native, avoids KeyHolder issues
        Long businessId = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, category, address, latitude, longitude, phone, status) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class,
                name, ownerId, category, fullAddress, latitude, longitude, phone);

        log.info("Created business id={} name='{}' ownerId={}", businessId, name, ownerId);

        // #113: keep users.business_id pointing at the owner's first business so the
        // login response / JWT carry a real businessId. Only fill it if unset — an
        // owner's "primary" business stays their first one.
        if (ownerId != null) {
            jdbc.update("UPDATE users SET business_id = ? WHERE id = ? AND business_id IS NULL",
                    businessId, ownerId);
        }

        return getBusinessById(businessId);
    }

    /**
     * Retrieves a business by ID.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getBusinessById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, owner_id, category, address, latitude, longitude, phone, website, description, status, currency, tax_rate, created_at " +
                        "FROM businesses WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
        return toDto(rows.get(0));
    }

    /**
     * Lists all businesses for a given owner.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getBusinessesByOwner(Long ownerId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, owner_id, category, address, latitude, longitude, phone, website, description, status, currency, tax_rate, created_at " +
                        "FROM businesses WHERE owner_id = ? ORDER BY created_at DESC", ownerId);
        return rows.stream().map(this::toDto).toList();
    }

    /**
     * Updates a business with the provided details.
     */
    @Transactional
    public Map<String, Object> updateBusiness(Long id, Map<String, Object> body) {
        jdbc.update(
                "UPDATE businesses SET name=COALESCE(?,name), category=COALESCE(?,category), " +
                        "address=COALESCE(?,address), phone=COALESCE(?,phone), website=COALESCE(?,website), " +
                        "description=COALESCE(?,description) WHERE id=?",
                body.get("name"), body.get("category"), body.get("address"),
                body.get("phone"), body.get("website"), body.get("description"), id);

        log.info("Updated business id={}", id);
        return getBusinessById(id);
    }

    /**
     * Creates a branch (child business) for a given parent business.
     */
    @Transactional
    public Map<String, Object> createBranch(Long businessId, Map<String, Object> body) {
        String name = (String) body.getOrDefault("name", "Branch");
        String address = (String) body.getOrDefault("address", null);
        String city = (String) body.getOrDefault("city", null);
        String country = (String) body.getOrDefault("country", null);
        String phone = (String) body.getOrDefault("phone", null);
        Double latitude = body.get("latitude") != null ? Double.parseDouble(body.get("latitude").toString()) : null;
        Double longitude = body.get("longitude") != null ? Double.parseDouble(body.get("longitude").toString()) : null;

        // Branches are stored as businesses with a parent_business_id reference.
        // The businesses table doesn't yet have a parent_business_id column, so we
        // create a lightweight "branch" record that references the parent via category field.
        Long branchId = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, category, address, latitude, longitude, phone, status) " +
                        "SELECT ?, owner_id, 'BRANCH', ?, ?, ?, ?, 'ACTIVE' FROM businesses WHERE id = ? RETURNING id",
                Long.class,
                name, address, latitude, longitude, phone, businessId);

        if (branchId == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create branch");
        }

        log.info("Created branch id={} for business id={}", branchId, businessId);
        Map<String, Object> dto = getBusinessById(branchId);
        dto.put("businessId", businessId);
        return dto;
    }

    /**
     * Lists all branches for a given parent business.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getBranches(Long businessId) {
        // Branches are stored as child businesses with category='BRANCH' referencing parent via owner_id match
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.id, b.name, b.address, b.latitude, b.longitude, b.phone, b.status, b.created_at " +
                        "FROM businesses b " +
                        "JOIN businesses parent ON parent.id = ? " +
                        "WHERE b.category = 'BRANCH' AND b.owner_id = parent.owner_id AND b.id != ?",
                businessId, businessId);

        return rows.stream().map(row -> {
            Map<String, Object> dto = toDto(row);
            dto.put("businessId", businessId);
            return dto;
        }).toList();
    }

    private Map<String, Object> toDto(Map<String, Object> row) {
        Map<String, Object> dto = new HashMap<>(row);
        // camelCase aliases for frontend compatibility
        dto.put("ownerId", row.get("owner_id"));
        dto.put("createdAt", row.get("created_at"));
        dto.put("taxRate", row.get("tax_rate"));   // #215
        return dto;
    }
}
