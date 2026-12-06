package com.booksy.platform.inbox;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.service.BusinessApprovalService;
import com.booksy.growth.androidtester.AndroidTesterService;
import com.booksy.growth.assisted.AssistedSalonService;
import com.booksy.growth.lead.SalonLead;
import com.booksy.growth.lead.SalonLeadService;
import com.booksy.platform.admin.PlatformAdminService;
import com.booksy.platform.admin.PlatformTrustService;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
import com.booksy.platform.inbox.InboxModels.Ctx;
import com.booksy.platform.inbox.InboxModels.Extras;
import com.booksy.platform.inbox.InboxModels.Opt;
import com.booksy.platform.inbox.InboxModels.Raw;
import com.booksy.platform.inbox.InboxModels.Recommended;
import com.booksy.platform.inbox.InboxModels.Spec;
import com.booksy.support.dto.AdminTicketThread;
import com.booksy.support.dto.MessageView;
import com.booksy.support.service.SupportAdminService;

/** Customer-facing and onboarding queues: tickets, salon applications, assisted salons, badges, Android testers, leads. */
final class OpsQueueSources {

    private OpsQueueSources() {}

    private static Raw bad(String m) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }

    private static final String OWNER_NAME = "trim(coalesce(u.first_name,'') || ' ' || coalesce(u.last_name,''))";

    // ==================================================================================================== SUPPORT

    @Component
    static class Support extends InboxSource {
        private final SupportAdminService support;
        private final PlatformAdminService admins;

        Support(JdbcTemplate jdbc, SupportAdminService support, PlatformAdminService admins) {
            super(jdbc);
            this.support = support;
            this.admins = admins;
        }

        @Override String type() { return "SUPPORT"; }

        @Override String readPath() { return "/support/tickets"; }

        @Override String inner() {
            return "SELECT t.ref AS src_id, t.requester_type, t.user_id, t.business_id AS biz_id, t.email, t.name, t.category, t.subject, "
                    + "t.priority, t.status AS tstatus, t.assignee, t.last_author_type, t.last_message_at, t.created_at, t.updated_at AS act_at, "
                    + "CASE WHEN t.status = 'NEW' OR (t.status IN ('OPEN','RESOLVED') AND t.last_author_type = 'USER') THEN 'OPEN' "
                    + "WHEN t.status IN ('WAITING_ON_USER','OPEN') THEN 'WAITING' ELSE 'DONE' END AS bucket FROM support_tickets t";
        }

        static String requester(String t) {
            return switch (InboxSource.or(t, "")) { case "USER" -> "müştəri"; case "BUSINESS" -> "salon"; case "GUEST" -> "qonaq"; default -> InboxSource.or(t, "?"); };
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = clip(s(r.get("subject")), 110);
            w.subtitle = or(s(r.get("category")), "?") + " · " + requester(s(r.get("requester_type")))
                    + (r.get("assignee") != null ? " · " + r.get("assignee") : "");
            w.name = s(r.get("name"));
            w.email = s(r.get("email"));
            w.userId = l(r.get("user_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.slaFrom = "NEW".equals(r.get("tstatus")) || inst(r.get("last_message_at")) == null ? w.createdAt : inst(r.get("last_message_at"));
            w.slaMinutes = 60;
            w.severity = switch (or(s(r.get("priority")), "NORMAL")) { case "URGENT", "HIGH" -> "high"; case "LOW" -> "low"; default -> "medium"; };
            w.bucket = s(r.get("bucket"));
            w.a.put("tstatus", s(r.get("tstatus")));
            w.a.put("priority", s(r.get("priority")));
            w.a.put("assignee", s(r.get("assignee")));
            next(w, "reply", "Cavab yaz");
            return w;
        }

        @Override Extras extras(Raw w) {
            AdminTicketThread th = support.detail(w.id);
            List<Map<String, Object>> hist = new ArrayList<>();
            String body = null;
            for (MessageView m : th.messages()) {
                Map<String, Object> h = new java.util.LinkedHashMap<>();
                h.put("at", m.createdAt());
                h.put("who", m.authorType() + (m.authorName() == null ? "" : " · " + m.authorName()));
                h.put("internal", m.internal());
                h.put("text", m.body());
                hist.add(h);
                if (!"ADMIN".equals(m.authorType()) && !m.internal()) body = m.body();
            }
            if (body == null && !th.messages().isEmpty()) body = th.messages().get(th.messages().size() - 1).body();
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Status / prioritet", w.a.get("tstatus") + " / " + w.a.get("priority")));
            ctx.add(new Ctx("Təyin olunub", or(s(w.a.get("assignee")), "kimsə yoxdur")));
            if (th.ticket().bookingRef() != null) ctx.add(new Ctx("Əlaqəli rezervasiya", th.ticket().bookingRef()));
            ctx.add(new Ctx("Mesajların sayı", String.valueOf(th.ticket().messageCount())));
            ctx.addAll(accountContext(w.userId, w.email));
            ctx.addAll(businessContext(w.businessId));
            List<Spec> acts = new ArrayList<>();
            if (!"CLOSED".equals(w.a.get("tstatus"))) {
                String p = "/support/tickets/x/replies";
                acts.add(spec("reply", "Cavab göndər", false, false, true, "POST", p));
                acts.add(spec("note", "Daxili qeyd", false, false, true, "POST", p));
                acts.add(spec("assign_me", "Özümə götür", false, false, false, "PUT", "/support/tickets/x"));
                acts.add(form(spec("assign", "Başqasına təyin et", false, false, false, "PUT", "/support/tickets/x"),
                        "Bilet seçilən admin-ə təyin olunacaq (istifadəçiyə e-poçt getmir).",
                        select("assignee", "Kimə", adminOptions(admins), s(w.a.get("assignee")))));
                acts.add(form(spec("priority", "Prioriteti dəyiş", false, false, false, "PUT", "/support/tickets/x"),
                        "Prioritet dəyişəcək; HIGH və URGENT biletlər siyahıda yuxarı çıxır (istifadəçiyə e-poçt getmir).",
                        select("priority", "Prioritet", List.of(new Opt("LOW", "LOW · aşağı"), new Opt("NORMAL", "NORMAL · adi"),
                                new Opt("HIGH", "HIGH · yüksək"), new Opt("URGENT", "URGENT · təcili")), or(s(w.a.get("priority")), "NORMAL"))));
                if (!"RESOLVED".equals(w.a.get("tstatus"))) acts.add(spec("resolve", "Həll olundu", false, false, false, "PUT", "/support/tickets/x"));
                acts.add(spec("close", "Bağla", false, false, false, "PUT", "/support/tickets/x"));
            }
            Recommended rec = "OPEN".equals(w.bucket)
                    ? new Recommended("reply", "Cavab yaz", "İstifadəçiyə e-poçtla cavab gedəcək, bilet «istifadəçi cavabı gözlənilir» statusuna keçəcək.") : null;
            return new Extras(body, ctx, rec, acts, hist);
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a, Map<String, String> p) {
            switch (key) {
                case "assign" -> { support.update(a.email(), w.id, null, null, p.get("assignee")); return ok("Bilet " + p.get("assignee") + " adlı admin-ə təyin olundu."); }
                case "priority" -> { support.update(a.email(), w.id, null, p.get("priority"), null); return ok("Prioritet " + p.get("priority") + " oldu."); }
                default -> { return perform(w, key, reason, note, a); }
            }
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            switch (key) {
                case "reply" -> { support.reply(a.email(), w.id, note, false, null); return ok("Cavab göndərildi."); }
                case "note" -> { support.reply(a.email(), w.id, note, true, null); return ok("Daxili qeyd əlavə olundu."); }
                case "assign_me" -> { support.update(a.email(), w.id, null, null, a.email()); return ok("Bilet sənə təyin olundu."); }
                case "resolve" -> { support.update(a.email(), w.id, "RESOLVED", null, null); return ok("Bilet həll olundu, istifadəçiyə məlumat gedəcək."); }
                case "close" -> { support.update(a.email(), w.id, "CLOSED", null, null); return ok("Bilet bağlandı."); }
                default -> { bad("Unknown action"); return null; }
            }
        }
    }

    // ================================================================================================ APPLICATION

    @Component
    static class Applications extends InboxSource {
        private final BusinessApprovalService approvals;

        Applications(JdbcTemplate jdbc, BusinessApprovalService approvals) {
            super(jdbc);
            this.approvals = approvals;
        }

        @Override String type() { return "APPLICATION"; }

        @Override String readPath() { return "/business-applications"; }

        @Override String inner() {
            return "SELECT b.public_id::text AS src_id, b.id AS biz_id, b.name AS salon_name, b.category, b.city, b.district, b.phone, b.created_at, "
                    + "b.approval_status, b.approval_note, b.rejected_reason, COALESCE(b.rejected_at, b.approved_at, b.created_at) AS act_at, "
                    + "CASE WHEN b.approval_status = 'PENDING' THEN 'OPEN' ELSE 'DONE' END AS bucket, "
                    + "u.id AS user_id, u.email, " + OWNER_NAME + " AS uname, u.email_verified, u.phone AS owner_phone "
                    + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id WHERE b.parent_business_id IS NULL AND NOT b.is_test";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = "Yeni salon müraciəti: " + or(s(r.get("salon_name")), "adsız");
            w.subtitle = or(s(r.get("category")), "kateqoriya yoxdur") + " · " + or(s(r.get("city")), or(s(r.get("district")), "yer yoxdur"));
            w.name = s(r.get("uname"));
            w.email = s(r.get("email"));
            w.userId = l(r.get("user_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.slaFrom = w.createdAt;
            w.slaMinutes = 24 * 60;
            w.severity = "medium";
            w.bucket = s(r.get("bucket"));
            w.a.put("biz_id", l(r.get("biz_id")));
            w.a.put("astatus", s(r.get("approval_status")));
            w.a.put("verified", b(r.get("email_verified")));
            w.a.put("phone", or(s(r.get("owner_phone")), s(r.get("phone"))));
            w.a.put("rejected_reason", s(r.get("rejected_reason")));
            next(w, "approve", "Təsdiq et");
            return w;
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Müraciət statusu", String.valueOf(w.a.get("astatus"))));
            ctx.add(new Ctx("Sahibin e-poçtu", (b(w.a.get("verified")) ? "təsdiqlənib" : "təsdiqlənməyib")));
            ctx.add(new Ctx("Telefon", or(s(w.a.get("phone")), "-")));
            try {
                Map<String, Object> it = approvals.item((Long) w.a.get("biz_id"));
                ctx.add(new Ctx("Ünvan", or(s(it.get("address")), "-")));
                ctx.add(new Ctx("Komanda", String.valueOf(it.get("teamSize"))));
                ctx.add(new Ctx("Xidmət kateqoriyaları", or(s(it.get("serviceCategories")), "xidmət əlavə edilməyib")));
            } catch (Exception e) {
                ctx.add(new Ctx("Detallar", "oxunmadı"));
            }
            if (w.a.get("rejected_reason") != null) ctx.add(new Ctx("Rədd səbəbi", String.valueOf(w.a.get("rejected_reason"))));
            List<Spec> acts = new ArrayList<>();
            Recommended rec = null;
            if ("OPEN".equals(w.bucket)) {
                acts.add(spec("approve", "Təsdiq et", false, false, true, "POST", "/business-applications/x/approve"));
                acts.add(spec("reject", "Rədd et", true, true, false, "POST", "/business-applications/x/reject"));
                if (b(w.a.get("verified"))) {
                    rec = new Recommended("approve", "Təsdiq et", "Sahibə təsdiq e-poçtu və push gedəcək, salon qurulmağa və rezervasiyaya açılacaq.");
                }
            }
            return new Extras("Salon müraciəti: " + w.title, ctx, rec, acts, auditHistory("business", String.valueOf(w.a.get("biz_id")), 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            long biz = (Long) w.a.get("biz_id");
            switch (key) {
                case "approve" -> { approvals.approve(biz, a.email(), a.userId(), note); return ok("Müraciət təsdiqləndi, sahibə məlumat gedəcək."); }
                case "reject" -> { approvals.reject(biz, a.email(), a.userId(), reason); return ok("Müraciət rədd edildi, sahibə məlumat gedəcək."); }
                default -> { bad("Unknown action"); return null; }
            }
        }
    }

    // ==================================================================================================== ASSISTED

    @Component
    static class Assisted extends InboxSource {
        private final AssistedSalonService assisted;

        Assisted(JdbcTemplate jdbc, AssistedSalonService assisted) {
            super(jdbc);
            this.assisted = assisted;
        }

        @Override String type() { return "ASSISTED"; }

        @Override String readPath() { return "/assisted-salons"; }

        @Override String inner() {
            return "SELECT b.public_id::text AS src_id, b.id AS biz_id, b.name AS salon_name, a.owner_name, a.owner_email AS email, a.created_at, "
                    + "a.invite_sent_at, a.invite_count, a.token_expires_at, a.claimed_at, a.revoked_at, a.existing_account, a.cancel_email_sent_at, "
                    + "(CASE WHEN a.invite_sent_at IS NULL THEN NULL ELSE GREATEST(0, (CURRENT_DATE - a.invite_sent_at::date)) END) AS unclaimed_days, "
                    + "COALESCE(a.claimed_at, a.revoked_at, a.created_at) AS act_at, "
                    + "CASE WHEN a.claimed_at IS NOT NULL OR a.revoked_at IS NOT NULL THEN 'DONE' "
                    + "WHEN (NOT a.existing_account AND (a.token_expires_at IS NULL OR a.token_expires_at < now())) "
                    + "  OR a.invite_sent_at IS NULL OR a.invite_sent_at < now() - interval '3 days' THEN 'OPEN' ELSE 'WAITING' END AS bucket, "
                    + "(NOT a.existing_account AND (a.token_expires_at IS NULL OR a.token_expires_at < now())) AS link_expired "
                    + "FROM assisted_salons a JOIN businesses b ON b.id = a.business_id";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = "Köməkli salon sahibləndirilməyib: " + or(s(r.get("salon_name")), "adsız");
            boolean expired = b(r.get("link_expired"));
            Long sent = l(r.get("invite_count"));
            w.subtitle = or(s(r.get("email")), "-") + " · " + (r.get("invite_sent_at") == null ? "dəvət göndərilməyib"
                    : expired ? "linkin vaxtı bitib" : "dəvət göndərilib (" + (sent == null ? 1 : sent) + "x)");
            w.name = s(r.get("owner_name"));
            w.email = s(r.get("email"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.severity = expired ? "medium" : "low";
            w.bucket = s(r.get("bucket"));
            w.a.put("biz_id", l(r.get("biz_id")));
            w.a.put("claimed", r.get("claimed_at") != null);
            w.a.put("revoked", r.get("revoked_at") != null);
            w.a.put("expired", expired);
            w.a.put("invite_sent_at", inst(r.get("invite_sent_at")));
            w.a.put("cancel_email_sent", r.get("cancel_email_sent_at") != null);
            // "X gündür qəbul etməyib": only while the owner has neither accepted nor been cancelled.
            if (r.get("unclaimed_days") instanceof Number n && r.get("claimed_at") == null && r.get("revoked_at") == null) {
                w.a.put("unclaimed_days", n.intValue());
            }
            next(w, "resend", "Dəvəti yenidən göndər");
            return w;
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Vəziyyət", b(w.a.get("claimed")) ? "sahib götürüb" : b(w.a.get("revoked")) ? "dəvət ləğv edilib"
                    : b(w.a.get("expired")) ? "link vaxtı bitib" : "dəvət gözlənilir"));
            ctx.add(new Ctx("Son dəvət", w.a.get("invite_sent_at") == null ? "göndərilməyib" : String.valueOf(w.a.get("invite_sent_at"))));
            if (w.a.get("unclaimed_days") instanceof Integer d) ctx.add(new Ctx("Qəbul etməyib", d + " gündür"));
            if (b(w.a.get("revoked")) && b(w.a.get("cancel_email_sent"))) ctx.add(new Ctx("Ləğv e-poçtu", "sahibə göndərilib"));
            ctx.addAll(businessContext(w.businessId));
            List<Spec> acts = new ArrayList<>();
            Recommended rec = null;
            if (!b(w.a.get("claimed"))) {
                acts.add(spec("resend", b(w.a.get("revoked")) ? "Dəvəti bərpa et və göndər" : "Dəvəti yenidən göndər", false, false, false,
                        "POST", "/assisted-salons/x/resend"));
                if (!b(w.a.get("revoked"))) acts.add(spec("revoke", "Dəvəti ləğv et", true, true, false, "POST", "/assisted-salons/x/revoke"));
                if (!b(w.a.get("revoked"))) {
                    rec = new Recommended("resend", "Dəvəti yenidən göndər",
                            "Sahibə yeni giriş linki e-poçtla göndəriləcək (saatda/günlük dəvət limiti tətbiq olunur).");
                }
            }
            return new Extras("Sahib hələ şifrə təyin etməyib, salon onun adına açılmayıb.", ctx, rec, acts,
                    auditHistory("ASSISTED_SALON", String.valueOf(w.a.get("biz_id")), 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            long biz = (Long) w.a.get("biz_id");
            switch (key) {
                case "resend" -> { assisted.resend(biz, a.email(), a.userId()); return ok("Dəvət yenidən göndərildi."); }
                case "revoke" -> { assisted.revoke(biz, a.email(), a.userId()); return ok("Dəvət ləğv edildi, salon arxivə göndərildi."); }
                default -> { bad("Unknown action"); return null; }
            }
        }
    }

    // ================================================================================================ VERIFICATION

    /** Only salons already picked up (PENDING); the old page has no salon-side request, so UNVERIFIED salons are not "requests". */
    @Component
    static class Verification extends InboxSource {
        private final PlatformTrustService trust;

        Verification(JdbcTemplate jdbc, PlatformTrustService trust) {
            super(jdbc);
            this.trust = trust;
        }

        @Override String type() { return "VERIFICATION"; }

        @Override String readPath() { return "/verification"; }

        @Override String inner() {
            return "SELECT b.public_id::text AS src_id, b.id AS biz_id, b.name AS salon_name, b.address, b.phone, b.website, "
                    + "b.verification_status AS vstatus, b.verification_notes, b.created_at, COALESCE(b.verified_at, b.created_at) AS act_at, "
                    + "CASE WHEN b.verification_status = 'PENDING' THEN 'OPEN' ELSE 'DONE' END AS bucket, "
                    + "u.id AS user_id, u.email, " + OWNER_NAME + " AS uname, u.email_verified, "
                    + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id) AS bookings, "
                    + "(SELECT COUNT(*) FROM reviews rv WHERE rv.business_id = b.id AND NOT rv.hidden) AS reviews, "
                    + "(SELECT COUNT(*) FROM services sv WHERE sv.business_id = b.id AND sv.is_active) AS services "
                    + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id "
                    + "WHERE b.verification_status IN ('PENDING','VERIFIED') AND b.suspended_at IS NULL";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = "Təsdiq nişanı: " + or(s(r.get("salon_name")), "adsız");
            w.subtitle = "Yoxlanılır · " + r.get("bookings") + " rezervasiya · " + r.get("reviews") + " rəy · " + r.get("services") + " xidmət";
            w.name = s(r.get("uname"));
            w.email = s(r.get("email"));
            w.userId = l(r.get("user_id"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.severity = "low";
            w.bucket = s(r.get("bucket"));
            w.a.put("biz_id", l(r.get("biz_id")));
            w.a.put("address", s(r.get("address")));
            w.a.put("phone", s(r.get("phone")));
            w.a.put("website", s(r.get("website")));
            w.a.put("notes", s(r.get("verification_notes")));
            w.a.put("owner_verified", b(r.get("email_verified")));
            next(w, "verify", "Yoxla və təsdiqlə");
            return w;
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Ünvan", or(s(w.a.get("address")), "-")));
            ctx.add(new Ctx("Telefon / sayt", or(s(w.a.get("phone")), "-") + " / " + or(s(w.a.get("website")), "-")));
            ctx.add(new Ctx("Sahibin e-poçtu", b(w.a.get("owner_verified")) ? "təsdiqlənib" : "təsdiqlənməyib"));
            if (w.a.get("notes") != null) ctx.add(new Ctx("Qeydlər", String.valueOf(w.a.get("notes"))));
            ctx.addAll(businessContext(w.businessId));
            List<Spec> acts = new ArrayList<>();
            if ("OPEN".equals(w.bucket)) {
                acts.add(spec("verify", "Nişanı ver", false, true, false, "PUT", "/businesses/x/verification"));
                acts.add(spec("reject", "Nişanı rədd et", true, true, false, "PUT", "/businesses/x/verification"));
            }
            return new Extras("Salonun məlumatlarına əsasən nişan qərarı verin; nəyi yoxladığınızı səbəb sahəsində yazın.", ctx, null, acts,
                    auditHistory("business", String.valueOf(w.a.get("biz_id")), 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            long biz = (Long) w.a.get("biz_id");
            switch (key) {
                case "verify" -> { trust.setVerification(a.email(), biz, "VERIFIED", reason); return ok("Təsdiq nişanı verildi."); }
                case "reject" -> { trust.setVerification(a.email(), biz, "REJECTED", reason); return ok("Nişan rədd edildi."); }
                default -> { bad("Unknown action"); return null; }
            }
        }
    }

    // ====================================================================================================== ANDROID

    @Component
    static class Android extends InboxSource {
        private final AndroidTesterService testers;

        Android(JdbcTemplate jdbc, AndroidTesterService testers) {
            super(jdbc);
            this.testers = testers;
        }

        @Override String type() { return "ANDROID"; }

        @Override String readPath() { return "/android-testers"; }

        @Override String inner() {
            return "SELECT t.id::text AS src_id, t.email, t.name, t.source, t.app, t.status AS tstatus, t.created_at, "
                    + "COALESCE(t.added_at, t.created_at) AS act_at, CASE WHEN t.status = 'PENDING' THEN 'OPEN' ELSE 'DONE' END AS bucket, "
                    + "t.business_id AS biz_id FROM android_tester_requests t";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            String app = "CUSTOMER".equals(r.get("app")) ? "müştəri tətbiqi" : "biznes tətbiqi";
            w.title = "Android test sorğusu (" + app + ")";
            w.subtitle = or(s(r.get("email")), "-") + " · mənbə: " + or(s(r.get("source")), "-");
            w.name = s(r.get("name"));
            w.email = s(r.get("email"));
            w.businessId = l(r.get("biz_id"));
            w.createdAt = inst(r.get("created_at"));
            w.severity = "low";
            w.bucket = s(r.get("bucket"));
            w.a.put("app", s(r.get("app")));
            next(w, "mark_added", "Play Console-a əlavə etdim");
            return w;
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Tətbiq", or(s(w.a.get("app")), "-")));
            ctx.add(new Ctx("E-poçt", or(w.email, "-")));
            List<Spec> acts = new ArrayList<>();
            Recommended rec = null;
            if ("OPEN".equals(w.bucket)) {
                acts.add(spec("mark_added", "Play Console-a əlavə etdim", false, false, false, "POST", "/android-testers/x/added"));
                acts.add(spec("delete", "Sorğunu sil", true, true, false, "DELETE", "/android-testers/x"));
                rec = new Recommended("mark_added", "Play Console-a əlavə etdim",
                        "Əvvəlcə e-poçtu Play Console test siyahısına əlavə et; basdıqda istifadəçiyə quraşdırma e-poçtu gedəcək.");
            }
            return new Extras("Android test qrupuna əlavə olunmaq istəyən istifadəçi.", ctx, rec, acts, auditHistory("android_tester", w.id, 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            long id = Long.parseLong(w.id);
            switch (key) {
                case "mark_added" -> { testers.markAdded(id); return ok("Əlavə edildi kimi qeyd olundu, quraşdırma e-poçtu göndərildi."); }
                case "delete" -> { testers.delete(id); return ok("Sorğu silindi."); }
                default -> { bad("Unknown action"); return null; }
            }
        }
    }

    // ======================================================================================================== LEAD

    @Component
    static class Leads extends InboxSource {
        private final SalonLeadService leads;

        Leads(JdbcTemplate jdbc, SalonLeadService leads) {
            super(jdbc);
            this.leads = leads;
        }

        @Override String type() { return "LEAD"; }

        @Override String readPath() { return "/salon-leads"; }

        @Override String inner() {
            return "SELECT l.public_id::text AS src_id, l.salon_name, l.contact_name, l.phone, l.email, l.instagram, l.message, l.source, "
                    + "l.status AS lstatus, l.created_at, l.updated_at AS act_at, "
                    + "CASE WHEN l.status = 'NEW' THEN 'OPEN' WHEN l.status IN ('CONTACTED','DEMO_SCHEDULED') THEN 'WAITING' ELSE 'DONE' END AS bucket "
                    + "FROM salon_leads l";
        }

        @Override Raw raw(Map<String, Object> r) {
            Raw w = new Raw();
            w.id = s(r.get("src_id"));
            w.title = "Salon sorğusu: " + or(s(r.get("salon_name")), "adsız");
            w.subtitle = or(s(r.get("contact_name")), "-") + " · " + or(s(r.get("phone")), "telefon yoxdur") + " · " + or(s(r.get("lstatus")), "?");
            w.name = s(r.get("contact_name"));
            w.email = s(r.get("email"));
            w.createdAt = inst(r.get("created_at"));
            w.severity = "NEW".equals(r.get("lstatus")) ? "medium" : "low";
            w.bucket = s(r.get("bucket"));
            w.a.put("lstatus", s(r.get("lstatus")));
            w.a.put("instagram", s(r.get("instagram")));
            w.a.put("message", s(r.get("message")));
            w.a.put("source", s(r.get("source")));
            w.a.put("phone", s(r.get("phone")));
            next(w, "contacted", "Əlaqə saxlandı");
            return w;
        }

        @Override Extras extras(Raw w) {
            List<Ctx> ctx = new ArrayList<>();
            ctx.add(new Ctx("Status", String.valueOf(w.a.get("lstatus"))));
            ctx.add(new Ctx("Telefon", or(s(w.a.get("phone")), "-")));
            ctx.add(new Ctx("Instagram", or(s(w.a.get("instagram")), "-")));
            ctx.add(new Ctx("Mənbə", or(s(w.a.get("source")), "-")));
            String path = "/salon-leads/x";
            List<Spec> acts = new ArrayList<>();
            String st = String.valueOf(w.a.get("lstatus"));
            if ("NEW".equals(st)) acts.add(spec("contacted", "Əlaqə saxlandı", false, false, true, "PATCH", path));
            if ("NEW".equals(st) || "CONTACTED".equals(st)) acts.add(spec("demo_scheduled", "Demo təyin edildi", false, false, true, "PATCH", path));
            if (!"ACTIVE".equals(st)) acts.add(spec("active", "Salon qoşuldu", false, false, true, "PATCH", path));
            if (!"DECLINED".equals(st)) acts.add(spec("declined", "İmtina", true, true, false, "PATCH", path));
            Recommended rec = "NEW".equals(st) ? new Recommended("contacted", "Əlaqə saxlandı",
                    "Sorğu «əlaqə saxlanılıb» statusuna keçəcək və gözləmə növbəsinə düşəcək (müştəriyə e-poçt getmir).") : null;
            return new Extras(or(s(w.a.get("message")), "(mesaj yoxdur)"), ctx, rec, acts, auditHistory("salon_lead", w.id, 5));
        }

        @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
            String status = switch (key) {
                case "contacted" -> "CONTACTED";
                case "demo_scheduled" -> "DEMO_SCHEDULED";
                case "active" -> "ACTIVE";
                case "declined" -> "DECLINED";
                default -> null;
            };
            if (status == null) { bad("Unknown action"); return null; }
            UUID id = UUID.fromString(w.id);
            String text = "declined".equals(key) ? reason : note;
            boolean hasNote = text != null && !text.isBlank();
            String merged = null;
            if (hasNote) {
                SalonLead cur = leads.get(id);
                String old = cur.adminNotes() == null ? "" : cur.adminNotes() + "\n";
                merged = old + "[" + java.time.LocalDate.now() + " " + a.email() + "] " + text.strip();
            }
            leads.update(id, status, merged, hasNote);
            return ok("Sorğunun statusu yeniləndi: " + status + ".");
        }
    }
}
