package com.booksy.platform.analytics.v2.b;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** The manual monthly cost table (analytics_costs): admin-written, audited, read by the unit economics panel. */
@Service
public class AnalyticsBCostService {

    static final Set<String> KINDS = Set.of("ads", "outreach", "tools", "hosting", "stores", "other");
    private static final Pattern MONTH = Pattern.compile("^[0-9]{4}-(0[1-9]|1[0-2])$");

    private final JdbcTemplate jdbc;

    public AnalyticsBCostService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record NewCost(String month, String kind, BigDecimal amount, String currency, String note) {}

    public Map<String, Object> list() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, month, kind, amount, currency, note, created_by, created_at FROM analytics_costs ORDER BY month DESC, id DESC LIMIT 500")) {
            items.add(item(r));
        }
        return Map.of("items", items);
    }

    public Map<String, Object> add(NewCost in, String actor) {
        if (in == null || in.month() == null || !MONTH.matcher(in.month()).matches()) throw bad("month yyyy-MM olmalıdır");
        if (in.kind() == null || !KINDS.contains(in.kind())) throw bad("kind: " + String.join("|", new java.util.TreeSet<>(KINDS)));
        if (in.amount() == null || in.amount().signum() < 0 || in.amount().compareTo(new BigDecimal("10000000")) > 0) throw bad("amount 0..10000000 olmalıdır");
        String currency = in.currency() == null || in.currency().isBlank() ? "AZN" : in.currency().trim().toUpperCase();
        if (currency.length() != 3) throw bad("currency 3 hərf olmalıdır");
        String note = in.note() == null ? null : in.note().trim();
        if (note != null && note.length() > 300) throw bad("note 300 simvoldan uzundur");
        if (note != null && note.isEmpty()) note = null;
        BigDecimal amount = in.amount().setScale(2, RoundingMode.HALF_UP);
        Map<String, Object> row = jdbc.queryForMap("INSERT INTO analytics_costs (month, kind, amount, currency, note, created_by) VALUES (?,?,?,?,?,?) "
                + "RETURNING id, month, kind, amount, currency, note, created_by, created_at", in.month(), in.kind(), amount, currency, note, actor);
        jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?,?,?,?,?)",
                actor, "analytics.cost_added", "analytics_cost", String.valueOf(row.get("id")), in.month() + " " + in.kind() + " " + amount + " " + currency);
        return item(row);
    }

    private static Map<String, Object> item(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("month", String.valueOf(r.get("month")).trim());
        m.put("kind", r.get("kind"));
        m.put("amount", AnalyticsBKit.money(r.get("amount")));
        m.put("currency", String.valueOf(r.get("currency")).trim());
        m.put("note", r.get("note"));
        m.put("createdBy", r.get("created_by"));
        m.put("createdAt", String.valueOf(r.get("created_at")));
        return m;
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
