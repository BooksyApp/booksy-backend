package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Help center articles, edited in the back office, read by customers and salons. Markdown text; the apps
 * render it without raw HTML, and every write lands in the admin audit trail. One row per language with the
 * same slug; a reader asking for a language that has no translation of an article gets the Azerbaijani one.
 */
@Service
public class HelpArticleService {

    static final Set<String> AUDIENCES = Set.of("customer", "salon");
    static final Set<String> LOCALES = Set.of("az", "en", "ru");
    static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{0,79}$");
    static final Pattern CATEGORY = Pattern.compile("^[a-z0-9][a-z0-9-]{0,39}$");
    static final int MAX_BODY = 30000;
    private static final String COLS = "id, audience, category, slug, locale, title, body, sort_order, published, updated_by, updated_at";

    private final JdbcTemplate jdbc;

    public HelpArticleService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** What a reader may see: published only. Without a slug, a list (no bodies); with one, that article in full. */
    public List<Map<String, Object>> publicView(String audience, String locale, String q, String slug) {
        String aud = require(AUDIENCES, audience, "Audience is customer or salon");
        String loc = locale == null || locale.isBlank() ? "az" : require(LOCALES, locale, "Language is az, en or ru");
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT DISTINCT ON (slug) audience, category, slug, locale, title, ")
                .append(slug == null || slug.isBlank() ? "LEFT(body, 400) AS body" : "body")
                .append(", sort_order FROM help_articles WHERE published AND audience = ? AND locale IN (?, 'az')");
        args.add(aud);
        args.add(loc);
        if (slug != null && !slug.isBlank()) {
            sql.append(" AND slug = ?");
            args.add(slug.trim());
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (LOWER(title) LIKE ? ESCAPE '\\' OR LOWER(body) LIKE ? ESCAPE '\\')");
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY slug, (locale = ?) DESC LIMIT 300");
        args.add(loc);
        List<Map<String, Object>> rows = new ArrayList<>(jdbc.queryForList(sql.toString(), args.toArray()));
        rows.sort(Comparator.<Map<String, Object>, String>comparing(r -> String.valueOf(r.get("category")))
                .thenComparing(r -> ((Number) r.get("sort_order")).intValue())
                .thenComparing(r -> String.valueOf(r.get("title"))));
        boolean list = slug == null || slug.isBlank();
        if (list) {
            // A list shows a short plain-text lead, not half of a Markdown page.
            for (Map<String, Object> r : rows) r.put("body", lead(String.valueOf(r.get("body"))));
        }
        return rows;
    }

    static String lead(String markdown) {
        String t = markdown.replaceAll("(?m)^#+\\s*", "").replaceAll("[*_`>\\[\\]]", "").replaceAll("\\s+", " ").trim();
        return t.length() > 160 ? t.substring(0, 157).trim() + "..." : t;
    }

    public List<Map<String, Object>> list(String audience, String locale) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM help_articles WHERE 1=1");
        if (audience != null && !audience.isBlank()) {
            sql.append(" AND audience = ?");
            args.add(require(AUDIENCES, audience, "Audience is customer or salon"));
        }
        if (locale != null && !locale.isBlank()) {
            sql.append(" AND locale = ?");
            args.add(require(LOCALES, locale, "Language is az, en or ru"));
        }
        sql.append(" ORDER BY audience, category, sort_order, slug, locale");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    @Transactional
    public Map<String, Object> create(String actor, Map<String, Object> body) {
        Clean c = clean(body, null);
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO help_articles (id, audience, category, slug, locale, title, body, sort_order, published, updated_by) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", id, c.audience, c.category, c.slug, c.locale, c.title, c.body,
                    c.sort, c.published, actor);
        } catch (DuplicateKeyException e) {
            throw bad("This article already exists in that language");
        }
        audit(actor, "help.create", id.toString(), c.slug + " · " + c.locale);
        return one(id);
    }

    @Transactional
    public Map<String, Object> update(String actor, UUID id, Map<String, Object> body) {
        Map<String, Object> cur = one(id);
        Clean c = clean(body, cur);
        try {
            jdbc.update("UPDATE help_articles SET audience = ?, category = ?, slug = ?, locale = ?, title = ?, body = ?, "
                    + "sort_order = ?, published = ?, updated_by = ?, updated_at = NOW() WHERE id = ?",
                    c.audience, c.category, c.slug, c.locale, c.title, c.body, c.sort, c.published, actor, id);
        } catch (DuplicateKeyException e) {
            throw bad("This article already exists in that language");
        }
        boolean was = Boolean.TRUE.equals(cur.get("published"));
        audit(actor, was == c.published ? "help.update" : (c.published ? "help.publish" : "help.unpublish"), id.toString(),
                c.slug + " · " + c.locale);
        return one(id);
    }

    @Transactional
    public void delete(String actor, UUID id) {
        Map<String, Object> cur = one(id);
        jdbc.update("DELETE FROM help_articles WHERE id = ?", id);
        audit(actor, "help.delete", id.toString(), cur.get("slug") + " · " + cur.get("locale"));
    }

    private Map<String, Object> one(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLS + " FROM help_articles WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Article not found");
        return rows.get(0);
    }

    private record Clean(String audience, String category, String slug, String locale, String title, String body, int sort, boolean published) {}

    private Clean clean(Map<String, Object> in, Map<String, Object> cur) {
        String audience = require(AUDIENCES, pick(in, cur, "audience"), "Audience is customer or salon");
        String locale = require(LOCALES, pick(in, cur, "locale"), "Language is az, en or ru");
        String category = str(pick(in, cur, "category")).trim().toLowerCase();
        if (!CATEGORY.matcher(category).matches()) throw bad("Category: lower-case letters, digits and - only");
        String slug = str(pick(in, cur, "slug")).trim().toLowerCase();
        if (!SLUG.matcher(slug).matches()) throw bad("Slug: lower-case letters, digits and - only");
        String title = str(pick(in, cur, "title")).trim();
        if (title.isEmpty() || title.length() > 200) throw bad("Give it a title (200 characters at most)");
        String body = str(pick(in, cur, "body"));
        if (body.length() > MAX_BODY) throw bad("Text is too long (" + MAX_BODY + " characters at most)");
        int sort;
        try {
            Object s = pick(in, cur, "sort_order", "sortOrder");
            sort = s == null || String.valueOf(s).isBlank() ? 0 : Integer.parseInt(String.valueOf(s));
        } catch (NumberFormatException e) {
            throw bad("Order must be a number");
        }
        Object p = pick(in, cur, "published");
        return new Clean(audience, category, slug, locale, title, body, sort, p != null && Boolean.parseBoolean(String.valueOf(p)));
    }

    private static Object pick(Map<String, Object> in, Map<String, Object> cur, String... keys) {
        for (String k : keys) if (in.containsKey(k)) return in.get(k);
        return cur == null ? null : cur.get(keys[0]);
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String require(Set<String> allowed, Object v, String message) {
        String s = v == null ? "" : String.valueOf(v).trim().toLowerCase();
        if (!allowed.contains(s)) throw bad(message);
        return s;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private void audit(String actor, String action, String target, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, 'help_article', ?, ?)", actor, action, target, detail);
        } catch (Exception ignored) {
            // an audit write must never fail the edit it records
        }
    }
}
