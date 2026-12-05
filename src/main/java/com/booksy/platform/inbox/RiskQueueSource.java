package com.booksy.platform.inbox;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.admin.PlatformRiskService;
import com.booksy.platform.admin.PlatformTrustService;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
import com.booksy.platform.inbox.InboxModels.Ctx;
import com.booksy.platform.inbox.InboxModels.Extras;
import com.booksy.platform.inbox.InboxModels.Opt;
import com.booksy.platform.inbox.InboxModels.Raw;
import com.booksy.platform.inbox.InboxModels.Recommended;
import com.booksy.platform.inbox.InboxModels.Spec;

/**
 * Risk signals (the old "Risk" page) as read-only inbox items. The signals are live queries with no row of their own,
 * so an item is "closed" by an admin_audit row (inbox.risk.reviewed / inbox.risk.block), the same way chat reports are.
 * "Qara siyahıya əlavə et" calls PlatformTrustService.block, exactly like the Blocklist page.
 */
@Component
class RiskQueueSource extends InboxSource {

    private final PlatformRiskService risk;
    private final PlatformTrustService trust;

    RiskQueueSource(JdbcTemplate jdbc, PlatformRiskService risk, PlatformTrustService trust) {
        super(jdbc);
        this.risk = risk;
        this.trust = trust;
    }

    @Override String type() { return "RISK"; }

    @Override String readPath() { return "/risk"; }

    /** Not SQL-backed: load() and one() read the live signals. */
    @Override String inner() { return "SELECT 1"; }

    @Override Raw raw(Map<String, Object> r) { throw new UnsupportedOperationException(); }

    private static String key(String v) {
        return v == null ? "" : v.toLowerCase().replaceAll("[^a-z0-9]", "");
    }

