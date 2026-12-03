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
import com.booksy.platform.category.BusinessCategoryLinks;

@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessService {

    private final JdbcTemplate jdbc;
    private final BusinessCountryResolver countries;

    /** Founder rule 2026-12-02: new salons wait for booqi's approval. Optional so unit tests can leave it out. */
    private BusinessApprovalService approvals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setApprovals(@org.springframework.context.annotation.Lazy BusinessApprovalService approvals) {
        this.approvals = approvals;
    }

    /**
     * What this salon still needs before customers can book it, for the hub banner.
     * {@code missing} are required steps (same rules as admin Activation); {@code recommended}
     * are things that help but do not block (photos, platform verification).
     */
    public Map<String, Object> readiness(Long businessId) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT (SELECT l.category_slug FROM business_category_links l WHERE l.business_id = b.id "
                        + "   ORDER BY l.position LIMIT 1) AS category, "
                        + "b.online_booking_enabled, b.suspended_at, b.verification_status, "
                        + "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id AND s.is_active "
                        + "   AND COALESCE(s.is_visible, TRUE)) AS services, "
                        + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible) AS staff, "
                        + "(SELECT COUNT(*) FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled) AS hours, "
                        + "(SELECT COUNT(*) FROM business_photos p WHERE p.business_id = b.id) AS photos "
                        + "FROM businesses b WHERE b.id = ?", businessId);
        List<String> missing = new java.util.ArrayList<>(
                com.booksy.platform.readiness.SalonReadiness.missingRequired(
                        ((Number) row.get("services")).longValue(), ((Number) row.get("staff")).longValue(),
                        ((Number) row.get("hours")).longValue(),
                        Boolean.TRUE.equals(row.get("online_booking_enabled")), (String) row.get("category")));
        if (row.get("suspended_at") != null) missing.add("suspended");
        List<String> recommended = new java.util.ArrayList<>();
        if (((Number) row.get("photos")).longValue() == 0) recommended.add("photos");
        if (!"VERIFIED".equalsIgnoreCase(String.valueOf(row.get("verification_status")))) recommended.add("verification");
        Map<String, Object> out = new HashMap<>();
        out.put("bookable", missing.isEmpty());
        out.put("missing", missing);
        out.put("recommended", recommended);
        return out;
    }

    /**
     * The categories a request asks for, in order (first = primary). {@code categories} wins when
     * sent; otherwise the legacy single {@code category} (name or slug) is {@code [category]}.
     * Blank, unknown, inactive or more than 5 is a 400 with an Azerbaijani message.
     */
    List<BusinessCategoryLinks.Cat> resolveCategories(String legacy, List<String> categories) {
        if (categories != null) return BusinessCategoryLinks.resolve(jdbc, categories);
        if (legacy == null || legacy.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ən azı bir kateqoriya seçilməlidir");
        }
        return BusinessCategoryLinks.resolve(jdbc, List.of(legacy));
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
        // Founder decision 2026-11-15: a salon always has a category.
        List<BusinessCategoryLinks.Cat> cats = resolveCategories(req.category(), req.categories());
        String category = cats.get(0).name();

        String fullAddress = foldAddress(req.address(), req.city(), req.country());

        Optional<BusinessCountryResolver.Country> country =
                countries.resolve(req.country(), req.latitude(), req.longitude());

        // Use RETURNING id — PostgreSQL native, avoids KeyHolder issues
        Long businessId = jdbc.queryForObject(
                "INSERT INTO businesses (name, owner_id, category, address, city, latitude, longitude, phone, status, "
                        + "building_number, apartment_number, zip_code, country) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?) RETURNING id",
                Long.class,
                name, ownerId, category, fullAddress, req.latitude(), req.longitude(), req.phone(),
                req.buildingNumber(), req.apartmentNumber(), req.zipCode(),
                req.country() == null || req.country().isBlank() ? null : req.country().trim());

        BusinessCategoryLinks.replace(jdbc, businessId, cats);
        country.ifPresent(c -> applyCountry(businessId, c));
        if (approvals != null) approvals.applyInitialStatus(businessId, ownerId);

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
    }

    /**
     * Retrieves a business by ID.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getBusinessById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, owner_id, category, address, city, latitude, longitude, phone, website, description, status, currency, tax_rate, deposit_percent, cancellation_window_hours, late_cancellation_fee, cover_image_url, logo_url, brand_color, receipt_footer, health_safety, health_safety_note, online_booking_enabled, min_booking_notice_minutes, max_booking_days_ahead, accepted_payment_methods, created_at, public_code, public_id, timezone, google_review_url, staff_assignment_mode, allow_parallel_services, building_number, apartment_number, zip_code, country, approval_status, rejected_reason " +
                        "FROM businesses WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
        Map<String, Object> dto = toDto(rows.get(0));
        withCategories(List.of(dto));
        return dto;
    }

    /**
     * V442: adds {@code categories} (slugs, first = primary) next to the legacy {@code category}
     * (the primary's name) to each business map. One query for the whole list.
     */
    private void withCategories(List<Map<String, Object>> dtos) {
        List<Long> ids = dtos.stream().map(d -> d.get("id")).filter(java.util.Objects::nonNull)
                .map(v -> ((Number) v).longValue()).toList();
        Map<Long, List<String>> byId = BusinessCategoryLinks.slugsFor(jdbc, ids);
        for (Map<String, Object> d : dtos) {
            Object id = d.get("id");
            d.put("categories", id == null ? List.of() : byId.getOrDefault(((Number) id).longValue(), List.of()));
        }
    }

    /**
     * Lists all businesses for a given owner.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getBusinessesByOwner(Long ownerId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, owner_id, category, address, city, latitude, longitude, phone, website, description, status, currency, tax_rate, deposit_percent, cancellation_window_hours, late_cancellation_fee, cover_image_url, logo_url, brand_color, receipt_footer, health_safety, health_safety_note, online_booking_enabled, min_booking_notice_minutes, max_booking_days_ahead, accepted_payment_methods, created_at, public_code, public_id, timezone, google_review_url, staff_assignment_mode, allow_parallel_services, building_number, apartment_number, zip_code, country, approval_status, rejected_reason " +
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
                "SELECT b.id, b.name, b.owner_id, b.category, b.address, b.city, b.latitude, b.longitude, b.phone, b.website, b.description, b.status, b.currency, b.tax_rate, b.deposit_percent, b.cancellation_window_hours, b.late_cancellation_fee, b.cover_image_url, b.logo_url, b.brand_color, b.receipt_footer, b.health_safety, b.health_safety_note, b.online_booking_enabled, b.min_booking_notice_minutes, b.max_booking_days_ahead, b.accepted_payment_methods, b.created_at, b.public_code, b.public_id, b.timezone, b.google_review_url, b.staff_assignment_mode, b.allow_parallel_services, b.building_number, b.apartment_number, b.zip_code, b.country, "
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
            // PERMS-2026-12: the granular keys, plus the old coarse keys an app released before
            // them looks for (present when the role holds any key of that bundle).
            java.util.Set<String> granular = owner
                    ? com.booksy.platform.security.RolePresets.everything()
                    : com.booksy.platform.security.LegacyPermissions.expand(perms.stream().map(String::valueOf).toList());
            List<Object> mine = new java.util.ArrayList<>(granular);
            mine.addAll(com.booksy.platform.security.LegacyPermissions.legacyKeysFor(granular));
            dto.put("myPermissions", mine);
            dto.put("myStaffId", r.get("my_staff_id"));
            out.add(dto);
        }
        withCategories(out);
        return out;
    }

    /**
     * Updates a business with the provided details.
     */
    @Transactional
    /**
     * SEC-23: the website is shown as a link on the public salon page and in emails. Only
     * http(s) — "javascript:", "data:" and friends are refused; a bare "salon.az" gets https://.
     * Null = unchanged, "" = cleared.
     */
    static String safeWebsite(String w) {
        if (w == null || w.isBlank()) return w;
        String t = w.trim();
        if (t.matches("(?i)^https?://[^\\s<>\"']+$")) return t;
        if (t.matches("(?i)^[a-z][a-z0-9+.-]*:.*")) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "The website must start with http:// or https://");
        }
        if (t.matches("^[^\\s<>\"'/:][^\\s<>\"']*$")) return "https://" + t;
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "That website address is not valid");
    }

    /**
     * SEC-23/SEC-25: cover and logo must be one of our uploads — no external links (the web
     * optimiser only serves our uploads). Null = unchanged, "" = cleared.
     */
    static String safeImageUrl(String u) {
        return com.booksy.platform.storage.ImageStorage.requireUploadUrl(u);
    }

    public Map<String, Object> updateBusiness(Long id, BusinessUpdateRequest req) {
        // UI2-HUBA-013: a salon must keep at least one payment method for the till
        if (req.acceptedPaymentMethods() != null
                && req.acceptedPaymentMethods().replace(",", "").isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At least one payment method is required");
        }
        // Categories, when sent, must be real ones (blank would silently keep the old value
        // through COALESCE, so it is refused instead). Absent = unchanged. `categories` wins;
        // the legacy single `category` means [category], except that an old hub echoing the
        // current primary back leaves the salon's other categories alone.
        String category = null;
        List<BusinessCategoryLinks.Cat> cats = null;
        if (req.categories() != null) {
            cats = BusinessCategoryLinks.resolve(jdbc, req.categories());
            category = cats.get(0).name();
        } else if (req.category() != null) {
            List<String> current = jdbc.queryForList("SELECT category FROM businesses WHERE id = ?", String.class, id);
            // A salon that already carries a legacy value keeps it when the form echoes it back.
            boolean unchanged = !current.isEmpty() && current.get(0) != null
                    && current.get(0).equalsIgnoreCase(req.category().trim());
            if (unchanged) {
                category = current.get(0);
            } else {
                cats = resolveCategories(req.category(), null);
                category = cats.get(0).name();
            }
        }
        // Before anything is written: an unsupported country refuses the whole update.
        Optional<BusinessCountryResolver.Country> country =
                countries.resolve(req.country(), req.latitude(), req.longitude());
        // #6 (salon-hub): fold city/country into the single address column, same as
        // createBusiness() — only when an address is actually present in this request,
        // so a bare city/country with no address can't clobber a previously-set address
        // with just ", City, Country".
        String fullAddress = foldAddress(req.address(), req.city(), req.country());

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
                        "accepted_payment_methods=COALESCE(?,accepted_payment_methods), " +
                        "staff_assignment_mode=COALESCE(?,staff_assignment_mode), " +
                        "allow_parallel_services=COALESCE(?,allow_parallel_services), " +
                        "health_safety=NULLIF(COALESCE(?,health_safety),''), " +
                        "health_safety_note=NULLIF(COALESCE(?,health_safety_note),''), " +
                        // null = field absent (untouched); '' = clear; otherwise the trimmed value.
                        "building_number=NULLIF(COALESCE(?,building_number),''), " +
                        "apartment_number=NULLIF(COALESCE(?,apartment_number),''), " +
                        "zip_code=NULLIF(COALESCE(?,zip_code),''), " +
                        "country=NULLIF(COALESCE(?,country),'') WHERE id=?",
                req.name(), category, fullAddress,
                req.phone(), safeWebsite(req.website()), req.description(),
                req.latitude(), req.longitude(),
                req.depositPercent(), req.cancellationWindowHours(), req.lateCancellationFee(),
                safeImageUrl(req.coverImageUrl()), req.currency(), req.taxRate(),
                safeImageUrl(req.logoUrl()), req.brandColor(), req.receiptFooter(),
                req.onlineBookingEnabled(), req.minBookingNoticeMinutes(),
                req.maxBookingDaysAhead(), req.acceptedPaymentMethods(),
                req.staffAssignmentMode(), req.allowParallelServices(),
                HealthSafety.normalize(req.healthSafety()), req.healthSafetyNote(),
                req.buildingNumber(), req.apartmentNumber(), req.zipCode(), req.country(), id);

        country.ifPresent(c -> applyCountry(id, c));
        if (cats != null) BusinessCategoryLinks.replace(jdbc, id, cats);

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
                        + "longitude, phone, status, approval_status) "
                        + "SELECT ?, owner_id, 'BRANCH', id, ?, ?, ?, ?, 'ACTIVE', approval_status FROM businesses WHERE id = ? "
                        + "RETURNING id",
                Long.class,
                name, req.address(), req.latitude(), req.longitude(), req.phone(), businessId);

        if (branchId == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create branch");
        }

        // A branch shows under the same categories as its parent.
        jdbc.update("INSERT INTO business_category_links (business_id, category_slug, position) "
                + "SELECT ?, category_slug, position FROM business_category_links WHERE business_id = ?",
                branchId, businessId);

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
        // Founder rule 2026-12-02: the apps show the "under review" screen from this.
        dto.put("approvalStatus", row.get("approval_status"));
        dto.put("approvalRejectedReason", "REJECTED".equals(row.get("approval_status")) ? row.get("rejected_reason") : null);
        dto.remove("rejected_reason");
        // V118: the public link is /salon/<slug>, not /salon/<id>.
        if (row.get("public_code") != null) {
            dto.put("slug", com.booksy.business.api.SalonSlugs.slug(
                    (String) row.get("name"), String.valueOf(row.get("public_code"))));
        }
        // business.getbooqi.tech: the panel's URL segment is <slug>_<publicId>, never the id.
        if (row.get("public_id") instanceof java.util.UUID publicId) {
            dto.put("publicId", publicId);
            dto.put("panelKey", com.booksy.business.api.SalonSlugs.panelKey((String) row.get("name"), publicId));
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
        dto.put("healthSafety", HealthSafety.parse((String) row.get("health_safety")));
        dto.put("healthSafetyNote", row.get("health_safety_note"));
        dto.put("onlineBookingEnabled", row.get("online_booking_enabled"));
        dto.put("minBookingNoticeMinutes", row.get("min_booking_notice_minutes"));
        dto.put("googleReviewUrl", row.get("google_review_url"));
        dto.put("maxBookingDaysAhead", row.get("max_booking_days_ahead"));
        dto.put("acceptedPaymentMethods", row.get("accepted_payment_methods"));
        dto.put("staffAssignmentMode", row.get("staff_assignment_mode"));
        dto.put("allowParallelServices", row.get("allow_parallel_services"));
        dto.put("buildingNumber", row.get("building_number"));
        dto.put("apartmentNumber", row.get("apartment_number"));
        dto.put("zipCode", row.get("zip_code"));
        dto.put("country", row.get("country"));
        // The address column holds "street, city, country" (customer pages show it whole). The owner's form
        // edits the parts, so it gets the city and the bare street back as well.
        dto.put("city", row.get("city"));
        dto.put("streetAddress", streetOf((String) row.get("address"), (String) row.get("city"), (String) row.get("country")));
        return dto;
    }

    /** Country words the address may end with (same list as the booqi_city_of SQL function). */
    private static final java.util.Set<String> COUNTRY_WORDS = java.util.Set.of(
            "azerbaijan", "azərbaycan", "azerbaycan", "азербайджан", "poland", "polska", "польша", "polşa");

    private static java.util.List<String> parts(String text) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null) return out;
        for (String p : text.split(",")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    /**
     * The street part of an address: trailing parts that are the city, the country or a known country word
     * are dropped, so a form that sends back "street, city, country" does not grow on every save.
     */
    static String streetOf(String address, String city, String country) {
        java.util.List<String> a = parts(address);
        while (a.size() > 1) {
            String last = a.get(a.size() - 1);
            boolean tail = (city != null && last.equalsIgnoreCase(city.trim()))
                    || (country != null && last.equalsIgnoreCase(country.trim()))
                    || COUNTRY_WORDS.contains(last.toLowerCase(java.util.Locale.ROOT));
            if (!tail) break;
            a.remove(a.size() - 1);
        }
        return a.isEmpty() ? null : String.join(", ", a);
    }

    /** "street, city, country" with no empty and no repeated parts; null when no address was sent. */
    static String foldAddress(String address, String city, String country) {
        if (address == null) return null;
        if (city == null || city.isBlank()) return address;
        java.util.List<String> a = parts(streetOf(address, city, country));
        a.add(city.trim());
        if (country != null && !country.isBlank()) a.add(country.trim());
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String p : a) {
            if (out.isEmpty() || !out.get(out.size() - 1).equalsIgnoreCase(p)) out.add(p);
        }
        return String.join(", ", out);
    }

    /**
     * FG-W4-13: the salon's Google review link, offered to a customer who rates 4 or 5 stars. It is
     * optional and nothing is given for posting a review. A blank value clears it.
     */
    public Map<String, Object> updateGoogleReviewUrl(long id, String url) {
        String value = url == null ? "" : url.trim();
        if (value.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The review link is too long");
        }
        if (!value.isEmpty() && !value.matches("(?i)^https://[^\\s<>\"']+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The review link must start with https://");
        }
        jdbc.update("UPDATE businesses SET google_review_url = NULLIF(?, '') WHERE id = ?", value, id);
        return Map.of("googleReviewUrl", value);
    }
}
