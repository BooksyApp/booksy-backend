package com.booksy.staff.portfolio;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.staff.api.PortfolioPhoto;
import com.booksy.staff.api.StaffPortfolioApi;

/**
 * FG-W2-29: a specialist's "Works" gallery. The image is a public upload (POST /api/uploads,
 * purpose STAFF_PORTFOLIO — re-encoded, EXIF dropped, JPEG/PNG ≤ 8 MB, see ImageStorage);
 * this service ties it to one staff member. Every salon-side call checks the staff member
 * belongs to the salon in the path, and every row is matched on business_id + staff_id.
 */
@Service
public class StaffPortfolioService implements StaffPortfolioApi {

    static final int MAX_PHOTOS = 30;
    static final int MAX_CAPTION = 200;

    private static final String COLUMNS = "p.id, p.staff_id, p.upload_id, p.caption, p.service_id, p.position";

    private static final RowMapper<PortfolioPhoto> ROW = (rs, i) -> new PortfolioPhoto(
            rs.getLong("id"),
            rs.getLong("staff_id"),
            ImageStorage.urlOf(rs.getObject("upload_id", UUID.class)),
            rs.getString("caption"),
            rs.getObject("service_id", Long.class),
            rs.getInt("position"));

    private final JdbcTemplate jdbc;
    private final ImageStorage images;

    public StaffPortfolioService(JdbcTemplate jdbc, ImageStorage images) {
        this.jdbc = jdbc;
        this.images = images;
    }

    // ----- salon side -----

    public List<PortfolioPhoto> list(long businessId, long staffId) {
        requireStaff(businessId, staffId);
        return jdbc.query("SELECT " + COLUMNS + " FROM staff_portfolio_photos p "
                + "WHERE p.business_id = ? AND p.staff_id = ? ORDER BY p.position, p.id", ROW, businessId, staffId);
    }

