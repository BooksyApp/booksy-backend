package com.booksy.business.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.BusinessBookingRulesApi;
import com.booksy.business.dto.BusinessSettingsDto;
import com.booksy.business.dto.BusinessSettingsUpdateRequest;

/**
 * #292: branding + booking-rule settings, stored as columns on {@code businesses}
 * (V50). Also backs {@link BusinessBookingRulesApi} for the booking module.
 */
@Service
@RequiredArgsConstructor
public class BusinessSettingsService implements BusinessBookingRulesApi {

    private static final String COLS =
            "logo_url, primary_color, booking_page_slug, min_lead_time_minutes, "
            + "max_advance_days, allow_online_booking, require_confirmation";

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public BusinessSettingsDto get(long businessId) {
        try {
            return jdbc.queryForObject(
                    "SELECT " + COLS + " FROM businesses WHERE id = ?",
                    (rs, n) -> new BusinessSettingsDto(
                            businessId,
                            rs.getString("logo_url"),
                            rs.getString("primary_color"),
                            rs.getString("booking_page_slug"),
                            rs.getInt("min_lead_time_minutes"),
                            rs.getInt("max_advance_days"),
                            rs.getBoolean("allow_online_booking"),
                            rs.getBoolean("require_confirmation")),
                    businessId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
    }

    @Transactional
    public BusinessSettingsDto update(long businessId, BusinessSettingsUpdateRequest req) {
        get(businessId); // 404 if unknown
        try {
            jdbc.update(
                    "UPDATE businesses SET "
                    + "logo_url = COALESCE(?, logo_url), "
                    + "primary_color = COALESCE(?, primary_color), "
                    + "booking_page_slug = COALESCE(?, booking_page_slug), "
                    + "min_lead_time_minutes = COALESCE(?, min_lead_time_minutes), "
                    + "max_advance_days = COALESCE(?, max_advance_days), "
                    + "allow_online_booking = COALESCE(?, allow_online_booking), "
                    + "require_confirmation = COALESCE(?, require_confirmation) "
                    + "WHERE id = ?",
                    com.booksy.platform.storage.ImageStorage.requireUploadUrl(req.logoUrl()), req.primaryColor(), req.bookingPageSlug(),
                    req.minLeadTimeMinutes(), req.maxAdvanceDays(),
                    req.allowOnlineBooking(), req.requireConfirmation(), businessId);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That booking-page slug is already taken");
        }
        return get(businessId);
    }

    // ── BusinessBookingRulesApi ─────────────────────────────────────────────

    @Override
    public BookingRules rules(long businessId) {
        return jdbc.query(
                "SELECT min_lead_time_minutes, max_advance_days, allow_online_booking, require_confirmation "
                + "FROM businesses WHERE id = ?",
                rs -> rs.next()
                        ? new BookingRules(rs.getInt(1), rs.getInt(2), rs.getBoolean(3), rs.getBoolean(4))
                        : new BookingRules(0, 365, true, false),
                businessId);
    }

    @Override
    public java.time.ZoneId zone(long businessId) {
        try {
            String tz = jdbc.query("SELECT timezone FROM businesses WHERE id = ?",
                    rs -> rs.next() ? rs.getString(1) : null, businessId);
            if (tz != null && !tz.isBlank()) return java.time.ZoneId.of(tz.trim());
        } catch (Exception e) {
            // Unknown zone id or lookup failure: fall through to the market default.
        }
        return BusinessBookingRulesApi.super.zone(businessId);
    }
}
