package com.booksy.growth.service;

import java.time.LocalDate;
import java.time.ZoneId;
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
 * FG-W2-08: birthday and win-back messages that go out without the salon creating a campaign.
 *
 * It does not send anything itself. Each day it writes an ordinary QUEUED campaign with its
 * recipients, so {@link MarketingCampaignDispatcher} applies what already protects every
 * campaign: the consent re-check, the salon's daily cap, the platform's marketing mail budget
 * and the unsubscribe footer. A client is queued at most once per cycle (marketing_automation_sends).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MarketingAutomationService {

    /** Win-back only reaches people whose last visit is at most this many days past the threshold, so turning it on does not mail years-old clients. */
    static final int WINBACK_WINDOW_DAYS = 7;
    private static final int LOCAL_SEND_HOUR = 9;

    private final JdbcTemplate jdbc;
    private final MarketingCampaignService campaigns;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    public Map<String, Object> get(long businessId) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM marketing_automation_settings WHERE business_id = ?", businessId);
        Map<String, Object> r = rows.isEmpty() ? Map.of() : rows.get(0);
        out.put("birthdayEnabled", r.getOrDefault("birthday_enabled", false));
        out.put("birthdayDaysBefore", r.getOrDefault("birthday_days_before", 3));
        out.put("birthdaySubject", r.get("birthday_subject"));
        out.put("birthdayBody", r.get("birthday_body"));
        out.put("winbackEnabled", r.getOrDefault("winback_enabled", false));
        out.put("winbackDaysAfter", r.getOrDefault("winback_days_after", 60));
        out.put("winbackSubject", r.get("winback_subject"));
        out.put("winbackBody", r.get("winback_body"));
        out.put("sentLast30Days", jdbc.queryForObject(
                "SELECT COUNT(*) FROM marketing_automation_sends s "
                + "JOIN marketing_campaign_recipients r ON r.campaign_id = s.campaign_id AND r.client_id = s.client_id "
                + "WHERE s.business_id = ? AND r.status = 'SENT' AND r.sent_at >= NOW() - INTERVAL '30 days'",
                Integer.class, businessId));
        return out;
    }

    @Transactional
    public Map<String, Object> update(long businessId, Map<String, Object> b) {
        boolean bEnabled = Boolean.TRUE.equals(b.get("birthdayEnabled"));
        boolean wEnabled = Boolean.TRUE.equals(b.get("winbackEnabled"));
        int bDays = intIn(b.get("birthdayDaysBefore"), 3, 0, 30, "birthdayDaysBefore");
        int wDays = intIn(b.get("winbackDaysAfter"), 60, 14, 365, "winbackDaysAfter");
        String bBody = text(b.get("birthdayBody"));
        String wBody = text(b.get("winbackBody"));
        if ((bEnabled && bBody == null) || (wEnabled && wBody == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A message text is required when an automation is on");
        }
        jdbc.update(
                "INSERT INTO marketing_automation_settings (business_id, birthday_enabled, birthday_days_before, birthday_subject, birthday_body, "
                + "winback_enabled, winback_days_after, winback_subject, winback_body) VALUES (?,?,?,?,?,?,?,?,?) "
                + "ON CONFLICT (business_id) DO UPDATE SET birthday_enabled = EXCLUDED.birthday_enabled, "
                + "birthday_days_before = EXCLUDED.birthday_days_before, birthday_subject = EXCLUDED.birthday_subject, "
                + "birthday_body = EXCLUDED.birthday_body, winback_enabled = EXCLUDED.winback_enabled, "
                + "winback_days_after = EXCLUDED.winback_days_after, winback_subject = EXCLUDED.winback_subject, "
                + "winback_body = EXCLUDED.winback_body, updated_at = NOW()",
                businessId, bEnabled, bDays, text(b.get("birthdaySubject")), bBody,
                wEnabled, wDays, text(b.get("winbackSubject")), wBody);
        return get(businessId);
    }

    /** Daily entry point: every salon that has an automation on and whose local time has reached the send hour. */
    public void runDue() {
        List<Map<String, Object>> due = jdbc.queryForList(
                "SELECT s.business_id, b.timezone, s.last_run_date FROM marketing_automation_settings s "
                + "JOIN businesses b ON b.id = s.business_id WHERE s.birthday_enabled OR s.winback_enabled");
        for (Map<String, Object> d : due) {
            long businessId = ((Number) d.get("business_id")).longValue();
            try {
                ZoneId zone = zone(d.get("timezone"));
                java.time.ZonedDateTime now = java.time.ZonedDateTime.now(zone);
                LocalDate today = now.toLocalDate();
                Object last = d.get("last_run_date");
                boolean ranToday = last != null && today.equals(((java.sql.Date) last).toLocalDate());
                if (now.getHour() < LOCAL_SEND_HOUR || ranToday) continue;
                tx.executeWithoutResult(t -> runForBusiness(businessId, today));
            } catch (Exception e) {
                log.error("Marketing automation failed for business {}: {}", businessId, e.toString());
            }
        }
    }

    void runForBusiness(long businessId, LocalDate today) {
        Map<String, Object> s = jdbc.queryForMap("SELECT * FROM marketing_automation_settings WHERE business_id = ?", businessId);
        if (Boolean.TRUE.equals(s.get("birthday_enabled")) && s.get("birthday_body") != null) {
            LocalDate target = today.plusDays(((Number) s.get("birthday_days_before")).longValue());
            List<Map<String, Object>> members = jdbc.queryForList(
                    "SELECT c.id, c.email FROM clients c WHERE c.business_id = ? AND c.status NOT IN ('DELETED','ERASED') "
                    + "AND c.birthday IS NOT NULL AND EXTRACT(MONTH FROM c.birthday) = ? AND EXTRACT(DAY FROM c.birthday) = ?",
                    businessId, target.getMonthValue(), target.getDayOfMonth());
            queue(businessId, "BIRTHDAY", "BIRTHDAY_THIS_MONTH", String.valueOf(target.getYear()), null, members,
                    (String) s.get("birthday_subject"), (String) s.get("birthday_body"), today);
        }
        if (Boolean.TRUE.equals(s.get("winback_enabled")) && s.get("winback_body") != null) {
            int days = ((Number) s.get("winback_days_after")).intValue();
            List<Map<String, Object>> members = campaigns.lapsedClients(businessId, days);
            queue(businessId, "WINBACK", "LAPSED_60D", null, days, members,
                    (String) s.get("winback_subject"), (String) s.get("winback_body"), today);
        }
        jdbc.update("UPDATE marketing_automation_settings SET last_run_date = ? WHERE business_id = ?", today, businessId);
    }

    /** Dedupe, consent-filter and queue one kind for one salon as a single campaign (skipped when nobody is due). */
    private void queue(long businessId, String kind, String segment, String fixedCycle, Integer winbackDays,
            List<Map<String, Object>> members, String subject, String body, LocalDate today) {
        Long campaignId = null;
        int queued = 0;
        for (Map<String, Object> m : members) {
            Object clientId = m.get("id");
            String cycle = fixedCycle;
            if (cycle == null) {
                LocalDate lastVisit = lastVisit(businessId, clientId, m.get("email"));
                if (lastVisit == null || lastVisit.isBefore(today.minusDays(winbackDays + WINBACK_WINDOW_DAYS))) continue;
                cycle = lastVisit.toString();
            }
            Boolean ok = jdbc.query(
                    "SELECT (allow_marketing_emails IS TRUE AND email IS NOT NULL AND email <> '' AND NOT EXISTS (SELECT 1 FROM customer_notification_prefs np "
                    + "WHERE np.email = LOWER(clients.email) AND np.type = 'SALON_NEWS' AND np.channel = 'email' AND NOT np.enabled)) FROM clients WHERE id = ?",
                    rs -> rs.next() && rs.getBoolean(1), clientId);
            if (!Boolean.TRUE.equals(ok)) continue;
            int fresh = jdbc.update(
                    "INSERT INTO marketing_automation_sends (business_id, client_id, kind, cycle_key) VALUES (?,?,?,?) "
                    + "ON CONFLICT (business_id, client_id, kind, cycle_key) DO NOTHING", businessId, clientId, kind, cycle);
            if (fresh == 0) continue;
            if (campaignId == null) {
                campaignId = jdbc.queryForObject(
                        "INSERT INTO marketing_campaigns (business_id, name, channel, segment, subject, body, status) "
                        + "VALUES (?,?,'EMAIL',?,?,?,'QUEUED') RETURNING id",
                        Long.class, businessId, "Auto: " + kind.toLowerCase() + " " + today, segment, subject, body);
            }
            jdbc.update("UPDATE marketing_automation_sends SET campaign_id = ? WHERE business_id = ? AND client_id = ? AND kind = ? AND cycle_key = ?",
                    campaignId, businessId, clientId, kind, cycle);
            jdbc.update("INSERT INTO marketing_campaign_recipients (campaign_id, client_id, email, phone, status) "
                    + "SELECT ?, id, email, phone, 'QUEUED' FROM clients WHERE id = ? ON CONFLICT (campaign_id, client_id) DO NOTHING",
                    campaignId, clientId);
            queued++;
        }
        if (campaignId != null) {
            jdbc.update("UPDATE marketing_campaigns SET recipient_count = ? WHERE id = ?", queued, campaignId);
            log.info("Marketing automation: {} {} message(s) queued for business {}", queued, kind, businessId);
        }
    }

    private LocalDate lastVisit(long businessId, Object clientId, Object email) {
        java.sql.Date d = jdbc.queryForObject(
                "SELECT MAX(a.appointment_date) FROM appointments a WHERE a.business_id = ? AND a.status = 'COMPLETED' "
                + "AND (a.client_id = ? OR (?::text IS NOT NULL AND LOWER(a.client_email) = LOWER(?::text)))",
                java.sql.Date.class, businessId, clientId, email, email);
        return d == null ? null : d.toLocalDate();
    }

    private static ZoneId zone(Object tz) {
        try {
            return ZoneId.of(String.valueOf(tz));
        } catch (Exception e) {
            return ZoneId.of("UTC");
        }
    }

    private static String text(Object o) {
        String s = o == null ? "" : o.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static int intIn(Object o, int def, int min, int max, String field) {
        if (o == null) return def;
        int v;
        try {
            v = Integer.parseInt(o.toString());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must be a number");
        }
        if (v < min || v > max) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must be " + min + ".." + max);
        return v;
    }
}
