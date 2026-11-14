package com.booksy.business.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
    private final BusinessCountryResolver countries;

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.subscription.api.FoundingOfferApi foundingOffer;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setFoundingOffer(com.booksy.subscription.api.FoundingOfferApi foundingOffer) {
        this.foundingOffer = foundingOffer;
    }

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

        Optional<BusinessCountryResolver.Country> country =
                countries.resolve(req.country(), req.latitude(), req.longitude());

        // Use RETURNING id — PostgreSQL native, avoids KeyHolder issues
        Long businessId = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, category, address, latitude, longitude, phone, status) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class,
                name, ownerId, req.category(), fullAddress, req.latitude(), req.longitude(), req.phone());

        country.ifPresent(c -> applyCountry(businessId, c));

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
     * The country decides the currency and the clock. Every salon defaulted to
     * Europe/Warsaw, so one in Baku (3h ahead) had its free slots, notice window and
     * no-show sweep three hours out. A country with no default zone keeps the salon's.
     */
    private void applyCountry(long businessId, BusinessCountryResolver.Country c) {
        jdbc.update("UPDATE businesses SET country_code = ?, currency = ?, "
                        + "timezone = COALESCE(?, timezone) WHERE id = ?",
                c.code(), c.currency(), c.timezone(), businessId);
        // A salon's country is what decides which founding pool it draws from, so this is
        // the moment it can take a seat. Idempotent: re-saving the address changes nothing.
        if (foundingOffer != null) foundingOffer.enrollIfEligible(businessId, c.code());
    }

    /**
     * Retrieves a business by ID.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getBusinessById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, owner_id, category, address, latitude, longitude, phone, website, description, status, currency, tax_rate, deposit_percent, cancellation_window_hours, late_cancellation_fee, cover_image_url, logo_url, brand_color, receipt_footer, online_booking_enabled, min_booking_notice_minutes, max_booking_days_ahead, accepted_payment_methods, created_at, public_code " +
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
                "SELECT id, name, owner_id, category, address, latitude, longitude, phone, website, description, status, currency, tax_rate, deposit_percent, cancellation_window_hours, late_cancellation_fee, cover_image_url, logo_url, brand_color, receipt_footer, online_booking_enabled, min_booking_notice_minutes, max_booking_days_ahead, accepted_payment_methods, created_at, public_code " +
                        "FROM businesses WHERE owner_id = ? ORDER BY created_at DESC", ownerId);
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> dto = new java.util.LinkedHashMap<>(toDto(r));
            dto.put("myRole", "OWNER");
            dto.put("isOwner", true);
            dto.put("myPermissions", List.of());
            out.add(dto);
        }
        // Salons this account works at as an invited team member, with the role the salon
        // gave them — the manager app opens these the same way, and limits by myRole.
        List<Map<String, Object>> team = jdbc.queryForList(
                "SELECT b.id, b.name, b.owner_id, b.category, b.address, b.latitude, b.longitude, b.phone, b.website, b.description, b.status, b.currency, b.tax_rate, b.deposit_percent, b.cancellation_window_hours, b.late_cancellation_fee, b.cover_image_url, b.logo_url, b.brand_color, b.receipt_footer, b.online_booking_enabled, b.min_booking_notice_minutes, b.max_booking_days_ahead, b.accepted_payment_methods, b.created_at, b.public_code, "
                        + "s.id AS my_staff_id, r.name AS my_role, r.is_owner AS my_is_owner, r.permissions AS my_permissions "
                        + "FROM staff s JOIN businesses b ON b.id = s.business_id "
                        + "LEFT JOIN business_roles r ON r.id = s.role_id "
                        + "WHERE s.user_id = ? AND s.is_active = TRUE AND b.owner_id <> ? ORDER BY b.created_at DESC",
                ownerId, ownerId);
        for (Map<String, Object> r : team) {
            // toDto copies every column; the raw role columns (one is a JDBC array, which
            // cannot be serialised) are turned into myRole / myPermissions below instead.
            Map<String, Object> base = new java.util.LinkedHashMap<>(r);
            base.keySet().removeIf(k -> k.startsWith("my_"));
            Map<String, Object> dto = new java.util.LinkedHashMap<>(toDto(base));
            boolean owner = Boolean.TRUE.equals(r.get("my_is_owner"));
            dto.put("myRole", r.get("my_role") == null ? "Staff" : r.get("my_role"));
            dto.put("isOwner", owner);
            List<Object> perms = new java.util.ArrayList<>();
            try {
                if (r.get("my_permissions") instanceof java.sql.Array a) perms.addAll(java.util.Arrays.asList((Object[]) a.getArray()));
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            dto.put("myPermissions", perms);
            dto.put("myStaffId", r.get("my_staff_id"));
            out.add(dto);
        }
        return out;
    }

    /**
     * Updates a business with the provided details.
     */
    @Transactional
    public Map<String, Object> updateBusiness(Long id, BusinessUpdateRequest req) {
        // Before anything is written: an unsupported country refuses the whole update.
        Optional<BusinessCountryResolver.Country> country =
                countries.resolve(req.country(), req.latitude(), req.longitude());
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
                        // Once a salon has a country its currency is that country's (set
                        // below and by the admin app); a hand-typed one no longer wins.
                        "currency=CASE WHEN country_code IS NULL THEN COALESCE(?,currency) ELSE currency END, "
                        + "tax_rate=COALESCE(?,tax_rate), " +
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

        country.ifPresent(c -> applyCountry(id, c));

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
        // V118: the public link is /salon/<slug>, not /salon/<id>.
        if (row.get("public_code") != null) {
            dto.put("slug", com.booksy.business.api.SalonSlugs.slug(
                    (String) row.get("name"), String.valueOf(row.get("public_code"))));
        }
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