    private Set<String> closed() {
        Set<String> out = new HashSet<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT target_id FROM admin_audit WHERE target_type = 'risk' "
                + "AND action IN ('inbox.risk.reviewed', 'inbox.risk.block')")) {
            out.add(String.valueOf(r.get("target_id")));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> m, String k) {
        Object o = m.get(k);
        return o instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    private static Raw item(String id, String title, String subtitle, String severity) {
        Raw w = new Raw();
        w.type = "RISK";
        w.id = id;
        w.title = title;
        w.subtitle = subtitle;
        w.severity = severity;
        return w;
    }

    private static void ctx(Raw w, String label, Object value) {
        @SuppressWarnings("unchecked") List<Ctx> c = (List<Ctx>) w.a.computeIfAbsent("ctx", k -> new ArrayList<Ctx>());
        c.add(new Ctx(label, value == null ? "-" : String.valueOf(value)));
    }

    private static void blockable(Raw w, String kind, Object value) {
        w.a.put("block_kind", kind);
        w.a.put("block_value", value == null ? null : String.valueOf(value));
    }

    private List<Raw> all() {
        Map<String, Object> sig = risk.signals();
        List<Raw> out = new ArrayList<>();
        for (Map<String, Object> r : list(sig, "selfReferrals")) {
            Raw w = item("selfref-" + r.get("id"), "Öz-özünə yönləndirmə: " + r.get("referred_email"),
                    "Yönləndirən: " + r.get("referrer_email") + " · " + r.get("reward_points") + " xal · status " + r.get("status"), "high");
            w.createdAt = inst(r.get("created_at"));
            w.email = s(r.get("referred_email"));
            ctx(w, "Yönləndirən", r.get("referrer_email") + " · " + or(s(r.get("referrer_phone")), "telefon yoxdur"));
            ctx(w, "Yönləndirilən", r.get("referred_email") + " · " + or(s(r.get("referred_phone")), "telefon yoxdur"));
            ctx(w, "Yönləndirilənin rezervasiyaları", r.get("referred_bookings"));
            ctx(w, "Mükafat", r.get("reward_points") + " xal · kod " + r.get("code"));
            w.a.put("body", "Eyni telefon və ya eyni soyad ilə, heç rezervasiya etməyən yeni hesab. Bu, istifadəçini ittiham etmir, yalnız baxmağa dəyər siqnaldır.");
            blockable(w, "email", r.get("referred_email"));
            out.add(w);
        }
        for (Map<String, Object> r : list(sig, "duplicateAccounts")) {
            String phone = s(r.get("phone"));
            Raw w = item("dup-" + key(phone), "Eyni telefonla " + r.get("accounts") + " hesab: " + phone, or(s(r.get("emails")), "-"), "low");
            w.createdAt = inst(r.get("first_seen"));
            ctx(w, "Telefon", phone);
            ctx(w, "Hesablar", r.get("emails"));
            ctx(w, "İlk / son qeydiyyat", inst(r.get("first_seen")) + " / " + inst(r.get("latest")));
            w.a.put("body", "Adətən zərərsizdir (iş və şəxsi e-poçt), amma yönləndirmə bonusu və ilk ziyarət endirimi bu yolla sui-istifadə edilir.");
            blockable(w, "phone", phone);
            out.add(w);
        }
        for (Map<String, Object> r : list(sig, "refundHeavy")) {
            Raw w = item("refund-" + r.get("id"), "Çox geri qaytarma: " + r.get("name"),
                    r.get("refund_count") + " geri qaytarma · " + r.get("refunded") + " / " + r.get("takings") + " (90 gün)", "medium");
            w.businessId = l(r.get("id"));
            ctx(w, "Dövriyyə (90 gün)", r.get("takings"));
            ctx(w, "Geri qaytarılan", r.get("refunded"));
            w.a.put("body", "Geri qaytarma payı digərlərindən xeyli yüksəkdir: ya çətinlikdə olan salon, ya da pulun arxa qapıdan çıxması.");
            out.add(w);
        }
        for (Map<String, Object> r : list(sig, "giftCardPatterns")) {
            Raw w = item("gift-" + key(s(r.get("code"))), "Hədiyyə kartı: " + r.get("why"),
                    or(s(r.get("business_name")), "-") + " · " + r.get("initial_amount") + " · qalıq " + r.get("balance"), "medium");
            w.createdAt = inst(r.get("created_at"));
            w.businessId = l(r.get("business_id"));
            ctx(w, "Kod", r.get("code"));
            ctx(w, "Kimə verilib", r.get("issued_to_email"));
            w.a.put("body", "Hədiyyə kartı platformada endirimi gizlətməyin ən asan yoludur: sahibə verilən və ya verildiyi gün boşaldılan kartlar.");
            out.add(w);
        }
        for (Map<String, Object> r : list(sig, "reviewsWithoutVisits")) {
            Raw w = item("novisit-" + r.get("id"), "Ziyarətsiz rəy: " + or(s(r.get("business_name")), "salon") + " (" + r.get("rating") + "★)",
                    "Müəllif: " + r.get("author_email"), "low");
            w.createdAt = inst(r.get("created_at"));
            w.businessId = l(r.get("business_id"));
            w.email = s(r.get("author_email"));
            ctx(w, "Müəllif", r.get("author_email"));
            w.a.put("body", "Müəllif bu salonda heç vaxt rezervasiya etməyib: ya rezervasiya platformadan kənarda olub, ya rəy həqiqi deyil.");
            out.add(w);
        }
        for (Map<String, Object> r : list(sig, "serialCancellers")) {
            String email = s(r.get("email"));
            Raw w = item("cancel-" + key(email), "Tez-tez ləğv edən: " + email,
                    r.get("bookings") + " rezervasiya · " + r.get("cancelled") + " ləğv · " + r.get("no_shows") + " gəlmədi", "low");
            w.email = email;
            ctx(w, "Rezervasiyalar (180 gün)", r.get("bookings"));
            ctx(w, "Ləğv / gəlmədi", r.get("cancelled") + " / " + r.get("no_shows"));
            w.a.put("body", "Rezervasiya edib daim ləğv edən müştəri salonun gününü alır; üç belə müştəri salonun platformaya inamını itirir.");
            blockable(w, "email", email);
            out.add(w);
        }
        return out;
    }

    @Override List<Raw> load(String bucket, int limit, String filter) {
        Set<String> closed = closed();
        List<Raw> out = new ArrayList<>();
        for (Raw w : all()) {
            boolean done = closed.contains(w.id);
            w.bucket = done ? "DONE" : "OPEN";
            if ("OPEN".equals(bucket) && !done) out.add(w);
            else if (("DONE".equals(bucket) || "NOT_OPEN".equals(bucket)) && done) out.add(w);
            if (out.size() >= limit) break;
        }
        return out;
    }

    @Override Optional<Raw> one(String sourceId) {
        Set<String> closed = closed();
        return all().stream().filter(w -> w.id.equals(sourceId)).findFirst().map(w -> {
            w.bucket = closed.contains(w.id) ? "DONE" : "OPEN";
            return w;
        });
    }

    @Override Extras extras(Raw w) {
        @SuppressWarnings("unchecked") List<Ctx> ctx = w.a.get("ctx") instanceof List<?> c ? (List<Ctx>) c : new ArrayList<>();
        List<Spec> acts = new ArrayList<>();
        Recommended rec = null;
        if ("OPEN".equals(w.bucket)) {
            if (w.a.get("block_kind") != null) {
                acts.add(form(spec("block", "Qara siyahıya əlavə et", true, true, false, "POST", "/risk/x/block"),
                        "Bu dəyərlə yeni qeydiyyat və giriş bloklanacaq. Qara siyahı səhifəsindən geri götürmək olar; səbəb audit jurnalına yazılır.",
                        select("kind", "Növ", List.of(new Opt("email", "E-poçt"), new Opt("phone", "Telefon"), new Opt("domain", "Domen (bütün şirkət)")),
                                String.valueOf(w.a.get("block_kind"))),
                        text("value", "Dəyər", "text", true, String.valueOf(w.a.get("block_value")))));
            }
            acts.add(form(spec("reviewed", "Bağla", false, false, true, "POST", "/risk/x/reviewed"),
                    "Siqnal baxıldı kimi qeyd olunacaq və növbədən çıxacaq. Heç bir hesaba və ya salona toxunulmur."));
        }
        return new Extras(s(w.a.get("body")), ctx, rec, acts, auditHistory("risk", w.id, 5));
    }

    @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a) {
        return perform(w, key, reason, note, a, Map.of());
    }

    @Override ActionResult perform(Raw w, String key, String reason, String note, Actor a, Map<String, String> p) {
        switch (key) {
            case "block" -> {
                trust.block(a.email(), p.get("kind"), p.get("value"), reason, null);
                return ok("Qara siyahıya əlavə edildi.");
            }
            case "reviewed" -> { return ok("Siqnal «baxıldı» kimi qeyd edildi."); }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
        }
    }
}
