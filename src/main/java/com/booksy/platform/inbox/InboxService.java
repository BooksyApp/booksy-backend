package com.booksy.platform.inbox;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.inbox.InboxModels.ActionDef;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
import com.booksy.platform.inbox.InboxModels.Counts;
import com.booksy.platform.inbox.InboxModels.Detail;
import com.booksy.platform.inbox.InboxModels.Extras;
import com.booksy.platform.inbox.InboxModels.Item;
import com.booksy.platform.inbox.InboxModels.Listing;
import com.booksy.platform.inbox.InboxModels.NextAction;
import com.booksy.platform.inbox.InboxModels.Raw;
import com.booksy.platform.inbox.InboxModels.Spec;
import com.booksy.platform.inbox.InboxModels.Who;
import com.booksy.platform.security.AdminAccess;

/**
 * The unified back-office inbox: merges the work queues of the separate admin pages. Reads are one query per source
 * (open rows) plus one more for waiting/done rows when asked; actions delegate to the services the old pages call.
 * Who sees and presses what follows {@link AdminAccess} for the old page's own endpoint, per type.
 */
@Service
public class InboxService {

    private static final Logger log = LoggerFactory.getLogger(InboxService.class);
    private static final int OPEN_CAP = 300;
    private static final int OTHER_CAP = 100;
    private static final Set<String> STATUSES = Set.of("OPEN", "WAITING", "DONE", "ALL");

    private final Map<String, InboxSource> sources = new LinkedHashMap<>();
    private final JdbcTemplate jdbc;
    private final PublicIds publicIds;

    public InboxService(List<InboxSource> all, JdbcTemplate jdbc, PublicIds publicIds) {
        for (String t : List.of("SUPPORT", "CASE", "CONTENT_REPORT", "LOOK", "MESSAGE_REPORT", "REVIEW", "APPLICATION", "ASSISTED",
                "VERIFICATION", "ANDROID", "LEAD", "RISK")) {
            all.stream().filter(s -> s.type().equals(t)).findFirst().ifPresent(s -> sources.put(t, s));
        }
        this.jdbc = jdbc;
        this.publicIds = publicIds;
    }

    /** Whether the old page's own endpoint (method + path under /api/admin) is open to this level. */
    public static boolean may(String level, String method, String path) {
        return AdminAccess.allowed(level, method, "/api/admin" + path);
    }

