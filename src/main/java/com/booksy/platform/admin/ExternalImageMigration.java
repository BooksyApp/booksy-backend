package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.storage.SafeImageFetcher;

/**
 * SEC-25: one-off, idempotent move of salon images that are still external links into our
 * own upload storage, so the web optimiser can be limited to our uploads. Each external
 * URL is fetched once through {@link SafeImageFetcher} (SSRF-guarded), re-encoded by
 * {@link ImageStorage} and the row repointed; every change and failure is written to
 * admin_audit (action image.migrate / image.migrate.failed) as the old -> new mapping.
 * Rows already on an upload are untouched, so running it again only retries failures.
 */
@Service
public class ExternalImageMigration {

    private static final Logger log = LoggerFactory.getLogger(ExternalImageMigration.class);

    /** table, column, image purpose, SQL giving (id, url, owner user id) for external rows. */
    record Target(String table, String column, ImageStorage.Purpose purpose, String select) {}

    static final List<Target> TARGETS = List.of(
            new Target("businesses", "cover_image_url", ImageStorage.Purpose.BUSINESS_COVER,
                    "SELECT id, cover_image_url AS url, owner_id AS owner FROM businesses "
                            + "WHERE cover_image_url ~* '^https?://'"),
            new Target("businesses", "logo_url", ImageStorage.Purpose.BUSINESS_LOGO,
                    "SELECT id, logo_url AS url, owner_id AS owner FROM businesses WHERE logo_url ~* '^https?://'"),
            new Target("staff", "avatar_url", ImageStorage.Purpose.STAFF_AVATAR,
                    "SELECT s.id, s.avatar_url AS url, b.owner_id AS owner FROM staff s "
                            + "JOIN businesses b ON b.id = s.business_id WHERE s.avatar_url ~* '^https?://'"),
            new Target("services", "image_url", ImageStorage.Purpose.BUSINESS_PHOTO,
                    "SELECT v.id, v.image_url AS url, b.owner_id AS owner FROM services v "
                            + "JOIN businesses b ON b.id = v.business_id WHERE v.image_url ~* '^https?://'"));

    private final JdbcTemplate jdbc;
    private final ImageStorage images;
    private final SafeImageFetcher fetcher;
    private final PlatformAdminService admin;

    public ExternalImageMigration(JdbcTemplate jdbc, ImageStorage images, SafeImageFetcher fetcher,
                                  PlatformAdminService admin) {
        this.jdbc = jdbc;
        this.images = images;
        this.fetcher = fetcher;
        this.admin = admin;
    }

    public Map<String, Object> run(String actor, boolean dryRun) {
        Map<String, String> done = new HashMap<>();      // old URL -> new upload URL, within this run
        List<Map<String, Object>> rows = new ArrayList<>();
        int moved = 0, failed = 0, relinked = 0;
        for (Target t : TARGETS) {
            for (Map<String, Object> r : jdbc.queryForList(t.select())) {
                String old = String.valueOf(r.get("url")).trim();
                Object id = r.get("id");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("table", t.table());
                row.put("column", t.column());
                row.put("id", id);
                row.put("from", old);
                rows.add(row);
                String next = null;
                String error = null;
                try {
                    next = ImageStorage.requireUploadUrl(old);       // already one of ours, just absolute
                    if (!dryRun) relinked++;
                } catch (RuntimeException notOurs) {
                    if (dryRun) {
                        row.put("status", "PENDING");
                        continue;
                    }
                    next = done.get(old);
                    if (next == null) {
                        try {
                            Object owner = r.get("owner");
                            if (owner == null) throw new SafeImageFetcher.Refused("no owner");
                            byte[] data = fetcher.fetch(old);
                            next = images.storeMigrated(((Number) owner).longValue(), t.purpose(), data).url();
                            done.put(old, next);
                        } catch (SafeImageFetcher.Refused e) {
                            error = e.getMessage();
                        } catch (RuntimeException e) {
                            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                        }
                    }
                }
                if (dryRun) {
                    row.put("status", "RELINK");
                    continue;
                }
                if (next != null) {
                    // The guard on the old value keeps a concurrent edit by the salon intact.
                    jdbc.update("UPDATE " + t.table() + " SET " + t.column() + " = ? WHERE id = ? AND " + t.column() + " = ?",
                            next, id, r.get("url"));
                    admin.audit(actor, "image.migrate", t.table() + "." + t.column(), String.valueOf(id), old + " -> " + next);
                    row.put("status", "MOVED");
                    row.put("to", next);
                    moved++;
                } else {
                    admin.audit(actor, "image.migrate.failed", t.table() + "." + t.column(), String.valueOf(id),
                            old + " : " + error);
                    row.put("status", "FAILED");
                    row.put("error", error);
                    failed++;
                }
            }
        }
        log.info("External image migration ({}): {} moved ({} relinked), {} failed", dryRun ? "dry run" : "run",
                moved, relinked, failed);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dryRun", dryRun);
        out.put("moved", moved);
        out.put("failed", failed);
        out.put("rows", rows);
        return out;
    }
}
