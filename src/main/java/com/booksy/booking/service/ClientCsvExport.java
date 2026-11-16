package com.booksy.booking.service;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.web.PageBounds;

/**
 * R02 guarantee #3, "your client list is yours": the salon's own client list as a CSV it can
 * take anywhere. The same list the Clients page shows (BusinessClientDirectory), one row per
 * client, with the marketing consent the salon holds for them: an export without it would
 * invite mailing people who never said yes.
 */
@Service
public class ClientCsvExport {

    /** Never more than this many rows (50 pages of the directory). */
    private static final int MAX_PAGES = 50;

    private final BusinessClientDirectory directory;
    private final JdbcTemplate jdbc;

    public ClientCsvExport(BusinessClientDirectory directory, JdbcTemplate jdbc) {
        this.directory = directory;
        this.jdbc = jdbc;
    }

    public record Csv(byte[] body, int rows) {}

    public Csv export(long businessId) {
        // Consent lives on the salon's own client records; a client known only from bookings
        // was never asked, which is a "no" (MarketingCampaignService treats NULL the same way).
        Map<Long, boolean[]> byId = new HashMap<>();
        Map<String, boolean[]> byEmail = new HashMap<>();
        jdbc.query(
                "SELECT id, LOWER(TRIM(email)) AS email, allow_marketing_emails IS TRUE AS em, "
                        + "allow_sms_notifications IS TRUE AS sms FROM clients "
                        + "WHERE business_id = ? AND COALESCE(status, 'ACTIVE') NOT IN ('DELETED', 'ERASED')",
                rs -> {
                    boolean[] c = {rs.getBoolean("em"), rs.getBoolean("sms")};
                    byId.put(rs.getLong("id"), c);
                    String email = rs.getString("email");
                    if (email != null && !email.isEmpty()) byEmail.putIfAbsent(email, c);
                },
                businessId);

        StringBuilder out = new StringBuilder("﻿"); // BOM: Excel then reads UTF-8 (ə, ş, ğ)
        out.append("name,phone,email,visits,last_visit,marketing_email_consent,sms_consent\r\n");
        int rows = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            List<Map<String, Object>> list = directory.listForBusiness(
                    businessId, PageBounds.of(PageBounds.MAX_LIMIT, page * PageBounds.MAX_LIMIT));
            for (Map<String, Object> c : list) {
                String name = (str(c.get("firstName")) + " " + str(c.get("lastName"))).trim();
                String email = str(c.get("email"));
                boolean[] consent = c.get("id") instanceof Number n && n.longValue() > 0 ? byId.get(n.longValue()) : null;
                if (consent == null && !email.isEmpty()) consent = byEmail.get(email.trim().toLowerCase(Locale.ROOT));
                out.append(cell(name)).append(',')
                        .append(cell(str(c.get("phone")))).append(',')
                        .append(cell(email)).append(',')
                        .append(cell(str(c.get("totalVisits")))).append(',')
                        .append(cell(str(c.get("lastVisitDate")))).append(',')
                        .append(consent != null && consent[0] ? "yes" : "no").append(',')
                        .append(consent != null && consent[1] ? "yes" : "no").append("\r\n");
                rows++;
            }
            if (list.size() < PageBounds.MAX_LIMIT) break;
        }
        return new Csv(out.toString().getBytes(StandardCharsets.UTF_8), rows);
    }

    private static String str(Object v) {
        return v == null ? "" : v.toString();
    }

    /**
     * One CSV field. Quoted when it needs to be, and defused against formula injection: a
     * client called "=HYPERLINK(...)" must not run in the owner's spreadsheet. A phone number
     * ("+994 50 ...") stays as it is.
     */
    static String cell(String v) {
        if (v == null || v.isEmpty()) return "";
        char first = v.charAt(0);
        boolean phoneLike = v.matches("[+\\-]?[0-9 ()\\-]+");
        if (first == '=' || first == '@' || first == '\t' || first == '\r'
                || ((first == '+' || first == '-') && !phoneLike)) {
            v = "'" + v;
        }
        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
            v = '"' + v.replace("\"", "\"\"") + '"';
        }
        return v;
    }
}
