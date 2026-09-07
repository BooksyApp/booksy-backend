package com.booksy.business.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.dto.BranchCreateRequest;
import com.booksy.business.dto.BusinessCreateRequest;
import com.booksy.business.dto.BusinessUpdateRequest;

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
    public Map<String, Object> createBusiness(BusinessCreateRequest req, String callerId) {
        Long ownerId = req.ownerId();

        // Never persist an ownerless business: the tenant filter treats owner_id IS NULL
        // as world-owned, so any authenticated user could then read/mutate it. Default
        // the owner to the authenticated creator when not explicitly provided.
        if (ownerId == null && callerId != null && !callerId.isBlank()) {
            try {
                ownerId = Long.parseLong(callerId.trim());
            } catch (NumberFormatException ignored) {}
        }

        String name = req.name() != null ? req.name() : "My Business";

        String fullAddress = req.address() != null && req.city() != null
                ? req.address() + ", " + req.city() + (req.country() != null ? ", " + req.country() : "")
                : req.address();

        // Use RETURNING id — PostgreSQL native, avoids KeyHolder issues
        Long businessId = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, category, address, latitude, longitude, phone, status) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class,
                name, ownerId, req.category(), fullAddress, req.latitude(), req.longitude(), req.phone());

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
                "SELECT id, name, owner_id, category, address, latitude, longitude, phone, website, description, status, currency, tax_rate, deposit_percent, cancellation_window_hours, late_cancellation_fee, cover_image_url, logo_url, brand_color, receipt_footer, online_booking_enabled, min_booking_notice_minutes, max_booking_days_ahead, accepted_payment_methods, created_at " +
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
                "SELECT id, name, owner_id, category, address, latitude, longitude, phone, website, description, status, currency, tax_rate, deposit_percent, cancellation_window_hours, late_cancellation_fee, cover_image_url, logo_url, brand_color, receipt_footer, online_booking_enabled, min_booking_notice_minutes, max_booking_days_ahead, accepted_payment_methods, created_at " +
                        "FROM businesses WHERE owner_id = ? ORDER BY created_at DESC", ownerId);
        return rows.stream().map(this::toDto).toList();
    }

    /**
     * Updates a business with the provided details.
     */
    @Transactional
    public Map<String, Object> updateBusiness(Long id, BusinessUpdateRequest req) {
        // #6 (salon-hub): fold city/country into the single address column, same as
        // createBusiness() — only when an address is actually present in this request,
        // so a bare city/country with no address can't clobber a previously-set address
        // with just ", City, Country".
        String fullAddress = req.address();
        if (fullAddress != null && req.city() != null) {
            fullAddress = fullAddress + ", " + req.city()
                    + (req.country() != null ? ", " + req.country() : "");
        }

        jdbc.update(
                "UPDATE businesses SET name=COALESCE(?,name), category=COALESCE(?,category), " +
                        "address=COALESCE(?,address), phone=COALESCE(?,phone), website=COALESCE(?,website), " +
                        "description=COALESCE(?,description), " +
                        "latitude=COALESCE(?,latitude), longitude=COALESCE(?,longitude), " +
                        // #244/#308: deposit + cancellation policy
                        "deposit_percent=COALESCE(?,deposit_percent), " +
                        "cancellation_window_hours=COALESCE(?,cancellation_window_hours), " +
                        "late_cancellation_fee=COALESCE(?,late_cancellation_fee), " +
                        // customer-app #4: '' clears the photo; null (field absent) leaves it.
                        "cover_image_url=NULLIF(COALESCE(?,cover_image_url),''), " +
                        // #215: read back since forever, settable only now.
                        "currency=COALESCE(?,currency), tax_rate=COALESCE(?,tax_rate), " +
                        "logo_url=NULLIF(COALESCE(?,logo_url),''), " +
                        "brand_color=NULLIF(COALESCE(?,brand_color),''), " +
                        "receipt_footer=NULLIF(COALESCE(?,receipt_footer),''), " +
                        "online_booking_enabled=COALESCE(?,online_booking_enabled), " +
                        "min_booking_notice_minutes=COALESCE(?,min_booking_notice_minutes), " +
                        "max_booking_days_ahead=COALESCE(?,max_booking_days_ahead), " +
                        "accepted_payment_methods=COALESCE(?,accepted_payment_methods) WHERE id=?",
                req.name(), req.category(), fullAddress,
                req.phone(), req.website(), req.description(),
                req.latitude(), req.longitude(),
                req.depositPercent(), req.cancellationWindowHours(), req.lateCancellationFee(),
                req.coverImageUrl(), req.currency(), req.taxRate(),
                req.logoUrl(), req.brandColor(), req.receiptFooter(),
                req.onlineBookingEnabled(), req.minBookingNoticeMinutes(),
                req.maxBookingDaysAhead(), req.acceptedPaymentMethods(), id);

        log.info("Updated business id={}", id);
        return getBusinessById(id);
    }

    /**
     * Creates a branch (child business) for a given parent business.
     */
    @Transactional
    public Map<String, Object> createBranch(Long businessId, BranchCreateRequest req) {
        String name = req.name() != null ? req.name() : "Branch";

        // #285: parent_business_id (V69) is the real relationship — category='BRANCH'
        // is kept alongside it purely for display/filtering, no longer as the only
        // signal of which business is the parent.
        Long branchId = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, category, parent_business_id, address, latitude, "
                        + "longitude, phone, status) "
                        + "SELECT ?, owner_id, 'BRANCH', id, ?, ?, ?, ?, 'ACTIVE' FROM businesses WHERE id = ? "
                        + "RETURNING id",
                Long.class,
                name, req.address(), req.latitude(), req.longitude(), req.phone(), businessId);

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
        // #285: the real parent_business_id column (V69), not the fragile
        // "category='BRANCH' AND owner_id matches" inference — which could never
        // actually tell two of an owner's branches apart from two of their unrelated
        // top-level businesses.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.id, b.name, b.address, b.latitude, b.longitude, b.phone, b.status, b.created_at " +
                        "FROM businesses b " +
                        "WHERE b.parent_business_id = ?",
                businessId);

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
        // #244/#308: deposit + cancellation policy (only present on the full-column reads)
        dto.put("depositPercent", row.get("deposit_percent"));
        dto.put("cancellationWindowHours", row.get("cancellation_window_hours"));
        dto.put("lateCancellationFee", row.get("late_cancellation_fee"));
        // customer-app #4: without this alias the salon saved a photo, the column held it,
        // and the settings form read `coverImageUrl` off a map whose only key was
        // `cover_image_url` — so the field came back empty every time and looked like the
        // save had failed. Every camelCase key in this DTO is hand-written; a new column
        // is invisible to the frontend until it is added here.
        dto.put("coverImageUrl", row.get("cover_image_url"));
        dto.put("logoUrl", row.get("logo_url"));
        dto.put("brandColor", row.get("brand_color"));
        dto.put("receiptFooter", row.get("receipt_footer"));
        dto.put("onlineBookingEnabled", row.get("online_booking_enabled"));
        dto.put("minBookingNoticeMinutes", row.get("min_booking_notice_minutes"));
        dto.put("maxBookingDaysAhead", row.get("max_booking_days_ahead"));
        dto.put("acceptedPaymentMethods", row.get("accepted_payment_methods"));
        return dto;
    }
}
