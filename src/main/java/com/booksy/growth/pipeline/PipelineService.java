package com.booksy.growth.pipeline;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.assisted.AssistedSalonService;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/** The salon pipeline: leads we recruit, their history, the CSV import and the hand-over to an assisted salon. */
@Service
public class PipelineService {

    private static final Logger log = LoggerFactory.getLogger(PipelineService.class);

    static final List<String> STAGES = List.of("TARGET", "WRITTEN", "REPLIED", "AGREED", "SETTING_UP", "LIVE", "LOST");
    static final Set<String> CHANNELS = Set.of("INSTAGRAM", "WHATSAPP", "IN_PERSON", "EMAIL", "OTHER");
    private static final Set<String> USER_EVENT_KINDS = Set.of("MESSAGE_SENT", "REPLY", "NOTE", "FOLLOW_UP");
    private static final int MAX_LIST = 200;

    private static final String LEAD_COLS = "l.id, l.name, l.district, l.channel, l.instagram, l.phone, l.email, l.stage, l.owner, "
            + "l.next_step, l.next_step_at, l.note, l.source, l.tier, l.followers_approx, l.rank, l.business_id, "
            + "l.last_contact_at, l.created_at, l.updated_at";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final AssistedSalonService assisted;
    private final PublicIds publicIds;

