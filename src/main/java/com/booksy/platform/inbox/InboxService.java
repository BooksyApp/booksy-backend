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
        for (String t : List.of("SUPPORT", "CASE", "CONTENT_REPORT", "MESSAGE_REPORT", "REVIEW", "APPLICATION", "ASSISTED",
                "VERIFICATION", "ANDROID", "LEAD")) {
            all.stream().filter(s -> s.type().equals(t)).findFirst().ifPresent(s -> sources.put(t, s));
        }
        this.jdbc = jdbc;
        this.publicIds = publicIds;
    }

    private static boolean may(String level, String method, String path) {
        return AdminAccess.allowed(level, method, "/api/admin" + path);
    }

    private static String norm(String v) {
        return v == null ? "" : v.trim().toUpperCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------------------------------------- list

    public Listing list(String level, String typeRaw, String statusRaw, String q, int limit, String cursor) {
        String type = norm(typeRaw);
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
        List<Item> view = items.stream()
                .filter(it -> type.isEmpty() || it.type().equals(type))
                .filter(it -> status.equals("ALL") || it.status().equals(status))
                .filter(it -> needle.isEmpty() || haystack(it).contains(needle))
                .sorted(ORDER)
                .collect(Collectors.toList());
        int end = Math.min(view.size(), offset + lim);
        List<Item> page = offset >= view.size() ? List.of() : view.subList(offset, end);
        return new Listing(page, new Counts(byType, openN, late), end < view.size() ? String.valueOf(end) : null);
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
        try {
            return s.load(bucket, cap);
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

    // ----------------------------------------------------------------------------------------------- action

    public ActionResult act(String level, Actor actor, String typeRaw, String sourceId, String action, String reason, String note) {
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
        ActionResult res = s.perform(raw, key, why, text, actor);
        audit(actor.email(), s.type(), key, sourceId, why != null ? why : text);
        return res;
    }

    /** Notes that are optional: closing, approving or marking something done may carry a note, but does not need one. */
    private static boolean optionalNote(ActionDef d) {
        return !(d.key().equals("reply") || d.key().equals("note"));
    }

    private void audit(String actor, String type, String key, String sourceId, String detail) {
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
                    r.nextKey == null || !"OPEN".equals(r.bucket) ? null : new NextAction(r.nextKey, r.nextLabel)));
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
