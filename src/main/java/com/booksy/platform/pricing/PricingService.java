package com.booksy.platform.pricing;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * v1 pricing config, owned by the ops admin. v1 takes no payment: plans are only ever
 * shown ("coming_soon") or hidden, and the public view carries nothing else.
 */
@Service
@RequiredArgsConstructor
public class PricingService {

    static final Set<String> LOCALES = Set.of("az", "en", "ru", "pl");
    static final Set<String> VISIBILITY = Set.of("hidden", "coming_soon");
    static final Set<String> PERIODS = Set.of("month", "year");
    static final String FALLBACK_LOCALE = "az";
    /** A price with effectiveFrom after today (Baku) is not shown yet. */
    static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Baku");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    /** Full config for the admin editor (includes hidden plans). */
    public Map<String, Object> adminView() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT config, updated_at, updated_by FROM pricing_config WHERE id = 1");
        if (rows.isEmpty()) {
            return Map.of("config", Map.of("isFreeDuringLaunch", true, "launchBanner", Map.of(), "plans", List.of()));
        }
        Map<String, Object> row = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("config", parse(String.valueOf(row.get("config"))));
        out.put("updatedAt", iso(row.get("updated_at")));
        out.put("updatedBy", row.get("updated_by"));
        return out;
    }

    public void save(String actor, JsonNode config) {
        validate(config);
        String json;
        try {
            json = mapper.writeValueAsString(config);
        } catch (Exception e) {
            throw bad("config is not serialisable");
        }
        jdbc.update("INSERT INTO pricing_config (id, config, updated_at, updated_by) VALUES (1, ?, now(), ?) "
                + "ON CONFLICT (id) DO UPDATE SET config = EXCLUDED.config, updated_at = now(), "
                + "updated_by = EXCLUDED.updated_by", json, actor);
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, 'pricing.update', 'pricing', '1', ?)", actor, "plans=" + config.path("plans").size());
        } catch (Exception ignored) {
            // audit must never block the save
        }
    }

    /** The marketplace new-client commission % for a country, 0 when not configured. */
    public java.math.BigDecimal commissionPct(String country) {
        if (country == null || country.isBlank()) return java.math.BigDecimal.ZERO;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT config FROM pricing_config WHERE id = 1");
        if (rows.isEmpty()) return java.math.BigDecimal.ZERO;
        JsonNode pct = parse(String.valueOf(rows.get(0).get("config")))
                .path("commission").path(country.toUpperCase()).path("marketplaceNewClientPct");
        return pct.isNumber() ? pct.decimalValue() : java.math.BigDecimal.ZERO;
    }

    /** Every country's configured commission %, for the admin Billing area. */
    public Map<String, java.math.BigDecimal> commissionByCountry() {
        Map<String, java.math.BigDecimal> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT config FROM pricing_config WHERE id = 1");
        if (rows.isEmpty()) return out;
        JsonNode commission = parse(String.valueOf(rows.get(0).get("config"))).path("commission");
        for (Iterator<Map.Entry<String, JsonNode>> it = commission.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            JsonNode pct = e.getValue().path("marketplaceNewClientPct");
            if (pct.isNumber()) out.put(e.getKey(), pct.decimalValue());
        }
        return out;
    }

    /** Sets one country's commission %, leaving the rest of the pricing config as it is. */
    public void saveCommission(String actor, String country, java.math.BigDecimal pct) {
        if (country == null || !country.matches("[A-Za-z]{2}")) throw bad("country must be a 2-letter code");
        if (pct == null || pct.signum() < 0 || pct.compareTo(new java.math.BigDecimal("100")) > 0)
            throw bad("marketplaceNewClientPct must be a number 0..100");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT config FROM pricing_config WHERE id = 1");
        ObjectNode cfg = rows.isEmpty() ? mapper.createObjectNode()
                : (ObjectNode) parse(String.valueOf(rows.get(0).get("config")));
        if (!cfg.has("isFreeDuringLaunch")) cfg.put("isFreeDuringLaunch", true);
        if (!cfg.has("plans")) cfg.putArray("plans");
        ObjectNode commission = cfg.path("commission").isObject() ? (ObjectNode) cfg.get("commission") : cfg.putObject("commission");
        commission.putObject(country.toUpperCase()).put("marketplaceNewClientPct", pct);
        save(actor, cfg);
    }

    /** What /api/public/pricing returns: visible plans only, resolved for country+locale. */
    public Map<String, Object> publicView(String country, String locale) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT config, updated_at FROM pricing_config WHERE id = 1");
        if (rows.isEmpty()) return publicView(null, country, locale, null);
        return publicView(parse(String.valueOf(rows.get(0).get("config"))), country, locale,
                iso(rows.get(0).get("updated_at")));
    }

    static Map<String, Object> publicView(JsonNode cfg, String country, String locale, String updatedAt) {
        String loc = locale != null && LOCALES.contains(locale.toLowerCase()) ? locale.toLowerCase() : FALLBACK_LOCALE;
        String cc = country == null ? "" : country.toUpperCase();
        boolean free = cfg == null || cfg.path("isFreeDuringLaunch").asBoolean(true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("isFreeDuringLaunch", free);
        out.put("launchBanner", cfg == null ? null : text(cfg.path("launchBanner"), loc));
        // FG-ADM-01: marketplace commission is stored and shown only; nothing is charged from it.
        JsonNode commission = cfg == null ? null : cfg.path("commission").path(cc);
        out.put("marketplaceNewClientPct", commission != null && commission.path("marketplaceNewClientPct").isNumber()
                ? commission.get("marketplaceNewClientPct").numberValue() : 0);
        List<Map<String, Object>> plans = new ArrayList<>();
        if (cfg != null) {
            for (JsonNode p : cfg.path("plans")) {
                String vis = p.path("visibility").asText("hidden");
                if (!VISIBILITY.contains(vis) || "hidden".equals(vis)) continue;
                Map<String, Object> plan = new LinkedHashMap<>();
                plan.put("id", p.path("id").asText());
                plan.put("name", text(p.path("name"), loc));
                JsonNode price = p.path("prices").path(cc);
                if (price.isMissingNode() || price.isNull()) price = p.path("prices").path("*");
                String from = price.path("effectiveFrom").asText(null);
                boolean notYet = from != null && from.compareTo(LocalDate.now(MARKET_ZONE).toString()) > 0;
                plan.put("price", price.has("amount") && !notYet ? price.get("amount").numberValue() : null);
                plan.put("currency", price.has("currency") && !notYet ? price.get("currency").asText() : null);
                plan.put("period", p.path("period").asText("month"));
                List<String> features = new ArrayList<>();
                JsonNode fs = p.path("features").path(loc);
                if (!fs.isArray()) fs = p.path("features").path(FALLBACK_LOCALE);
                fs.forEach(f -> features.add(f.asText()));
                plan.put("features", features);
                plan.put("badge", text(p.path("badge"), loc));
                plan.put("status", vis);
                plans.add(plan);
            }
        }
        out.put("plans", plans);
        out.put("updatedAt", updatedAt);
        return out;
    }

    private static String text(JsonNode localized, String loc) {
        if (localized == null || localized.isMissingNode() || localized.isNull()) return null;
        if (localized.isTextual()) return localized.asText();
        for (String l : new String[] {loc, FALLBACK_LOCALE, "en"}) {
            String v = localized.path(l).asText("");
            if (!v.isBlank()) return v;
        }
        return null;
    }

    static void validate(JsonNode c) {
        if (c == null || !c.isObject()) throw bad("config must be an object");
        if (!c.path("isFreeDuringLaunch").isBoolean()) throw bad("isFreeDuringLaunch must be true/false");
        localized(c.path("launchBanner"), "launchBanner", 200);
        JsonNode plans = c.path("plans");
        if (!plans.isArray() || plans.size() > 8) throw bad("plans must be a list of at most 8");
        JsonNode commission = c.path("commission");
        if (!commission.isMissingNode() && !commission.isNull()) {
            if (!commission.isObject()) throw bad("commission must be an object by country");
            for (Iterator<Map.Entry<String, JsonNode>> it = commission.fields(); it.hasNext();) {
                Map.Entry<String, JsonNode> e = it.next();
                if (!e.getKey().matches("[A-Z]{2}")) throw bad("commission: bad country key " + e.getKey());
                JsonNode pct = e.getValue().path("marketplaceNewClientPct");
                if (!pct.isNumber() || pct.asDouble() < 0 || pct.asDouble() > 100)
                    throw bad("commission " + e.getKey() + ": marketplaceNewClientPct must be a number 0..100");
            }
        }
        Set<String> ids = new java.util.HashSet<>();
        for (JsonNode p : plans) {
            String id = p.path("id").asText("");
            if (!id.matches("[a-z0-9_-]{1,32}")) throw bad("plan id must be a-z, 0-9, _ or - (max 32)");
            if (!ids.add(id)) throw bad("duplicate plan id " + id);
            if (!VISIBILITY.contains(p.path("visibility").asText())) throw bad("plan " + id + ": visibility must be hidden or coming_soon");
            if (!PERIODS.contains(p.path("period").asText("month"))) throw bad("plan " + id + ": period must be month or year");
            localized(p.path("name"), "plan " + id + " name", 80);
            if (p.path("name").path(FALLBACK_LOCALE).asText("").isBlank()) throw bad("plan " + id + ": az name is required");
            if (!p.path("badge").isMissingNode() && !p.path("badge").isNull()) localized(p.path("badge"), "plan " + id + " badge", 40);
            JsonNode prices = p.path("prices");
            if (!prices.isMissingNode() && !prices.isNull()) {
                if (!prices.isObject()) throw bad("plan " + id + ": prices must be an object by country");
                for (Iterator<Map.Entry<String, JsonNode>> it = prices.fields(); it.hasNext();) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (!e.getKey().matches("[A-Z]{2}|\\*")) throw bad("plan " + id + ": bad country key " + e.getKey());
                    JsonNode v = e.getValue();
                    if (!v.path("amount").isNumber() || v.path("amount").asDouble() < 0 || v.path("amount").asDouble() > 100000)
                        throw bad("plan " + id + ": amount must be a number 0..100000");
                    if (!v.path("currency").asText("").matches("[A-Z]{3}")) throw bad("plan " + id + ": currency must be ISO code");
                    JsonNode from = v.path("effectiveFrom");
                    if (!from.isMissingNode() && !from.isNull() && !from.asText("").matches("\\d{4}-\\d{2}-\\d{2}"))
                        throw bad("plan " + id + ": effectiveFrom must be YYYY-MM-DD");
                }
            }
            JsonNode features = p.path("features");
            if (!features.isMissingNode() && !features.isNull()) {
                if (!features.isObject()) throw bad("plan " + id + ": features must be an object by locale");
                for (Iterator<Map.Entry<String, JsonNode>> it = features.fields(); it.hasNext();) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (!LOCALES.contains(e.getKey()) || !e.getValue().isArray() || e.getValue().size() > 12)
                        throw bad("plan " + id + ": features." + e.getKey() + " must be a list (max 12) with locale az/en/ru/pl");
                    for (JsonNode f : e.getValue()) if (!f.isTextual() || f.asText().length() > 160)
                        throw bad("plan " + id + ": feature text must be a string (max 160)");
                }
            }
        }
    }

    private static void localized(JsonNode n, String what, int max) {
        if (n.isMissingNode() || n.isNull()) return;
        if (!n.isObject()) throw bad(what + " must be an object by locale");
        for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            if (!LOCALES.contains(e.getKey())) throw bad(what + ": unknown locale " + e.getKey());
            if (!e.getValue().isTextual() || e.getValue().asText().length() > max)
                throw bad(what + "." + e.getKey() + " must be text (max " + max + ")");
        }
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            ObjectNode empty = mapper.createObjectNode();
            empty.put("isFreeDuringLaunch", true);
            empty.putArray("plans");
            return empty;
        }
    }

    private static String iso(Object ts) {
        if (ts instanceof Timestamp t) return t.toInstant().toString();
        return ts == null ? null : Instant.parse(String.valueOf(ts)).toString();
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
