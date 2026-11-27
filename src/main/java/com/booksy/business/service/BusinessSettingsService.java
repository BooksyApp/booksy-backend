package com.booksy.business.service;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.BusinessBookingRulesApi;
import com.booksy.business.api.BusinessNotificationTextsApi;
import com.booksy.business.dto.BusinessSettingsDto;
import com.booksy.business.dto.BusinessSettingsUpdateRequest;

/**
 * #292: branding + booking-rule settings, stored as columns on {@code businesses}
 * (V50). Also backs {@link BusinessBookingRulesApi} for the booking module.
 */
@Service
@RequiredArgsConstructor
public class BusinessSettingsService implements BusinessBookingRulesApi, BusinessNotificationTextsApi {

    private static final String COLS =
            "logo_url, primary_color, booking_page_slug, min_lead_time_minutes, "
            + "max_advance_days, allow_online_booking, require_confirmation, slot_interval_minutes";

    /** The start-time steps a salon may choose (mirrors SlotEngine.ALLOWED_STEPS and the V408 CHECK). */
    public static final java.util.List<Integer> SLOT_STEPS = java.util.List.of(5, 10, 15, 20, 25, 30);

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
                            rs.getBoolean("require_confirmation"),
                            SLOT_STEPS.contains(rs.getInt("slot_interval_minutes")) ? rs.getInt("slot_interval_minutes") : 15),
                    businessId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
    }

    @Transactional
    public BusinessSettingsDto update(long businessId, BusinessSettingsUpdateRequest req) {
        get(businessId); // 404 if unknown
        if (req.slotIntervalMinutes() != null && !SLOT_STEPS.contains(req.slotIntervalMinutes())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "slotIntervalMinutes must be one of " + SLOT_STEPS);
        }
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
        if (req.slotIntervalMinutes() != null) {
            jdbc.update("UPDATE businesses SET slot_interval_minutes = ? WHERE id = ?", req.slotIntervalMinutes(), businessId);
        }
        return get(businessId);
    }

    // ── FG-W3-11: editable booking-email paragraphs ─────────────────────────

    private static final java.util.List<String> NOTIFICATION_KINDS = java.util.List.of("CONFIRMATION", "REMINDER", "CANCELLATION");
    private static final java.util.List<String> NOTIFICATION_LOCALES = java.util.List.of("az", "en", "ru");
    private static final int NOTIFICATION_TEXT_MAX = 500;

    /** Every kind and locale is present; "" means none set. */
    @Transactional(readOnly = true)
    public Map<String, Map<String, String>> notificationTexts(long businessId) {
        get(businessId); // 404 if unknown
        Map<String, Map<String, String>> out = new java.util.LinkedHashMap<>();
        for (String kind : NOTIFICATION_KINDS) {
            Map<String, String> byLocale = new java.util.LinkedHashMap<>();
            for (String locale : NOTIFICATION_LOCALES) byLocale.put(locale, "");
            out.put(kind, byLocale);
        }
        jdbc.query("SELECT kind, locale, body FROM business_notification_texts WHERE business_id = ?",
                rs -> { out.get(rs.getString("kind")).put(rs.getString("locale"), rs.getString("body")); },
                businessId);
        return out;
    }

    /** Replaces the whole set; a blank text removes that paragraph. */
    @Transactional
    public Map<String, Map<String, String>> updateNotificationTexts(long businessId, Map<String, Map<String, String>> req) {
        get(businessId); // 404 if unknown
        jdbc.update("DELETE FROM business_notification_texts WHERE business_id = ?", businessId);
        if (req == null) return notificationTexts(businessId);
        for (Map.Entry<String, Map<String, String>> kind : req.entrySet()) {
            if (!NOTIFICATION_KINDS.contains(kind.getKey())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown notification kind");
            }
            if (kind.getValue() == null) continue;
            for (Map.Entry<String, String> entry : kind.getValue().entrySet()) {
                if (!NOTIFICATION_LOCALES.contains(entry.getKey())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown notification language");
                }
                String text = entry.getValue() == null ? "" : entry.getValue().trim();
                if (text.length() > NOTIFICATION_TEXT_MAX) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Notification text is longer than 500 characters");
                }
                if (text.isEmpty()) continue;
                jdbc.update("INSERT INTO business_notification_texts (business_id, kind, locale, body) VALUES (?, ?, ?, ?)",
                        businessId, kind.getKey(), entry.getKey(), text);
            }
        }
        return notificationTexts(businessId);
    }

    @Override
    public String customText(long businessId, String kind, String locale) {
        java.util.List<String> rows = jdbc.queryForList(
                "SELECT body FROM business_notification_texts WHERE business_id = ? AND kind = ? AND locale = ?",
                String.class, businessId, kind, locale);
        return rows.isEmpty() ? null : rows.get(0);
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
