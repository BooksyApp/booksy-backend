package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Website content the operator edits without a release: home banners, FAQ answers, legal
 * pages and SEO texts. Plain text only; the site renders it as text, so nothing stored
 * here can carry markup. Every write lands in the admin audit trail.
 */
@Service
public class SiteContentService {

    static final Set<String> KINDS = Set.of("banner", "faq", "page", "seo");
    static final Set<String> LOCALES = Set.of("az", "en", "ru", "pl");
    static final int MAX_TITLE = 200;
    static final int MAX_BODY = 20000;

    private static final String COLS = "id, kind, slug, locale, title, body, group_name, link_url, image_url, "
            + "sort_order, active, starts_at, ends_at, updated_by, updated_at";

    private final JdbcTemplate jdbc;

    public SiteContentService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> list(String kind, String locale) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM site_content WHERE 1=1");
        if (kind != null && !kind.isBlank()) {
            sql.append(" AND kind = ?");
            args.add(requireKind(kind));
        }
        if (locale != null && !locale.isBlank()) {
            sql.append(" AND locale = ?");
            args.add(requireLocale(locale));
        }
        sql.append(" ORDER BY kind, locale, COALESCE(group_name, ''), sort_order, created_at");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /** What the site may show right now: active and inside its date window. */
    public List<Map<String, Object>> publicView(String kind, String locale, String slug) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT kind, slug, locale, title, body, group_name, link_url, image_url, "
                + "sort_order FROM site_content WHERE active = TRUE "
                + "AND (starts_at IS NULL OR starts_at <= NOW()) AND (ends_at IS NULL OR ends_at > NOW())");
        if (kind != null && !kind.isBlank()) {
            sql.append(" AND kind = ?");
            args.add(requireKind(kind));
        }
        if (locale != null && !locale.isBlank()) {
            sql.append(" AND locale = ?");
            args.add(requireLocale(locale));
        }
        if (slug != null && !slug.isBlank()) {
            sql.append(" AND slug = ?");
            args.add(slug.trim());
        }
        sql.append(" ORDER BY kind, COALESCE(group_name, ''), sort_order, created_at LIMIT 500");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    @Transactional
    public Map<String, Object> create(String actor, Map<String, Object> body) {
        Clean c = clean(body, null);
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO site_content (id, kind, slug, locale, title, body, group_name, link_url, image_url, "
                        + "sort_order, active, starts_at, ends_at, updated_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::timestamptz, ?::timestamptz, ?)",
                id, c.kind, c.slug, c.locale, c.title, c.body, c.group, c.link, c.image, c.sort, c.active,
                c.startsAt, c.endsAt, actor);
        audit(actor, "content.create", id.toString(), c.kind + " · " + c.title);
        return one(id);
    }

    @Transactional
    public Map<String, Object> update(String actor, UUID id, Map<String, Object> body) {
        Map<String, Object> current = one(id);
        Clean c = clean(body, current);
        jdbc.update("UPDATE site_content SET kind = ?, slug = ?, locale = ?, title = ?, body = ?, group_name = ?, "
                        + "link_url = ?, image_url = ?, sort_order = ?, active = ?, starts_at = ?::timestamptz, "
                        + "ends_at = ?::timestamptz, updated_by = ?, updated_at = NOW() WHERE id = ?",
                c.kind, c.slug, c.locale, c.title, c.body, c.group, c.link, c.image, c.sort, c.active,
                c.startsAt, c.endsAt, actor, id);
        audit(actor, c.active == Boolean.TRUE.equals(current.get("active")) ? "content.update"
                : (c.active ? "content.show" : "content.hide"), id.toString(), c.kind + " · " + c.title);
        return one(id);
    }

    @Transactional
    public void delete(String actor, UUID id) {
        Map<String, Object> current = one(id);
        jdbc.update("DELETE FROM site_content WHERE id = ?", id);
        audit(actor, "content.delete", id.toString(), current.get("kind") + " · " + current.get("title"));
    }

    private Map<String, Object> one(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLS + " FROM site_content WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Content not found");
        return rows.get(0);
    }

    private record Clean(String kind, String slug, String locale, String title, String body, String group,
                         String link, String image, int sort, boolean active, String startsAt, String endsAt) {}

    /** A partial body keeps what the row already has, so a "hide" toggle can send {active:false} alone. */
    private Clean clean(Map<String, Object> in, Map<String, Object> cur) {
        String kind = requireKind(pick(in, cur, "kind"));
        String locale = requireLocale(orDefault(pick(in, cur, "locale"), "az"));
        String title = orDefault(pick(in, cur, "title"), "").trim();
        if (title.isEmpty()) throw bad("Give it a title");
        if (title.length() > MAX_TITLE) throw bad("Title is too long (" + MAX_TITLE + " characters at most)");
        String body = orDefault(pick(in, cur, "body"), "");
        if (body.length() > MAX_BODY) throw bad("Text is too long (" + MAX_BODY + " characters at most)");
        String slug = blankToNull(pick(in, cur, "slug"));
        if (slug != null && !slug.matches("^[a-z0-9][a-z0-9/_-]{0,79}$"))
            throw bad("Slug: lower-case letters, digits, - _ / only");
        if ((kind.equals("page") || kind.equals("seo")) && slug == null) throw bad("A page or SEO text needs a slug");
        String link = safeUrl(blankToNull(pick(in, cur, "link_url", "linkUrl")), "Link");
        String image = safeUrl(blankToNull(pick(in, cur, "image_url", "imageUrl")), "Image");
        Object sortRaw = pick(in, cur, "sort_order", "sortOrder");
        int sort;
        try {
            sort = sortRaw == null || String.valueOf(sortRaw).isBlank() ? 0 : Integer.parseInt(String.valueOf(sortRaw));
        } catch (NumberFormatException e) {
            throw bad("Order must be a number");
        }
        Object a = pick(in, cur, "active");
        boolean active = a == null || Boolean.parseBoolean(String.valueOf(a));
        String startsAt = blankToNull(pick(in, cur, "starts_at", "startsAt"));
        String endsAt = blankToNull(pick(in, cur, "ends_at", "endsAt"));
        return new Clean(kind, slug, locale, title, body, blankToNull(pick(in, cur, "group_name", "groupName")),
                link, image, sort, active, startsAt, endsAt);
    }

    /** First present key of the request, else the same key of the stored row. */
    private static Object pick(Map<String, Object> in, Map<String, Object> cur, String... keys) {
        for (String k : keys) if (in.containsKey(k)) return in.get(k);
        if (cur != null) {
            String snake = keys[0];
            Object v = cur.get(snake);
            return v == null ? null : (v instanceof java.sql.Timestamp || v instanceof java.time.OffsetDateTime
                    ? v.toString() : v);
        }
        return null;
    }

    /** Relative paths and https links only: a banner must never carry a javascript: or data: URL. */
    static String safeUrl(String url, String what) {
        if (url == null) return null;
        String u = url.trim();
        if (u.length() > 500) throw bad(what + " is too long");
        boolean ok = u.matches("^https://[^\\s<>\"']+$") || u.matches("^/[^\\s<>\"'/][^\\s<>\"']*$") || u.equals("/");
        if (!ok) throw bad(what + " must be an https:// link or a path starting with /");
        return u;
    }

    private static String requireKind(Object kind) {
        String k = kind == null ? "" : String.valueOf(kind).trim().toLowerCase();
        if (!KINDS.contains(k)) throw bad("Kind must be banner, faq, page or seo");
        return k;
    }

    private static String requireLocale(Object locale) {
        String l = locale == null ? "" : String.valueOf(locale).trim().toLowerCase();
        if (!LOCALES.contains(l)) throw bad("Language must be az, en, ru or pl");
        return l;
    }

    private static String orDefault(Object v, String fallback) {
        return v == null ? fallback : String.valueOf(v);
    }

    private static String blankToNull(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private void audit(String actor, String action, String target, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, 'site_content', ?, ?)", actor, action, target, detail);
        } catch (Exception ignored) {
            // an audit write must never fail the edit it records
        }
    }
}
