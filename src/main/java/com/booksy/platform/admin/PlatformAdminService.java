package com.booksy.platform.admin;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.StripeGate;

/**
 * The platform's own back office.
 *
 * Everything here crosses tenants on purpose, which is exactly why it is the only place
 * in the codebase allowed to: every other query is scoped to one business by the tenant
 * filter. Nothing here deletes a salon or a customer — a year of appointments is not
 * something an administrator should be able to remove with a button. Suspension is the
 * lever instead: the salon disappears from the apps and keeps its history.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformAdminService {

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.platform.security.UserSessionState sessionState;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionState(com.booksy.platform.security.UserSessionState sessionState) {
        this.sessionState = sessionState;
    }

    private final JdbcTemplate jdbc;
    private final StripeGate stripeGate;   // #107
    private final com.booksy.growth.api.PromotionApi promotions;

    // ----- countries and currency -----

    public List<Map<String, Object>> countries() {
        return jdbc.queryForList(
                "SELECT c.*, (SELECT COUNT(*) FROM businesses b WHERE b.country_code = c.code) AS businesses "
                + "FROM supported_countries c ORDER BY c.active DESC, c.name");
    }

    @Transactional
    public Map<String, Object> upsertCountry(Map<String, Object> body) {
        String code = str(body.get("code"));
        if (code == null || code.length() != 2) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A two-letter country code is required");
        }
        String currency = str(body.get("currency"));
        if (currency == null || currency.length() != 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A three-letter currency code is required");
        }
        // #106: the platform's all-in cut in this country. Absent means "leave it alone" —
        // an edit form that posts only the timezone must not silently zero the fee and
        // hand every salon in the country a free month.
        BigDecimal feePercent = fee(body.get("platformFeePercent"), "platformFeePercent", ONE_HUNDRED);
        BigDecimal feeFixed = fee(body.get("platformFeeFixed"), "platformFeeFixed", null);

        jdbc.update(
                "INSERT INTO supported_countries (code, name, currency, currency_symbol, dial_code, "
                + "default_locale, default_timezone, active, platform_fee_percent, platform_fee_fixed) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, 0), COALESCE(?, 0)) "
                + "ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, currency = EXCLUDED.currency, "
                + "currency_symbol = EXCLUDED.currency_symbol, dial_code = EXCLUDED.dial_code, "
                + "default_locale = EXCLUDED.default_locale, default_timezone = EXCLUDED.default_timezone, "
                + "active = EXCLUDED.active, "
                + "platform_fee_percent = COALESCE(?, supported_countries.platform_fee_percent), "
                + "platform_fee_fixed = COALESCE(?, supported_countries.platform_fee_fixed)",
                code.toUpperCase(), str(body.get("name")), currency.toUpperCase(),
                str(body.get("currencySymbol")), str(body.get("dialCode")),
                str(body.get("defaultLocale")), str(body.get("defaultTimezone")),
                body.get("active") == null || Boolean.TRUE.equals(body.get("active")),
                feePercent, feeFixed, feePercent, feeFixed);
        return jdbc.queryForMap("SELECT * FROM supported_countries WHERE code = ?", code.toUpperCase());
    }

    /**
     * Turning a country off stops new salons being created there and hides it from the
     * apps. It does not touch the salons already in it — a country toggled off by mistake
     * would otherwise cancel a working business's bookings.
     */
    @Transactional
    public void setCountryActive(String actor, String code, boolean active) {
        int rows = jdbc.update("UPDATE supported_countries SET active = ? WHERE code = ?", active, code.toUpperCase());
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Country not found");
        audit(actor, active ? "country.enable" : "country.disable", "country", code.toUpperCase(), null);
    }

    // ----- businesses -----

    public List<Map<String, Object>> businesses(String query, String country, String status) {
        return businesses(query, country, status, null);
    }

    /** As above; {@code cohort} "ilk100" = any İlk 100 status, or one status (LR-17 / PO-4). */
    public List<Map<String, Object>> businesses(String query, String country, String status, String cohort) {
        StringBuilder sql = new StringBuilder(
                "SELECT b.id, b.name, b.address, b.country_code, b.currency, b.status, b.created_at, "
                + "b.suspended_at, b.suspended_reason, b.online_booking_enabled, b.category, b.is_test, "
                + "b.ilk100_status, b.ilk100_seat, b.ilk100_live_at, b.verification_status, "
                + "(SELECT COUNT(*) FROM staff s WHERE s.business_id = b.id) AS staff_count, "
                + "(SELECT COUNT(*) FROM services sv WHERE sv.business_id = b.id) AS service_count, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id) AS booking_count, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id "
                + " AND a.appointment_date >= CURRENT_DATE - 30) AS bookings_30d, "
                + "(SELECT COALESCE(SUM(sl.total), 0) FROM sales sl WHERE sl.business_id = b.id "
                + " AND sl.sale_date >= CURRENT_DATE - 30) AS revenue_30d "
                + "FROM businesses b WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (query != null && !query.isBlank()) {
            sql.append(" AND (LOWER(b.name) LIKE ? OR LOWER(COALESCE(b.address, '')) LIKE ?)");
            String like = "%" + query.trim().toLowerCase() + "%";
            args.add(like);
            args.add(like);
        }
        if (country != null && !country.isBlank()) {
            sql.append(" AND b.country_code = ?");
            args.add(country.toUpperCase());
        }
        if ("suspended".equalsIgnoreCase(status)) {
            sql.append(" AND b.suspended_at IS NOT NULL");
        } else if ("active".equalsIgnoreCase(status)) {
            sql.append(" AND b.suspended_at IS NULL");
        }
        if ("ilk100".equalsIgnoreCase(cohort)) {
            sql.append(" AND b.ilk100_status IS NOT NULL");
        } else if (cohort != null && ILK100_STATUSES.contains(cohort.toLowerCase())) {
            sql.append(" AND b.ilk100_status = ?");
            args.add(cohort.toLowerCase());
        }
        sql.append(" ORDER BY b.created_at DESC LIMIT 500");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /** One salon, with the owner and the numbers an administrator would ask about. */
    public Map<String, Object> business(long id) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap("SELECT * FROM businesses WHERE id = ?", id);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("owners", jdbc.queryForList(
                "SELECT id, email, first_name, last_name, phone, created_at FROM users "
                + "WHERE business_id = ? ORDER BY id", id));
        out.put("staff", jdbc.queryForList(
                "SELECT id, name, email FROM staff WHERE business_id = ? ORDER BY name", id));
        out.put("clients", jdbc.queryForObject(
                "SELECT COUNT(*) FROM clients WHERE business_id = ?", Integer.class, id));
        return out;
    }

    @Transactional
    public void setBusinessSuspended(String actor, long id, boolean suspended, String reason) {
        int rows = suspended
                ? jdbc.update("UPDATE businesses SET suspended_at = now(), suspended_reason = ?, "
                        + "online_booking_enabled = false WHERE id = ?", reason, id)
                : jdbc.update("UPDATE businesses SET suspended_at = NULL, suspended_reason = NULL, "
                        + "online_booking_enabled = true WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        audit(actor, suspended ? "business.suspend" : "business.restore", "business", String.valueOf(id), reason);
        log.info("Business {} {} by platform admin", id, suspended ? "suspended" : "restored");
    }

    /** FG-W4-11: salons that opted in to marketplace promotion, with their marketplace bookings in the last 7 days. */
    public List<Map<String, Object>> promotedSalons() {
        return jdbc.queryForList(
                "SELECT b.id, b.name, b.city, b.country_code, COUNT(a.id) AS marketplace_bookings_7d "
                + "FROM businesses b LEFT JOIN appointments a ON a.business_id = b.id "
                + "AND a.booking_source = 'web_marketplace' AND a.status != 'CANCELLED' "
                + "AND a.appointment_date >= CURRENT_DATE - 6 "
                + "WHERE b.is_promoted GROUP BY b.id ORDER BY b.name LIMIT 500");
    }

    /**
     * is_promoted is derived from an active promotion, so the admin does not flip it: turning it on
     * grants free placement (recorded as FREE_GRANT with who and why); turning it off removes the grant.
     * A paid promotion keeps the flag on until it ends.
     */
    public void setMarketplacePromoted(String actor, long id, boolean promoted, int days, String note) {
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, id);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        if (promoted) promotions.grantFreePromotion(id, days, actor, note);
        else promotions.revokeFreePromotion(id);
        audit(actor, promoted ? "business.promote" : "business.unpromote", "business", String.valueOf(id), note);
    }

    static final java.util.Set<String> ILK100_STATUSES =
            java.util.Set.of("applied", "accepted", "live", "waitlist", "declined");

    /**
     * LR-17 / PO-4: put a salon in (or take it out of) the İlk 100 cohort. A null status
     * clears all three fields. A seat already held by another salon is a 409.
     */
    public void setIlk100(String actor, long id, String status, Integer seat, String liveAt) {
        String st = status == null || status.isBlank() ? null : status.trim().toLowerCase();
        if (st != null && !ILK100_STATUSES.contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown İlk 100 status");
        }
        if (seat != null && (seat < 1 || seat > 100)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Seat must be 1-100");
        }
        java.time.LocalDate live;
        try {
            live = liveAt == null || liveAt.isBlank() ? null : java.time.LocalDate.parse(liveAt.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "liveAt must be YYYY-MM-DD");
        }
        if (st == null) {
            seat = null;
            live = null;
        }
        int n;
        try {
            n = jdbc.update("UPDATE businesses SET ilk100_status = ?, ilk100_seat = ?, ilk100_live_at = ? WHERE id = ?",
                    st, seat, live, id);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Seat " + seat + " is already taken");
        }
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        audit(actor, "business.ilk100", "business", String.valueOf(id),
                st == null ? "cleared" : st + (seat == null ? "" : " seat " + seat) + (live == null ? "" : " live " + live));
    }

    /** Moving a salon to a country also moves it to that country's money and clock. */
    @Transactional
    public void setBusinessCountry(String actor, long id, String code) {
        List<Map<String, Object>> country = jdbc.queryForList(
                "SELECT currency, default_timezone FROM supported_countries WHERE code = ?", code.toUpperCase());
        if (country.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That country is not supported");
        }
        jdbc.update("UPDATE businesses SET country_code = ?, currency = ?, "
                        + "timezone = COALESCE(?, timezone) WHERE id = ?",
                code.toUpperCase(), country.get(0).get("currency"), country.get(0).get("default_timezone"), id);
        audit(actor, "business.country", "business", String.valueOf(id), code.toUpperCase());
    }

    // ----- customers -----

    /**
     * Everyone with a customer account, across salons.
     *
     * A person is one row in `users` and one `clients` row per salon they have visited, so
     * the counts are the only honest way to say how much of the platform they use.
     */
    public List<Map<String, Object>> customers(String query) {
        StringBuilder sql = new StringBuilder(
                "SELECT u.id, u.email, u.first_name, u.last_name, u.phone, u.created_at, "
                + "u.is_active, u.is_test, u.referral_code, "
                + "(SELECT COUNT(DISTINCT c.business_id) FROM clients c "
                + " WHERE LOWER(c.email) = LOWER(u.email)) AS salons, "
                + "(SELECT COUNT(*) FROM appointments a WHERE LOWER(a.client_email) = LOWER(u.email)) AS bookings, "
                + "(SELECT MAX(a.appointment_date) FROM appointments a "
                + " WHERE LOWER(a.client_email) = LOWER(u.email)) AS last_booking "
                + "FROM users u WHERE u.role = 'CUSTOMER'");
        List<Object> args = new java.util.ArrayList<>();
        if (query != null && !query.isBlank()) {
            sql.append(" AND (LOWER(u.email) LIKE ? OR LOWER(COALESCE(u.first_name, '')) LIKE ? "
                    + "OR LOWER(COALESCE(u.last_name, '')) LIKE ?)");
            String like = "%" + query.trim().toLowerCase() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY u.created_at DESC LIMIT 500");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());
        // MULTI-ROLE: what else each account is (owner / team member); `role` is untouched.
        Map<Long, String> roles = new java.util.LinkedHashMap<>();
        rows.forEach(r -> roles.put(((Number) r.get("id")).longValue(), "CUSTOMER"));
        Map<Long, Map<String, Object>> contexts = AdminUserContexts.forUsers(jdbc, roles);
        rows.forEach(r -> r.put("contexts", contexts.get(((Number) r.get("id")).longValue())));
        return rows;
    }

    /**
     * Blocking an account rather than deleting it.
     *
     * Deletion is the customer's own right (App settings → Delete my data), and it erases
     * their record at every salon. An administrator blocking abuse wants the account
     * unusable, not the salons' books rewritten.
     */
    @Transactional
    public void setCustomerActive(String actor, long userId, boolean active) {
        int rows = jdbc.update("UPDATE users SET is_active = ? WHERE id = ? AND role = 'CUSTOMER'",
                active, userId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
        if (sessionState != null) sessionState.forget(userId);   // effective now, not in a minute
        audit(actor, active ? "customer.unblock" : "customer.block", "user", String.valueOf(userId), null);
        log.info("Customer {} {} by platform admin", userId, active ? "unblocked" : "blocked");
    }

    // ----- settings, categories, and what the apps are allowed to show -----

    /**
     * #107: the keys that can move money, which this endpoint must never hand back.
     *
     * <p>Stripe's secret key authorises charges and refunds; the webhook secret lets
     * anything that holds it forge a "this booking is paid" callback. Both are writable
     * from the panel and neither is readable from it — what comes back is a hint
     * ({@code "test ····UtDf"}), which is enough to confirm a key is present and to tell
     * test mode from live, and useless to anyone who intercepts it.
     */
    private static final Set<String> WRITE_ONLY_SETTINGS =
            Set.of("stripe.secret_key", "stripe.webhook_secret", "stripe.billing_webhook_secret",
                    "sms.http_api_key", "sms.inbound_secret", "whatsapp.token", "ai.anthropic_api_key",
                    "app.alert_telegram_token");

    /** A hint for a stored secret: the last four characters only. Stripe's own format keeps its test/live tag. */
    static String secretHint(String key, String value) {
        if (key.startsWith("stripe.")) return StripeGate.hint(value);
        if (value == null || value.isBlank()) return "";
        return "···· " + (value.length() <= 4 ? value : value.substring(value.length() - 4));
    }

    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        jdbc.queryForList("SELECT key, value FROM platform_settings ORDER BY key")
                .forEach(row -> {
                    String key = String.valueOf(row.get("key"));
                    Object value = row.get("value");
                    // Web push's VAPID private key is generated by the server and is never shown or editable.
                    if (key.startsWith("push.vapid_") || key.startsWith("ads.hmac_")) return;
                    out.put(key, WRITE_ONLY_SETTINGS.contains(key)
                            ? secretHint(key, value == null ? null : String.valueOf(value))
                            : value);
                });
        return out;
    }

    /** Only keys that already exist: a typo should not create a setting nothing reads. */
    @Transactional
    public void saveSettings(String actor, Map<String, Object> body) {
        saveSettings(actor, body, null);
    }

    /** Revert: the same write path as the panel's save, plus its own audit row. */
    @Transactional
    public void revertSetting(String actor, String key, String value, String changeId) {
        saveSettings(actor, Map.of(key, value), "geri qaytarma: " + changeId);
        audit(actor, "settings.revert", "setting", key, "geri qaytarıldı: " + changeId);
    }

    /** Same write path; {@code note} is kept on the history row (a revert says what it undoes). */
    @Transactional
    public void saveSettings(String actor, Map<String, Object> body, String note) {
        boolean touchedStripe = false;
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
            if (key.startsWith("push.vapid_")) continue;   // server-generated, not editable

            // #107: the panel reads these back as a mask, so a plain "load the form, save
            // the form" round trip posts "test ····UtDf" as the new secret key and locks
            // the platform out of Stripe. Only something shaped like a real credential is
            // allowed to replace one; anything else — the mask, a blank field the admin
            // never touched — leaves the stored value alone.
            if (WRITE_ONLY_SETTINGS.contains(key) && !looksLikeCredential(key, value)) continue;

            // The commission booqi keeps from online and wallet payments: a percentage from 0 to 100.
            if (key.equals("platform.commission_percent") || key.equals("wallet.commission_percent")) {
                value = value.trim().replace(',', '.');
                if (!value.matches("^\\d{1,3}(\\.\\d{1,2})?$") || new java.math.BigDecimal(value).compareTo(new java.math.BigDecimal("100")) > 0) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST, "Commission must be a percentage from 0 to 100");
                }
            }
            // A-06: the support contact is printed on every legal page; refuse a broken one.
            if (key.equals("support.email") && !value.isBlank()
                    && !value.trim().matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "Support email is not a valid address");
            }
            // Referral rewards are paid in loyalty points: a whole number from 0 to 10000, or blank for the default.
            if (key.equals("referral.referrer_points") || key.equals("referral.new_user_points")) {
                value = value.trim();
                if (!value.isEmpty() && !value.matches("^\\d{1,5}$")) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST, "Reward points: a whole number, 0 to 99999");
                }
            }
            // Store links are opened by the apps' "update" button: https only, never javascript:.
            if (key.equals("app.ios_url") || key.equals("app.android_url") || key.equals("app.android_optin_url")
                    || key.equals("app.customer_ios_url") || key.equals("app.customer_android_url")
                    || key.equals("app.customer_android_optin_url")) {
                value = value.trim();
                if (!value.isEmpty() && !value.matches("^https://[^\\s<>\"']+$")) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST, "Store link must start with https://");
                }
            }
            // FG-B-01: tracker ids are pasted into script URLs on the public site; only the
            // exact shape Meta / Google issue is accepted, so an id can never carry markup.
            if (key.equals("analytics.meta_pixel_id") || key.equals("analytics.ga_measurement_id")) {
                value = value.trim();
                if (!isValidTrackerId(key, value)) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST,
                            key.equals("analytics.meta_pixel_id")
                                    ? "Meta Pixel id: 8-20 digits"
                                    : "Google Analytics id: G-XXXXXXXXXX");
                }
            }
            // Channel switches (admin only): strictly true or false; SMS/WhatsApp stay false until a provider exists.
            if (key.equals("notify.sms_enabled") || key.equals("notify.whatsapp_enabled")) {
                value = value.trim().toLowerCase(java.util.Locale.ROOT);
                if (!value.equals("true") && !value.equals("false")) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST, key + ": true or false");
                }
            }
            if (key.equals("sms.provider") && !Set.of("off", "test", "http").contains(value.trim().toLowerCase())) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "SMS provider: off, test or http");
            }
            if (key.equals("whatsapp.provider") && !Set.of("off", "test", "cloud").contains(value.trim().toLowerCase())) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "WhatsApp provider: off, test or cloud");
            }
            if (key.equals("sms.http_base_url") && !value.isBlank() && !value.trim().matches("^https://[^\\s<>\"']+$")) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "SMS gateway URL must start with https://");
            }
            if (key.equals("whatsapp.phone_number_id") && !value.isBlank() && !value.trim().matches("^[0-9]{5,30}$")) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "WhatsApp phone number id: digits only");
            }
            if (key.equals("support.whatsapp")) {
                value = value.replaceAll("[^0-9]", "");
                if (!value.isEmpty() && (value.length() < 7 || value.length() > 15)) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST,
                            "WhatsApp number: country code and number, digits only (e.g. 994501234567)");
                }
            }

            List<String> before = jdbc.query("SELECT value FROM platform_settings WHERE key = ?",
                    (rs, i) -> rs.getString(1), key);
            int rows = jdbc.update(
                    "UPDATE platform_settings SET value = ?, updated_at = now(), updated_by = ? WHERE key = ?",
                    value, actor, key);
            if (rows > 0) {
                recordSettingChange(actor, key, before.isEmpty() ? null : before.get(0), value, note);
                // Never audit the value of a secret: the audit log is readable from the
                // panel, which would put back exactly what the masking took out.
                audit(actor, "settings.update", "setting", key,
                        WRITE_ONLY_SETTINGS.contains(key) ? secretHint(key, value) : value);
                if (key.startsWith("stripe.")) touchedStripe = true;
            }
        }
        // The gate caches for ten seconds; an admin who saves a key and reloads should not
        // have to wait out a cache they cannot see.
        if (touchedStripe) stripeGate.invalidate();
    }

    /** The previous value goes to settings_changes; a secret is stored only as a hint, in both columns. */
    private void recordSettingChange(String actor, String key, String oldValue, String newValue, String note) {
        if (Objects.equals(oldValue == null ? "" : oldValue, newValue == null ? "" : newValue)) return;
        boolean secret = SettingsChangeRules.isSecret(key, WRITE_ONLY_SETTINGS);
        String o = secret ? SettingsChangeRules.mask(oldValue) : oldValue;
        String n = secret ? SettingsChangeRules.mask(newValue) : newValue;
        jdbc.update("INSERT INTO settings_changes (changed_by, key, old_value, new_value, masked, note) VALUES (?, ?, ?, ?, ?, ?)",
                actor, key, o, n, secret, note);
    }

    /** Blank means "off". Pixel ids are digits; GA4 measurement ids are G- plus letters/digits. */
    static boolean isValidTrackerId(String key, String value) {
        if (value == null || value.isEmpty()) return true;
        return key.equals("analytics.meta_pixel_id")
                ? value.matches("^[0-9]{8,20}$")
                : value.matches("^G-[A-Z0-9]{6,14}$");
    }

    /**
     * Whether a posted secret is a real one rather than the mask this endpoint returned.
     *
     * <p>Prefix-matched against what Stripe actually issues. Deliberately not a blank
     * check: blank is the common case (an admin editing an unrelated setting) and must
     * mean "unchanged", so clearing a key is done by replacing it, not by emptying it.
     */
    private static boolean looksLikeCredential(String key, String value) {
        if (value == null || value.isBlank()) return false;
        // Messaging secrets: any real value, but never the mask this endpoint returned.
        if (!key.startsWith("stripe.")) return !value.contains("····");
        return ("stripe.webhook_secret".equals(key) || "stripe.billing_webhook_secret".equals(key)) ? value.startsWith("whsec_") : value.startsWith("sk_");
    }

    public List<Map<String, Object>> categories() {
        return jdbc.queryForList(
                "SELECT c.*, (SELECT COUNT(*) FROM businesses b WHERE b.category = c.name) AS businesses "
                + "FROM business_categories c ORDER BY c.name");
    }

    /**
     * A category needs a slug, and the admin form never had one.
     *
     * The public list is `SELECT slug, name ... WHERE active ORDER BY sort_order` — so an
     * insert without a slug violated NOT NULL and every category added here failed, which
     * is why nothing an administrator created ever reached the apps. The slug is derived
     * from the name rather than asked for: it is a key, not a decision.
     */
    @Transactional
    public void saveCategory(String actor, Map<String, Object> body) {
        String name = str(body.get("name"));
        if (name == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A category needs a name");
        String slug = str(body.get("slug"));
        if (slug == null) slug = slugify(name);
        boolean active = body.get("active") == null || Boolean.TRUE.equals(body.get("active"));
        Integer sortOrder = body.get("sortOrder") == null ? null
                : Integer.valueOf(String.valueOf(body.get("sortOrder")));

        Object id = body.get("id");
        if (id == null) {
            // A slug already in use means the category exists — re-adding it should bring
            // it back rather than fail with a constraint error nobody can act on.
            jdbc.update(
                    "INSERT INTO business_categories (slug, name, sort_order, active, name_az, name_ru, name_pl) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (slug) DO UPDATE SET name = EXCLUDED.name, active = EXCLUDED.active, "
                    + "name_az = EXCLUDED.name_az, name_ru = EXCLUDED.name_ru, name_pl = EXCLUDED.name_pl",
                    slug, name, sortOrder == null ? 100 : sortOrder, active,
                    str(body.get("nameAz")), str(body.get("nameRu")), str(body.get("namePl")));
            audit(actor, "category.create", "category", slug, name);
        } else {
            long categoryId = categoryIdOf(id);
            // Renaming has to carry the salons with it: `businesses.category` holds the
            // name, not an id, so a rename alone would orphan every salon in it.
            List<String> old = jdbc.queryForList(
                    "SELECT name FROM business_categories WHERE id = ?", String.class, categoryId);
            jdbc.update(
                    "UPDATE business_categories SET name = ?, slug = ?, active = ?, "
                    + "name_az = ?, name_ru = ?, name_pl = ?, "
                    + "sort_order = COALESCE(?, sort_order) WHERE id = ?",
                    name, slug, active, str(body.get("nameAz")), str(body.get("nameRu")),
                    str(body.get("namePl")), sortOrder, categoryId);
            if (!old.isEmpty() && !old.get(0).equals(name)) {
                jdbc.update("UPDATE businesses SET category = ? WHERE category = ?", name, old.get(0));
                audit(actor, "category.rename", "category", String.valueOf(id), old.get(0) + " -> " + name);
            } else {
                audit(actor, "category.update", "category", String.valueOf(id), name + (active ? "" : " (hidden)"));
            }
        }
    }

    /**
     * Hiding a category takes it out of the apps without touching the salons in it.
     * Deleting is the destructive version and stays a separate, deliberate action.
     */
    @Transactional
    public void setCategoryActive(String actor, long id, boolean active) {
        int rows = jdbc.update("UPDATE business_categories SET active = ? WHERE id = ?", active, id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Category not found");
        audit(actor, active ? "category.show" : "category.hide", "category", String.valueOf(id), null);
    }

    /** The order the apps list them in, sent as the ids in the order they should appear. */
    @Transactional
    public void reorderCategories(String actor, List<Object> ids) {
        int order = 10;
        for (Object id : ids) {
            jdbc.update("UPDATE business_categories SET sort_order = ? WHERE id = ?",
                    order, categoryIdOf(id));
            order += 10;
        }
        audit(actor, "category.reorder", "category", null, String.valueOf(ids.size()) + " categories");
    }

    /** UUID phase 2: a category reference from the admin is its public id (a number still works). */
    private long categoryIdOf(Object raw) {
        com.booksy.platform.ids.api.IdRef ref = com.booksy.platform.ids.api.IdRef.parse(String.valueOf(raw).trim());
        if (ref == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a category id");
        if (!ref.isUuid()) return ref.numeric();
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM business_categories WHERE public_id = ?", Long.class, ref.uuid());
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such category");
        return ids.get(0);
    }

    /** "Brows & lashes" -> "brows-lashes". Deterministic, so the same name maps back. */
    private static String slugify(String name) {
        String slug = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase()
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        return slug.isEmpty() ? "category" : slug.substring(0, Math.min(slug.length(), 64));
    }

    /**
     * Deleting a category leaves the salons in it without one rather than deleting them.
     * A category is a label; removing a label is not removing a business.
     */
    @Transactional
    public void deleteCategory(String actor, long id) {
        List<String> names = jdbc.queryForList(
                "SELECT name FROM business_categories WHERE id = ?", String.class, id);
        if (names.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Category not found");
        jdbc.update("UPDATE businesses SET category = NULL WHERE category = ?", names.get(0));
        // V442: the salons that listed it among several keep the rest; the next one becomes primary.
        List<Long> affected = jdbc.queryForList("SELECT l.business_id FROM business_category_links l "
                + "JOIN business_categories c ON c.slug = l.category_slug WHERE c.id = ?", Long.class, id);
        jdbc.update("DELETE FROM business_categories WHERE id = ?", id);
        if (affected != null && !affected.isEmpty()) {
            String in = String.join(",", java.util.Collections.nCopies(affected.size(), "?"));
            Object[] ids = affected.toArray();
            jdbc.update("UPDATE business_category_links l SET position = x.rn - 1 FROM ("
                    + "SELECT business_id, category_slug, row_number() OVER (PARTITION BY business_id ORDER BY position) AS rn "
                    + "FROM business_category_links WHERE business_id IN (" + in + ")) x "
                    + "WHERE l.business_id = x.business_id AND l.category_slug = x.category_slug", ids);
            jdbc.update("UPDATE businesses b SET category = (SELECT c.name FROM business_category_links l "
                    + "JOIN business_categories c ON c.slug = l.category_slug "
                    + "WHERE l.business_id = b.id AND l.position = 0) WHERE b.id IN (" + in + ")", ids);
        }
        audit(actor, "category.delete", "category", names.get(0), null);
    }

    /** The map box for a country, so the apps open where the salons are. */
    @Transactional
    public void setCountryMap(String actor, String code, Double lat, Double lng, Integer zoom) {
        int rows = jdbc.update(
                "UPDATE supported_countries SET center_lat = ?, center_lng = ?, default_zoom = ? WHERE code = ?",
                lat, lng, zoom, code.toUpperCase());
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Country not found");
        audit(actor, "country.map", "country", code.toUpperCase(), lat + "," + lng + " @" + zoom);
    }

    // ----- bookings -----

    /**
     * Bookings across every salon, newest first.
     *
     * The one view nobody else has: a salon sees its own diary, and a support question
     * ("my booking vanished") is answered by looking at the appointment, not by asking
     * the salon to look for you.
     */
    public List<Map<String, Object>> bookings(String query, String status, Long businessId, String from, String to) {
        StringBuilder sql = new StringBuilder(
                "SELECT a.public_id AS id, a.appointment_date, a.start_time, a.end_time, a.status, a.payment_status, "
                + "a.price, a.client_name, a.client_email, a.created_at, a.booking_source, "
                + "b.id AS business_id, b.name AS business_name, s.name AS service_name, st.name AS staff_name "
                + "FROM appointments a "
                + "JOIN businesses b ON b.id = a.business_id "
                + "LEFT JOIN services s ON s.id = a.service_id "
                + "LEFT JOIN staff st ON st.id = a.staff_id WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (query != null && !query.isBlank()) {
            sql.append(" AND (LOWER(a.client_name) LIKE ? OR LOWER(COALESCE(a.client_email, '')) LIKE ? "
                    + "OR LOWER(b.name) LIKE ?)");
            String like = "%" + query.trim().toLowerCase() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND a.status = ?");
            args.add(status.toUpperCase());
        }
        if (businessId != null) {
            sql.append(" AND a.business_id = ?");
            args.add(businessId);
        }
        if (from != null && !from.isBlank()) {
            sql.append(" AND a.appointment_date >= CAST(? AS date)");
            args.add(from);
        }
        if (to != null && !to.isBlank()) {
            sql.append(" AND a.appointment_date <= CAST(? AS date)");
            args.add(to);
        }
        sql.append(" ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT 300");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    // ----- reviews -----

    /**
     * Reviews across the platform, worst first.
     *
     * Moderation is a platform job, not a salon's: a salon deleting its own one-star
     * reviews is the thing review systems exist to prevent.
     */
    public List<Map<String, Object>> reviews(String query, Integer maxRating) {
        StringBuilder sql = new StringBuilder(
                "SELECT r.id, r.rating, r.comment, r.created_at, r.reply, "
                + "b.id AS business_id, b.name AS business_name, "
                + "TRIM(CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, ''))) AS author "
                + "FROM reviews r JOIN businesses b ON b.id = r.business_id "
                + "LEFT JOIN users u ON u.id = r.user_id WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (query != null && !query.isBlank()) {
            sql.append(" AND (LOWER(COALESCE(r.comment, '')) LIKE ? OR LOWER(b.name) LIKE ?)");
            String like = "%" + query.trim().toLowerCase() + "%";
            args.add(like);
            args.add(like);
        }
        if (maxRating != null) {
            sql.append(" AND r.rating <= ?");
            args.add(maxRating);
        }
        sql.append(" ORDER BY r.rating ASC, r.created_at DESC LIMIT 300");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /** Removing a review is the one deletion here, because abuse has to be removable. */
    @Transactional
    public void deleteReview(String actor, long reviewId) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap("SELECT business_id, rating FROM reviews WHERE id = ?", reviewId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found");
        }
        jdbc.update("DELETE FROM reviews WHERE id = ?", reviewId);
        audit(actor, "review.delete", "review", String.valueOf(reviewId),
                "business " + row.get("business_id") + ", rating " + row.get("rating"));
    }

    // ----- administrators -----

    public List<Map<String, Object>> admins() {
        return jdbc.queryForList(
                "SELECT id, email, first_name, last_name, is_active, admin_level AS level, created_at FROM users "
                + "WHERE role = 'ADMIN' ORDER BY created_at");
    }

    // Set from the controller so hand-built tests of this service need not supply them.
    private com.booksy.auth.api.AccountRecoveryApi recovery;
    private com.booksy.platform.security.AdminAccessInterceptor accessCache;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAccess(com.booksy.auth.api.AccountRecoveryApi recovery,
                   com.booksy.platform.security.AdminAccessInterceptor accessCache) {
        this.recovery = recovery;
        this.accessCache = accessCache;
    }

    public String levelOf(String email) {
        return accessCache == null ? com.booksy.platform.security.AdminAccess.FULL : accessCache.levelOf(email);
    }

    /** Change an administrator's level (FULL / OPERATOR / SUPPORT). Not your own; never leave no FULL admin. */
    @Transactional
    public void setAdminLevel(String actor, long userId, String level) {
        String l = com.booksy.platform.security.AdminAccess.normalise(level);
        if (l == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Level must be FULL, OPERATOR or SUPPORT");
        List<String> emails = jdbc.queryForList("SELECT email FROM users WHERE id = ? AND role = 'ADMIN'", String.class, userId);
        if (emails.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Administrator not found");
        if (emails.get(0).equalsIgnoreCase(actor)) throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot change your own level");
        if (!l.equals("FULL")) {
            Integer left = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND admin_level = 'FULL' AND id <> ?", Integer.class, userId);
            if (left == null || left == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "That is the last full administrator");
        }
        jdbc.update("UPDATE users SET admin_level = ? WHERE id = ?", l, userId);
        if (accessCache != null) accessCache.evict();
        audit(actor, "admin.level", "user", String.valueOf(userId), emails.get(0) + " → " + l);
    }

    /**
     * Invite someone by email. A new address becomes an administrator account with no usable password and gets the
     * "set your password" mail; an existing account is only given the level (and no mail), so an invite can never
     * be used to reset someone else's password.
     */
    @Transactional
    public Map<String, Object> inviteAdmin(String actor, String email, String level, String firstName) {
        String address = email == null ? "" : email.trim().toLowerCase();
        if (!address.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid email address");
        }
        String l = com.booksy.platform.security.AdminAccess.normalise(level);
        if (l == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Level must be FULL, OPERATOR or SUPPORT");
        List<Map<String, Object>> existing = jdbc.queryForList("SELECT id, role FROM users WHERE LOWER(email) = ?", address);
        boolean created = false;
        if (existing.isEmpty()) {
            jdbc.update("INSERT INTO users (email, password_hash, first_name, role, is_active, email_verified, admin_level) "
                    + "VALUES (?, ?, ?, 'ADMIN', TRUE, TRUE, ?)",
                    address, "!invited-" + java.util.UUID.randomUUID(), firstName == null || firstName.isBlank() ? null : firstName.trim(), l);
            created = true;
        } else {
            String role = String.valueOf(existing.get(0).get("role"));
            // MULTI-ROLE: the role label is legacy; a customer-born account may own a salon or sit on a team.
            if (!"ADMIN".equals(role) && (!"CUSTOMER".equals(role)
                    || hasSalonMembership(((Number) existing.get(0).get("id")).longValue(), address))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That address belongs to a salon account; use another one");
            }
            jdbc.update("UPDATE users SET role = 'ADMIN', admin_level = ? WHERE LOWER(email) = ?", l, address);
        }
        if (accessCache != null) accessCache.evict();
        if (created && recovery != null) recovery.sendPasswordSetup(address);
        audit(actor, created ? "admin.invite" : "admin.grant", "user", address, l);
        return Map.of("email", address, "level", l, "mailSent", created && recovery != null);
    }

    /**
     * Promoting and demoting, so the next administrator is not made with a SQL console.
     *
     * An administrator cannot demote themselves: a platform with nobody able to reach the
     * back office is a support ticket to a hosting provider.
     */
    @Transactional
    public void setAdmin(String actor, long userId, boolean isAdmin) {
        List<String> emails = jdbc.queryForList("SELECT email FROM users WHERE id = ?", String.class, userId);
        if (emails.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        if (!isAdmin && emails.get(0).equalsIgnoreCase(actor)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot remove your own access");
        }
        if (isAdmin && hasSalonMembership(userId, emails.get(0))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That account owns or works at a salon; use another address");
        }
        if (!isAdmin) {
            Integer left = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND id <> ?", Integer.class, userId);
            if (left == null || left == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That is the last administrator");
            }
        }
        jdbc.update("UPDATE users SET role = ? WHERE id = ?", isAdmin ? "ADMIN" : "CUSTOMER", userId);
        audit(actor, isAdmin ? "admin.grant" : "admin.revoke", "user", String.valueOf(userId), emails.get(0));
    }

    /** Owns a salon, is on a team, or has an open team invitation: not an account that can become a back-office one. */
    private boolean hasSalonMembership(long userId, String email) {
        Integer n = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM businesses WHERE owner_id = ?) "
                + "+ (SELECT COUNT(*) FROM staff WHERE user_id = ? AND is_active = TRUE) "
                + "+ (SELECT COUNT(*) FROM staff_invites i WHERE LOWER(i.email) = LOWER(?) AND i.accepted_at IS NULL "
                + "AND i.revoked_at IS NULL AND i.expires_at > NOW())", Integer.class, userId, userId, email);
        return n != null && n > 0;
    }

    // ----- audit -----

    public List<Map<String, Object>> auditLog() {
        return auditLog(null, null, null, null, 300);
    }

    /** Everything an admin did on one record (e.g. a salon: its edits, staff, services, notes), newest first. */
    public List<Map<String, Object>> auditFor(String targetType, String targetId, int limit) {
        return jdbc.queryForList("SELECT actor_email, action, target_type, target_id, detail, created_at "
                + "FROM admin_audit WHERE target_type = ? AND target_id = ? ORDER BY created_at DESC LIMIT ?",
                targetType, targetId, Math.min(Math.max(limit, 1), 1000));
    }

    /** The trail, newest first, narrowed by actor / action prefix / free text / days back. */
    public List<Map<String, Object>> auditLog(String actor, String action, String q, Integer days, int limit) {
        StringBuilder sql = new StringBuilder("SELECT actor_email, action, target_type, target_id, detail, created_at "
                + "FROM admin_audit WHERE 1=1");
        List<Object> args = new java.util.ArrayList<>();
        if (actor != null && !actor.isBlank()) {
            sql.append(" AND LOWER(actor_email) = LOWER(?)");
            args.add(actor.trim());
        }
        if (action != null && !action.isBlank()) {
            sql.append(" AND action LIKE ?");
            args.add(action.trim().replace("%", "").replace("_", "\\_") + "%");
        }
        if (q != null && !q.isBlank()) {
            sql.append(" AND (LOWER(detail) LIKE ? OR LOWER(target_id) LIKE ? OR LOWER(action) LIKE ?)");
            String like = "%" + q.trim().toLowerCase().replace("%", "") + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (days != null && days > 0) {
            sql.append(" AND created_at >= NOW() - (? * INTERVAL '1 day')");
            args.add(Math.min(days, 3650));
        }
        sql.append(" ORDER BY created_at DESC LIMIT ").append(Math.max(1, Math.min(limit, 1000)));
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /**
     * Everything tied to one account, for a data-access request. No password hash, no tokens.
     * Reading personal data is itself written to the audit trail.
     */
    public Map<String, Object> exportUserData(String actor, long userId) {
        List<Map<String, Object>> users = jdbc.queryForList(
                "SELECT email, first_name, last_name, phone, role, is_active, email_verified, created_at "
                + "FROM users WHERE id = ?", userId);
        if (users.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "User not found");
        }
        Map<String, Object> account = users.get(0);
        String email = String.valueOf(account.get("email"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("account", account);
        out.put("clientRecords", jdbc.queryForList(
                "SELECT b.name AS salon, c.first_name, c.last_name, c.email, c.phone, c.birthday, c.gender, c.address, "
                + "c.city, c.country, c.allow_marketing_emails, c.allow_sms_notifications, c.status, c.created_at "
                + "FROM clients c LEFT JOIN businesses b ON b.id = c.business_id "
                + "WHERE LOWER(c.email) = LOWER(?) ORDER BY c.created_at", email));
        out.put("appointments", jdbc.queryForList(
                "SELECT b.name AS salon, a.appointment_date, a.start_time, a.service_name, a.status, "
                + "a.payment_status, a.price, a.created_at FROM appointments a "
                + "JOIN clients c ON c.id = a.client_id LEFT JOIN businesses b ON b.id = a.business_id "
                + "WHERE LOWER(c.email) = LOWER(?) ORDER BY a.appointment_date DESC LIMIT 2000", email));
        out.put("reviews", jdbc.queryForList(
                "SELECT b.name AS salon, r.rating, r.comment, r.created_at FROM reviews r "
                + "LEFT JOIN businesses b ON b.id = r.business_id WHERE r.user_id = ? ORDER BY r.created_at", userId));
        out.put("exportedAt", java.time.Instant.now().toString());
        audit(actor, "user.export", "user", String.valueOf(userId), "Data-access export");
        return out;
    }

    /** Never lets a failed write to the log fail the action it was recording. */
    void audit(String actor, String action, String targetType, String targetId, String detail) {
        // admin_audit.detail is varchar(500) and action/target_id are varchar(64). A longer value used to make this insert
        // fail, which aborts the surrounding transaction, so the edit itself was silently rolled back while the API
        // answered 204. Clip to the column limits so the audit can never take the real change down with it.
        if (detail != null && detail.length() > 480) detail = detail.substring(0, 477) + "...";
        if (action != null && action.length() > 64) action = action.substring(0, 64);
        if (targetId != null && targetId.length() > 64) targetId = targetId.substring(0, 64);
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, ?, ?, ?)", actor, action, targetType, targetId, detail);
        } catch (Exception e) {
            log.warn("Could not write audit row for {} {}: {}", action, targetId, e.toString());
        }
    }

    // ----- the number on the front page -----

    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("countries", count("SELECT COUNT(*) FROM supported_countries WHERE active = true"));
        out.put("businesses", count("SELECT COUNT(*) FROM businesses WHERE suspended_at IS NULL"));
        out.put("suspended", count("SELECT COUNT(*) FROM businesses WHERE suspended_at IS NOT NULL"));
        out.put("customers", count("SELECT COUNT(*) FROM users WHERE role = 'CUSTOMER'"));
        out.put("bookings30d",
                count("SELECT COUNT(*) FROM appointments WHERE appointment_date >= CURRENT_DATE - 30"));
        out.put("newBusinesses30d",
                count("SELECT COUNT(*) FROM businesses WHERE created_at >= now() - interval '30 days'"));
        out.put("newCustomers30d",
                count("SELECT COUNT(*) FROM users WHERE role = 'CUSTOMER' AND created_at >= now() - interval '30 days'"));
        // Per country, because "how are we doing" on a platform that operates in five of
        // them is five answers, not one.
        out.put("byCountry", jdbc.queryForList(
                "SELECT c.code, c.name, c.currency, "
                + "(SELECT COUNT(*) FROM businesses b WHERE b.country_code = c.code) AS businesses, "
                + "(SELECT COUNT(*) FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + " WHERE b.country_code = c.code AND a.appointment_date >= CURRENT_DATE - 30) AS bookings30d "
                + "FROM supported_countries c WHERE c.active = true ORDER BY c.name"));
        return out;
    }

    /** Days the trend chart may ask for: a week to a year, so the query stays cheap. */
    static int clampTrendDays(Integer days) {
        if (days == null) return 30;
        return Math.max(7, Math.min(365, days));
    }

    /**
     * One row per day for the dashboard chart: bookings by their appointment day, and new
     * customers and salons by sign-up day. Days with nothing are zero, not missing, so the
     * chart has no gaps to interpolate.
     */
    public Map<String, Object> trends(Integer requestedDays) {
        int days = clampTrendDays(requestedDays);
        List<Map<String, Object>> series = jdbc.queryForList(
                "SELECT to_char(d.day, 'YYYY-MM-DD') AS day, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.appointment_date = d.day) AS bookings, "
                + "(SELECT COUNT(*) FROM users u WHERE u.role = 'CUSTOMER' AND u.created_at::date = d.day) AS customers, "
                + "(SELECT COUNT(*) FROM businesses b WHERE b.created_at::date = d.day) AS businesses "
                + "FROM generate_series(CURRENT_DATE - (?::int - 1), CURRENT_DATE, interval '1 day') AS d(day) "
                + "ORDER BY d.day",
                days);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", days);
        out.put("series", series);
        return out;
    }

    private long count(String sql) {
        try {
            Long n = jdbc.queryForObject(sql, Long.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            // One broken count must not blank the whole dashboard.
            return 0;
        }
    }

    private static String str(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.isEmpty() ? null : v;
    }

    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    /**
     * A money rate off a JSON body: null when the caller did not send one (the SQL then
     * keeps whatever is stored), a validated non-negative decimal otherwise.
     *
     * <p>Rejects rather than clamps. A fee is the one number on this screen where being
     * quietly corrected is worse than being refused — "-5" or "1200" is a typo or a
     * percent/fraction mix-up, and either way the admin needs to see it, not discover it
     * in a payout report.
     */
    private static BigDecimal fee(Object raw, String field, BigDecimal max) {
        String v = str(raw);
        if (v == null) return null;
        BigDecimal d;
        try {
            d = new BigDecimal(v);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must be a number");
        }
        if (d.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " cannot be negative");
        }
        if (max != null && d.compareTo(max) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " cannot exceed " + max);
        }
        return d;
    }
}
