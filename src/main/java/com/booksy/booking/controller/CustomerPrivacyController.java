package com.booksy.booking.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.ClientService;

/**
 * customer-app #6: the privacy rights a customer can exercise themselves.
 *
 * Consent (allow_marketing_emails, allow_sms_notifications), export and erasure all
 * already existed — but only through /api/clients, which is salon-scoped: the salon
 * could set the customer's consent and export their data, while the customer, whose
 * data it is, could do neither. Consent matters more now that marketing campaigns
 * filter recipients by exactly those two columns (#509), and GDPR gives the data
 * subject, not the salon, the right of access and erasure.
 *
 * Everything here is keyed by the authenticated email across every clients row that
 * carries it: a customer is a client of each salon they have visited, and "stop
 * marketing to me" or "delete my data" does not mean "at this one salon".
 */
@com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.USER, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "account", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Nest(key = "profile", kind = com.booksy.platform.ids.api.PublicIdKind.CLIENT), @com.booksy.platform.ids.api.IdsOut.Nest(key = "appointments", kind = com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)})
@RestController
@RequestMapping("/api/customer/privacy")
@RequiredArgsConstructor
public class CustomerPrivacyController {

    private final JdbcTemplate jdbc;
    private final ClientService clientService;
    private final com.booksy.platform.consent.ConsentLogService consentLog;

    private static final String LIVE = " AND status NOT IN ('DELETED','ERASED')";

    @GetMapping("/consent")
    public Map<String, Object> getConsent(Authentication auth) {
        String email = requireEmail(auth);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE allow_marketing_emails IS TRUE) AS email_yes, "
                + "COUNT(*) FILTER (WHERE allow_sms_notifications IS TRUE) AS sms_yes "
                + "FROM clients WHERE LOWER(email) = LOWER(?)" + LIVE,
                email);
        long total = num(row.get("total"));

        Map<String, Object> out = new LinkedHashMap<>();
        // Unanimous-or-no: the honest answer to "may we contact you" is no unless every
        // record says yes, so a partially-consented customer is never shown as opted in.
        out.put("allowMarketingEmails", total > 0 && num(row.get("email_yes")) == total);
        out.put("allowSmsNotifications", total > 0 && num(row.get("sms_yes")) == total);
        // A customer asking about their data deserves to know the answer is not "one salon".
        out.put("salonCount", total);
        return out;
    }

    @PutMapping("/consent")
    public Map<String, Object> updateConsent(Authentication auth, @RequestBody Map<String, Object> body) {
        String email = requireEmail(auth);
        Boolean marketing = asBool(body.get("allowMarketingEmails"));
        Boolean sms = asBool(body.get("allowSmsNotifications"));
        if (marketing == null && sms == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "allowMarketingEmails or allowSmsNotifications is required");
        }
        // COALESCE so sending one flag does not silently clear the other.
        jdbc.update(
                "UPDATE clients SET allow_marketing_emails = COALESCE(?, allow_marketing_emails), "
                + "allow_sms_notifications = COALESCE(?, allow_sms_notifications), updated_at = NOW() "
                + "WHERE LOWER(email) = LOWER(?)" + LIVE,
                marketing, sms, email);
        // ENG-2: every change of mind is written down, with when and from where.
        if (marketing != null) consentLog.record(null, email, null, "marketing_email", marketing, null, "web_profile");
        if (sms != null) consentLog.record(null, email, null, "marketing_sms", sms, null, "web_profile");
        return getConsent(auth);
    }

    /** GDPR right of access: everything every salon holds about this customer. */
    @GetMapping("/export")
    public Map<String, Object> export(Authentication auth) {
        String email = requireEmail(auth);
        List<Map<String, Object>> perSalon = new ArrayList<>();
        for (Long id : clientIds(email)) {
            Map<String, Object> one = clientService.export(id);
            one.put("businessName", businessNameOf(id));
            perSalon.add(one);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("email", email);
        out.put("account", jdbc.queryForList(
                "SELECT id, email, first_name, last_name, phone, role, created_at FROM users "
                + "WHERE LOWER(email) = LOWER(?)", email));
        out.put("salons", perSalon);
        out.put("exportedAt", java.time.Instant.now().toString());
        return out;
    }

    /**
     * GDPR right to erasure. Irreversible, so it needs the caller to say so explicitly:
     * a stray POST from a mis-wired screen must not wipe someone's account. Financial
     * records survive by design (ClientService.erasePersonalData keeps sales for
     * accounting) — erasure strips identity, it does not rewrite the books.
     */
    @PostMapping("/erase")
    public Map<String, Object> erase(Authentication auth, @RequestBody(required = false) Map<String, Object> body) {
        String email = requireEmail(auth);
        Object confirm = body == null ? null : body.get("confirm");
        if (!"ERASE".equals(confirm)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This permanently deletes your personal data. Send {\"confirm\":\"ERASE\"} to proceed.");
        }
        List<Long> ids = clientIds(email);
        for (Long id : ids) {
            clientService.erasePersonalData(id);
        }
        // The login itself has to go too, otherwise the customer can sign back in to an
        // account whose data was erased and the erasure is only half-done.
        jdbc.update("DELETE FROM refresh_tokens WHERE user_id IN "
                + "(SELECT id FROM users WHERE LOWER(email) = LOWER(?))", email);
        jdbc.update("UPDATE users SET first_name = 'Erased', last_name = NULL, phone = NULL, "
                + "password_hash = 'ERASED', is_active = FALSE, updated_at = NOW(), "
                + "email = CONCAT('erased+', id, '@invalid.local') "
                + "WHERE LOWER(email) = LOWER(?)", email);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("erasedSalonRecords", ids.size());
        out.put("message", "Your personal data has been erased. This session is no longer valid.");
        return out;
    }

    private List<Long> clientIds(String email) {
        return jdbc.queryForList(
                "SELECT id FROM clients WHERE LOWER(email) = LOWER(?)" + LIVE, Long.class, email);
    }

    private String businessNameOf(Long clientId) {
        try {
            return jdbc.queryForObject(
                    "SELECT b.name FROM businesses b JOIN clients c ON c.business_id = b.id WHERE c.id = ?",
                    String.class, clientId);
        } catch (Exception e) {
            return null; // an export must not fail because one salon row lost its business
        }
    }

    private static String requireEmail(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    private static Boolean asBool(Object o) {
        return o instanceof Boolean b ? b : null;
    }
}
