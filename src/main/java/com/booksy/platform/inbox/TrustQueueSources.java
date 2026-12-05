package com.booksy.platform.inbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.service.LooksService;
import com.booksy.moderation.service.ModerationService;
import com.booksy.platform.admin.AbuseCaseService;
import com.booksy.platform.admin.PlatformOperationsService;
import com.booksy.platform.admin.ReviewReportAdminService;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
import com.booksy.platform.inbox.InboxModels.Ctx;
import com.booksy.platform.inbox.InboxModels.Extras;
import com.booksy.platform.inbox.InboxModels.Raw;
import com.booksy.platform.inbox.InboxModels.Recommended;
import com.booksy.platform.inbox.InboxModels.Spec;

/** Trust and safety queues: abuse cases, content reports, chat reports, reported or low-rated reviews. */
final class TrustQueueSources {

    private TrustQueueSources() {}

    static final int SLA_24H = 24 * 60;

    // =================================================================================================== CASE

    @Component
    static class Cases extends InboxSource {
        private final AbuseCaseService cases;

        Cases(JdbcTemplate jdbc, AbuseCaseService cases) {
            super(jdbc);
            this.cases = cases;
        }

        @Override String type() { return "CASE"; }

        @Override String readPath() { return "/cases"; }

        @Override String inner() {
            return "SELECT c.public_id::text AS src_id, c.id AS case_id, c.subject_type, c.subject_id, c.signal, c.summary, c.severity, "
                    + "c.status AS cstatus, c.assigned_to, c.opened_by, c.opened_at AS created_at, COALESCE(c.resolved_at, c.opened_at) AS act_at, "
                    + "CASE WHEN c.status IN ('OPEN','INVESTIGATING') THEN 'OPEN' ELSE 'DONE' END AS bucket, "
                    + "uu.id AS user_id, uu.email AS user_email, trim(coalesce(uu.first_name,'') || ' ' || coalesce(uu.last_name,'')) AS uname, "
                    + "bb.id AS biz_id, bb.name AS bname "
                    + "FROM abuse_cases c "
                    + "LEFT JOIN users uu ON c.subject_type = 'user' AND (uu.id = CASE WHEN c.subject_id ~ '^[0-9]+$' THEN c.subject_id::bigint END "
                    + "  OR (c.subject_id LIKE '%@%' AND lower(uu.email) = lower(c.subject_id))) "
                    + "LEFT JOIN businesses bb ON c.subject_type = 'business' AND bb.id = CASE WHEN c.subject_id ~ '^[0-9]+$' THEN c.subject_id::bigint END";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = clip(s(r.get("summary")), 110);
            w.subtitle = "Siqnal: " + or(s(r.get("signal")), "əl ilə") + " · " + or(s(r.get("subject_type")), "?")
                    + (r.get("assigned_to") != null ? " · " + r.get("assigned_to") + " işləyir" : " · təyin olunmayıb");
            w.name = or(s(r.get("uname")), s(r.get("bname")));
            w.email = s(r.get("user_email"));
            w.userId = l(r.get("user_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.severity = switch (or(s(r.get("severity")), "MEDIUM")) { case "HIGH" -> "high"; case "LOW" -> "low"; default -> "medium"; };
            w.bucket = s(r.get("bucket"));
            w.a.put("case_id", l(r.get("case_id")));
            w.a.put("subject_type", s(r.get("subject_type")));
            w.a.put("subject_id", s(r.get("subject_id")));
            w.a.put("cstatus", s(r.get("cstatus")));
            w.a.put("assigned", r.get("assigned_to") != null);
            if (r.get("assigned_to") == null) next(w, "assign_me", "Özümə götür"); else next(w, "confirm", "Qərar ver");
            return w;
        }

        @Override Extras extras(Raw w) {
            long id = (Long) w.a.get("case_id");
            Map<String, Object> d = cases.caseDetail(id);
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Status", String.valueOf(w.a.get("cstatus"))));
            ctx.add(new Ctx("Subyekt", w.a.get("subject_type") + " " + w.a.get("subject_id")));
            @SuppressWarnings("unchecked") List<Map<String, Object>> history = (List<Map<String, Object>>) d.get("history");
            ctx.add(new Ctx("Eyni subyekt üzrə əvvəlki hallar", String.valueOf(history == null ? 0 : history.size())));
            if ("user".equals(w.a.get("subject_type"))) ctx.addAll(accountContext(w.userId, w.email));
            else ctx.addAll(businessContext(w.businessId));
            @SuppressWarnings("unchecked") List<Map<String, Object>> events = (List<Map<String, Object>>) d.get("events");
            List<Map<String, Object>> hist = new ArrayList<>();
            if (events != null) for (Map<String, Object> e : events) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("at", inst(e.get("created_at")));
                m.put("actor", e.get("actor"));
                m.put("action", e.get("action"));
                m.put("detail", e.get("detail"));
                hist.add(m);
            }
            List<Spec> acts = new ArrayList<>();
            boolean open = "OPEN".equals(w.bucket);
            if (open) {
                acts.add(spec("assign_me", "Özümə götür", false, false, false, "POST", "/cases/x/assign"));
                acts.add(spec("note", "Qeyd yaz", false, false, true, "POST", "/cases/x/notes"));
                acts.add(spec("confirm", "Təsdiqlə (pozuntu var)", false, true, false, "POST", "/cases/x/resolve"));
                acts.add(spec("dismiss", "Rədd et (əsassız)", false, true, false, "POST", "/cases/x/resolve"));
                if ("user".equals(w.a.get("subject_type")) && w.userId != null) {
                    acts.add(spec("block_account", "Hesabı blokla", true, true, false, "POST", "/cases/x/block-account"));
                }
            }
            Recommended rec = open && !(Boolean) w.a.get("assigned")
                    ? new Recommended("assign_me", "Özümə götür", "Hal «araşdırılır» statusuna keçəcək və komanda görəcək ki, üzərində işləyirsən.") : null;
            return new Extras(w.title, ctx, rec, acts, hist);
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            long id = (Long) w.a.get("case_id");
            switch (key) {
                case "assign_me" -> { cases.assign(a.email(), id, a.email()); return ok("Hal sənə təyin olundu."); }
                case "note" -> { cases.comment(a.email(), id, note); return ok("Qeyd əlavə olundu."); }
                case "confirm" -> { cases.resolve(a.email(), id, true, reason); return ok("Hal təsdiqləndi və bağlandı."); }
                case "dismiss" -> { cases.resolve(a.email(), id, false, reason); return ok("Hal rədd edildi və bağlandı."); }
                case "block_account" -> {
                    cases.blockAccount(a.email(), id, w.userId, reason);
                    return ok("Hesab bloklandı, sessiyalar bağlandı.");
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
            }
        }
    }

    // ============================================================================================ CONTENT_REPORT

    @Component
    static class ContentReports extends InboxSource {
        private final ModerationService moderation;
        private final LooksService looks;
        private final PlatformOperationsService ops;
        private final PublicIds publicIds;

        ContentReports(JdbcTemplate jdbc, ModerationService moderation, LooksService looks, PlatformOperationsService ops, PublicIds publicIds) {
            super(jdbc);
            this.moderation = moderation;
            this.looks = looks;
            this.ops = ops;
            this.publicIds = publicIds;
        }

        @Override String type() { return "CONTENT_REPORT"; }

        @Override String readPath() { return "/content-reports"; }

        @Override String inner() {
            return "SELECT r.public_id::text AS src_id, r.target_type, r.target_ref, r.reason, r.note, r.resolution, r.created_at, "
                    + "COALESCE(r.resolved_at, r.created_at) AS act_at, CASE WHEN r.status = 'OPEN' THEN 'OPEN' ELSE 'DONE' END AS bucket, "
                    + "ru.id AS reporter_id, ru.email AS reporter_email, trim(coalesce(ru.first_name,'') || ' ' || coalesce(ru.last_name,'')) AS reporter_name, "
                    + "b.id AS biz_id, b.name AS salon_name, au.email AS author_email "
                    + "FROM content_reports r LEFT JOIN users ru ON ru.id = r.reporter_user_id "
                    + "LEFT JOIN businesses b ON b.id = r.business_id LEFT JOIN users au ON au.id = r.author_user_id";
        }

        static String target(String t) {
            return switch (or(t, "")) {
                case "LOOK" -> "look";
                case "STORY" -> "hekayə";
                case "REVIEW" -> "rəy";
                case "CONVERSATION" -> "söhbət";
                case "SALON" -> "salon";
                default -> or(t, "məzmun");
            };
        }

        static String reasonLabel(String r) {
            return switch (or(r, "")) {
                case "SPAM" -> "Spam";
                case "ABUSE" -> "Təhqir / qısnama";
                case "NUDITY" -> "Uyğunsuz məzmun";
                case "FAKE" -> "Saxta / yanıldıcı";
                case "OTHER" -> "Digər";
                default -> or(r, "-");
            };
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = "Şikayət: " + target(s(r.get("target_type")));
            w.subtitle = reasonLabel(s(r.get("reason"))) + (r.get("salon_name") != null ? " · " + r.get("salon_name") : "");
            w.name = s(r.get("reporter_name"));
            w.email = s(r.get("reporter_email"));
            w.userId = l(r.get("reporter_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.slaFrom = w.createdAt;
            w.slaMinutes = SLA_24H;
            String reason = or(s(r.get("reason")), "");
            w.severity = reason.equals("NUDITY") || reason.equals("ABUSE") ? "high" : reason.equals("OTHER") ? "low" : "medium";
            w.bucket = s(r.get("bucket"));
            w.a.put("target_type", s(r.get("target_type")));
            w.a.put("target_ref", s(r.get("target_ref")));
            w.a.put("reason", reason);
            w.a.put("note", s(r.get("note")));
            w.a.put("resolution", s(r.get("resolution")));
            w.a.put("author_email", s(r.get("author_email")));
            next(w, "close", "Bağla");
            if (hideable(w) && (reason.equals("NUDITY") || reason.equals("ABUSE"))) next(w, "hide", "Gizlət");
            return w;
        }

        private static boolean hideable(Raw w) {
            String t = String.valueOf(w.a.get("target_type"));
            return t.equals("LOOK") || t.equals("REVIEW");
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Hədəf", target(String.valueOf(w.a.get("target_type"))) + " · " + w.a.get("target_ref")));
            ctx.add(new Ctx("Səbəb", reasonLabel(String.valueOf(w.a.get("reason")))));
            if (w.a.get("author_email") != null) ctx.add(new Ctx("Məzmunun müəllifi", String.valueOf(w.a.get("author_email"))));
            Long same = jdbc.queryForObject("SELECT COUNT(*) FROM content_reports WHERE target_ref = ? AND target_type = ?", Long.class,
                    w.a.get("target_ref"), w.a.get("target_type"));
            ctx.add(new Ctx("Bu məzmuna ümumi şikayət", String.valueOf(same == null ? 0 : same)));
            if (w.a.get("resolution") != null) ctx.add(new Ctx("Qərar", String.valueOf(w.a.get("resolution"))));
            ctx.addAll(businessContext(w.businessId));
            List<Spec> acts = new ArrayList<>();
            Recommended rec = null;
            if ("OPEN".equals(w.bucket)) {
                acts.add(spec("close", "Bağla (məzmun qaydasındadır)", false, false, true, "POST", "/content-reports/x/close"));
                if (hideable(w)) {
                    acts.add(spec("hide", "Məzmunu gizlət", true, true, false, "POST", "/content-reports/x/close"));
                    String reason = String.valueOf(w.a.get("reason"));
                    if (reason.equals("NUDITY") || reason.equals("ABUSE") || reason.equals("SPAM")) {
                        rec = new Recommended("hide", "Məzmunu gizlət",
                                "Məzmun dərhal ictimai səhifələrdən çıxacaq və şikayət bağlanacaq (gizlətmə geri qaytarıla bilər).");
                    }
                }
            }
            return new Extras(s(w.a.get("note")), ctx, rec, acts, auditHistory("content_report", w.id, 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            switch (key) {
                case "close" -> {
                    moderation.close(w.id, a.email(), note);
                    return ok("Şikayət bağlandı.");
                }
                case "hide" -> {
                    String type = String.valueOf(w.a.get("target_type"));
                    String ref = String.valueOf(w.a.get("target_ref"));
                    UUID target;
                    try {
                        target = UUID.fromString(ref);
                    } catch (IllegalArgumentException e) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Hədəfin identifikatoru səhvdir");
                    }
                    if ("LOOK".equals(type)) {
                        looks.hide(target, reason, a.email());
                    } else if ("REVIEW".equals(type)) {
                        long reviewId = publicIds.find(PublicIdKind.REVIEW, target)
                                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rəy tapılmadı"));
                        ops.setReviewHidden(a.email(), reviewId, true, reason);
                    } else {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bu növ məzmun gizlədilə bilmir");
                    }
                    try {
                        moderation.close(w.id, a.email(), "Hidden: " + reason);
                    } catch (ResponseStatusException e) {
                        // hiding a look already closes its reports
                    }
                    return ok("Məzmun gizlədildi və şikayət bağlandı.");
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
            }
        }
    }

    // ============================================================================================ MESSAGE_REPORT

    /**
     * Chat reports have no status column and no decision endpoint (the old page is read-only), so "reviewed" is an
     * admin_audit row; the message text is never read or shown here (privacy rule of the old page).
     */
    @Component
    static class MessageReports extends InboxSource {
        MessageReports(JdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override String type() { return "MESSAGE_REPORT"; }

        @Override String readPath() { return "/messaging/reports"; }

        @Override String inner() {
            return "SELECT r.public_id::text AS src_id, r.reporter_side, r.reason, r.created_at, r.created_at AS act_at, "
                    + "CASE WHEN EXISTS (SELECT 1 FROM admin_audit a WHERE a.action = 'inbox.message_report.reviewed' "
                    + "  AND a.target_id = r.public_id::text) THEN 'DONE' ELSE 'OPEN' END AS bucket, "
                    + "b.id AS biz_id, b.name AS salon_name, ru.id AS user_id, ru.email AS email, "
                    + "trim(coalesce(ru.first_name,'') || ' ' || coalesce(ru.last_name,'')) AS uname "
                    + "FROM message_reports r JOIN businesses b ON b.id = r.business_id LEFT JOIN users ru ON ru.id = r.reporter_user_id "
                    + "WHERE r.created_at > now() - interval '60 days'";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = "Söhbət şikayəti";
            String side = "SALON".equalsIgnoreCase(s(r.get("reporter_side"))) ? "salon" : "müştəri";
            w.subtitle = or(s(r.get("salon_name")), "-") + " · şikayətçi: " + side + " · " + or(s(r.get("reason")), "səbəb göstərilməyib");
            w.name = s(r.get("uname"));
            w.email = s(r.get("email"));
            w.userId = l(r.get("user_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.slaFrom = w.createdAt;
            w.slaMinutes = SLA_24H;
            w.severity = "medium";
            w.bucket = s(r.get("bucket"));
            w.a.put("side", side);
            w.a.put("reason", s(r.get("reason")));
            next(w, "reviewed", "Baxıldı");
            return w;
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Şikayətçi tərəf", String.valueOf(w.a.get("side"))));
            ctx.add(new Ctx("Səbəb", or(s(w.a.get("reason")), "-")));
            ctx.add(new Ctx("Məxfilik", "Söhbətin mətni burada göstərilmir"));
            ctx.addAll(businessContext(w.businessId));
            List<Spec> acts = new ArrayList<>();
            if ("OPEN".equals(w.bucket)) acts.add(spec("reviewed", "Baxıldı", false, false, true, "POST", "/messaging/reports/x/reviewed"));
            return new Extras("Söhbət şikayəti: yalnız metadata göstərilir.", ctx, null, acts, auditHistory("message_report", w.id, 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            if (!"reviewed".equals(key)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
            return ok("Şikayət «baxıldı» kimi qeyd edildi.");
        }
    }

    // ===================================================================================================== REVIEW

    /** Reviews salons reported (review_reports) plus fresh low-rated reviews nobody has answered (the moderation page's "needs a look"). */
    @Component
    static class Reviews extends InboxSource {
        private final ReviewReportAdminService reports;
        private final PlatformOperationsService ops;

        Reviews(JdbcTemplate jdbc, ReviewReportAdminService reports, PlatformOperationsService ops) {
            super(jdbc);
            this.reports = reports;
            this.ops = ops;
        }

        @Override String type() { return "REVIEW"; }

        @Override String readPath() { return "/review-reports"; }

        @Override String inner() {
            String cols = "rv.id AS review_id, rv.rating, rv.comment AS review_comment, b.id AS biz_id, b.name AS biz_name, "
                    + "u.id AS user_id, u.email AS email, trim(coalesce(u.first_name,'') || ' ' || coalesce(u.last_name,'')) AS uname";
            return "SELECT 'report-' || rr.public_id::text AS src_id, 'REPORT' AS kind, rr.reason, rr.comment AS note, rr.status AS rstatus, rr.resolution, "
                    + "rr.created_at, COALESCE(rr.resolved_at, rr.created_at) AS act_at, "
                    + "CASE WHEN rr.status = 'CLOSED' THEN 'DONE' ELSE 'OPEN' END AS bucket, " + cols
                    + " FROM review_reports rr JOIN reviews rv ON rv.id = rr.review_id LEFT JOIN businesses b ON b.id = rr.business_id "
                    + "LEFT JOIN users u ON u.id = rv.user_id "
                    + "UNION ALL "
                    + "SELECT 'review-' || rv.public_id::text, 'LOW', NULL::text, NULL::text, NULL::text, NULL::text, rv.created_at, rv.created_at, "
                    + "CASE WHEN EXISTS (SELECT 1 FROM admin_audit a WHERE a.action = 'inbox.review.keep' "
                    + "  AND a.target_id = 'review-' || rv.public_id::text) THEN 'DONE' ELSE 'OPEN' END, " + cols
                    + " FROM reviews rv LEFT JOIN businesses b ON b.id = rv.business_id LEFT JOIN users u ON u.id = rv.user_id "
                    + "WHERE rv.hidden = false AND rv.rating <= 2 AND rv.reply IS NULL AND rv.created_at > now() - interval '30 days'";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            boolean report = "REPORT".equals(r.get("kind"));
            w.id = s(r.get("src_id"));
            w.name = s(r.get("uname"));
            w.email = s(r.get("email"));
            w.userId = l(r.get("user_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.bucket = s(r.get("bucket"));
            w.a.put("kind", report ? "REPORT" : "LOW");
            w.a.put("review_id", l(r.get("review_id")));
            w.a.put("rating", r.get("rating"));
            w.a.put("review_comment", s(r.get("review_comment")));
            w.a.put("note", s(r.get("note")));
            w.a.put("rstatus", s(r.get("rstatus")));
            w.a.put("resolution", s(r.get("resolution")));
            String comment = clip(s(r.get("review_comment")), 90);
            if (report) {
                w.title = "Rəy şikayəti: " + or(s(r.get("biz_name")), "salon");
                w.subtitle = "Səbəb: " + or(s(r.get("reason")), "-") + " · rəy " + r.get("rating") + "★" + (comment == null ? "" : " · " + comment);
                w.severity = "medium";
                if ("REVIEWING".equals(r.get("rstatus"))) next(w, "hide", "Qərar ver"); else next(w, "take", "Baxışa götür");
            } else {
                w.title = "Aşağı reytinqli rəy (" + r.get("rating") + "★)";
                w.subtitle = or(s(r.get("biz_name")), "-") + (comment == null ? "" : " · " + comment);
                w.severity = "low";
                next(w, "keep", "Saxla");
            }
            return w;
        }

        @Override Extras extras(Raw w) {
            boolean report = "REPORT".equals(w.a.get("kind"));
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Reytinq", w.a.get("rating") + "★"));
            if (report) {
                ctx.add(new Ctx("Şikayət statusu", or(s(w.a.get("rstatus")), "-")));
                if (w.a.get("resolution") != null) ctx.add(new Ctx("Qərar", String.valueOf(w.a.get("resolution"))));
            }
            ctx.addAll(businessContext(w.businessId));
            ctx.addAll(accountContext(w.userId, w.email));
            List<Spec> acts = new ArrayList<>();
            boolean open = "OPEN".equals(w.bucket);
            if (open && report) {
                if (!"REVIEWING".equals(w.a.get("rstatus"))) acts.add(spec("take", "Baxışa götür", false, false, false, "PUT", "/review-reports/x"));
                acts.add(spec("hide", "Rəyi gizlət", true, true, false, "PUT", "/review-reports/x"));
                acts.add(spec("reject", "Şikayəti rədd et (rəy qalır)", false, false, true, "PUT", "/review-reports/x"));
            } else if (open) {
                acts.add(spec("hide", "Rəyi gizlət", true, true, false, "PUT", "/reviews/x/hidden"));
                acts.add(spec("keep", "Saxla (problem yoxdur)", false, false, true, "PUT", "/reviews/x/hidden"));
            }
            String body = report ? "Salonun şikayəti: " + or(s(w.a.get("note")), "-") + "\n\nRəy: " + or(s(w.a.get("review_comment")), "-")
                    : or(s(w.a.get("review_comment")), "(mətn yoxdur)");
            return new Extras(body, ctx, null, acts, auditHistory("review", w.id, 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            boolean report = "REPORT".equals(w.a.get("kind"));
            long reviewId = (Long) w.a.get("review_id");
            switch (key) {
                case "take" -> {
                    reports.act(a.email(), w.id.substring("report-".length()), "REVIEW", null);
                    return ok("Şikayət baxışa götürüldü.");
                }
                case "reject" -> {
                    reports.act(a.email(), w.id.substring("report-".length()), "REJECT", note);
                    return ok("Şikayət rədd edildi, rəy qalır.");
                }
                case "hide" -> {
                    if (report) reports.act(a.email(), w.id.substring("report-".length()), "HIDE", reason);
                    else ops.setReviewHidden(a.email(), reviewId, true, reason);
                    return ok("Rəy gizlədildi.");
                }
                case "keep" -> { return ok("Rəy saxlanıldı, növbədən çıxdı."); }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
            }
        }
    }
}