    private static String norm(String v) {
        return v == null ? "" : v.trim().toUpperCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------------------------------------- list

    public Listing list(String level, String typeRaw, String statusRaw, String q, int limit, String cursor) {
        return list(level, typeRaw, statusRaw, q, limit, cursor, null);
    }

    /** {@code filterRaw} names a view of one type (REVIEW "contact"); it only applies together with that type. */
    public Listing list(String level, String typeRaw, String statusRaw, String q, int limit, String cursor, String filterRaw) {
        String type = norm(typeRaw);
        String filter = filterRaw == null || filterRaw.isBlank() || type.isEmpty() ? null : filterRaw.trim().toLowerCase(Locale.ROOT);
        if (filter != null && !(type.equals("REVIEW") && filter.equals("contact"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter");
        }
        if (!type.isEmpty() && !sources.containsKey(type)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown type");
        String status = statusRaw == null || statusRaw.isBlank() ? "OPEN" : norm(statusRaw);
        if (!STATUSES.contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status must be OPEN, WAITING, DONE or ALL");
        int lim = Math.max(1, Math.min(limit, 100));
        int offset = 0;
        if (cursor != null && !cursor.isBlank()) {
            try {
                offset = Math.max(0, Integer.parseInt(cursor.trim()));
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bad cursor");
            }
        }

        Map<String, List<Raw>> open = new LinkedHashMap<>();
        List<Raw> other = new ArrayList<>();
        for (InboxSource s : sources.values()) {
            if (!may(level, "GET", s.readPath())) continue;
            open.put(s.type(), safe(s, "OPEN", OPEN_CAP));
            boolean wanted = type.isEmpty() || type.equals(s.type());
            if (wanted && !status.equals("OPEN")) {
                String bucket = status.equals("ALL") ? "NOT_OPEN" : status;
                other.addAll(safe(s, bucket, OTHER_CAP));
            }
        }

        List<Raw> all = new ArrayList<>();
        open.values().forEach(all::addAll);
        all.addAll(other);
        List<Item> items = build(all);
        // A named view reads its own rows (the normal OPEN rows of that type never include them).
        List<Item> shown = items;
        Map<String, Long> filters = new LinkedHashMap<>();
        if (type.equals("REVIEW") && open.containsKey("REVIEW")) {
            InboxSource rs = sources.get("REVIEW");
            List<Raw> contactOpen = safe(rs, "OPEN", OPEN_CAP, "contact");
            filters.put("contact", (long) contactOpen.size());
            if (filter != null) {
                List<Raw> view = new ArrayList<>(contactOpen);
                if (!status.equals("OPEN")) view.addAll(safe(rs, status.equals("ALL") ? "NOT_OPEN" : status, OTHER_CAP, "contact"));
                shown = build(view);
            }
        }

        Map<String, Long> byType = new LinkedHashMap<>();
        long openN = 0;
        long late = 0;
        for (InboxSource s : sources.values()) if (open.containsKey(s.type())) byType.put(s.type(), 0L);
        for (Item it : items) {
            if (!"OPEN".equals(it.status())) continue;
            byType.merge(it.type(), 1L, Long::sum);
            openN++;
            if ("LATE".equals(it.slaState())) late++;
        }

        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Item> view = shown.stream()
                .filter(it -> type.isEmpty() || it.type().equals(type))
                .filter(it -> status.equals("ALL") || it.status().equals(status))
                .filter(it -> needle.isEmpty() || haystack(it).contains(needle))
                .sorted(ORDER)
                .collect(Collectors.toList());
        int end = Math.min(view.size(), offset + lim);
        List<Item> page = offset >= view.size() ? List.of() : view.subList(offset, end);
        return new Listing(page, new Counts(byType, openN, late, filters), end < view.size() ? String.valueOf(end) : null);
    }

    private static String haystack(Item it) {
        return (it.title() + " " + it.subtitle() + " " + it.id() + " " + (it.who().name() == null ? "" : it.who().name()) + " "
                + (it.who().email() == null ? "" : it.who().email())).toLowerCase(Locale.ROOT);
    }

    private static int rank(String s) {
        return switch (s == null ? "" : s) { case "high" -> 0; case "medium" -> 1; default -> 2; };
    }

    private static int statusRank(String s) {
        return switch (s) { case "OPEN" -> 0; case "WAITING" -> 1; default -> 2; };
    }

    private static final Comparator<Item> ORDER = Comparator
            .comparingInt((Item i) -> "LATE".equals(i.slaState()) ? 0 : 1)
            .thenComparingInt(i -> statusRank(i.status()))
            .thenComparingInt(i -> rank(i.severity()))
            .thenComparing(i -> i.createdAt() == null ? Instant.MAX : i.createdAt());

    private List<Raw> safe(InboxSource s, String bucket, int cap) {
        return safe(s, bucket, cap, null);
    }

    private List<Raw> safe(InboxSource s, String bucket, int cap, String filter) {
        try {
            return s.load(bucket, cap, filter);
        } catch (RuntimeException e) {
            // One broken queue must not take the whole inbox down.
            log.warn("Inbox source {} failed to load {}: {}", s.type(), bucket, e.toString());
            return List.of();
        }
    }

    // ----------------------------------------------------------------------------------------------- detail

    public Detail detail(String level, String typeRaw, String sourceId) {
        InboxSource s = source(typeRaw);
        if (!may(level, "GET", s.readPath())) throw forbidden();
        Raw raw = s.one(sourceId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Element tapılmadı"));
        Item item = build(List.of(raw)).get(0);
        Extras ex = s.extras(raw);
        List<ActionDef> actions = allowed(level, ex);
        return new Detail(item, ex.body(), ex.context(), ex.recommended() != null && actions.stream().anyMatch(a -> a.key().equals(ex.recommended().key()))
                ? ex.recommended() : null, actions, ex.history());
    }

    private static List<ActionDef> allowed(String level, Extras ex) {
        return ex.actions().stream().filter(a -> may(level, a.method(), a.path())).map(Spec::def).collect(Collectors.toList());
    }

    // -------------------------------------------------------------------------------------------------- bulk

    private record BulkAct(String type, String key, String label, boolean danger, boolean needsReason, String method, String path) {}

    /** Actions that make sense on many rows at once: no free text per row, same effect on each. Paths mirror the old pages' endpoints. */
    private static final List<BulkAct> BULK = List.of(
            new BulkAct("SUPPORT", "resolve", "Həll et", false, false, "PUT", "/support/tickets/x"),
            new BulkAct("SUPPORT", "close", "Bağla", false, false, "PUT", "/support/tickets/x"),
            new BulkAct("CASE", "assign_me", "Özümə götür", false, false, "POST", "/cases/x/assign"),
            new BulkAct("CASE", "dismiss", "Rədd et (əsassız)", false, true, "POST", "/cases/x/resolve"),
            new BulkAct("CASE", "confirm", "Təsdiqlə (pozuntu var)", false, true, "POST", "/cases/x/resolve"),
            new BulkAct("CONTENT_REPORT", "close", "Şikayəti bağla (qaydasındadır)", false, false, "POST", "/content-reports/x/close"),
            new BulkAct("CONTENT_REPORT", "hide", "Məzmunu gizlət", true, true, "POST", "/content-reports/x/close"),
            new BulkAct("LOOK", "approve", "Təsdiq et", false, false, "POST", "/looks/x/approve"),
            new BulkAct("LOOK", "reject", "Rədd et", true, true, "POST", "/looks/x/reject"),
            new BulkAct("MESSAGE_REPORT", "reviewed", "Baxıldı", false, false, "POST", "/messaging/reports/x/reviewed"),
            new BulkAct("REVIEW", "keep", "Saxla", false, false, "PUT", "/reviews/x/hidden"),
            new BulkAct("REVIEW", "reject", "Şikayəti rədd et (rəy qalır)", false, false, "PUT", "/review-reports/x"),
            new BulkAct("REVIEW", "hide", "Rəyi gizlət", true, true, "PUT", "/review-reports/x"),
            new BulkAct("APPLICATION", "approve", "Təsdiq et", false, false, "POST", "/business-applications/x/approve"),
            new BulkAct("APPLICATION", "reject", "Rədd et", true, true, "POST", "/business-applications/x/reject"),
            new BulkAct("ASSISTED", "resend", "Dəvəti yenidən göndər", false, false, "POST", "/assisted-salons/x/resend"),
            new BulkAct("ANDROID", "mark_added", "Play Console-a əlavə etdim", false, false, "POST", "/android-testers/x/added"),
            new BulkAct("LEAD", "contacted", "Əlaqə saxlandı", false, false, "PATCH", "/salon-leads/x"),
            new BulkAct("RISK", "reviewed", "Bağla", false, false, "POST", "/risk/x/reviewed"));

    static final int BULK_MAX = 50;

    /** The bulk actions this level may use, per type (only types it may read). */
    public List<InboxModels.BulkDef> bulkActions(String level) {
        return BULK.stream()
                .filter(b -> sources.containsKey(b.type()) && may(level, "GET", sources.get(b.type()).readPath()) && may(level, b.method(), b.path()))
                .map(b -> new InboxModels.BulkDef(b.type(), b.key(), b.label(), b.danger(), b.needsReason()))
                .collect(Collectors.toList());
    }

    /**
     * The same action on up to 50 rows of ONE type. Every row goes through {@link #act} (access check, the old page's own
     * service method, its own audit row inbox.&lt;type&gt;.&lt;key&gt;); one failing row never stops the others.
     */
    public InboxModels.BulkResult bulk(String level, Actor actor, List<String> idsRaw, String action, String reason) {
        List<String> ids = idsRaw == null ? List.of() : idsRaw.stream().filter(x -> x != null && !x.isBlank()).map(String::trim).distinct().toList();
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Heç nə seçilməyib");
        if (ids.size() > BULK_MAX) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bir dəfəyə ən çox " + BULK_MAX + " element");
        String type = null;
        for (String id : ids) {
            int i = id.indexOf(':');
            if (i <= 0 || i == id.length() - 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Səhv identifikator: " + id);
            String t = norm(id.substring(0, i));
            if (type == null) type = t;
            else if (!type.equals(t)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Kütləvi əməliyyat yalnız eyni növ üzrə olur");
        }
        InboxSource s = source(type);
        if (!may(level, "GET", s.readPath())) throw forbidden();
        String key = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        final String ft = type;
        BulkAct def = BULK.stream().filter(b -> b.type().equals(ft) && b.key().equals(key)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bu əməliyyat kütləvi icra üçün deyil"));
        if (!may(level, def.method(), def.path())) throw forbidden();
        String why = reason == null || reason.isBlank() ? null : reason.strip();
        if ((def.needsReason() || def.danger()) && (why == null || why.length() < 3)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Səbəb yazmaq məcburidir");
        }
        List<InboxModels.BulkItemResult> out = new ArrayList<>(ids.size());
        int ok = 0;
        for (String id : ids) {
            String sourceId = id.substring(id.indexOf(':') + 1);
            try {
                ActionResult r = act(level, actor, type, sourceId, key, def.needsReason() ? why : null, def.needsReason() ? null : why, null);
                out.add(new InboxModels.BulkItemResult(id, r.ok(), r.message()));
                if (r.ok()) ok++;
            } catch (ResponseStatusException e) {
                out.add(new InboxModels.BulkItemResult(id, false, e.getReason() == null ? "Alınmadı" : e.getReason()));
            } catch (RuntimeException e) {
                log.warn("Inbox bulk {} {} failed for {}: {}", type, key, id, e.toString());
                out.add(new InboxModels.BulkItemResult(id, false, "Alınmadı"));
            }
        }
        return new InboxModels.BulkResult(ok, out.size() - ok, out);
    }

    // ----------------------------------------------------------------------------------------------- action

    public ActionResult act(String level, Actor actor, String typeRaw, String sourceId, String action, String reason, String note) {
        return act(level, actor, typeRaw, sourceId, action, reason, note, null);
    }

    public ActionResult act(String level, Actor actor, String typeRaw, String sourceId, String action, String reason, String note,
                            Map<String, Object> rawParams) {
        InboxSource s = source(typeRaw);
        if (!may(level, "GET", s.readPath())) throw forbidden();
        String key = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        Raw raw = s.one(sourceId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Element tapılmadı"));
        Spec spec = s.extras(raw).actions().stream().filter(sp -> sp.def().key().equals(key)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bu element üçün belə əməliyyat yoxdur"));
        if (!may(level, spec.method(), spec.path())) throw forbidden();
        String why = reason == null || reason.isBlank() ? null : reason.strip();
        String text = note == null || note.isBlank() ? null : note.strip();
        if (spec.def().needsReason() && (why == null || why.length() < 3)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Səbəb yazmaq məcburidir");
        }
        if (spec.def().needsNote() && text == null && !optionalNote(spec.def())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mətn yazmaq məcburidir");
        }
        Map<String, String> params = checkedParams(spec.def(), rawParams);
        ActionResult res = s.perform(raw, key, why, text, actor, params);
        String detail = why != null ? why : text;
        if (detail == null && !params.isEmpty()) {
            detail = params.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
        }
        audit(actor.email(), s.type(), key, sourceId, detail);
        return res;
    }

    /** Form inputs of the action: required ones present, selects restricted to their options. Unknown inputs are dropped. */
    private static Map<String, String> checkedParams(ActionDef def, Map<String, Object> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        for (InboxModels.Field f : def.fields() == null ? List.<InboxModels.Field>of() : def.fields()) {
            Object v = raw == null ? null : raw.get(f.name());
            String t = v == null ? "" : String.valueOf(v).strip();
            if (t.isEmpty()) {
                if (f.required()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "«" + f.label() + "» sahəsi məcburidir");
                continue;
            }
            if (t.length() > 300) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "«" + f.label() + "» çox uzundur");
            if ("select".equals(f.type()) && f.options() != null && f.options().stream().noneMatch(o -> o.value().equals(t))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "«" + f.label() + "» üçün belə seçim yoxdur");
            }
            out.put(f.name(), t);
        }
        return out;
    }

    /** Notes that are optional: closing, approving or marking something done may carry a note, but does not need one. */
    private static boolean optionalNote(ActionDef d) {
        return !(d.key().equals("reply") || d.key().equals("note"));
    }

    void audit(String actor, String type, String key, String sourceId, String detail) {
        String d = detail == null ? null : detail.length() > 480 ? detail.substring(0, 477) + "..." : detail;
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, ?, ?, ?)",
                    actor, clip("inbox." + type.toLowerCase(Locale.ROOT) + "." + key, 64), type.toLowerCase(Locale.ROOT), clip(sourceId, 64), d);
        } catch (RuntimeException e) {
            log.warn("Could not write inbox audit row for {} {}: {}", type, sourceId, e.toString());
        }
    }

    private static String clip(String v, int n) {
        return v == null || v.length() <= n ? v : v.substring(0, n);
    }

    private InboxSource source(String typeRaw) {
        InboxSource s = sources.get(norm(typeRaw));
        if (s == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown type");
        return s;
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Your access level does not allow this action.");
    }

    // ------------------------------------------------------------------------------------------- building

    /** Public ids resolved in two batched calls, SLA and age computed once. */
    private List<Item> build(List<Raw> raws) {
        Map<Long, UUID> users = pub(PublicIdKind.USER, raws.stream().map(r -> r.userId).toList());
        Map<Long, UUID> biz = pub(PublicIdKind.BUSINESS, raws.stream().map(r -> r.businessId).toList());
        Instant now = Instant.now();
        List<Item> out = new ArrayList<>(raws.size());
        for (Raw r : raws) {
            long age = r.createdAt == null ? 0 : Math.max(0, Duration.between(r.createdAt, now).toMinutes());
            String sla = null;
            if (r.slaMinutes != null && "OPEN".equals(r.bucket)) {
                Instant from = r.slaFrom != null ? r.slaFrom : r.createdAt;
                long waited = from == null ? 0 : Math.max(0, Duration.between(from, now).toMinutes());
                sla = waited >= r.slaMinutes ? "LATE" : waited >= r.slaMinutes * 0.75 ? "SOON" : "OK";
            }
            Who who = new Who(r.name == null || r.name.isBlank() ? null : r.name, r.email,
                    r.userId == null ? null : users.get(r.userId), r.businessId == null ? null : biz.get(r.businessId));
            out.add(new Item(r.type + ":" + r.id, r.type, r.title, r.subtitle, who, r.createdAt, age,
                    "OPEN".equals(r.bucket) ? r.slaMinutes : null, sla, r.severity, r.bucket,
                    r.nextKey == null || !"OPEN".equals(r.bucket) ? null : new NextAction(r.nextKey, r.nextLabel),
                    r.a.get("unclaimed_days") instanceof Integer d ? d : null));
        }
        return out;
    }

    private Map<Long, UUID> pub(PublicIdKind kind, Collection<Long> ids) {
        List<Long> distinct = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) return Map.of();
        try {
            return new HashMap<>(publicIds.toPublicAll(kind, distinct));
        } catch (RuntimeException e) {
            log.warn("Inbox could not resolve {} public ids: {}", kind, e.toString());
            return Map.of();
        }
    }
}
