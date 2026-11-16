package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.api.AccessTokenApi;
import com.booksy.notification.api.PlatformMessageApi;

/**
 * Reaching people, and standing in their shoes.
 *
 * Two things that have nothing in common except that both are how a platform team talks
 * to the people using it: sending one message to a defined group, and opening the product
 * as one particular account to see what they are seeing.
 *
 * Both are loud in the audit trail on purpose. A broadcast cannot be recalled and an
 * impersonation is a real session as a real person; neither should be possible to do
 * quietly.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformBroadcastService {

    /**
     * Who a broadcast can go to. Deliberately a fixed list rather than free-form SQL:
     * a back office that can send mail to the result of an arbitrary query is one typo
     * away from mailing everybody.
     */
    /**
     * The latest consent_log decision of type {@code type} for the user aliased {@code u}
     * (matched by email, since profile/unsubscribe opt-outs are logged without a user id).
     * consent_log is authoritative; clients.allow_marketing_emails is per-salon CRM data.
     */
    private static String latestConsent(String type) {
        return "(SELECT c.granted FROM consent_log c WHERE LOWER(c.email) = LOWER(u.email) "
                + "AND c.consent_type = '" + type + "' ORDER BY c.created_at DESC, c.id DESC LIMIT 1)";
    }

    /** Promotional mail to customers needs a recorded opt-in; no record means no consent. */
    private static final String CUSTOMER_OPTED_IN = " AND " + latestConsent("marketing_email") + " IS TRUE";

    private static final Map<String, String> AUDIENCES = Map.of(
            "salon-owners",
            "SELECT DISTINCT u.email FROM users u JOIN businesses b ON b.owner_id = u.id "
            + "WHERE u.is_active AND b.suspended_at IS NULL",

            "salon-owners-stalled",
            "SELECT DISTINCT u.email FROM users u JOIN businesses b ON b.owner_id = u.id "
            + "WHERE u.is_active AND b.suspended_at IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.business_id = b.id) "
            + "AND " + latestConsent("owner_tips") + " IS NOT FALSE",

            "customers",
            "SELECT DISTINCT u.email FROM users u WHERE u.role = 'CUSTOMER' AND u.is_active "
            + "AND u.email NOT LIKE '%@booqi.invalid'" + CUSTOMER_OPTED_IN,

            "customers-active",
            "SELECT DISTINCT u.email FROM users u WHERE u.role = 'CUSTOMER' AND u.is_active "
            + "AND EXISTS (SELECT 1 FROM appointments a WHERE LOWER(a.client_email) = LOWER(u.email) "
            + "            AND a.appointment_date >= CURRENT_DATE - 90)" + CUSTOMER_OPTED_IN,

            "customers-lapsed",
            "SELECT DISTINCT u.email FROM users u WHERE u.role = 'CUSTOMER' AND u.is_active "
            + "AND EXISTS (SELECT 1 FROM appointments a WHERE LOWER(a.client_email) = LOWER(u.email)) "
            + "AND NOT EXISTS (SELECT 1 FROM appointments a WHERE LOWER(a.client_email) = LOWER(u.email) "
            + "                AND a.appointment_date >= CURRENT_DATE - 120)" + CUSTOMER_OPTED_IN);

    /** Promotional audiences and the consent their unsubscribe link withdraws; service mail has no link. */
    private static final Map<String, String> UNSUBSCRIBE_TYPE = Map.of(
            "customers", "marketing_email",
            "customers-active", "marketing_email",
            "customers-lapsed", "marketing_email",
            "salon-owners-stalled", "owner_tips");

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;
    private final PlatformMessageApi messages;
    private final AccessTokenApi accessTokens;

    /** The audiences, with how many people are in each one right now. */
    public List<Map<String, Object>> audiences(String countryCode) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String key : AUDIENCES.keySet().stream().sorted().toList()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", key);
            row.put("size", recipients(key, countryCode).size());
            out.add(row);
        }
        return out;
    }

    /**
     * Send it.
     *
     * The count comes back rather than a fire-and-forget acknowledgement, because the
     * first question after pressing the button is always "how many did that go to".
     */
    public Map<String, Object> send(String actor, String audience, String countryCode,
                                    String subject, String body, boolean alsoPush) {
        if (subject == null || subject.isBlank() || body == null || body.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A broadcast needs a subject and a body");
        }
        List<String> emails = recipients(audience, countryCode);
        if (emails.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That audience is empty right now");
        }

        int queued = messages.broadcastEmail(emails, subject, body, UNSUBSCRIBE_TYPE.get(audience));
        int pushed = alsoPush ? messages.broadcastPush(emails, subject, body) : 0;

        admin.audit(actor, "broadcast.send", "audience", audience,
                queued + " emails" + (alsoPush ? ", " + pushed + " pushes" : "") + " — " + subject);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audience", audience);
        out.put("recipients", emails.size());
        out.put("queued", queued);
        out.put("pushed", pushed);
        return out;
    }

    List<String> recipients(String audience, String countryCode) {
        String sql = AUDIENCES.get(audience);
        if (sql == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown audience");
        try {
            if (countryCode != null && !countryCode.isBlank()) {
                // Scoping by country means "people connected to a business in it": a
                // customer has no country of their own, only the salons they book.
                String scoped = "SELECT DISTINCT e.email FROM (" + sql + ") e "
                        + "WHERE EXISTS (SELECT 1 FROM businesses b WHERE b.country_code = ? AND ("
                        + "  b.owner_id IN (SELECT id FROM users WHERE LOWER(email) = LOWER(e.email)) "
                        + "  OR EXISTS (SELECT 1 FROM appointments a WHERE a.business_id = b.id "
                        + "             AND LOWER(a.client_email) = LOWER(e.email))))";
                return jdbc.queryForList(scoped, String.class, countryCode.toUpperCase());
            }
            return jdbc.queryForList(sql, String.class);
        } catch (Exception e) {
            log.warn("Could not build audience {}: {}", audience, e.toString());
            return List.of();
        }
    }

    // ----- standing in someone's shoes -----

    /**
     * A real session as a real user, for the calls that cannot be answered any other way.
     *
     * Support is regularly told "the button is not there" about a screen nobody else can
     * reproduce. The alternatives are asking for their password or guessing; this is the
     * honest version, and the audit row it writes names the administrator, the account and
     * the reason before the token is minted.
     *
     * The reason is required. A support tool whose most sensitive action needs no
     * justification is one nobody can review afterwards.
     */
    public Map<String, Object> impersonate(String actor, long userId, String reason) {
        if (reason == null || reason.trim().length() < 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Say why you are opening this account. It goes in the audit trail.");
        }
        Map<String, Object> user;
        try {
            user = jdbc.queryForMap("SELECT id, email, role FROM users WHERE id = ?", userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        String email = String.valueOf(user.get("email"));
        if ("ADMIN".equalsIgnoreCase(String.valueOf(user.get("role")))) {
            // One administrator taking another's session is not support, and it would let
            // an audit trail be written under somebody else's name.
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Administrator accounts cannot be opened this way.");
        }

        admin.audit(actor, "user.impersonate", "user", String.valueOf(userId), email + " — " + reason.trim());

        AccessTokenApi.IssuedToken issued = accessTokens.issueFor(email);
        if (issued == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", issued.token());
        out.put("email", issued.email());
        out.put("role", issued.role());
        out.put("businessId", issued.businessId());
        return out;
    }
}
