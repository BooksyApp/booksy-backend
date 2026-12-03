package com.booksy.business.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.business.dto.PublicServiceDto;
import com.booksy.business.dto.PublicStaffDto;
import com.booksy.business.dto.PublicStudioDetailDto;
import com.booksy.business.dto.PublicStudioDto;
import com.booksy.business.dto.ReviewDto;

/**
 * #72: the SQL + response assembly behind {@link com.booksy.business.controller.PublicStudioController}.
 * All queries stay outside the RowMappers so they never run inside a ResultSet loop.
 */
@Slf4j
@Service
public class PublicStudioService {

    /** "Bu ay N rezerv": real bookings only, so cancelled and no-show ones do not count. */
    static final String BOOKED_30D_SQL = "(SELECT COUNT(*) FROM appointments a WHERE a.service_id = s.id AND a.business_id = s.business_id "
            + "AND a.appointment_date >= CURRENT_DATE - 30 AND a.status NOT IN ('CANCELLED', 'NO_SHOW'))";


    private final JdbcTemplate jdbcTemplate;

    /** ilk100_home off = no İlk 100 badge and no home rail (the admin's switch, read at request time). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;
    private final ReviewService reviewService;
    private final com.booksy.growth.api.PromotionApi promotions;   // #128

    public PublicStudioService(JdbcTemplate jdbcTemplate, ReviewService reviewService,
                               com.booksy.growth.api.PromotionApi promotions) {
        this.jdbcTemplate = jdbcTemplate;
        this.reviewService = reviewService;
        this.promotions = promotions;
    }

    // UX-13 / UX-19: free-slot questions, answered by the booking module. Setter-injected
    // like the slugs so the hand-built unit tests need not supply it.
    private com.booksy.booking.api.SlotAvailabilityApi slots;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSlots(com.booksy.booking.api.SlotAvailabilityApi slots) {
        this.slots = slots;
    }

    /** UX-19: how far ahead "next free" looks. */
    static final int NEXT_FREE_DAYS = 14;
    /** UX-13: the most salons the date filter will probe — it runs the slot calculation. */
    static final int DATE_FILTER_MAX_SALONS = 60;

    // Setter-injected so the unit tests that build this by hand need not supply it.
    private com.booksy.business.api.SalonSlugs salonSlugs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSalonSlugs(com.booksy.business.api.SalonSlugs salonSlugs) {
        this.salonSlugs = salonSlugs;
    }

    /** FG-W3-08: the salon's ticked health and safety practices (known codes only). */
    private List<String> healthSafetyOf(long studioId) {
        return HealthSafety.parse(jdbcTemplate.queryForList("SELECT health_safety FROM businesses WHERE id = ?", String.class, studioId)
                .stream().filter(c -> c != null).findFirst().orElse(null));
    }

    private String healthSafetyNoteOf(long studioId) {
        return jdbcTemplate.queryForList("SELECT health_safety_note FROM businesses WHERE id = ?", String.class, studioId)
                .stream().filter(c -> c != null && !c.isBlank()).findFirst().orElse(null);
    }

