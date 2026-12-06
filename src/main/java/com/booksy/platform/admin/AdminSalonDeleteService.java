package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.web.CodedStatusException;

/**
 * Delete a whole salon for good, from the admin console. Only for a salon that is already switched off
 * (suspended, which is also what revoking an assisted salon does) and has no business history at all.
 *
 * Rules, in one place:
 * <ul>
 *   <li>Setup data goes (hours, team, schedules, services, photo rows, assisted-salon row, notification settings ...),
 *       in one transaction, children before parents.</li>
 *   <li>Loose references (funnel events, pipeline leads, queued messages ...) are set to NULL, their rows stay.</li>
 *   <li>Anything else that points at the salon or its team (appointments, reviews, money, clients, gift cards ...)
 *       and holds even one row blocks the delete with 409. The blocker list is discovered from the live schema, so a
 *       table added tomorrow blocks by default instead of being wiped by a cascade.</li>
 *   <li>The audit trail (admin_audit, audit_log) is never touched.</li>
 * </ul>
 * Plain JdbcTemplate on purpose (same as {@link AdminSalonManageService}): platform may not reach into module internals.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminSalonDeleteService {

    private static final Pattern IDENT = Pattern.compile("[a-z][a-z0-9_]*");

    /** Setup tables keyed by staff_id, deleted first. */
    static final List<String> SETUP_BY_STAFF = List.of(
            "staff_working_hours", "shifts", "calendar_feed_tokens", "staff_portfolio_photos",
            "staff_monthly_targets", "recurring_blocks", "time_off", "staff_invites");

    /** Setup tables keyed by business_id, deleted in this order (children first). staff / services / categories last; roles after staff (staff.role_id). */
    static final List<String> SETUP_BY_BUSINESS = List.of(
            "business_hours", "business_hours_exceptions", "business_category_links", "business_photos",
            "business_notification_settings", "business_notification_texts", "business_notification_channel_overrides",
            "availability_versions", "online_sales_settings", "marketing_automation_settings", "resource_types",
            "addons", "service_peak_rules", "slot_discounts", "slot_holds", "quick_sale_items", "commission_rules",
            "salon_price_overrides", "client_field_defs", "invitations", "hub_event_reads",
            "impersonation_codes", "inbox_notifications", "wallet_code_failures", "webhook_deliveries",
            "webhook_endpoints", "api_keys", "business_integrations", "business_domains", "stock_locations",
            "services", "categories", "staff", "business_roles", "assisted_salons");

    /** Loose references: the salon id is cleared, the row stays. */
    static final List<String> NULLIFY = List.of(
            "funnel_events", "pipeline_leads", "android_tester_requests", "message_outbox", "content_reports");

    /** Never touched, never blocks: the trail of what happened. */
    static final Set<String> KEEP = Set.of("audit_log", "admin_audit");

    private static final Set<String> HANDLED_ELSEWHERE = Set.of("users", "businesses");

    static final String MSG_NOT_SUSPENDED = "Əvvəl salonu gizlət/ləğv et";

    private static final Map<String, String> LABELS = labels();

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;
    private final PlatformSupportService support;
    private final ImageStorage images;

    // ----- preview -----

    /** What a delete would remove and what stands in its way. Read-only. */
    public Map<String, Object> preview(long businessId) {
        return plan(businessId).toMap();
    }

    // ----- delete -----

    @Transactional
    public Map<String, Object> delete(String actor, long businessId, String confirmName) {
        Plan p = plan(businessId);
        if (confirmName == null || !confirmName.equals(p.name)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Təsdiq üçün salonun adını dəqiq yazın: " + p.name);
        }
        if (!p.blockers.isEmpty()) {
            throw new CodedStatusException(HttpStatus.CONFLICT,
                    "Salon silinə bilməz: " + String.join("; ", p.blockers), "SALON_DELETE_BLOCKED",
                    Map.of("blockers", p.blockers));
        }
        List<UUID> uploads = new ArrayList<>();
        for (String u : jdbc.queryForList("SELECT upload_id FROM business_photos WHERE business_id = ?",
                String.class, businessId)) {
            addUpload(uploads, u);
        }
        // cover_image_url is nullable: queryForList then holds a null element, which Stream.findFirst() rejects (NPE).
        List<String> covers = jdbc.queryForList("SELECT cover_image_url FROM businesses WHERE id = ?", String.class, businessId);
        String cover = covers.isEmpty() ? null : covers.get(0);
        UUID coverId = ImageStorage.uploadIdOf(cover);
        if (coverId != null && !uploads.contains(coverId)) uploads.add(coverId);

        Map<String, Integer> removed = new LinkedHashMap<>();
        String staffIds = "(SELECT id FROM staff WHERE business_id = ?)";
        for (String t : SETUP_BY_STAFF) {
            if (p.staffTables.contains(t)) {
                removed.put(t, jdbc.update("DELETE FROM " + t + " WHERE staff_id IN " + staffIds, businessId));
            }
        }
        jdbc.update("DELETE FROM service_staff_assignments WHERE staff_id IN " + staffIds
                + " OR service_id IN (SELECT id FROM services WHERE business_id = ?)", businessId, businessId);
        for (String t : NULLIFY) {
            if (p.businessTables.contains(t)) {
                jdbc.update("UPDATE " + t + " SET business_id = NULL WHERE business_id = ?", businessId);
            }
        }
        for (String t : SETUP_BY_STAFF) {
            if (p.businessTables.contains(t)) {
                removed.merge(t, jdbc.update("DELETE FROM " + t + " WHERE business_id = ?", businessId), Integer::sum);
            }
        }
        for (String t : SETUP_BY_BUSINESS) {
            if (p.businessTables.contains(t)) {
                removed.put(t, jdbc.update("DELETE FROM " + t + " WHERE business_id = ?", businessId));
            }
        }
        jdbc.update("DELETE FROM businesses WHERE id = ?", businessId);
        removed.put("businesses", 1);

        boolean ownerErased = false;
        if (p.ownerErasable) {
            support.deleteCustomer(actor, p.ownerId, "salon deleted: " + p.name);
            ownerErased = true;
        }
        Map<String, Integer> nonZero = new LinkedHashMap<>();
        removed.forEach((k, v) -> { if (v != null && v > 0) nonZero.put(k, v); });
        admin.audit(actor, "business.delete", "business", String.valueOf(businessId),
                "deleted salon \"" + p.name + "\" (owner " + (ownerErased ? "erased" : "kept") + "): " + nonZero);
        afterCommit(() -> {
            for (UUID id : uploads) {
                try {
                    images.delete(id);
                } catch (RuntimeException e) {
                    log.warn("Salon {} deleted but upload {} stayed: {}", businessId, id, e.toString());
                }
            }
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", true);
        out.put("name", p.name);
        out.put("removed", nonZero);
        out.put("ownerErased", ownerErased);
        out.put("filesRemoved", uploads.size());
        return out;
    }

    // ----- planning -----

    private Plan plan(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, suspended_at IS NOT NULL AS suspended, owner_id FROM businesses WHERE id = ?", businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon tapılmadı");
        Map<String, Object> b = rows.get(0);
        Plan p = new Plan();
        p.businessId = businessId;
        p.name = String.valueOf(b.get("name"));
        p.ownerId = b.get("owner_id") == null ? null : ((Number) b.get("owner_id")).longValue();
        if (!Boolean.TRUE.equals(b.get("suspended"))) p.blockers.add(MSG_NOT_SUSPENDED);

        // Which tables point at this salon or its team: read from the live schema, not from a list of ours.
        List<Map<String, Object>> cols = jdbc.queryForList(
                "SELECT c.table_name, c.column_name FROM information_schema.columns c "
                + "JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name "
                + "WHERE c.table_schema = current_schema() AND t.table_type = 'BASE TABLE' "
                + "AND c.column_name IN ('business_id', 'staff_id') ORDER BY c.table_name");
        Set<String> historyBlocked = new LinkedHashSet<>();
        for (Map<String, Object> c : cols) {
            String table = String.valueOf(c.get("table_name"));
            if (!IDENT.matcher(table).matches() || KEEP.contains(table) || HANDLED_ELSEWHERE.contains(table)) continue;
            if ("business_id".equals(c.get("column_name"))) {
                p.businessTables.add(table);
                int n = count("SELECT COUNT(*) FROM " + table + " WHERE business_id = ?", businessId);
                if (n > 0) classify(p, table, n, SETUP_BY_BUSINESS.contains(table) || NULLIFY.contains(table)
                        || SETUP_BY_STAFF.contains(table), historyBlocked);
            } else {
                p.staffTables.add(table);
            }
        }
        for (Map<String, Object> c : cols) {
            String table = String.valueOf(c.get("table_name"));
            if (!"staff_id".equals(c.get("column_name")) || !IDENT.matcher(table).matches()
                    || KEEP.contains(table) || HANDLED_ELSEWHERE.contains(table)) continue;
            int n = count("SELECT COUNT(*) FROM " + table + " WHERE staff_id IN (SELECT id FROM staff WHERE business_id = ?)",
                    businessId);
            boolean setup = SETUP_BY_STAFF.contains(table);
            if (n > 0 && !(setup && p.businessTables.contains(table))) classify(p, table, n, setup, historyBlocked);
        }
        // Setup tables we only know by name: counted for the preview even when the schema search missed them.
        int ssa = count("SELECT COUNT(*) FROM service_staff_assignments WHERE service_id IN "
                + "(SELECT id FROM services WHERE business_id = ?)", businessId);
        if (ssa > 0) p.willDelete.put("service_staff_assignments", ssa);

        int children = count("SELECT COUNT(*) FROM businesses WHERE parent_business_id = ?", businessId);
        if (children > 0) p.blockers.add("Alt filiallar var: " + children);

        if (p.ownerId != null) {
            int others = count("SELECT COUNT(*) FROM businesses WHERE owner_id = ? AND id <> ?", p.ownerId, businessId);
            if (others > 0) p.blockers.add("Sahibin başqa salonu var: " + others);
            int linked = count("SELECT COUNT(*) FROM users WHERE business_id = ? AND id <> ?", businessId, p.ownerId);
            if (linked > 0) p.blockers.add("Salona bağlı başqa istifadəçi hesabları var: " + linked);
            p.ownerErasable = ownerErasable(p.ownerId, businessId, p);
        }
        int photos = p.willDelete.getOrDefault("business_photos", 0);
        p.files = photos;
        return p;
    }

    private void classify(Plan p, String table, int n, boolean setup, Set<String> historyBlocked) {
        if (NULLIFY.contains(table)) {
            p.willClear.merge(table, n, Integer::sum);
        } else if (setup) {
            p.willDelete.merge(table, n, Integer::sum);
        } else if (historyBlocked.add(table)) {
            p.blockers.add(label(table) + ": " + n);
        }
    }

    /** The owner account goes too, but only when it is nothing but the salon's owner. Never an admin. */
    private boolean ownerErasable(long ownerId, long businessId, Plan p) {
        List<Map<String, Object>> u = jdbc.queryForList("SELECT email, role FROM users WHERE id = ?", ownerId);
        if (u.isEmpty()) return false;
        String role = String.valueOf(u.get(0).get("role")).toUpperCase();
        String email = String.valueOf(u.get(0).get("email"));
        if (role.contains("ADMIN")) return false;
        if (count("SELECT COUNT(*) FROM staff WHERE user_id = ? AND business_id <> ?", ownerId, businessId) > 0) return false;
        if (count("SELECT COUNT(*) FROM appointments WHERE LOWER(client_email) = LOWER(?) AND business_id IS DISTINCT FROM ?",
                email, businessId) > 0) return false;
        if (count("SELECT COUNT(*) FROM reviews WHERE user_id = ? AND business_id <> ?", ownerId, businessId) > 0) return false;
        return true;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static void addUpload(List<UUID> out, String raw) {
        if (raw == null) return;
        try {
            UUID id = UUID.fromString(raw);
            if (!out.contains(id)) out.add(id);
        } catch (IllegalArgumentException ignored) {
            // not an upload id
        }
    }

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

    static String label(String table) {
        return LABELS.getOrDefault(table, table);
    }

    private static Map<String, String> labels() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("appointments", "Rezervasiyalar");
        m.put("salon_appointments", "Rezervasiyalar");
        m.put("renter_appointments", "Kirayəçi rezervasiyaları");
        m.put("reviews", "Rəylər");
        m.put("review_requests", "Rəy sorğuları");
        m.put("review_reports", "Rəy şikayətləri");
        m.put("sales", "Satışlar");
        m.put("salon_sales", "Satışlar");
        m.put("invoices", "Fakturalar");
        m.put("billing_invoices", "Abunə fakturaları");
        m.put("business_subscriptions", "Abunəliklər");
        m.put("business_billing_customers", "Ödəniş profili");
        m.put("payment_attempts", "Ödəniş cəhdləri");
        m.put("payment_confirmations", "Ödəniş təsdiqləri");
        m.put("payment_links", "Ödəniş linkləri");
        m.put("refunds", "Geri ödəmələr");
        m.put("sale_refunds", "Geri ödəmələr");
        m.put("wallet_transactions", "Pul kisəsi hərəkətləri");
        m.put("wallet_topups", "Pul kisəsi artımları");
        m.put("salon_promotions", "Kampaniyalar");
        m.put("promotion_events", "Kampaniya hadisələri");
        m.put("promotion_attributions", "Kampaniya nəticələri");
        m.put("promo_codes", "Promo kodlar");
        m.put("clients", "Müştəri bazası");
        m.put("client_notes", "Müştəri qeydləri");
        m.put("client_tags", "Müştəri etiketləri");
        m.put("client_photos", "Müştəri şəkilləri");
        m.put("client_balance_entries", "Müştəri balansı");
        m.put("client_favorites", "Seçilmişlər");
        m.put("gift_cards", "Hədiyyə kartları");
        m.put("gift_card_orders", "Hədiyyə kartı sifarişləri");
        m.put("memberships", "Üzvlüklər");
        m.put("loyalty_accounts", "Sadiqlik hesabları");
        m.put("loyalty_cards", "Sadiqlik kartları");
        m.put("commissions", "Komissiyalar");
        m.put("commission_payments", "Komissiya ödənişləri");
        m.put("payroll_runs", "Əmək haqqı");
        m.put("expenses", "Xərclər");
        m.put("looks", "Looks paylaşımları");
        m.put("salon_stories", "Hekayələr");
        m.put("support_tickets", "Dəstək müraciətləri");
        m.put("consent_log", "Razılıq jurnalı");
        m.put("platform_referrals", "Tövsiyə mükafatları");
        m.put("referral_usages", "Tövsiyə istifadələri");
        m.put("waitlist_entries", "Gözləmə siyahısı");
        m.put("products", "Məhsullar");
        m.put("stock_movements", "Anbar hərəkətləri");
        // setup tables, as the preview lists them
        m.put("business_hours", "İş saatları");
        m.put("business_hours_exceptions", "İstisna iş günləri");
        m.put("business_category_links", "Kateqoriya bağlantıları");
        m.put("business_photos", "Salon şəkilləri");
        m.put("business_roles", "Rollar");
        m.put("staff", "Komanda üzvləri");
        m.put("staff_working_hours", "Komanda iş cədvəli");
        m.put("shifts", "Növbələr");
        m.put("services", "Xidmətlər");
        m.put("categories", "Xidmət kateqoriyaları");
        m.put("assisted_salons", "Dəvətlə yaradılma qeydi");
        m.put("stock_locations", "Anbar yeri");
        m.put("business_notification_settings", "Bildiriş ayarları");
        m.put("service_staff_assignments", "Xidmət-usta bağlantıları");
        m.put("funnel_events", "Qarşılama hadisələri");
        m.put("pipeline_leads", "Pipeline lead-ləri");
        m.put("message_outbox", "Növbədəki mesajlar");
        return m;
    }

    private static final class Plan {
        long businessId;
        String name;
        Long ownerId;
        boolean ownerErasable;
        int files;
        final List<String> blockers = new ArrayList<>();
        final Map<String, Integer> willDelete = new LinkedHashMap<>();
        final Map<String, Integer> willClear = new LinkedHashMap<>();
        final Set<String> businessTables = new LinkedHashSet<>();
        final Set<String> staffTables = new LinkedHashSet<>();

        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", businessId);
            out.put("name", name);
            out.put("canDelete", blockers.isEmpty());
            out.put("blockers", blockers);
            List<Map<String, Object>> counts = new ArrayList<>();
            willDelete.forEach((t, n) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("key", t);
                row.put("label", label(t));
                row.put("count", n);
                counts.add(row);
            });
            out.put("willDelete", counts);
            List<Map<String, Object>> cleared = new ArrayList<>();
            willClear.forEach((t, n) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("key", t);
                row.put("label", label(t));
                row.put("count", n);
                cleared.add(row);
            });
            out.put("willClear", cleared);
            out.put("ownerWillBeErased", ownerErasable);
            return out;
        }
    }
}
