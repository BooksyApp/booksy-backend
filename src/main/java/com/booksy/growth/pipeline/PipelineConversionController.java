package com.booksy.growth.pipeline;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Which channel / district brings salons that go live. FULL admins only (/pipeline/** in AdminAccess).
 * Leads created in the window (range = 1 | 7 | 30 | 90 | 365 days ending today, Baku, or from/to), grouped by
 * {@code channel} (the lead's contact channel: INSTAGRAM, WHATSAPP, IN_PERSON, EMAIL, OTHER) and by
 * {@code rayon} (the lead's district up to the first "(", "/" or ",": notes like "(yoxlanmalı)" are cut; "Bilinmir" when empty).
 */
@RestController
@RequestMapping("/api/admin/pipeline/conversion")
@PreAuthorize("hasRole('ADMIN')")
public class PipelineConversionController {

    private static final java.time.ZoneId BAKU = java.time.ZoneId.of("Asia/Baku");

    private final JdbcTemplate jdbc;

    public PipelineConversionController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** {channel:[{channel,leads,written,replied,live}], rayon:[{rayon,leads,written,replied,live}]}, most leads first. */
    @GetMapping
    public Map<String, Object> conversion(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate t = to == null ? LocalDate.now(BAKU) : to;
        LocalDate f = from != null ? from : t.minusDays((range == null ? 30 : Math.max(1, Math.min(range, 366))) - 1L);
        if (f.isAfter(t)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır");
        java.time.OffsetDateTime a = f.atStartOfDay(BAKU).toOffsetDateTime();
        java.time.OffsetDateTime b = t.plusDays(1).atStartOfDay(BAKU).toOffsetDateTime();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", group("COALESCE(l.channel, 'OTHER')", "channel", a, b));
        out.put("rayon", group("COALESCE(NULLIF(TRIM(split_part(split_part(split_part(l.district, '(', 1), '/', 1), ',', 1)), ''), 'Bilinmir')", "rayon", a, b));
        return out;
    }

    private List<Map<String, Object>> group(String expr, String key, java.time.OffsetDateTime a, java.time.OffsetDateTime b) {
        return jdbc.query("SELECT " + expr + " AS k, COUNT(*) AS leads, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM pipeline_events e WHERE e.lead_id = l.id AND e.kind = 'MESSAGE_SENT')) AS written, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM pipeline_events e WHERE e.lead_id = l.id AND e.kind = 'REPLY')) AS replied, "
                + "COUNT(*) FILTER (WHERE l.stage = 'LIVE') AS live "
                + "FROM pipeline_leads l WHERE l.created_at >= ? AND l.created_at < ? GROUP BY 1 ORDER BY leads DESC, 1",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put(key, rs.getString("k"));
                    m.put("leads", rs.getLong("leads"));
                    m.put("written", rs.getLong("written"));
                    m.put("replied", rs.getLong("replied"));
                    m.put("live", rs.getLong("live"));
                    return m;
                }, a, b);
    }
}