    @Transactional
    public PortfolioPhoto add(long businessId, long staffId, long userId, String uploadRef, String caption, Long serviceId) {
        requireStaff(businessId, staffId);
        UUID upload = images.requireOwned(userId, ImageStorage.Purpose.STAFF_PORTFOLIO,
                List.of(uploadRef == null ? "" : uploadRef)).get(0);
        String text = caption(caption);
        requireService(businessId, serviceId);
        Integer elsewhere = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff_portfolio_photos WHERE upload_id = ? AND staff_id <> ?",
                Integer.class, upload, staffId);
        if (elsewhere != null && elsewhere > 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That photo is already in another portfolio.");
        }
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM staff_portfolio_photos WHERE staff_id = ?",
                Integer.class, staffId);
        if (count != null && count >= MAX_PHOTOS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A portfolio can hold up to " + MAX_PHOTOS + " photos. Remove one first.");
        }
        Long id = jdbc.queryForObject("INSERT INTO staff_portfolio_photos "
                + "(business_id, staff_id, upload_id, caption, service_id, position) VALUES (?, ?, ?, ?, ?, "
                + "(SELECT COALESCE(MAX(position), -1) + 1 FROM staff_portfolio_photos WHERE staff_id = ?)) "
                + "ON CONFLICT (staff_id, upload_id) DO UPDATE SET caption = EXCLUDED.caption, "
                + "service_id = EXCLUDED.service_id RETURNING id",
                Long.class, businessId, staffId, upload, text, serviceId, staffId);
        return one(businessId, staffId, id);
    }

    @Transactional
    public PortfolioPhoto update(long businessId, long staffId, long photoId, String caption, Long serviceId) {
        requireStaff(businessId, staffId);
        String text = caption(caption);
        requireService(businessId, serviceId);
        int rows = jdbc.update("UPDATE staff_portfolio_photos SET caption = ?, service_id = ? "
                + "WHERE id = ? AND staff_id = ? AND business_id = ?", text, serviceId, photoId, staffId, businessId);
        if (rows == 0) throw notFound();
        return one(businessId, staffId, photoId);
    }

    /** The row goes, and the file with it once no portfolio row points at the upload. */
    @Transactional
    public void delete(long businessId, long staffId, long photoId) {
        requireStaff(businessId, staffId);
        List<UUID> upload = jdbc.queryForList(
                "SELECT upload_id FROM staff_portfolio_photos WHERE id = ? AND staff_id = ? AND business_id = ?",
                UUID.class, photoId, staffId, businessId);
        if (upload.isEmpty()) throw notFound();
        jdbc.update("DELETE FROM staff_portfolio_photos WHERE id = ? AND staff_id = ? AND business_id = ?",
                photoId, staffId, businessId);
        Integer still = jdbc.queryForObject("SELECT COUNT(*) FROM staff_portfolio_photos WHERE upload_id = ?",
                Integer.class, upload.get(0));
        if (still == null || still == 0) images.delete(upload.get(0));
    }

    /** {@code ids} must be exactly this person's photos, in the new order. */
    @Transactional
    public List<PortfolioPhoto> reorder(long businessId, long staffId, List<Long> ids) {
        requireStaff(businessId, staffId);
        List<Long> current = jdbc.queryForList(
                "SELECT id FROM staff_portfolio_photos WHERE staff_id = ? AND business_id = ?",
                Long.class, staffId, businessId);
        List<Long> wanted = ids == null ? List.of() : ids;
        if (wanted.size() != current.size() || new HashSet<>(wanted).size() != wanted.size()
                || !new HashSet<>(current).equals(new HashSet<>(wanted))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Send every photo of this portfolio exactly once.");
        }
        for (int i = 0; i < wanted.size(); i++) {
            jdbc.update("UPDATE staff_portfolio_photos SET position = ? WHERE id = ? AND staff_id = ? AND business_id = ?",
                    i, wanted.get(i), staffId, businessId);
        }
        return list(businessId, staffId);
    }

    // ----- public side (StaffPortfolioApi) -----

    private static final String PUBLIC_FROM = " FROM staff_portfolio_photos p JOIN staff s ON s.id = p.staff_id "
            + "AND s.business_id = p.business_id AND COALESCE(s.is_active, true) = true WHERE p.business_id = ?";

    @Override
    public List<PortfolioPhoto> publicPortfolio(long businessId) {
        return jdbc.query("SELECT " + COLUMNS + PUBLIC_FROM + " ORDER BY p.staff_id, p.position, p.id", ROW, businessId);
    }

    @Override
    public List<PortfolioPhoto> publicPortfolio(long businessId, long staffId) {
        return jdbc.query("SELECT " + COLUMNS + PUBLIC_FROM + " AND p.staff_id = ? ORDER BY p.position, p.id",
                ROW, businessId, staffId);
    }

    @Override
    public boolean isActiveStaffOf(long businessId, long staffId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ? "
                + "AND COALESCE(is_active, true) = true", Integer.class, staffId, businessId);
        return n != null && n > 0;
    }

    // ----- checks -----

    /** Tenant isolation: the staff member must be one of this salon's. Another salon's → 404. */
    void requireStaff(long businessId, long staffId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ?",
                Integer.class, staffId, businessId);
        if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found");
    }

    private void requireService(long businessId, Long serviceId) {
        if (serviceId == null) return;
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM services WHERE id = ? AND business_id = ?",
                Integer.class, serviceId, businessId);
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That service is not this salon's.");
        }
    }

    static String caption(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.trim();
        if (t.length() > MAX_CAPTION) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A caption can be up to " + MAX_CAPTION + " characters.");
        }
        return t;
    }

    private PortfolioPhoto one(long businessId, long staffId, long id) {
        List<PortfolioPhoto> rows = jdbc.query("SELECT " + COLUMNS + " FROM staff_portfolio_photos p "
                + "WHERE p.id = ? AND p.staff_id = ? AND p.business_id = ?", ROW, id, staffId, businessId);
        if (rows.isEmpty()) throw notFound();
        return rows.get(0);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found");
    }
}
