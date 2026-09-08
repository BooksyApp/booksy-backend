package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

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

    private final JdbcTemplate jdbc;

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
        jdbc.update(
                "INSERT INTO supported_countries (code, name, currency, currency_symbol, dial_code, "
                + "default_locale, default_timezone, active) VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, currency = EXCLUDED.currency, "
                + "currency_symbol = EXCLUDED.currency_symbol, dial_code = EXCLUDED.dial_code, "
                + "default_locale = EXCLUDED.default_locale, default_timezone = EXCLUDED.default_timezone, "
                + "active = EXCLUDED.active",
                code.toUpperCase(), str(body.get("name")), currency.toUpperCase(),
                str(body.get("currencySymbol")), str(body.get("dialCode")),
                str(body.get("defaultLocale")), str(body.get("defaultTimezone")),
                body.get("active") == null || Boolean.TRUE.equals(body.get("active")));
        return jdbc.queryForMap("SELECT * FROM supported_countries WHERE code = ?", code.toUpperCase());
    }

    /**
     * Turning a country off stops new salons being created there and hides it from the
     * apps. It does not touch the salons already in it — a country toggled off by mistake
     * would otherwise cancel a working business's bookings.
     */
    @Transactional
    public void setCountryActive(String code, boolean active) {
        int rows = jdbc.update("UPDATE supported_countries SET active = ? WHERE code = ?", active, code.toUpperCase());
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Country not found");
    }

    // ----- businesses -----

    public List<Map<String, Object>> businesses(String query, String country, String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT b.id, b.name, b.address, b.country_code, b.currency, b.status, b.created_at, "
                + "b.suspended_at, b.suspended_reason, b.online_booking_enabled, b.category, "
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
    public void setBusinessSuspended(long id, boolean suspended, String reason) {
        int rows = suspended
                ? jdbc.update("UPDATE businesses SET suspended_at = now(), suspended_reason = ?, "
                        + "online_booking_enabled = false WHERE id = ?", reason, id)
                : jdbc.update("UPDATE businesses SET suspended_at = NULL, suspended_reason = NULL, "
                        + "online_booking_enabled = true WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        log.info("Business {} {} by platform admin", id, suspended ? "suspended" : "restored");
    }

    /** Moving a salon to a country also moves it to that country's money. */
    @Transactional
    public void setBusinessCountry(long id, String code) {
        List<Map<String, Object>> country = jdbc.queryForList(
                "SELECT currency FROM supported_countries WHERE code = ?", code.toUpperCase());
        if (country.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That country is not supported");
        }
        jdbc.update("UPDATE businesses SET country_code = ?, currency = ? WHERE id = ?",
                code.toUpperCase(), country.get(0).get("currency"), id);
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
                + "u.is_active, u.referral_code, "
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
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /**
     * Blocking an account rather than deleting it.
     *
     * Deletion is the customer's own right (App settings → Delete my data), and it erases
     * their record at every salon. An administrator blocking abuse wants the account
     * unusable, not the salons' books rewritten.
     */
    @Transactional
    public void setCustomerActive(long userId, boolean active) {
        int rows = jdbc.update("UPDATE users SET is_active = ? WHERE id = ? AND role = 'CUSTOMER'",
                active, userId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
        log.info("Customer {} {} by platform admin", userId, active ? "unblocked" : "blocked");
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
}
