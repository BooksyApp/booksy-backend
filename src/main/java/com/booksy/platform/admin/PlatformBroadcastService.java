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

    /**
     * R02 G4: a customer the salon brought is the salon's, not booqi's audience. Someone who
     * has booked, and every one of whose bookings came through a salon's own channel (its link,
     * its QR code, entered by the salon in the hub, or by booqi's admin on the salon's behalf)
     * never gets booqi's marketing. A booking through the API (booqi's own app) keeps them. One booking
     * through booqi (the marketplace, or the generic "web" / unknown of older rows) is enough to
     * stay; so is having no booking at all (they signed up on booqi).
     */
    private static final String NOT_SALON_BROUGHT =
            " AND NOT (EXISTS (SELECT 1 FROM appointments sb WHERE LOWER(sb.client_email) = LOWER(u.email)) "
            + "AND NOT EXISTS (SELECT 1 FROM appointments sb WHERE LOWER(sb.client_email) = LOWER(u.email) "
            + "AND (sb.booking_source IS NULL OR sb.booking_source NOT IN ('web_link', 'qr', 'hub', 'admin'))))";

    /** Promotional mail to customers needs a recorded opt-in; no record means no consent. */
    private static final String CUSTOMER_OPTED_IN =
            " AND " + latestConsent("marketing_email") + " IS TRUE" + NOT_SALON_BROUGHT;

    /**
     * R02 G4: a platform broadcast never carries one salon's offer: no link to a salon page and
     * no salon's promo code. (Salon offers reach a salon's own clients through that salon's
     * campaigns, which are limited to its own client list.)
     */
    private static final java.util.regex.Pattern SALON_LINK =
            java.util.regex.Pattern.compile("(?i)(/salon/[^\\s\"'<>)]+|/s/[a-z0-9_-]+|[?&]promo=)");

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
        String salonSpecific = salonSpecific(subject + "\n" + body);
        if (salonSpecific != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A booqi broadcast cannot promote one salon (" + salonSpecific + "). "
                    + "Salons reach their own clients with their own campaigns.");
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

    // ----- test send to the signed-in admin's own address -----

    static final int TEST_LIMIT_PER_HOUR = 5;
    static final String TEST_ACTION = "broadcast.test";
    private static final String DEFAULT_TEST_SUBJECT = "booqi kütləvi mesaj: sınaq";
    private static final String DEFAULT_TEST_TEXT = "Bu, kütləvi mesajın sınaq göndərişidir. Yalnız sizə gəlir.";

    /**
     * The same composed message as a real broadcast (same layout, same footer for the audience's consent type), sent to
     * ONE address: the signed-in admin's own e-mail. The address never comes from the request. At most
     * {@value #TEST_LIMIT_PER_HOUR} per admin per hour (429). Audited; the audit row is also the "last test" marker that
     * {@link #testStatus()} reads, so a failed send does not unlock the real send.
     */
    public Map<String, Object> sendTest(String actorEmail, String channel, String subject, String text, String audience) {
        if (channel != null && !channel.isBlank() && !"EMAIL".equalsIgnoreCase(channel.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sınaq yalnız e-poçt kanalı ilə göndərilir");
        }
        if (actorEmail == null || !actorEmail.contains("@") || actorEmail.contains("@booqi.invalid")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sınaq göndərmək üçün öz e-poçt ünvanınızla daxil olmalısınız");
        }
        if (audience != null && !audience.isBlank() && !AUDIENCES.containsKey(audience)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bilinməyən auditoriya");
        }
        String subj = subject == null || subject.isBlank() ? DEFAULT_TEST_SUBJECT : subject.trim();
        String body = text == null || text.isBlank() ? DEFAULT_TEST_TEXT : text;
        String salonSpecific = salonSpecific(subj + "\n" + body);
        if (salonSpecific != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Kütləvi mesaj bir salonu təbliğ edə bilməz (" + salonSpecific + ")");
        }
        Integer recent = jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action = ? AND actor_email = ? "
                + "AND created_at > now() - interval '1 hour'", Integer.class, TEST_ACTION, actorEmail);
        if (recent != null && recent >= TEST_LIMIT_PER_HOUR) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Saatda ən çox " + TEST_LIMIT_PER_HOUR + " sınaq göndərmək olar. Bir az sonra yenidən cəhd edin.");
        }
        boolean ok = false;
        try {
            ok = messages.broadcastEmail(List.of(actorEmail), subj, body,
                    audience == null || audience.isBlank() ? null : UNSUBSCRIBE_TYPE.get(audience)) > 0;
        } catch (Exception e) {
            log.warn("broadcast test send failed: {}", e.toString());
        }
        admin.audit(actorEmail, TEST_ACTION, "admin", null, (ok ? "ok" : "fail") + " — " + subj);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("to", actorEmail);
        out.put("channel", "EMAIL");
        out.put("remainingThisHour", Math.max(0, TEST_LIMIT_PER_HOUR - (recent == null ? 0 : recent) - 1));
        return out;
    }

    /** {lastTestAt, lastTestOk, by}: the most recent test by any admin; nulls (and false) before the first one. */
    public Map<String, Object> testStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT actor_email, created_at, detail FROM admin_audit "
                + "WHERE action = ? ORDER BY id DESC LIMIT 1", TEST_ACTION);
        if (rows.isEmpty()) {
            out.put("lastTestAt", null);
            out.put("lastTestOk", false);
            out.put("by", null);
            return out;
        }
        Map<String, Object> r = rows.get(0);
        java.sql.Timestamp at = (java.sql.Timestamp) r.get("created_at");
        String detail = r.get("detail") == null ? "" : r.get("detail").toString();
        out.put("lastTestAt", at.toInstant().toString());
        out.put("lastTestOk", detail.startsWith("ok"));
        out.put("by", r.get("actor_email"));
        return out;
    }

    /** What makes this text one salon's offer (a salon link, a salon's promo code), or null. */
    String salonSpecific(String text) {
        java.util.regex.Matcher m = SALON_LINK.matcher(text);
        if (m.find()) return "salon link " + m.group(1);
        String upper = text.toUpperCase(java.util.Locale.ROOT);
        try {
            for (String code : jdbc.queryForList(
                    "SELECT DISTINCT UPPER(code) FROM promo_codes WHERE active AND LENGTH(code) >= 4", String.class)) {
                if (java.util.regex.Pattern.compile("(?<![A-Z0-9])" + java.util.regex.Pattern.quote(code) + "(?![A-Z0-9])")
                        .matcher(upper).find()) {
                    return "promo code " + code;
                }
            }
        } catch (Exception e) {
            // No promo table to check against: the link rule above still applies.
            log.warn("broadcast promo-code check skipped: {}", e.toString());
        }
        return null;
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