    private Map<Long, String> logosOf(java.util.Collection<Long> ids) {
        Map<Long, String> out = new java.util.HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        if (com.booksy.platform.features.FeatureGate.off(features, "ilk100_home", null)) return out;
        Long[] arr = ids.toArray(new Long[0]);
        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement(
                    "SELECT id, NULLIF(logo_url, '') FROM businesses WHERE id = ANY(?) AND logo_url IS NOT NULL");
            ps.setArray(1, con.createArrayOf("bigint", arr));
            return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            if (rs.getString(2) != null) out.put(rs.getLong(1), rs.getString(2));
        });
        return out;
    }

    private Map<Long, String> slugsOf(java.util.Collection<Long> ids) {
        return salonSlugs == null ? Map.of() : salonSlugs.slugsFor(ids);
    }

    // FG-W2-29: the specialists' "Works" galleries, owned by the staff module.
    private com.booksy.staff.api.StaffPortfolioApi portfolios;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPortfolios(com.booksy.staff.api.StaffPortfolioApi portfolios) {
        this.portfolios = portfolios;
    }

    /** A salon whose public page opens: it exists and is not suspended (same rule as findStudio). */
    private boolean isOpenStudio(long studioId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM businesses WHERE id = ? AND suspended_at IS NULL AND approval_status = 'APPROVED'", Integer.class, studioId);
        return n != null && n > 0;
    }

    /** FG-W2-29: every active specialist's portfolio photos; empty when the salon page does not open. */
    public Optional<List<com.booksy.staff.api.PortfolioPhoto>> portfolio(long studioId) {
        if (!isOpenStudio(studioId)) return Optional.empty();
        return Optional.of(portfolios == null ? List.of() : portfolios.publicPortfolio(studioId));
    }

    /** One specialist's portfolio; empty when the salon is gone or the person is not its active staff. */
    public Optional<List<com.booksy.staff.api.PortfolioPhoto>> staffPortfolio(long studioId, long staffId) {
        if (portfolios == null || !isOpenStudio(studioId) || !portfolios.isActiveStaffOf(studioId, staffId)) {
            return Optional.empty();
        }
        return Optional.of(portfolios.publicPortfolio(studioId, staffId));
    }

    // Optional so the unit tests that build this by hand need not; always present in the app.
    private com.booksy.platform.payments.StripeGate stripeGate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStripeGate(com.booksy.platform.payments.StripeGate stripeGate) {
        this.stripeGate = stripeGate;
    }

    /**
     * With no payment provider the deposit is recorded but never taken (createDepositCheckout
     * returns early), so telling a customer "this salon asks for a 30% deposit, your booking
     * is held until it is paid" was untrue. Not advertised when it cannot be collected.
     */
    private java.math.BigDecimal advertisedDeposit(java.math.BigDecimal percent) {
        return stripeGate != null && !stripeGate.isStripeEnabled() ? null : percent;
    }

    // -------------------------------------------------------------------------
    // List — batch-fetch services and staff to avoid N+1 queries.
    // For N businesses this used to fire 1 + N + N queries; now it fires 3.
    // -------------------------------------------------------------------------
    public List<PublicStudioDto> listStudios(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit) {
        return listStudios(query, minLat, maxLat, minLng, maxLng, limit, false);
    }

    /**
     * @param openNow keep only salons whose published hours cover this moment
     *
     * The one filter a booking app is expected to have, and the one it could not offer:
     * the customer app has no way to ask "who is open right now" without fetching the
     * hours of every result one at a time. The hours have always been here, next to the
     * businesses being filtered.
     */
    public List<PublicStudioDto> listStudios(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit,
            boolean openNow) {
        return listStudios(query, minLat, maxLat, minLng, maxLng, limit, openNow, null);
    }

    /** @param q optional service search text; each salon gets {@code matchedService} for it */
    public List<PublicStudioDto> listStudios(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit,
            boolean openNow, String q) {
        return listStudios(query, minLat, maxLat, minLng, maxLng, limit, openNow, q, null, null, null);
    }

    /**
     * UX-13: with {@code date}, keep only salons that have a free slot that day (any visible
     * service, any staff) starting in [{@code from}, {@code to}). Applied to the salons that
     * already passed every other filter, using the booking module's own slot calculation.
     */
    public List<PublicStudioDto> listStudios(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit,
            boolean openNow, String q, java.time.LocalDate date, java.time.LocalTime from,
            java.time.LocalTime to) {
        return listStudios(query, minLat, maxLat, minLng, maxLng, limit, openNow, q, date, from, to, null);
    }

    /**
     * @param country optional ISO 3166-1 alpha-2 market; keeps only salons whose
     *                {@code country_code} is that country (additive: null = every active country)
     */
    public List<PublicStudioDto> listStudios(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit,
            boolean openNow, String q, java.time.LocalDate date, java.time.LocalTime from,
            java.time.LocalTime to, String country) {
        return listStudios(query, minLat, maxLat, minLng, maxLng, limit, openNow, q, date, from, to, country, null);
    }

    /** @param city optional city (search panel "HARADA"): businesses.city, case-insensitive */
    public List<PublicStudioDto> listStudios(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit,
            boolean openNow, String q, java.time.LocalDate date, java.time.LocalTime from,
            java.time.LocalTime to, String country, String city) {
        List<PublicStudioDto> all = listStudiosUnfiltered(
                query, minLat, maxLat, minLng, maxLng, limit, openNow, q, country, city);
        if (date == null || slots == null || all.isEmpty()) return all;
        return filterByFreeSlot(all, date, from, to);
    }

    List<PublicStudioDto> filterByFreeSlot(List<PublicStudioDto> studios, java.time.LocalDate date,
                                           java.time.LocalTime from, java.time.LocalTime to) {
        List<PublicStudioDto> out = new ArrayList<>();
        int probed = 0;
        for (PublicStudioDto s : studios) {
            if (probed++ >= DATE_FILTER_MAX_SALONS) break;
            List<Long> serviceIds = jdbcTemplate.queryForList(
                    "SELECT id FROM services WHERE business_id = ? AND COALESCE(is_active, true) = true "
                            + "AND COALESCE(is_visible, true) = true ORDER BY id LIMIT 8",
                    Long.class, s.id());
            if (slots.hasFreeSlot(s.id(), serviceIds, date, from, to)) out.add(s);
        }
        return out;
    }

    /**
     * The one definition of "a salon a customer may see" (alias {@code b}): active, not suspended,
     * not a test salon, in a switched-on country, with at least one visible service and one active
     * staff member. The directory, the search panel's suggestions and its city list all use it,
     * so nothing can be suggested that the directory would then hide.
     */
    public static final String LISTED_SALON = "b.status = 'ACTIVE'"
            + " AND b.suspended_at IS NULL AND b.approval_status = 'APPROVED'"
            // Test salons (QA, seed) are for the team, not for customers.
            + " AND NOT b.is_test"
            + " AND b.name NOT LIKE 'QA %'"
            + " AND (b.country_code IS NULL OR EXISTS ("
            + "   SELECT 1 FROM supported_countries c"
            + "   WHERE c.code = b.country_code AND c.active = true))"
            + " AND EXISTS (SELECT 1 FROM services s WHERE s.business_id = b.id"
            + "             AND COALESCE(s.is_active, TRUE) AND COALESCE(s.is_visible, TRUE))"
            + " AND EXISTS (SELECT 1 FROM staff st WHERE st.business_id = b.id"
            + "             AND COALESCE(st.is_active, TRUE) AND COALESCE(st.visible, TRUE))";

    private List<PublicStudioDto> listStudiosUnfiltered(
            String query, Double minLat, Double maxLat, Double minLng, Double maxLng, Integer limit,
            boolean openNow, String q, String country, String city) {

        // #495: the only gate used to be "a business row exists", so a business appeared
        // in the customer app the instant it registered — before it had a single service
        // or staff member. 7 of the 9 live listings were abandoned QA signups and none of
        // the 9 could actually be booked. A salon that cannot take a booking does not
        // belong in a booking app, and this also stops every half-finished signup from
        // permanently polluting the directory, which is what made cleanup pointless.
        StringBuilder sql = new StringBuilder(
                "SELECT id, name, address, latitude, longitude, status, cover_image_url, created_at, category,"
                + " online_booking_enabled, verification_status, featured_until, currency FROM businesses b"
                // A salon the platform has suspended, or one in a country that has been
                // switched off, is not listed and cannot be booked. Both are decisions the
                // back office makes and the apps have to honour, or a customer books into
                // a salon nobody is watching.
                + " WHERE " + LISTED_SALON);
        List<Object> args = new ArrayList<>();

        // The visitor's market. A salon with no country set yet has no market to belong to,
        // so it only shows when no country was asked for.
        if (country != null && country.trim().matches("(?i)[a-z]{2}")) {
            sql.append(" AND b.country_code = ?");
            args.add(country.trim().toUpperCase());
        }
        if (city != null && !city.isBlank()) {
            // "Baku" and "Bakı" are the same city: fold the Azerbaijani letters on both sides.
            sql.append(" AND translate(lower(b.city), 'ıəöüşçğ', 'ieouscg') = translate(lower(?), 'ıəöüşçğ', 'ieouscg')");
            args.add(city.trim());
        }

        if (query != null && !query.isBlank()) {
            String likeValue = "%" + query.trim().toLowerCase() + "%";
            // The customer app sends a category name when someone taps a tile on Home.
            //
            // A category is stored as free text, so the same trade sits in the table as
            // "Hair salon", "hair-salon" and "Hair Salon" depending on which signup wrote
            // it. A LIKE against the tile's label matched only one of those spellings, so
            // tapping a category on Home found nothing. Comparing both sides with the
            // punctuation and case stripped matches all three.
            //
            // Services too: a customer tapping "Massage" wants somewhere that does one,
            // which is not the same as a salon that calls itself a massage salon.
            sql.append(" AND (LOWER(b.name) LIKE ? OR LOWER(COALESCE(b.address, '')) LIKE ?"
                    + " OR LOWER(COALESCE(b.category, '')) LIKE ?"
                    + " OR regexp_replace(LOWER(COALESCE(b.category, '')), '[^a-z0-9]', '', 'g')"
                    + "    = regexp_replace(LOWER(?), '[^a-z0-9]', '', 'g')"
                    // V442: a salon with several categories is found under any of them. The
                    // slug is compared as-is (the (business_id, slug) key and the slug index
                    // serve it); the name only through the small catalog table.
                    + " OR EXISTS (SELECT 1 FROM business_category_links l"
                    + "            JOIN business_categories bc ON bc.slug = l.category_slug"
                    + "            WHERE l.business_id = b.id AND (l.category_slug = ?"
                    + "              OR regexp_replace(LOWER(bc.name), '[^a-z0-9]', '', 'g')"
                    + "                 = regexp_replace(LOWER(?), '[^a-z0-9]', '', 'g')))"
                    + " OR EXISTS (SELECT 1 FROM services s WHERE s.business_id = b.id"
                    + "            AND COALESCE(s.is_active, true) AND LOWER(s.name) LIKE ?))");
            args.add(likeValue);
            args.add(likeValue);
            args.add(likeValue);
            args.add(query.trim());
            args.add(query.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", ""));
            args.add(query.trim());
            args.add(likeValue);
        }
        if (openNow) {
            // The salon's own clock, from its published week. A day with no row, or one
            // switched off, is closed — an absent row is not an invitation.
            //
            // A closing time before the opening time is a shift that runs past midnight,
            // which is how a late salon records Friday night; both halves of it count.
            // UI2-WEBA-004: "today" and "now" are the market's (Asia/Baku), not the database
            // server's, and a closure day (business_hours_exceptions) beats the weekly row; an
            // exception with custom hours replaces them for that day.
            java.time.ZonedDateTime nowBaku = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Baku"));
            java.time.LocalDate todayBaku = nowBaku.toLocalDate();
            java.time.LocalTime timeBaku = nowBaku.toLocalTime();
            String dayName = todayBaku.getDayOfWeek().name();
            sql.append(" AND (CASE"
                    + " WHEN EXISTS (SELECT 1 FROM business_hours_exceptions x WHERE x.business_id = b.id"
                    + "   AND ?::date BETWEEN x.start_date AND x.end_date AND x.is_closed) THEN FALSE"
                    + " WHEN EXISTS (SELECT 1 FROM business_hours_exceptions x WHERE x.business_id = b.id"
                    + "   AND ?::date BETWEEN x.start_date AND x.end_date AND NOT x.is_closed"
                    + "   AND x.open_time IS NOT NULL AND x.close_time IS NOT NULL)"
                    + "   THEN EXISTS (SELECT 1 FROM business_hours_exceptions x WHERE x.business_id = b.id"
                    + "     AND ?::date BETWEEN x.start_date AND x.end_date AND NOT x.is_closed"
                    + "     AND ?::time BETWEEN x.open_time AND x.close_time)"
                    + " ELSE EXISTS (SELECT 1 FROM business_hours h"
                    + "   WHERE h.business_id = b.id"
                    + "     AND COALESCE(h.is_enabled, TRUE)"
                    + "     AND h.start_time IS NOT NULL AND h.end_time IS NOT NULL"
                    + "     AND UPPER(TRIM(h.day_of_week)) = ?"
                    + "     AND ((h.start_time <= h.end_time"
                    + "           AND ?::time BETWEEN h.start_time AND h.end_time)"
                    + "          OR (h.start_time > h.end_time"
                    + "              AND (?::time >= h.start_time OR ?::time <= h.end_time)))) END)");
            args.add(todayBaku.toString());
            args.add(todayBaku.toString());
            args.add(todayBaku.toString());
            args.add(timeBaku.toString());
            args.add(dayName);
            args.add(timeBaku.toString());
            args.add(timeBaku.toString());
            args.add(timeBaku.toString());
        }
        if (minLat != null) {
            sql.append(" AND b.latitude >= ?");
            args.add(minLat);
        }
        if (maxLat != null) {
            sql.append(" AND b.latitude <= ?");
            args.add(maxLat);
        }
        if (minLng != null) {
            sql.append(" AND b.longitude >= ?");
            args.add(minLng);
        }
        if (maxLng != null) {
            sql.append(" AND b.longitude <= ?");
            args.add(maxLng);
        }

        // #128: no longer "featured first" in SQL. Sorting every promoted salon to the top
        // is unbounded — sell ten and the first ten results are all adverts — and it is
        // stable, so the same salon takes the top place on every request while the others
        // pay for a placement they never get. Ordered plainly here; the promoted ones are
        // lifted, capped and rotated below.
        sql.append(" ORDER BY b.id DESC");
        int safeLimit = (limit != null && limit > 0 && limit <= 200) ? limit : 100;
        sql.append(" LIMIT ?");
        args.add(safeLimit);

        // Step 1: Fetch businesses (fields only — no nested queries).
        List<StudioRow> rows = jdbcTemplate.query(sql.toString(), this::mapStudioRow, args.toArray());

        if (rows.isEmpty()) {
            return List.of();
        }

        java.util.Set<Long> liftedIds = new java.util.HashSet<>();
        rows = liftPromoted(rows, liftedIds);
        // ADS-01: nothing is counted here. Each lifted promoted slot gets a signed token; the web reports
        // a viewable impression or a click with it.
        java.util.Map<Long, Integer> promoPositions = new java.util.LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            if (liftedIds.contains(rows.get(i).id())) promoPositions.put(rows.get(i).id(), i + 1);
        }
        final java.util.Map<Long, String> promoTokens = promoPositions.isEmpty() ? java.util.Map.of()
                : promotions.issueTokens(promoPositions,
                        (q != null && !q.isBlank()) || (query != null && !query.isBlank()) ? "search" : "list");

        // Step 2: Collect IDs for batch fetch.
        // IDs originate from our own DB query result, not from user input,
        // so building the IN clause via string interpolation is safe here.
        String inClause = rows.stream()
                .map(r -> String.valueOf(r.id()))
                .collect(Collectors.joining(","));

        // Step 3: Batch fetch all active services for these businesses (1 query).
        List<Map<String, Object>> allServices = jdbcTemplate.queryForList(
                "SELECT s.id, s.business_id, s.name, s.duration, s.price, "
                        // Only offers that are running today, so a January sale stops
                        // advertising itself in March without anybody remembering to
                        // switch it off.
                        + "CASE WHEN s.discount_percent IS NOT NULL "
                        + "      AND (s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE) "
                        + "      AND (s.discount_ends_on   IS NULL OR s.discount_ends_on   >= CURRENT_DATE) "
                        + "     THEN s.discount_percent END AS active_discount, "
                        + "s.discount_ends_on "
                        + "FROM services s "
                        + "WHERE s.business_id IN (" + inClause + ") "
                        + "  AND COALESCE(s.is_active, true) = true "
                        + "  AND COALESCE(s.is_visible, true) = true");

        // Step 4: Batch fetch all active staff for these businesses (1 query).
        List<Map<String, Object>> allStaff = jdbcTemplate.queryForList(
                "SELECT id, business_id "
                        + "FROM staff "
                        + "WHERE business_id IN (" + inClause + ") "
                        + "  AND COALESCE(is_active, true) = true AND COALESCE(visible, true) = true");

        // Ratings and recent booking counts, batched the same way — the app was inventing
        // both because nothing here supplied them.
        Map<Long, Map<String, Object>> ratingByBusiness = indexByBusiness(safeQuery(
                "SELECT business_id, AVG(rating) AS avg_rating, COUNT(*) AS n FROM reviews "
                + "WHERE business_id IN (" + inClause + ") AND rating IS NOT NULL AND hidden = false "
                + "GROUP BY business_id"));
        // m in the Bayesian score: the mean of the per-salon averages across all reviewed salons.
        List<Map<String, Object>> meanRows = safeQuery(
                "SELECT AVG(a) AS mean FROM (SELECT AVG(rating) AS a FROM reviews "
                + "WHERE rating IS NOT NULL AND hidden = false GROUP BY business_id) t");
        double globalMean = !meanRows.isEmpty() && meanRows.get(0).get("mean") instanceof Number mn
                ? mn.doubleValue() : 0d;
        Map<Long, Map<String, Object>> bookingsByBusiness = indexByBusiness(safeQuery(
                "SELECT business_id, COUNT(*) AS n FROM appointments "
                + "WHERE business_id IN (" + inClause + ") AND appointment_date >= CURRENT_DATE - 30 "
                + "AND status NOT IN ('CANCELLED') GROUP BY business_id"));

        log.debug("Fetched {} businesses with {} services and {} staff in 3 queries",
                rows.size(), allServices.size(), allStaff.size());

        // Step 5: Group by businessId for O(1) lookup.
        Map<Long, List<Map<String, Object>>> servicesByBusiness = allServices.stream()
                .collect(Collectors.groupingBy(r -> ((Number) r.get("business_id")).longValue()));

        Map<Long, List<Map<String, Object>>> staffByBusiness = allStaff.stream()
                .collect(Collectors.groupingBy(r -> ((Number) r.get("business_id")).longValue()));

        // Step 6: Enrich each studio row into the final DTO.
        Map<Long, String> slugById = slugsOf(rows.stream().map(StudioRow::id).toList());
        Map<Long, List<String>> categoriesById = com.booksy.platform.category.BusinessCategoryLinks.slugsFor(
                jdbcTemplate, rows.stream().map(StudioRow::id).toList());
        Map<Long, String> logoById = logosOf(rows.stream().map(StudioRow::id).toList());
        Map<Long, String> zoneById = zonesOf(rows.stream().map(StudioRow::id).toList());
        java.util.Set<Long> ilk100Live = ilk100LiveOf(rows.stream().map(StudioRow::id).toList());
        Map<Long, SalonCardExtras.Extras> extrasById = SalonCardExtras.load(jdbcTemplate,
                rows.stream().map(StudioRow::id).toList(), allServices,
                java.time.ZonedDateTime.now(SalonCardExtras.MARKET));
        return rows.stream().map(row -> {
            SalonCardExtras.Extras extra = extrasById.getOrDefault(row.id(), SalonCardExtras.Extras.empty());
            List<Map<String, Object>> bizServices = servicesByBusiness.getOrDefault(row.id(), List.of());
            boolean hasTeam = !staffByBusiness.getOrDefault(row.id(), List.of()).isEmpty();
            boolean hasReviews = reviewService.hasReviews(row.id());
            // The best offer on the menu, which is what the badge should say — a salon
            // with 10% off one service and 40% off another is advertising the 40%.
            // The offer the badge is about, so the end date sent with it is that offer's
            // own — not the earliest or the latest on the menu.
            Map<String, Object> bestRow = bizServices.stream()
                    .filter(s -> s.get("active_discount") != null)
                    .max(java.util.Comparator.comparingDouble(
                            s -> ((Number) s.get("active_discount")).doubleValue()))
                    .orElse(null);
            Double bestDiscount = bestRow == null
                    ? null : ((Number) bestRow.get("active_discount")).doubleValue();
            java.time.LocalDate bestEndsOn = null;
            if (bestRow != null && bestRow.get("discount_ends_on") instanceof java.sql.Date ends) {
                bestEndsOn = ends.toLocalDate();
            }

            // "from" has to be the discounted price, or a card advertises 20% off and
            // then shows the price without it.
            double minPrice = bizServices.stream()
                    .mapToDouble(s -> {
                        Number p = (Number) s.get("price");
                        if (p == null) return 0d;
                        Number off = (Number) s.get("active_discount");
                        return off == null
                                ? p.doubleValue()
                                : Math.round(p.doubleValue() * (100 - off.doubleValue()) / 100);
                    })
                    .filter(p -> p > 0)
                    .min()
                    .orElse(0d);

            return new PublicStudioDto(
                    row.id(),
                    row.name(),
                    row.address(),
                    row.latitude(),
                    row.longitude(),
                    minPrice == 0d ? null : minPrice,
                    hasTeam,
                    hasReviews,
                    row.coverImageUrl(),
                    avgOf(ratingByBusiness.get(row.id())),
                    countOf(ratingByBusiness.get(row.id())),
                    row.createdAt(),
                    countOf(bookingsByBusiness.get(row.id())),
                    row.category(),
                    !Boolean.FALSE.equals(row.onlineBookingEnabled()),
                    "VERIFIED".equalsIgnoreCase(row.verificationStatus()),
                    // Featuring is time-boxed, so an expired promotion stops promoting
                    // without anybody having to remember to switch it off.
                    row.featuredUntil() != null && row.featuredUntil().toInstant().isAfter(java.time.Instant.now()),
                    bestDiscount,
                    bestEndsOn,
                    row.currency(),
                    slugById.get(row.id()),
                    logoById.get(row.id()),
                    bayesianScore(ratingByBusiness.get(row.id()), globalMean),
                    bestMatch(bizServices, q),
                    CityLocator.cityOf(row.latitude(), row.longitude()),
                    zoneById.get(row.id()),
                    ilk100Live.contains(row.id()) ? "live" : null,
                    promoTokens.get(row.id()),
                    extra.openNow(), extra.opensAt(), extra.opensOn(), extra.nextOpenAt(), extra.closesAt(),
                    extra.topServices(), extra.photos(), extra.weeklyBookings(),
                    categoriesById.getOrDefault(row.id(), List.of()));
        }).toList();
    }

    // -------------------------------------------------------------------------
    // Single-studio detail. Runs the main query first, then fetches services and
    // staff separately — keeping queries outside the ResultSet iteration loop.
    // Returns empty when there is no such business (the controller maps that to 404).
    // -------------------------------------------------------------------------
    public Optional<PublicStudioDetailDto> findStudio(long studioId) {
        return findStudio(studioId, true);
    }

    /**
     * {@code withNextFree=false} skips the per-master "next free" scan — the expensive part of
     * this answer (~0.5 s on a busy salon when its cache is cold). The salon page asks that
     * way first, to know at once whether the salon exists (404) and to paint, then streams in
     * the full answer.
     */
    public Optional<PublicStudioDetailDto> findStudio(long studioId, boolean withNextFree) {
        return findStudio(studioId, withNextFree, java.util.Set.of());
    }

    /** Same, without the reviews of authors this customer chose to hide (Guideline 1.2). */
    public Optional<PublicStudioDetailDto> findStudio(long studioId, boolean withNextFree, java.util.Set<Long> hiddenAuthors) {
        String sql =
                "SELECT b.id, b.name, b.address, b.latitude, b.longitude, b.description, b.phone, "
                        + "b.website, b.category, "
                        + "b.deposit_percent, b.cancellation_window_hours, b.late_cancellation_fee, "
                        + "b.cover_image_url, "
                        + "b.online_booking_enabled, b.min_booking_notice_minutes, b.max_booking_days_ahead, "
                        + "b.verification_status, b.tips_enabled, b.tip_presets, "
                        // #119: the country decides the money, with businesses.currency as
                        // the fallback.
                        //
                        // Reading the column alone returned "USD" for salons in Warsaw and
                        // London alike — V17 gave it a DEFAULT 'USD' and it is only ever
                        // written when an admin sets the salon's country, so every salon
                        // created another way kept the default and the app priced it in
                        // dollars. supported_countries (V93) is the authority; the column
                        // stays as the answer for a salon whose country is not set yet.
                        + "COALESCE(c.currency, b.currency) AS currency "
                        + "FROM businesses b "
                        + "LEFT JOIN supported_countries c ON c.code = b.country_code "
                        // A suspended salon is gone from the directory; its page must not
                        // still open from an old link or a shared URL.
                        + "WHERE b.id = ? AND b.suspended_at IS NULL AND b.approval_status = 'APPROVED' LIMIT 1";

        // Step 1: Map the business row only (no nested queries inside the mapper).
        List<StudioDetailRow> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new StudioDetailRow(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("address"),
                        getNullableDouble(rs, "latitude"),
                        getNullableDouble(rs, "longitude"),
                        rs.getString("description"),
                        rs.getString("phone"),
                        rs.getString("website"),
                        rs.getString("category"),
                        rs.getBigDecimal("deposit_percent"),
                        (Integer) rs.getObject("cancellation_window_hours"),
                        rs.getBigDecimal("late_cancellation_fee"),
                        rs.getString("cover_image_url"),
                        (Boolean) rs.getObject("online_booking_enabled"),
                        (Integer) rs.getObject("min_booking_notice_minutes"),
                        (Integer) rs.getObject("max_booking_days_ahead"),
                        rs.getString("verification_status"),
                        rs.getString("currency"),
                        (Boolean) rs.getObject("tips_enabled"),
                        rs.getString("tip_presets")),
                studioId);

        if (rows.isEmpty()) {
            return Optional.empty();
        }

        StudioDetailRow row = rows.get(0);

        // Step 2 & 3: Fetch services and staff after the ResultSet is closed.
        List<PublicServiceDto> services = fetchServices(studioId);
        List<PublicStaffDto> staff =
                withNextFree ? withNextFree(studioId, fetchStaff(studioId)) : fetchStaff(studioId);
        List<ReviewDto> reviews = reviewService.getReviewsByBusinessId(studioId);
        if (!hiddenAuthors.isEmpty()) {
            reviews = reviews.stream().filter(r -> r.userId() == null || !hiddenAuthors.contains(r.userId())).toList();
        }

        log.debug("Fetched studio {} with {} services, {} staff, and {} reviews in multiple queries",
                studioId, services.size(), staff.size(), reviews.size());

        // M-12: the same figures as the directory card (visible, rated reviews).
        Map<String, Object> ratingRow = indexByBusiness(safeQuery(
                "SELECT business_id, AVG(rating) AS avg_rating, COUNT(*) AS n FROM reviews "
                + "WHERE business_id IN (" + studioId + ") AND rating IS NOT NULL AND hidden = false "
                + "GROUP BY business_id")).get(studioId);

        return Optional.of(new PublicStudioDetailDto(
                row.id(),
                row.name(),
                row.address(),
                row.latitude(),
                row.longitude(),
                row.description(),
                row.phone(),
                row.website(),
                row.category(),
                advertisedDeposit(row.depositPercent()),
                row.cancellationWindowHours(),
                row.lateCancellationFee(),
                row.coverImageUrl(),
                row.onlineBookingEnabled(),
                row.minBookingNoticeMinutes(),
                row.maxBookingDaysAhead(),
                "VERIFIED".equalsIgnoreCase(row.verificationStatus()),
                row.currency(),
                row.tipsEnabled(),
                row.tipPresets(),
                services,
                staff,
                reviews,
                slugsOf(List.of(row.id())).get(row.id()),
                jdbcTemplate.queryForList("SELECT upload_id FROM business_photos WHERE business_id = ? ORDER BY position, id",
                                java.util.UUID.class, studioId).stream()
                        .map(com.booksy.platform.storage.ImageStorage::urlOf).toList(),
                logosOf(List.of(row.id())).get(row.id()),
                CityLocator.cityOf(row.latitude(), row.longitude()),
                zonesOf(List.of(row.id())).get(row.id()),
                jdbcTemplate.queryForList("SELECT brand_color FROM businesses WHERE id = ?", String.class, studioId)
                        .stream().filter(c -> c != null && c.matches("^#[0-9A-Fa-f]{6}$")).findFirst().orElse(null),
                ilk100LiveOf(List.of(row.id())).contains(row.id()) ? "live" : null,
                healthSafetyOf(studioId), healthSafetyNoteOf(studioId),
                closuresOf(studioId),
                weekBookingsOf(studioId),
                withNextFree && discovery != null ? discovery.nextFreeSlots(studioId, 3) : List.of(),
                avgOf(ratingRow), countOf(ratingRow),
                com.booksy.platform.category.BusinessCategoryLinks.slugsFor(jdbcTemplate, List.of(studioId))
                        .getOrDefault(studioId, List.of())));
    }

    private int weekBookingsOf(long studioId) {
        try {
            Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM appointments WHERE business_id = ? "
                    + "AND appointment_date >= CURRENT_DATE - 7 AND status <> 'CANCELLED'", Integer.class, studioId);
            return n == null ? 0 : n;
        } catch (org.springframework.dao.DataAccessException e) {
            return 0;
        }
    }

    private SalonDiscoveryService discovery;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDiscovery(@org.springframework.context.annotation.Lazy SalonDiscoveryService discovery) {
        this.discovery = discovery;
    }

    /** UI2-HUBA-038: closures and custom-hours days that have not ended yet; empty on any lookup failure. */
    private List<PublicStudioDetailDto.Closure> closuresOf(long studioId) {
        try {
            return jdbcTemplate.query(
                    "SELECT start_date, end_date, is_closed, open_time, close_time FROM business_hours_exceptions "
                            + "WHERE business_id = ? AND end_date >= CURRENT_DATE ORDER BY start_date LIMIT 60",
                    (rs, i) -> new PublicStudioDetailDto.Closure(
                            rs.getDate("start_date").toString(), rs.getDate("end_date").toString(),
                            rs.getBoolean("is_closed"),
                            rs.getTime("open_time") == null ? null : rs.getTime("open_time").toString().substring(0, 5),
                            rs.getTime("close_time") == null ? null : rs.getTime("close_time").toString().substring(0, 5)),
                    studioId);
        } catch (org.springframework.dao.DataAccessException e) {
            log.debug("Closures lookup skipped: {}", e.toString());
            return List.of();
        }
    }

    /**
     * LR-14: ids of live İlk 100 members (V138 {@code ilk100_status = 'live'}). Only "live"
     * is public — the badge and the home rail; any other state is the admin's business.
     * Empty (never an error) on a database without the column yet.
     */
    private java.util.Set<Long> ilk100LiveOf(java.util.Collection<Long> ids) {
        java.util.Set<Long> out = new java.util.HashSet<>();
        if (ids == null || ids.isEmpty()) return out;
        if (com.booksy.platform.features.FeatureGate.off(features, "ilk100_home", null)) return out;
        Long[] arr = ids.toArray(new Long[0]);
        try {
            jdbcTemplate.query(con -> {
                var ps = con.prepareStatement(
                        "SELECT id FROM businesses WHERE id = ANY(?) AND ilk100_status = 'live'");
                ps.setArray(1, con.createArrayOf("bigint", arr));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> out.add(rs.getLong(1)));
        } catch (org.springframework.dao.DataAccessException e) {
            log.debug("İlk 100 lookup skipped: {}", e.toString());
        }
        return out;
    }

    private Map<Long, String> zonesOf(java.util.Collection<Long> ids) {
        Map<Long, String> out = new java.util.HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        if (com.booksy.platform.features.FeatureGate.off(features, "ilk100_home", null)) return out;
        Long[] arr = ids.toArray(new Long[0]);
        jdbcTemplate.query(con -> {
            var ps = con.prepareStatement("SELECT id, timezone FROM businesses WHERE id = ANY(?)");
            ps.setArray(1, con.createArrayOf("bigint", arr));
            return ps;
        }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            if (rs.getString(2) != null && !rs.getString(2).isBlank()) out.put(rs.getLong(1), rs.getString(2));
        });
        return out;
    }

    // -------------------------------------------------------------------------
    // RowMapper helpers — extract fields only, no secondary queries.
    // -------------------------------------------------------------------------

    private StudioRow mapStudioRow(ResultSet rs, int rowNum) throws SQLException {
        return new StudioRow(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("address"),
                getNullableDouble(rs, "latitude"),
                getNullableDouble(rs, "longitude"),
                rs.getString("cover_image_url"),
                rs.getTimestamp("created_at") == null ? null : rs.getTimestamp("created_at").toLocalDateTime(),
                rs.getString("category"),
                (Boolean) rs.getObject("online_booking_enabled"),
                rs.getString("verification_status"),
                rs.getTimestamp("featured_until"),
                rs.getString("currency"));
    }

    /** An aggregate that fails must not take the directory down with it. */
    private List<Map<String, Object>> safeQuery(String sql) {
        try {
            return jdbcTemplate.queryForList(sql);
        } catch (Exception e) {
            log.warn("Studio list aggregate failed: {}", e.toString());
            return List.of();
        }
    }

    private static Map<Long, Map<String, Object>> indexByBusiness(List<Map<String, Object>> rows) {
        Map<Long, Map<String, Object>> out = new java.util.HashMap<>();
        for (Map<String, Object> r : rows) {
            out.put(((Number) r.get("business_id")).longValue(), r);
        }
        return out;
    }

    private static Double avgOf(Map<String, Object> row) {
        Object v = row == null ? null : row.get("avg_rating");
        // Null, not a default score: "no reviews yet" and "rated 4.8" are different facts
        // and the app has to be able to tell them apart.
        return v instanceof Number n ? Math.round(n.doubleValue() * 10) / 10.0 : null;
    }

    static final int BAYES_C = 10;

    /** (C*m + sum(ratings)) / (C + n); null when the salon has no reviews. */
    private static Double bayesianScore(Map<String, Object> row, double globalMean) {
        int n = countOf(row);
        if (n == 0 || !(row.get("avg_rating") instanceof Number avg)) return null;
        return bayesian(avg.doubleValue(), n, globalMean);
    }

    static double bayesian(double avg, int n, double globalMean) {
        double score = (BAYES_C * globalMean + avg * n) / (BAYES_C + n);
        return Math.round(score * 1000) / 1000.0;
    }

    /**
     * The visible service whose name best matches q: case-insensitive contains, an exact
     * name first, then a whole-word hit, then the shortest name. Null when q is blank or
     * nothing matches.
     */
    static PublicStudioDto.MatchedService bestMatch(List<Map<String, Object>> services, String q) {
        if (q == null || q.isBlank()) return null;
        String needle = q.trim().toLowerCase(java.util.Locale.ROOT);
        Map<String, Object> best = null;
        int bestRank = Integer.MAX_VALUE;
        int bestLen = Integer.MAX_VALUE;
        for (Map<String, Object> svc : services) {
            if (!(svc.get("name") instanceof String name)) continue;
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (!lower.contains(needle)) continue;
            int rank = lower.equals(needle) ? 0
                    : java.util.Arrays.asList(lower.split("[^\\p{L}\\p{N}]+")).contains(needle) ? 1 : 2;
            if (rank < bestRank || (rank == bestRank && name.length() < bestLen)) {
                best = svc;
                bestRank = rank;
                bestLen = name.length();
            }
        }
        if (best == null) return null;
        Number p = (Number) best.get("price");
        Number off = (Number) best.get("active_discount");
        double price = p == null ? 0d : off == null
                ? p.doubleValue() : Math.round(p.doubleValue() * (100 - off.doubleValue()) / 100);
        Number dur = (Number) best.get("duration");
        return new PublicStudioDto.MatchedService((String) best.get("name"), price, dur == null ? 0 : dur.intValue());
    }

    private static int countOf(Map<String, Object> row) {
        Object v = row == null ? null : row.get("n");
        return v instanceof Number n ? n.intValue() : 0;
    }

    private Double getNullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    // -------------------------------------------------------------------------
    // Per-studio service/staff fetchers (used only by the single-detail endpoint
    // which by definition fetches one business at a time).
    // -------------------------------------------------------------------------

    private List<PublicServiceDto> fetchServices(long studioId) {
        String sql =
                "SELECT s.id, s.name, s.duration, s.price, s.description, s.service_type, "
                        + "c.name AS category_name, s.discount_label, "
                        // Only while the offer is actually running. A window that has
                        // closed must stop discounting on its own, or every salon that
                        // ran a January sale is still running it in March.
                        + "CASE WHEN s.discount_percent IS NOT NULL "
                        + "      AND (s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE) "
                        + "      AND (s.discount_ends_on   IS NULL OR s.discount_ends_on   >= CURRENT_DATE) "
                        + "     THEN s.discount_percent END AS active_discount, "
                        + "s.discount_ends_on, COALESCE(s.mobile_service, false) AS mobile_service, "
                        + "COALESCE(s.virtual_appointment, false) AS virtual_appointment, "
                        + "s.client_questions, s.message_to_client, s.travel_fee, s.service_area, s.price_type, s.price_max, "                        + "NULLIF(s.image_url, '') AS image_url, "
                        + "(SELECT l.upload_id FROM looks l WHERE l.service_id = s.id AND l.status = 'APPROVED' "
                        + "  ORDER BY l.created_at DESC, l.id DESC LIMIT 1) AS look_upload, "
                        + BOOKED_30D_SQL + " AS booked_30d , "
                        + "EXISTS (SELECT 1 FROM visit_packages vp WHERE vp.service_id = s.id) AS is_combo "
                        + "FROM services s LEFT JOIN categories c ON c.id = s.category_id "
                        + "WHERE s.business_id = ? AND COALESCE(s.is_active, true) = true "
                        + "AND COALESCE(s.is_visible, true) = true ORDER BY s.id ASC";
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    double listPrice = getNullablePrice(rs, "price");
                    java.math.BigDecimal off = rs.getBigDecimal("active_discount");
                    boolean onOffer = off != null && listPrice > 0;
                    // Rounded to whole units: a salon offering 15% off 179 wants 152, not
                    // 152.15, and no till in this product deals in fractions of a zloty.
                    double payable = onOffer
                            ? Math.round(listPrice * (100 - off.doubleValue()) / 100)
                            : listPrice;
                    return new PublicServiceDto(
                            rs.getLong("id"),
                            rs.getString("name"),
                            getDurationMinutes(rs),
                            payable,
                            rs.getString("description"),
                            rs.getString("service_type"),
                            rs.getString("category_name"),
                            onOffer ? listPrice : null,
                            onOffer ? off.doubleValue() : null,
                            onOffer ? rs.getString("discount_label") : null,
                            onOffer && rs.getDate("discount_ends_on") != null
                                    ? rs.getDate("discount_ends_on").toLocalDate() : null,
                            rs.getBoolean("mobile_service"),
                            rs.getBoolean("virtual_appointment"),
                            parseQuestions(rs.getString("client_questions")),
                            rs.getString("message_to_client"),
                            rs.getBigDecimal("travel_fee"),
                            rs.getString("service_area"),
                            rs.getString("price_type"),
                            serviceImage(rs.getString("image_url"), rs.getObject("look_upload", java.util.UUID.class)),
                            rs.getInt("booked_30d"),
                            rs.getBoolean("is_combo"),
                            rs.getBoolean("is_combo") ? comboSteps(rs.getLong("id")) : List.of(),
                            "RANGE".equals(rs.getString("price_type")) ? rs.getBigDecimal("price_max") : null);
                },
                studioId);
    }

    /** B-05: the steps of a combo, in order, for the public profile. */
    private List<Map<String, Object>> comboSteps(long comboServiceId) {
        return jdbcTemplate.query(
                "SELECT st.step_service_id, sv.name, sv.duration, st.gap_after_minutes FROM visit_package_steps st "
                        + "JOIN services sv ON sv.id = st.step_service_id WHERE st.package_service_id = ? ORDER BY st.position",
                (r, n) -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("serviceId", r.getLong("step_service_id"));
                    m.put("name", r.getString("name"));
                    m.put("durationMinutes", r.getInt("duration"));
                    m.put("gapAfterMinutes", r.getInt("gap_after_minutes"));   // V416: wait before the next step
                    return m;
                }, comboServiceId);
    }

    static String serviceImage(String imageUrl, java.util.UUID lookUpload) {
        if (imageUrl != null && !imageUrl.isBlank()) return imageUrl;
        return lookUpload == null ? null : com.booksy.platform.storage.ImageStorage.urlOf(lookUpload);
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private static List<Map<String, Object>> parseQuestions(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return JSON.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    /** UX-19: the detail endpoint only — one availability scan per team member. */
    /**
     * "Next free" per master. Working it out runs the full slot calculation for up to
     * 14 days x 4 services per master (hundreds of queries): at 50 concurrent visitors the
     * salon page's p50 reached 6 s (SRE load test 2026-11-15). Cached under the salon's
     * availability version (V134, bumped by triggers on any booking/hours/staff/service
     * change), so a change shows at once; the 30 s TTL only bounds clock drift.
     */
    private final com.github.benmanes.caffeine.cache.Cache<String, Optional<java.time.LocalDateTime>> nextFreeCache =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterWrite(java.time.Duration.ofSeconds(30))
                    .maximumSize(5_000)
                    .build();

    private List<PublicStaffDto> withNextFree(long studioId, List<PublicStaffDto> staff) {
        if (slots == null) return staff;
        long version = slots.availabilityVersion(studioId);
        return staff.stream().map(m -> {
            String key = studioId + ":" + version + ":" + m.id() + ":" + m.serviceIds();
            java.time.LocalDateTime next = nextFreeCache.get(key, k -> {
                try {
                    return Optional.ofNullable(slots.nextFree(studioId, m.id(), m.serviceIds(), NEXT_FREE_DAYS));
                } catch (Exception e) {
                    log.debug("nextFree failed for staff {}: {}", m.id(), e.toString());
                    return Optional.empty();
                }
            }).orElse(null);
            return new PublicStaffDto(m.id(), m.fullName(), m.role(), m.avatarUrl(), m.serviceIds(), next, m.serviceTerms(),
                    m.rating(), m.reviewCount());
        }).toList();
    }

    private List<PublicStaffDto> fetchStaff(long studioId) {
        String sql =
                "SELECT id, name, position, avatar_url FROM staff "
                        + "WHERE business_id = ? AND COALESCE(is_active, true) = true "
                        + "AND COALESCE(visible, true) = true ORDER BY id ASC";
        Map<Long, List<Long>> servicesByStaff = new java.util.HashMap<>();
        jdbcTemplate.query(
                "SELECT st.id AS staff_id, v.id AS service_id FROM staff st "
                        + "JOIN services v ON v.business_id = st.business_id "
                        + "WHERE st.business_id = ? AND (EXISTS (SELECT 1 FROM service_staff_assignments a "
                        + "WHERE a.service_id = v.id AND a.staff_id = st.id) "
                        + "OR NOT EXISTS (SELECT 1 FROM service_staff_assignments a WHERE a.service_id = v.id)) "
                        + "ORDER BY v.id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> servicesByStaff
                        .computeIfAbsent(rs.getLong("staff_id"), k -> new java.util.ArrayList<>())
                        .add(rs.getLong("service_id")),
                studioId);
        Map<Long, List<PublicStaffDto.ServiceTerm>> termsByStaff = new java.util.HashMap<>();
        jdbcTemplate.query(
                "SELECT a.staff_id, a.service_id, a.price, a.duration_minutes FROM service_staff_assignments a "
                        + "JOIN services v ON v.id = a.service_id WHERE v.business_id = ? "
                        + "AND (a.price IS NOT NULL OR a.duration_minutes IS NOT NULL) ORDER BY a.service_id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> termsByStaff
                        .computeIfAbsent(rs.getLong("staff_id"), k -> new java.util.ArrayList<>())
                        .add(new PublicStaffDto.ServiceTerm(
                                rs.getLong("service_id"),
                                rs.getObject("price") == null ? null : rs.getBigDecimal("price").doubleValue(),
                                rs.getObject("duration_minutes") == null ? null : rs.getInt("duration_minutes"))),
                studioId);
        // staff.rating: the average of the reviews that name this specialist (one query per salon).
        Map<Long, Double[]> ratingByStaff = new java.util.HashMap<>();
        try {
            jdbcTemplate.query(
                    "SELECT staff_id, AVG(rating), COUNT(*) FROM reviews WHERE business_id = ? AND staff_id IS NOT NULL "
                            + "AND rating IS NOT NULL GROUP BY staff_id",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> ratingByStaff.put(rs.getLong(1),
                            new Double[] {Math.round(rs.getDouble(2) * 10d) / 10d, (double) rs.getInt(3)}),
                    studioId);
        } catch (org.springframework.dao.DataAccessException e) {
            // no ratings rather than no staff
        }
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new PublicStaffDto(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("position"),
                        rs.getString("avatar_url"),
                        servicesByStaff.getOrDefault(rs.getLong("id"), List.of()),
                        null,
                        termsByStaff.getOrDefault(rs.getLong("id"), List.of()),
                        ratingByStaff.containsKey(rs.getLong("id")) ? ratingByStaff.get(rs.getLong("id"))[0] : null,
                        ratingByStaff.containsKey(rs.getLong("id")) ? ratingByStaff.get(rs.getLong("id"))[1].intValue() : 0),
                studioId);
    }

    private int getDurationMinutes(ResultSet rs) throws SQLException {
        Number value = (Number) rs.getObject("duration");
        return value == null ? 0 : value.intValue();
    }

    private double getNullablePrice(ResultSet rs, String column) throws SQLException {
        Number value = (Number) rs.getObject(column);
        return value == null ? 0d : value.doubleValue();
    }

    // -------------------------------------------------------------------------
    // Internal intermediate records (not exposed in the API).
    // -------------------------------------------------------------------------

    /**
     * #128: move the promoted salons to the top — a few of them, in a fair order.
     *
     * <p>Replaces an unbounded {@code ORDER BY featured DESC}. Two things were wrong with
     * that: it had no cap, so selling ten promotions filled the first ten results with
     * adverts and the organic list started below the fold; and it was stable, so whichever
     * salon sorted first took the top place on every single request while the rest paid the
     * same price for nothing.
     *
     * <p>The cap and the order are decided by the growth module, which is the only thing
     * that knows what has already been delivered today. Everything not lifted keeps its
     * place in the ordinary list rather than being dropped — a salon that paid is still a
     * salon, and the overflow is not hidden.
     *
     * <p>Nothing is counted here any more (ADS-01): serving a row is not seeing it.
     */
    private List<StudioRow> liftPromoted(List<StudioRow> rows, java.util.Set<Long> liftedOut) {
        java.time.Instant now = java.time.Instant.now();
        List<Long> promoted = rows.stream()
                .filter(r -> r.featuredUntil() != null && r.featuredUntil().toInstant().isAfter(now))
                .map(StudioRow::id)
                .toList();
        if (promoted.isEmpty()) return rows;

        List<Long> lifted;
        try {
            lifted = promotions.rankPromoted(promoted, promotions.maxPerList());
        } catch (Exception e) {
            // The list is the product; the advert is not. Fall back to plain order.
            log.debug("Could not rank promotions: {}", e.toString());
            return rows;
        }
        if (lifted.isEmpty()) return rows;

        List<StudioRow> out = new java.util.ArrayList<>(rows.size());
        for (Long id : lifted) {
            rows.stream().filter(r -> r.id() == id).findFirst().ifPresent(out::add);
        }
        for (StudioRow row : rows) {
            if (!lifted.contains(row.id())) out.add(row);
        }

        // Only the ones that reached the top are served as promoted slots (and given a token).
        liftedOut.addAll(lifted);
        return out;
    }

    private record StudioRow(
            long id,
            String name,
            String address,
            Double latitude,
            Double longitude,
            String coverImageUrl,
            java.time.LocalDateTime createdAt,
            String category,
            Boolean onlineBookingEnabled,
            String verificationStatus,
            java.sql.Timestamp featuredUntil,
            String currency
    ) {}

    private record StudioDetailRow(
            long id,
            String name,
            String address,
            Double latitude,
            Double longitude,
            String description,
            String phone,
            String website,
            String category,
            java.math.BigDecimal depositPercent,
            Integer cancellationWindowHours,
            java.math.BigDecimal lateCancellationFee,
            String coverImageUrl,
            Boolean onlineBookingEnabled,
            Integer minBookingNoticeMinutes,
            Integer maxBookingDaysAhead,
            String verificationStatus,
            String currency,
            Boolean tipsEnabled,
            String tipPresets
    ) {}
}
