package com.booksy.growth.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * salon-hub #46: MarketingPage was 100% static demo data with no backend at all. This is
 * the backend.
 *
 * Campaigns target a <em>segment</em>, not a hand-picked list, because the two things a
 * salon actually wants are "win back the people who stopped coming" and "look after the
 * people who spend the most". Both are queries; a copied list is stale the day after.
 *
 * <p><b>Consent is not optional.</b> #47 added allow_marketing_emails and
 * allow_sms_notifications, and a marketing send is exactly the thing those flags exist to
 * govern. A client who has not opted in is never a recipient — and because a NULL flag
 * means "never asked", not "yes", only an explicit true qualifies.
 */
@Service
@Slf4j
public class MarketingCampaignService {

    /**
     * A client of this business who has not completed a visit in 90 days, but has completed
     * one before — otherwise this is just "everyone who ever registered", which is a
     * different and much less useful audience.
     *
     * Matched on client_id where the appointment carries one and on email otherwise:
     * appointments.client_id is only populated where the caller supplied it, so a join on
     * it alone would quietly miss most history.
     */
    private static final String LAPSED_90D =
            "SELECT c.id, c.email, c.phone FROM clients c "
            + "WHERE c.business_id = ? AND c.status NOT IN ('DELETED','ERASED') "
            + "AND EXISTS (SELECT 1 FROM appointments a WHERE a.business_id = c.business_id "
            + "            AND a.status = 'COMPLETED' "
            + "            AND (a.client_id = c.id OR (c.email IS NOT NULL AND LOWER(a.client_email) = LOWER(c.email)))) "
            + "AND NOT EXISTS (SELECT 1 FROM appointments a2 WHERE a2.business_id = c.business_id "
            + "            AND a2.status = 'COMPLETED' AND a2.appointment_date >= CURRENT_DATE - INTERVAL '90 days' "
            + "            AND (a2.client_id = c.id OR (c.email IS NOT NULL AND LOWER(a2.client_email) = LOWER(c.email))))";

    /** R02 L-10: the same audience at 60 days, for an earlier win-back than LAPSED_90D. */
    private static final String LAPSED_60D = LAPSED_90D.replace("'90 days'", "'60 days'");

    /** W2-51: clients whose birthday falls in the current calendar month (birthday template). */
    private static final String BIRTHDAY_THIS_MONTH =
            "SELECT c.id, c.email, c.phone FROM clients c "
            + "WHERE c.business_id = ? AND c.status NOT IN ('DELETED','ERASED') "
            + "AND c.birthday IS NOT NULL AND EXTRACT(MONTH FROM c.birthday) = EXTRACT(MONTH FROM CURRENT_DATE)";

    /** W2-51: every live client (holiday templates). Consent is applied by preview and queue, as for any segment. */
    private static final String ALL_CLIENTS =
            "SELECT c.id, c.email, c.phone FROM clients c "
            + "WHERE c.business_id = ? AND c.status NOT IN ('DELETED','ERASED')";

    /** FG-W2-08: the lapsed audience at any number of days (win-back automation). */
    public List<Map<String, Object>> lapsedClients(long businessId, int days) {
        return jdbc.queryForList(LAPSED_90D.replace("'90 days'", "'" + days + " days'"), businessId);
    }

    /** Ranked by money actually collected — completed sales only, never booked-but-unpaid. */
    private static final String TOP_SPENDERS =
            "SELECT c.id, c.email, c.phone, COALESCE(SUM(s.total), 0) AS spent FROM clients c "
            + "LEFT JOIN sales s ON s.client_id = c.id AND s.business_id = c.business_id AND s.status = 'COMPLETED' "
            + "WHERE c.business_id = ? AND c.status NOT IN ('DELETED','ERASED') "
            + "GROUP BY c.id, c.email, c.phone HAVING COALESCE(SUM(s.total), 0) > 0 "
            + "ORDER BY spent DESC LIMIT 100";

    /** Sent / still-waiting counts: a big campaign is spread over days by the daily caps. */
    private static final String PROGRESS =
            "(SELECT COUNT(*) FROM marketing_campaign_recipients r WHERE r.campaign_id = m.id AND r.status = 'SENT') AS sent_count, "
            + "(SELECT COUNT(*) FROM marketing_campaign_recipients r WHERE r.campaign_id = m.id AND r.status = 'QUEUED') AS queued_count ";

    private final JdbcTemplate jdbc;

    public MarketingCampaignService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> list(long businessId) {
        return jdbc.queryForList(
                "SELECT id, business_id, name, channel, segment, subject, body, status, "
                + "scheduled_at, sent_at, recipient_count, created_at, " + PROGRESS
                + "FROM marketing_campaigns m WHERE business_id = ? ORDER BY created_at DESC", businessId)
                .stream().map(MarketingCampaignService::toDto).toList();
    }