    public PipelineService(JdbcTemplate jdbc, PlatformTransactionManager txm, AssistedSalonService assisted, PublicIds publicIds) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txm);
        this.assisted = assisted;
        this.publicIds = publicIds;
    }

    // ------------------------------------------------------------------ read

    public List<Map<String, Object>> list(String stage, String q, boolean due) {
        StringBuilder sql = new StringBuilder("SELECT " + LEAD_COLS + ", "
                + "(SELECT e.kind FROM pipeline_events e WHERE e.lead_id = l.id AND e.kind IN ('MESSAGE_SENT','REPLY') ORDER BY e.at DESC, e.id DESC LIMIT 1) AS lm_kind, "
                + "(SELECT e.text FROM pipeline_events e WHERE e.lead_id = l.id AND e.kind IN ('MESSAGE_SENT','REPLY') ORDER BY e.at DESC, e.id DESC LIMIT 1) AS lm_text, "
                + "(SELECT e.at FROM pipeline_events e WHERE e.lead_id = l.id AND e.kind IN ('MESSAGE_SENT','REPLY') ORDER BY e.at DESC, e.id DESC LIMIT 1) AS lm_at "
                + "FROM pipeline_leads l WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (stage != null && !stage.isBlank()) {
            sql.append(" AND l.stage = ?");
            args.add(stage(stage));
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (lower(l.name) LIKE ? OR lower(coalesce(l.instagram,'')) LIKE ? OR lower(coalesce(l.district,'')) LIKE ? "
                    + "OR lower(coalesce(l.phone,'')) LIKE ? OR lower(coalesce(l.email,'')) LIKE ? OR lower(coalesce(l.owner,'')) LIKE ?)");
            for (int i = 0; i < 6; i++) args.add(like);
        }
        if (due) sql.append(" AND l.next_step_at IS NOT NULL AND l.next_step_at <= now() AND l.stage NOT IN ('LIVE','LOST')");
        sql.append(" ORDER BY greatest(l.updated_at, coalesce(l.last_contact_at, l.updated_at)) DESC, l.rank NULLS LAST LIMIT ").append(MAX_LIST);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            Map<String, Object> m = lead(r);
            Object kind = r.get("lm_kind");
            if (kind != null) {
                Map<String, Object> lm = new LinkedHashMap<>();
                lm.put("kind", kind);
                lm.put("text", r.get("lm_text"));
                lm.put("at", iso(r.get("lm_at")));
                m.put("lastMessage", lm);
            } else {
                m.put("lastMessage", null);
            }
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> summary() {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String s : STAGES) counts.put(s, 0);
        for (Map<String, Object> r : jdbc.queryForList("SELECT stage, COUNT(*) AS n FROM pipeline_leads GROUP BY stage")) {
            counts.put((String) r.get("stage"), ((Number) r.get("n")).intValue());
        }
        List<Map<String, Object>> due = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT " + LEAD_COLS + " FROM pipeline_leads l WHERE l.next_step_at IS NOT NULL "
                + "AND l.next_step_at <= now() AND l.stage NOT IN ('LIVE','LOST') ORDER BY l.next_step_at ASC LIMIT " + MAX_LIST)) {
            due.add(lead(r));
        }
        Map<String, Object> conv = new LinkedHashMap<>();
        conv.put("written", stageMoves("WRITTEN"));
        conv.put("replied", stageMoves("REPLIED"));
        conv.put("agreed", stageMoves("AGREED"));
        conv.put("live", stageMoves("LIVE"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("counts", counts);
        out.put("due", due);
        out.put("conversion14d", conv);
        return out;
    }

    /** Leads that moved INTO a stage in the last 14 days (one per lead, however often it moved). */
    private int stageMoves(String to) {
        Integer n = jdbc.queryForObject("SELECT COUNT(DISTINCT lead_id) FROM pipeline_events WHERE kind = 'STAGE' "
                + "AND at >= now() - interval '14 days' AND text LIKE ?", Integer.class, "%->" + to);
        return n == null ? 0 : n;
    }

    public Map<String, Object> get(UUID id) {
        Map<String, Object> m = lead(row(id));
        List<Map<String, Object>> events = new ArrayList<>();
        for (Map<String, Object> e : jdbc.queryForList("SELECT id, at, kind, text, by_actor FROM pipeline_events WHERE lead_id = ? "
                + "ORDER BY at DESC, id DESC LIMIT 500", id)) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", e.get("id"));
            o.put("at", iso(e.get("at")));
            o.put("kind", e.get("kind"));
            o.put("text", e.get("text"));
            o.put("by", e.get("by_actor"));
            events.add(o);
        }
        m.put("events", events);
        m.put("liveSignal", liveSignal(row(id).get("business_id")));
        return m;
    }

    /** {hasBusiness, approved, hasServices, hasBooking}: read from the linked salon, never moves a stage. */
    private Map<String, Object> liveSignal(Object businessId) {
        Map<String, Object> s = new LinkedHashMap<>();
        boolean has = businessId != null;
        boolean approved = false, services = false, booking = false;
        if (has) {
            long bid = ((Number) businessId).longValue();
            approved = exists("SELECT 1 FROM businesses WHERE id = ? AND approval_status = 'APPROVED'", bid);
            services = exists("SELECT 1 FROM services WHERE business_id = ? AND is_active = TRUE", bid);
            booking = exists("SELECT 1 FROM appointments a WHERE a.business_id = ? AND a.status IN ('PENDING','CONFIRMED','COMPLETED') "
                    + "AND NOT EXISTS (SELECT 1 FROM users u WHERE u.is_test = TRUE AND a.client_email IS NOT NULL AND lower(u.email) = lower(a.client_email))", bid);
        }
        s.put("hasBusiness", has);
        s.put("approved", approved);
        s.put("hasServices", services);
        s.put("hasBooking", booking);
        return s;
    }

    private boolean exists(String sql, Object... args) {
        return !jdbc.queryForList(sql + " LIMIT 1", args).isEmpty();
    }

    // ------------------------------------------------------------------ write

    public Map<String, Object> create(Map<String, Object> body, String actor) {
        String name = text(body, "name", 200);
        if (name == null) throw bad("Salonun adı boş ola bilməz");
        String instagram = PipelineCsv.handle(str(body.get("instagram")));
        if (body.get("instagram") != null && !str(body.get("instagram")).isBlank() && instagram == null) throw bad("Instagram ünvanı düzgün deyil");
        String channel = body.get("channel") == null ? (instagram != null ? "INSTAGRAM" : "OTHER") : channel(str(body.get("channel")));
        String stage = body.get("stage") == null ? "TARGET" : stage(str(body.get("stage")));
        UUID id = UUID.randomUUID();
        try {
            tx.executeWithoutResult(st -> {
                jdbc.update("INSERT INTO pipeline_leads (id, name, district, channel, instagram, phone, email, stage, owner, next_step, next_step_at, "
                        + "note, source, tier, followers_approx, rank, last_contact_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        id, name, text(body, "district", 200), channel, instagram, text(body, "phone", 60), email(body), stage,
                        text(body, "owner", 120), text(body, "nextStep", 300), ts(body.get("nextStepAt")), text(body, "note", 20000),
                        text(body, "source", 500), text(body, "tier", 16), intOf(body.get("followersApprox")), intOf(body.get("rank")),
                        "WRITTEN".equals(stage) || "REPLIED".equals(stage) ? Timestamp.from(Instant.now()) : null);
                event(id, "NOTE", "Lead yaradıldı" + ("TARGET".equals(stage) ? "" : " (" + stage + ")"), actor);
            });
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu salon artıq pipeline-dadır");
        }
        audit(actor, "pipeline.lead_created", id, name);
        return get(id);
    }

    public Map<String, Object> patch(UUID id, Map<String, Object> body, String actor) {
        Map<String, Object> cur = row(id);
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (body.containsKey("name")) {
            String v = text(body, "name", 200);
            if (v == null) throw bad("Salonun adı boş ola bilməz");
            put(sets, args, "name", v);
        }
        if (body.containsKey("district")) put(sets, args, "district", text(body, "district", 200));
        if (body.containsKey("channel")) put(sets, args, "channel", channel(str(body.get("channel"))));
        if (body.containsKey("instagram")) {
            String raw = str(body.get("instagram"));
            String h = PipelineCsv.handle(raw);
            if (raw != null && !raw.isBlank() && h == null) throw bad("Instagram ünvanı düzgün deyil");
            put(sets, args, "instagram", h);
        }
        if (body.containsKey("phone")) put(sets, args, "phone", text(body, "phone", 60));
        if (body.containsKey("email")) put(sets, args, "email", email(body));
        if (body.containsKey("owner")) put(sets, args, "owner", text(body, "owner", 120));
        if (body.containsKey("nextStep")) put(sets, args, "next_step", text(body, "nextStep", 300));
        if (body.containsKey("nextStepAt")) put(sets, args, "next_step_at", ts(body.get("nextStepAt")));
        if (body.containsKey("note")) put(sets, args, "note", text(body, "note", 20000));
        if (body.containsKey("source")) put(sets, args, "source", text(body, "source", 500));
        if (body.containsKey("tier")) put(sets, args, "tier", text(body, "tier", 16));
        if (body.containsKey("followersApprox")) put(sets, args, "followers_approx", intOf(body.get("followersApprox")));
        if (body.containsKey("rank")) put(sets, args, "rank", intOf(body.get("rank")));
        String from = (String) cur.get("stage");
        String to = body.containsKey("stage") ? stage(str(body.get("stage"))) : from;
        boolean moved = !to.equals(from);
        if (moved) {
            put(sets, args, "stage", to);
            if ("WRITTEN".equals(to) || "REPLIED".equals(to)) put(sets, args, "last_contact_at", Timestamp.from(Instant.now()));
        }
        if (sets.isEmpty()) return get(id);
        sets.add("updated_at = now()");
        args.add(id);
        try {
            tx.executeWithoutResult(st -> {
                jdbc.update("UPDATE pipeline_leads SET " + String.join(", ", sets) + " WHERE id = ?", args.toArray());
                if (moved) event(id, "STAGE", from + "->" + to, actor);
            });
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu Instagram və ya ad artıq başqa lead-dədir");
        }
        audit(actor, moved ? "pipeline.stage_changed" : "pipeline.lead_updated", id, moved ? from + "->" + to : null);
        return get(id);
    }

    /** MESSAGE_SENT / REPLY / NOTE / FOLLOW_UP. MESSAGE_SENT moves TARGET to WRITTEN, REPLY moves TARGET/WRITTEN to REPLIED. */
    public Map<String, Object> addEvent(UUID id, String kindRaw, String textRaw, String actor) {
        String kind = kindRaw == null ? "" : kindRaw.trim().toUpperCase(Locale.ROOT);
        if (!USER_EVENT_KINDS.contains(kind)) throw bad("Hadisə növü MESSAGE_SENT, REPLY, NOTE və ya FOLLOW_UP olmalıdır");
        String text = textRaw == null ? null : textRaw.trim();
        if (text != null && text.length() > 2000) text = text.substring(0, 2000);
        if (text != null && text.isEmpty()) text = null;
        final String finalText = text;
        Map<String, Object> cur = row(id);
        String stage = (String) cur.get("stage");
        String to = stage;
        if ("MESSAGE_SENT".equals(kind) && "TARGET".equals(stage)) to = "WRITTEN";
        if ("REPLY".equals(kind) && ("TARGET".equals(stage) || "WRITTEN".equals(stage))) to = "REPLIED";
        final String target = to;
        tx.executeWithoutResult(st -> {
            event(id, kind, finalText, actor);
            if ("MESSAGE_SENT".equals(kind) || "REPLY".equals(kind)) {
                jdbc.update("UPDATE pipeline_leads SET last_contact_at = now(), updated_at = now() WHERE id = ?", id);
            } else {
                jdbc.update("UPDATE pipeline_leads SET updated_at = now() WHERE id = ?", id);
            }
            if (!target.equals(stage)) {
                jdbc.update("UPDATE pipeline_leads SET stage = ?, updated_at = now() WHERE id = ?", target, id);
                event(id, "STAGE", stage + "->" + target, actor);
            }
        });
        audit(actor, "pipeline.event_" + kind.toLowerCase(Locale.ROOT), id, null);
        return get(id);
    }

    /** Creates the assisted salon for this lead (needs the owner's e-mail) and moves the lead to SETTING_UP. */
    public Map<String, Object> convert(UUID id, Map<String, Object> body, String actor, Long actorId) {
        Map<String, Object> cur = row(id);
        if (cur.get("business_id") != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu lead üçün salon artıq yaradılıb");
        String ownerEmail = body == null ? null : text(body, "ownerEmail", 255);
        if (ownerEmail == null) ownerEmail = (String) cur.get("email");
        String ownerName = body == null ? null : text(body, "ownerName", 200);
        String phone = body == null ? null : text(body, "phone", 60);
        if (phone == null) phone = (String) cur.get("phone");
        List<String> missing = new ArrayList<>();
        if (ownerEmail == null || ownerEmail.isBlank()) missing.add("sahibin e-poçt ünvanı (ownerEmail)");
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Salon yaratmaq üçün çatışmayan məlumat: " + String.join(", ", missing));
        }
        String district = (String) cur.get("district");
        String template = body == null ? null : text(body, "serviceTemplate", 60);
        Map<String, Object> item = assisted.create(new AssistedSalonService.CreateRequest((String) cur.get("name"), ownerName, ownerEmail,
                phone, district, district, template, null, null), actor, actorId);
        long bid = ((Number) item.get("id")).longValue();
        String from = (String) cur.get("stage");
        tx.executeWithoutResult(st -> {
            jdbc.update("UPDATE pipeline_leads SET business_id = ?, stage = 'SETTING_UP', updated_at = now(), "
                    + "email = coalesce(email, ?) WHERE id = ?", bid, lower(body == null ? null : text(body, "ownerEmail", 255)), id);
            if (!"SETTING_UP".equals(from)) event(id, "STAGE", from + "->SETTING_UP", actor);
            event(id, "NOTE", "Köməkli salon yaradıldı", actor);
        });
        audit(actor, "pipeline.converted", id, "business " + bid);
        Map<String, Object> out = get(id);
        out.put("businessPublicId", publicIds.toPublic(PublicIdKind.BUSINESS, bid));
        return out;
    }

    // ------------------------------------------------------------------ import

    public Map<String, Object> importCsv(String csv, String actor) {
        List<List<String>> rows = PipelineCsv.parse(csv);
        int created = 0, updated = 0, skipped = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        if (rows.isEmpty()) throw bad("CSV boşdur");
        Map<String, Integer> col = new LinkedHashMap<>();
        List<String> header = rows.get(0);
        for (int i = 0; i < header.size(); i++) col.putIfAbsent(header.get(i).trim().toLowerCase(Locale.ROOT), i);
        if (!col.containsKey("name")) throw bad("CSV-də 'name' sütunu yoxdur");
        for (int r = 1; r < rows.size(); r++) {
            List<String> cells = rows.get(r);
            if (cells.stream().allMatch(c -> c == null || c.isBlank())) continue;
            final int rowNo = r + 1;
            try {
                String res = tx.execute(st -> importRow(cells, col, actor));
                if ("created".equals(res)) created++;
                else if ("updated".equals(res)) updated++;
                else skipped++;
            } catch (RuntimeException e) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("row", rowNo);
                err.put("message", e instanceof ResponseStatusException rse ? rse.getReason() : "Sətir işlənmədi");
                if (!(e instanceof ResponseStatusException)) log.warn("Pipeline import row {} failed: {}", rowNo, e.toString());
                errors.add(err);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("updated", updated);
        out.put("skipped", skipped);
        out.put("errors", errors);
        audit(actor, "pipeline.import", null, "created=" + created + " updated=" + updated + " skipped=" + skipped + " errors=" + errors.size());
        return out;
    }

    private String importRow(List<String> cells, Map<String, Integer> col, String actor) {
        String name = clip(cell(cells, col, "name"), 200);
        if (name == null) throw bad("Ad boşdur");
        String district = clip(cell(cells, col, "district_baku"), 200);
        String instagram = PipelineCsv.handle(cell(cells, col, "instagram"));
        String contact = cell(cells, col, "public_business_contact");
        String phone = clip(PipelineCsv.phone(contact), 60);
        String email = clip(PipelineCsv.email(contact), 255);
        String status = cell(cells, col, "status");
        String stage = PipelineCsv.stageFromStatus(status);
        String note = cell(cells, col, "why_good_fit");
        if (status != null && "TARGET".equals(stage) && (status.toLowerCase(Locale.ROOT).contains("skipped") || status.toLowerCase(Locale.ROOT).contains("replaced"))) {
            note = (note == null ? "" : note + "\n") + "[status] " + status;
        }
        String source = clip(cell(cells, col, "sources"), 500);
        String tier = clip(cell(cells, col, "tier"), 16);
        Integer followers = PipelineCsv.followers(cell(cells, col, "followers_approx"));
        Integer rank = PipelineCsv.intOrNull(cell(cells, col, "rank"));
        Instant contactAt = "TARGET".equals(stage) ? null : PipelineCsv.statusTime(status);
        String channel = instagram != null ? "INSTAGRAM" : "OTHER";

        List<Map<String, Object>> found = instagram != null
                ? jdbc.queryForList("SELECT * FROM pipeline_leads WHERE lower(instagram) = ?", instagram)
                : jdbc.queryForList("SELECT * FROM pipeline_leads WHERE instagram IS NULL AND lower(name) = lower(?) AND lower(coalesce(district,'')) = lower(?)",
                        name, district == null ? "" : district);
        if (found.isEmpty()) {
            UUID id = UUID.randomUUID();
            jdbc.update("INSERT INTO pipeline_leads (id, name, district, channel, instagram, phone, email, stage, note, source, tier, followers_approx, rank, last_contact_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, name, district, channel, instagram, phone, email, stage, note, source, tier,
                    followers, rank, contactAt == null ? null : Timestamp.from(contactAt));
            event(id, "IMPORT", "CSV import" + (status == null ? "" : ": " + clip(status, 200)), actor);
            if (!"TARGET".equals(stage)) eventAt(id, "STAGE", "TARGET->" + stage, actor, contactAt);
            return "created";
        }
        Map<String, Object> cur = found.get(0);
        UUID id = (UUID) cur.get("id");
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        fill(cur, sets, args, "district", district);
        fill(cur, sets, args, "instagram", instagram);
        fill(cur, sets, args, "phone", phone);
        fill(cur, sets, args, "email", email);
        fill(cur, sets, args, "note", note);
        fill(cur, sets, args, "source", source);
        fill(cur, sets, args, "tier", tier);
        fill(cur, sets, args, "followers_approx", followers);
        fill(cur, sets, args, "rank", rank);
        String curStage = (String) cur.get("stage");
        boolean forward = STAGES.indexOf(stage) > STAGES.indexOf(curStage) && !"LOST".equals(curStage) && STAGES.indexOf(stage) <= STAGES.indexOf("REPLIED");
        if (forward) {
            sets.add("stage = ?");
            args.add(stage);
            if (contactAt != null && cur.get("last_contact_at") == null) {
                sets.add("last_contact_at = ?");
                args.add(Timestamp.from(contactAt));
            }
        }
        if (sets.isEmpty()) return "skipped";
        sets.add("updated_at = now()");
        args.add(id);
        jdbc.update("UPDATE pipeline_leads SET " + String.join(", ", sets) + " WHERE id = ?", args.toArray());
        event(id, "IMPORT", "CSV import yenilədi", actor);
        if (forward) eventAt(id, "STAGE", curStage + "->" + stage, actor, contactAt);
        return "updated";
    }

    private static void fill(Map<String, Object> cur, List<String> sets, List<Object> args, String column, Object value) {
        if (value == null) return;
        Object old = cur.get(column);
        if (old == null || (old instanceof String s && s.isBlank())) {
            sets.add(column + " = ?");
            args.add(value);
        }
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> row(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + LEAD_COLS + " FROM pipeline_leads l WHERE l.id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Lead tapılmadı");
        return rows.get(0);
    }

    private Map<String, Object> lead(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("id")));
        m.put("name", r.get("name"));
        m.put("district", r.get("district"));
        m.put("channel", r.get("channel"));
        m.put("instagram", r.get("instagram"));
        m.put("phone", r.get("phone"));
        m.put("email", r.get("email"));
        m.put("stage", r.get("stage"));
        m.put("owner", r.get("owner"));
        m.put("nextStep", r.get("next_step"));
        m.put("nextStepAt", iso(r.get("next_step_at")));
        m.put("note", r.get("note"));
        m.put("source", r.get("source"));
        m.put("tier", r.get("tier"));
        m.put("followersApprox", r.get("followers_approx"));
        m.put("rank", r.get("rank"));
        Object bid = r.get("business_id");
        m.put("businessId", bid == null ? null : publicIds.toPublic(PublicIdKind.BUSINESS, ((Number) bid).longValue()).toString());
        m.put("lastContactAt", iso(r.get("last_contact_at")));
        m.put("createdAt", iso(r.get("created_at")));
        m.put("updatedAt", iso(r.get("updated_at")));
        return m;
    }

    private void event(UUID leadId, String kind, String text, String actor) {
        eventAt(leadId, kind, text, actor, null);
    }

    private void eventAt(UUID leadId, String kind, String text, String actor, Instant at) {
        jdbc.update("INSERT INTO pipeline_events (lead_id, at, kind, text, by_actor) VALUES (?, ?, ?, ?, ?)", leadId,
                Timestamp.from(at == null ? Instant.now() : at), kind, text, actor);
    }

    private void audit(String actor, String action, UUID id, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, 'pipeline_lead', ?, ?)",
                    actor == null ? "unknown" : actor, action, id == null ? null : id.toString(), detail);
        } catch (RuntimeException e) {
            log.warn("Could not write audit row for {}: {}", action, e.toString());
        }
    }

    private static void put(List<String> sets, List<Object> args, String column, Object value) {
        sets.add(column + " = ?");
        args.add(value);
    }

    private static String cell(List<String> cells, Map<String, Integer> col, String name) {
        Integer i = col.get(name);
        if (i == null || i >= cells.size()) return null;
        String v = cells.get(i);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String clip(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static String text(Map<String, Object> body, String key, int max) {
        Object o = body.get(key);
        if (o == null) return null;
        String s = o.toString().trim();
        if (s.isEmpty()) return null;
        if (s.length() > max) throw bad("'" + key + "' çox uzundur (maks. " + max + ")");
        return s;
    }

    private static String email(Map<String, Object> body) {
        String e = text(body, "email", 255);
        if (e != null && !e.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw bad("E-poçt düzgün deyil");
        return lower(e);
    }

    private static String stage(String s) {
        String v = s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
        if (!STAGES.contains(v)) throw bad("Mərhələ yanlışdır: " + s);
        return v;
    }

    private static String channel(String s) {
        String v = s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
        if (!CHANNELS.contains(v)) throw bad("Kanal yanlışdır: " + s);
        return v;
    }

    private static Integer intOf(Object o) {
        if (o == null || o.toString().isBlank()) return null;
        if (o instanceof Number n) return n.intValue();
        Integer v = PipelineCsv.intOrNull(o.toString());
        if (v == null) throw bad("Rəqəm gözlənilir: " + o);
        return v;
    }

    private static Timestamp ts(Object o) {
        if (o == null || o.toString().isBlank()) return null;
        try {
            return Timestamp.from(OffsetDateTime.parse(o.toString().trim()).toInstant());
        } catch (RuntimeException e1) {
            try {
                return Timestamp.from(Instant.parse(o.toString().trim()));
            } catch (RuntimeException e2) {
                throw bad("Tarix ISO formatında olmalıdır (məs. 2026-12-06T10:00:00+04:00)");
            }
        }
    }

    private static String iso(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp t) return t.toInstant().toString();
        if (o instanceof OffsetDateTime d) return d.toInstant().toString();
        return o.toString();
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
