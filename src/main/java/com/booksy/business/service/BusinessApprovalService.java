package com.booksy.business.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.BusinessApprovalApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.notification.api.SalonPushApi;
import com.booksy.platform.approval.SalonApprovalState;
import com.booksy.platform.audit.AuditLogService;

/**
 * Salon applications: the admin queue, approve / reject, and telling the owner (email, push, inbox) and
 * the ops inbox. A decision never fails because a message could not go out: each channel is best-effort,
 * and an owner email that could not be queued is retried by {@link #retryDecisionMails()}.
 */
@Service
public class BusinessApprovalService implements BusinessApprovalApi {

    private static final Logger log = LoggerFactory.getLogger(BusinessApprovalService.class);

    public static final String PUSH_APPROVED = "SALON_APPROVED";
    public static final String PUSH_REJECTED = "SALON_REJECTED";

    private static final String ITEM_SQL = "SELECT b.id, b.name, b.phone, b.address, b.district, b.city, b.category, "
            + "b.created_at, b.approval_status, b.approved_at, b.approved_by, b.rejected_reason, b.rejected_at, b.approval_note, "
            + "u.first_name, u.last_name, u.email AS owner_email, u.phone AS owner_phone, u.email_verified, "
            + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active) AS team_size, "
            + "(SELECT string_agg(DISTINCT s.category_name, ',') FROM ("
            + "   SELECT c.name AS category_name FROM services sv JOIN categories c ON c.id = sv.category_id "
            + "   WHERE sv.business_id = b.id) s) AS service_categories "
            + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id ";

    private final JdbcTemplate jdbc;
    private final SalonApprovalState state;
    private final PlatformMessageApi messages;
    private final SalonPushApi push;
    private final AuditLogService audit;
    private final String opsEmail;

    public BusinessApprovalService(JdbcTemplate jdbc, SalonApprovalState state, PlatformMessageApi messages,
                                   SalonPushApi push, AuditLogService audit,
                                   @Value("${business.approval.ops-email:${support.ops-email:}}") String opsEmail) {
        this.jdbc = jdbc;
        this.state = state;
        this.messages = messages;
        this.push = push;
        this.audit = audit;
        this.opsEmail = opsEmail;
    }

    // ----- owner side -----

    @Override
    public SalonApproval forUser(long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.name, b.approval_status, b.rejected_reason, b.created_at, "
                        + "COALESCE(b.rejected_at, b.approved_at) AS decided_at FROM businesses b "
                        + "WHERE b.owner_id = ? OR b.id IN (SELECT st.business_id FROM staff st WHERE st.user_id = ?) "
                        + "ORDER BY (b.approval_status = 'APPROVED') DESC, b.id DESC LIMIT 1", userId, userId);
        if (rows.isEmpty()) return new SalonApproval(null, null, null, null, null);
        Map<String, Object> r = rows.get(0);
        String status = String.valueOf(r.get("approval_status"));
        return new SalonApproval(status, SalonApprovalState.REJECTED.equals(status) ? (String) r.get("rejected_reason") : null,
                (String) r.get("name"), time(r.get("created_at")), time(r.get("decided_at")));
    }

    /** Sign-up just created this salon: mark it PENDING when approval is required and tell ops. */
    public String applyInitialStatus(long businessId, Long ownerId) {
        String status = state.initialStatusFor(ownerId, businessId);
        if (SalonApprovalState.PENDING.equals(status)) {
            jdbc.update("UPDATE businesses SET approval_status = 'PENDING', approved_at = NULL, approved_by = NULL, "
                    + "approval_mail_queued_at = NULL WHERE id = ?", businessId);
            state.evict();
            afterCommit(() -> alertOps(businessId));
        } else {
            jdbc.update("UPDATE businesses SET approved_at = COALESCE(approved_at, now()), "
                    + "approved_by = COALESCE(approved_by, 'auto'), approval_mail_queued_at = COALESCE(approval_mail_queued_at, now()) "
                    + "WHERE id = ?", businessId);
        }
        return status;
    }

    private void alertOps(long businessId) {
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("New salon application {} saved but no ops e-mail is configured (SUPPORT_OPS_EMAIL)", businessId);
            return;
        }
        try {
            Map<String, Object> it = item(businessId);
            String subject = "[booqi] Yeni salon müraciəti: " + it.get("name");
            String body = "Yeni salon qeydiyyatdan keçdi və təsdiq gözləyir.\n\n"
                    + "Salon: " + it.get("name") + "\nSahibi: " + nz(it.get("ownerName")) + "\nE-poçt: " + nz(it.get("ownerEmail"))
                    + "\nTelefon: " + nz(it.get("ownerPhone") != null ? it.get("ownerPhone") : it.get("phone"))
                    + "\nÜnvan: " + nz(it.get("address")) + "\nKateqoriya: " + nz(it.get("category"))
                    + "\n\nAdmin panel > Salon müraciətləri (/api/admin/business-applications)";
            messages.broadcastEmail(List.of(opsEmail), subject, body);
        } catch (Exception e) {
            log.warn("Ops e-mail for salon application {} failed: {}", businessId, e.toString());
        }
    }

    // ----- admin side -----

    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put(SalonApprovalState.PENDING, 0L);
        out.put(SalonApprovalState.APPROVED, 0L);
        out.put(SalonApprovalState.REJECTED, 0L);
        jdbc.queryForList("SELECT approval_status, COUNT(*) AS n FROM businesses WHERE parent_business_id IS NULL "
                        + "AND NOT is_test GROUP BY approval_status")
                .forEach(r -> out.put(String.valueOf(r.get("approval_status")), ((Number) r.get("n")).longValue()));
        return out;
    }

    public Map<String, Object> list(String status, String q, int page, int size) {
        String st = status == null || status.isBlank() ? SalonApprovalState.PENDING : status.trim().toUpperCase();
        if (!List.of(SalonApprovalState.PENDING, SalonApprovalState.APPROVED, SalonApprovalState.REJECTED).contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status must be PENDING, APPROVED or REJECTED");
        }
        int sz = Math.max(1, Math.min(size, 100));
        int pg = Math.max(0, page);
        StringBuilder where = new StringBuilder("WHERE b.approval_status = ? AND b.parent_business_id IS NULL AND NOT b.is_test");
        List<Object> args = new ArrayList<>(List.of(st));
        if (q != null && !q.isBlank()) {
            where.append(" AND (b.name ILIKE ? OR u.email ILIKE ? OR COALESCE(u.first_name, '') || ' ' || COALESCE(u.last_name, '') ILIKE ? "
                    + "OR COALESCE(b.phone, '') ILIKE ? OR COALESCE(u.phone, '') ILIKE ?)");
            String like = "%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%";
            for (int i = 0; i < 5; i++) args.add(like);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM businesses b LEFT JOIN users u ON u.id = b.owner_id " + where,
                Long.class, args.toArray());
        String order = SalonApprovalState.PENDING.equals(st) ? "b.created_at ASC, b.id ASC"
                : "COALESCE(b.rejected_at, b.approved_at, b.created_at) DESC, b.id DESC";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(sz);
        pageArgs.add((long) pg * sz);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(ITEM_SQL + where + " ORDER BY " + order + " LIMIT ? OFFSET ?", pageArgs.toArray())) {
            items.add(toItem(r));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total == null ? 0 : total);
        out.put("page", pg);
        out.put("size", sz);
        out.put("counts", counts());
        return out;
    }

    public Map<String, Object> item(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(ITEM_SQL + "WHERE b.id = ?", businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        return toItem(rows.get(0));
    }

    @Transactional
    public Map<String, Object> approve(long businessId, String actorEmail, Long actorUserId, String note) {
        String current = currentStatus(businessId);
        if (SalonApprovalState.APPROVED.equals(current)) return item(businessId);
        String n = trim(note, 1000);
        jdbc.update("UPDATE businesses SET approval_status = 'APPROVED', approved_at = now(), approved_by = ?, "
                + "approval_note = COALESCE(?, approval_note), rejected_reason = NULL, rejected_at = NULL, "
                + "approval_mail_queued_at = NULL WHERE id = ?", actorEmail, n, businessId);
        decided(businessId, actorUserId, "APPROVE", "Salon application approved" + (n == null ? "" : ": " + n), true, null);
        return item(businessId);
    }

    @Transactional
    public Map<String, Object> reject(long businessId, String actorEmail, Long actorUserId, String reason) {
        String r = trim(reason, 500);
        if (r == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A reason is required");
        currentStatus(businessId);
        jdbc.update("UPDATE businesses SET approval_status = 'REJECTED', rejected_reason = ?, rejected_at = now(), "
                + "approved_at = NULL, approved_by = ?, approval_mail_queued_at = NULL WHERE id = ?", r, actorEmail, businessId);
        decided(businessId, actorUserId, "REJECT", "Salon application rejected: " + r, false, r);
        return item(businessId);
    }

    private String currentStatus(long businessId) {
        List<String> s = jdbc.queryForList("SELECT approval_status FROM businesses WHERE id = ?", String.class, businessId);
        if (s.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        return s.get(0);
    }

    private void decided(long businessId, Long actorUserId, String action, String summary, boolean approved, String reason) {
        state.evict();
        audit.record(businessId, actorUserId, "POST", "BUSINESS_APPLICATION", String.valueOf(businessId),
                "/api/admin/business-applications/" + businessId + "/" + action.toLowerCase(), 200, summary);
        log.info("Salon application {} {}", businessId, approved ? "approved" : "rejected");
        afterCommit(() -> notifyOwner(businessId, approved, reason));
    }

    /** Email (retried if it cannot be queued), plus the owner's inbox row and push. Never throws. */
    void notifyOwner(long businessId, boolean approved, String reason) {
        queueDecisionMail(businessId);
        try {
            String title = approved ? "Salonunuz təsdiqləndi" : "Müraciətiniz təsdiqlənmədi";
            String body = approved ? "booqi Business-ə daxil olub salonunuzu qura bilərsiniz."
                    : (reason == null ? "Ətraflı məlumat üçün bizimlə əlaqə saxlayın." : "Səbəb: " + reason);
            push.notifyTeam(businessId, null, approved ? PUSH_APPROVED : PUSH_REJECTED, title, body,
                    Map.of("route", approved ? "/" : "/approval", "businessId", String.valueOf(businessId),
                            "approvalStatus", approved ? SalonApprovalState.APPROVED : SalonApprovalState.REJECTED));
        } catch (Exception e) {
            log.warn("Approval push/inbox for salon {} failed: {}", businessId, e.toString());
        }
    }

    /** Queues the owner's decision email once; true when it is queued (now or earlier). */
    boolean queueDecisionMail(long businessId) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT b.name, b.approval_status, b.rejected_reason, b.approval_mail_queued_at, u.email "
                            + "FROM businesses b JOIN users u ON u.id = b.owner_id WHERE b.id = ?", businessId);
            if (rows.isEmpty()) return false;
            Map<String, Object> r = rows.get(0);
            if (r.get("approval_mail_queued_at") != null) return true;
            String status = String.valueOf(r.get("approval_status"));
            if (SalonApprovalState.PENDING.equals(status)) return false;
            boolean ok = messages.sendBusinessApprovalDecision((String) r.get("email"), businessId, (String) r.get("name"),
                    SalonApprovalState.APPROVED.equals(status), (String) r.get("rejected_reason"));
            if (ok) {
                jdbc.update("UPDATE businesses SET approval_mail_queued_at = now() WHERE id = ? AND approval_status = ?",
                        businessId, status);
            } else {
                log.warn("Approval e-mail for salon {} not queued; the retry sweep will try again", businessId);
            }
            return ok;
        } catch (Exception e) {
            log.warn("Approval e-mail for salon {} failed: {}; the retry sweep will try again", businessId, e.toString());
            return false;
        }
    }

    /** A decision mail that could not be queued is tried again for a day. */
    @Scheduled(fixedDelayString = "${business.approval.mail-retry-ms:300000}", initialDelay = 120000)
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "salonApprovalMailRetry", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void retryDecisionMails() {
        try {
            for (Long id : jdbc.queryForList("SELECT id FROM businesses WHERE approval_status <> 'PENDING' "
                    + "AND approval_mail_queued_at IS NULL AND COALESCE(rejected_at, approved_at) > now() - INTERVAL '1 day' "
                    + "ORDER BY id LIMIT 50", Long.class)) {
                queueDecisionMail(id);
            }
        } catch (Exception e) {
            log.warn("Approval e-mail retry sweep failed: {}", e.toString());
        }
    }

    // ----- helpers -----

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    private static Map<String, Object> toItem(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("name", r.get("name"));
        String owner = (nz(r.get("first_name")) + " " + nz(r.get("last_name"))).trim();
        m.put("ownerName", owner.isEmpty() ? null : owner);
        m.put("ownerEmail", r.get("owner_email"));
        m.put("ownerPhone", r.get("owner_phone"));
        m.put("ownerEmailVerified", Boolean.TRUE.equals(r.get("email_verified")));
        m.put("phone", r.get("phone"));
        m.put("address", r.get("address"));
        m.put("district", r.get("district"));
        m.put("city", r.get("city"));
        m.put("category", r.get("category"));
        List<String> cats = new ArrayList<>();
        if (r.get("category") != null) cats.add(String.valueOf(r.get("category")));
        if (r.get("service_categories") != null) {
            for (String c : String.valueOf(r.get("service_categories")).split(",")) {
                if (!c.isBlank() && !cats.contains(c.trim())) cats.add(c.trim());
            }
        }
        m.put("categories", cats);
        m.put("teamSize", r.get("team_size") == null ? 0 : ((Number) r.get("team_size")).intValue());
        m.put("createdAt", r.get("created_at"));
        m.put("approvalStatus", r.get("approval_status"));
        m.put("approvedAt", r.get("approved_at"));
        m.put("approvedBy", r.get("approved_by"));
        m.put("rejectedReason", r.get("rejected_reason"));
        m.put("rejectedAt", r.get("rejected_at"));
        m.put("approvalNote", r.get("approval_note"));
        return m;
    }

    private static LocalDateTime time(Object o) {
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (o instanceof LocalDateTime l) return l;
        return null;
    }

    private static String trim(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String nz(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