    /**
     * How many people this campaign would reach, before committing to it. Reported both
     * ways on purpose: a salon that sees "40 in segment, 6 reachable" learns it has a
     * consent problem, which "6 recipients" alone would hide.
     */
    public Map<String, Object> preview(long businessId, String segment, String channel) {
        List<Map<String, Object>> members = resolveSegment(businessId, segment);
        long reachable = members.stream().filter(m -> hasContact(m, channel)).count();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment", segment);
        out.put("channel", channel);
        out.put("segmentSize", members.size());
        out.put("reachable", reachable);
        return out;
    }

    /** The values the table's CHECK constraints accept (V73). */
    static final java.util.Set<String> CHANNELS = java.util.Set.of("EMAIL", "SMS");
    static final java.util.Set<String> SEGMENTS = java.util.Set.of("LAPSED_60D", "LAPSED_90D", "TOP_SPENDERS", "BIRTHDAY_THIS_MONTH", "ALL_CLIENTS");
    static final String TAG_SEGMENT_PREFIX = "TAG:";

    @Transactional
    public Map<String, Object> create(long businessId, Map<String, Object> body) {
        String channel = req(body.get("channel"), "channel is required").toUpperCase();
        String segment = req(body.get("segment"), "segment is required").toUpperCase();
        String name = req(body.get("name"), "name is required");
        String text = req(body.get("body"), "body is required");
        // H-06: an unknown value was a 409 "data integrity" from the CHECK constraint.
        if (!CHANNELS.contains(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown channel: " + channel);
        }
        if (!SEGMENTS.contains(segment) && !segment.startsWith(TAG_SEGMENT_PREFIX)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown segment: " + segment);
        }

        Long id = jdbc.queryForObject(
                "INSERT INTO marketing_campaigns (business_id, name, channel, segment, subject, body, status) "
                + "VALUES (?,?,?,?,?,?, 'DRAFT') RETURNING id",
                Long.class, businessId, name, channel, segment,
                body.get("subject") == null ? null : body.get("subject").toString(), text);
        return findById(id);
    }

    /**
     * Materialise the recipient list and hand the campaign off for delivery.
     *
     * The list is written down rather than recomputed at send time: a segment moves, and
     * "who did we actually contact" has to stay answerable afterwards.
     *
     * Delivery itself is not wired here. notification.email.enabled defaults to false and
     * the sending domain has no SPF/DKIM/DMARC (backend #496), so pretending a send
     * succeeded would be the same lie this page shipped with. Recipients are QUEUED and
     * the campaign says so.
     */
    @Transactional
    public Map<String, Object> queue(long businessId, long campaignId) {
        Map<String, Object> campaign = findById(campaignId);
        if (!String.valueOf(campaign.get("businessId")).equals(String.valueOf(businessId))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaign not found");
        }
        if (!"DRAFT".equals(campaign.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a draft campaign can be queued");
        }

        String channel = String.valueOf(campaign.get("channel"));
        List<Map<String, Object>> members = resolveSegment(businessId, String.valueOf(campaign.get("segment")));

        int queued = 0;
        for (Map<String, Object> m : members) {
            boolean reachable = hasContact(m, channel);
            jdbc.update(
                    "INSERT INTO marketing_campaign_recipients (campaign_id, client_id, email, phone, status, error) "
                    + "VALUES (?,?,?,?,?,?) ON CONFLICT (campaign_id, client_id) DO NOTHING",
                    campaignId, m.get("id"), m.get("email"), m.get("phone"),
                    reachable ? "QUEUED" : "SKIPPED",
                    reachable ? null : ("EMAIL".equals(channel)
                            ? "No email address, or marketing email consent not given"
                            : "No phone number, or SMS consent not given"));
            if (reachable) queued++;
        }

        jdbc.update("UPDATE marketing_campaigns SET status = 'QUEUED', recipient_count = ?, updated_at = NOW() "
                + "WHERE id = ?", queued, campaignId);
        return findById(campaignId);
    }

    public List<Map<String, Object>> recipients(long campaignId) {
        // No id: an internal row, never exposed (UUID phase 2); client_id is flipped to its UUID.
        return jdbc.queryForList(
                "SELECT client_id, email, phone, status, error FROM marketing_campaign_recipients "
                + "WHERE campaign_id = ? ORDER BY status, id", campaignId);
    }

    // ── internals ────────────────────────────────────────────────────────────

    /** FG-W2-05: {@code TAG:<tag public id>} — the clients this salon has put that tag on. */
    private List<Map<String, Object>> resolveSegment(long businessId, String segment) {
        if (segment.startsWith(TAG_SEGMENT_PREFIX)) {
            return tagMembers(businessId, segment.substring(TAG_SEGMENT_PREFIX.length()));
        }
        return switch (segment) {
            case "LAPSED_60D" -> jdbc.queryForList(LAPSED_60D, businessId);
            case "LAPSED_90D" -> jdbc.queryForList(LAPSED_90D, businessId);
            case "TOP_SPENDERS" -> jdbc.queryForList(TOP_SPENDERS, businessId);
            case "BIRTHDAY_THIS_MONTH" -> jdbc.queryForList(BIRTHDAY_THIS_MONTH, businessId);
            case "ALL_CLIENTS" -> jdbc.queryForList(ALL_CLIENTS, businessId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown segment: " + segment);
        };
    }

    private List<Map<String, Object>> tagMembers(long businessId, String tagPublicId) {
        java.util.UUID publicId;
        try {
            publicId = java.util.UUID.fromString(tagPublicId);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown segment: " + tagPublicId);
        }
        List<Long> tagIds = jdbc.queryForList(
                "SELECT id FROM client_tags WHERE business_id = ? AND public_id = ?", Long.class, businessId, publicId);
        if (tagIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown tag segment");
        }
        return jdbc.queryForList(
                "SELECT c.id, c.email, c.phone FROM clients c JOIN client_tag_links l ON l.client_id = c.id "
                + "WHERE c.business_id = ? AND l.tag_id = ? AND c.status NOT IN ('DELETED','ERASED')",
                businessId, tagIds.get(0));
    }

    /**
     * #47: a contact detail is not permission. Both must be present, and a NULL consent
     * flag means the client was never asked — which is not a yes.
     */
    private boolean hasContact(Map<String, Object> member, String channel) {
        Object clientId = member.get("id");
        if (clientId == null) return false;
        String column = "EMAIL".equals(channel) ? "allow_marketing_emails" : "allow_sms_notifications";
        String contact = "EMAIL".equals(channel) ? "email" : "phone";
        Boolean ok = jdbc.query(
                "SELECT (" + column + " IS TRUE AND " + contact + " IS NOT NULL AND " + contact + " <> '') "
                + "FROM clients WHERE id = ?",
                rs -> rs.next() && rs.getBoolean(1), clientId);
        return Boolean.TRUE.equals(ok);
    }

    private Map<String, Object> findById(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, business_id, name, channel, segment, subject, body, status, "
                + "scheduled_at, sent_at, recipient_count, created_at, " + PROGRESS
                + "FROM marketing_campaigns m WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaign not found");
        return toDto(rows.get(0));
    }

    private static Map<String, Object> toDto(Map<String, Object> r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", r.get("id"));
        d.put("businessId", r.get("business_id"));
        d.put("name", r.get("name"));
        d.put("channel", r.get("channel"));
        d.put("segment", r.get("segment"));
        d.put("subject", r.get("subject"));
        d.put("body", r.get("body"));
        d.put("status", r.get("status"));
        d.put("scheduledAt", str(r.get("scheduled_at")));
        d.put("sentAt", str(r.get("sent_at")));
        d.put("recipientCount", r.get("recipient_count"));
        d.put("createdAt", str(r.get("created_at")));
        d.put("sentCount", r.get("sent_count"));
        d.put("queuedCount", r.get("queued_count"));
        return d;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static String req(Object o, String message) {
        String s = o == null ? "" : o.toString().trim();
        if (s.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        return s;
    }

    /**
     * FG-W4-10: what a sent campaign brought back. A booking or a completed sale counts when it
     * was made by a client who was sent the campaign, within 14 days after that client's send.
     * Clicks are counted from the tracked link in each message (people who clicked, and total clicks);
     * opens are not tracked.
     */
    public Map<String, Object> results(long businessId, long campaignId) {
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM marketing_campaigns WHERE id = ? AND business_id = ?",
                Integer.class, campaignId, businessId);
        if (owned == null || owned == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaign not found");
        }
        Map<String, Object> out = new LinkedHashMap<>(jdbc.queryForMap(
                "SELECT "
                + "(SELECT COUNT(*) FROM marketing_campaign_recipients r WHERE r.campaign_id = ? AND r.status = 'SENT') AS sent, "
                + "(SELECT COUNT(*) FROM marketing_campaign_recipients r WHERE r.campaign_id = ? AND r.status = 'FAILED') AS failed, "
                + "(SELECT COUNT(*) FROM marketing_campaign_recipients r WHERE r.campaign_id = ? AND r.status = 'SENT' AND r.click_count > 0) AS clicked, "
                + "(SELECT COALESCE(SUM(r.click_count), 0) FROM marketing_campaign_recipients r WHERE r.campaign_id = ? AND r.status = 'SENT') AS clicks, "
                + "(SELECT COUNT(*) FROM marketing_campaign_recipients r JOIN appointments a ON a.client_id = r.client_id AND a.business_id = ? "
                + "WHERE r.campaign_id = ? AND r.status = 'SENT' AND a.status <> 'CANCELLED' "
                + "AND a.created_at >= r.sent_at AND a.created_at < r.sent_at + INTERVAL '14 days') AS bookings, "
                + "(SELECT COALESCE(SUM(s.total), 0) FROM marketing_campaign_recipients r JOIN sales s ON s.client_id = r.client_id AND s.business_id = ? "
                + "WHERE r.campaign_id = ? AND r.status = 'SENT' AND s.status = 'COMPLETED' "
                + "AND s.created_at >= r.sent_at AND s.created_at < r.sent_at + INTERVAL '14 days') AS revenue",
                campaignId, campaignId, campaignId, campaignId, businessId, campaignId, businessId, campaignId));
        out.put("windowDays", 14);
        return out;
    }
}
