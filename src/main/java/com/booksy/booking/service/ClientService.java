package com.booksy.booking.service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.ClientCreateRequest;
import com.booksy.booking.dto.ClientUpdateRequest;
import com.booksy.platform.web.IdempotencyGuard;
import com.booksy.platform.web.PageBounds;

/**
 * #72: SQL for the lightweight {@code /api/clients/**} endpoints, moved out of
 * {@code ClientController}. Listing and the appointment-derived shape stay in
 * {@link BusinessClientDirectory} (#153); this holds the {@code clients}-table
 * create + by-id read + idempotency (#160). Behaviour is unchanged.
 *
 * Clients without a registered account are identified by their name/phone/email
 * from appointment records.
 */
@Service
@Slf4j
public class ClientService {

    private final JdbcTemplate jdbc;
    // ENG-2: optional so a bare ClientService (tests) still builds.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.consent.ConsentLogService consentLog;
    private final BusinessClientDirectory businessClients;  // #153
    private final IdempotencyGuard idempotency;             // #160
    private final com.booksy.invitation.api.InvitationApi invitations;  // #55
    // Optional so a bare ClientService (tests) still builds.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.api.PlatformMessageApi platformMessages;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.growth.api.AndroidTesterApi androidTesters;

    public ClientService(JdbcTemplate jdbc, BusinessClientDirectory businessClients, IdempotencyGuard idempotency,
                         com.booksy.invitation.api.InvitationApi invitations) {
        this.jdbc = jdbc;
        this.businessClients = businessClients;
        this.idempotency = idempotency;
        this.invitations = invitations;
    }

    /** #153: one shared implementation with GET /api/bookings/business/{id}/clients. */
    public List<Map<String, Object>> listForBusiness(int businessId, Integer limit, Integer offset) {
        return businessClients.listForBusiness(businessId, PageBounds.of(limit, offset));  // #157
    }

    public Map<String, Object> getById(long id) {
        // Try clients table first
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM clients WHERE id = ?", id);
            if (!rows.isEmpty()) return toClientDtoFromTable(rows.get(0));
        } catch (Exception ignored) { /* clients table may not exist */ }

        // Fall back: look up by client_id in appointments
        // #36: spent/visits count only COMPLETED appointments (money actually collected).
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT client_id AS id, client_name, client_phone, client_email, business_id, " +
                "COUNT(*) AS total_visits, SUM(price) AS total_spent, MAX(appointment_date) AS last_visit_date " +
                "FROM appointments WHERE client_id = ? AND status = 'COMPLETED' GROUP BY client_id, client_name, client_phone, client_email, business_id LIMIT 1",
                id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        return businessClients.toDto(rows.get(0), 0);   // #153: shared mapping
    }

    public Map<String, Object> create(int businessId, ClientCreateRequest req, String idemKey) {
        // #160: replay a create with the same Idempotency-Key.
        var replay = idempotency.lookup("client", idemKey);
        if (replay.isPresent()) return getById(replay.get());

        String firstName = req.firstName() == null ? "" : req.firstName();
        String lastName = req.lastName();
        String email = req.email();
        String phone = req.phone();
        if (firstName.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "firstName is required");

        // Try inserting into clients table
        try {
            Long clientId = jdbc.queryForObject(
                    "INSERT INTO clients (business_id, first_name, last_name, email, phone, status, "
                    + "allow_marketing_emails, allow_sms_notifications, created_at, updated_at) " +
                    "VALUES (?,?,?,?,?,'ACTIVE',?,?,?,?) RETURNING id",
                    Long.class,
                    businessId, firstName.trim(), lastName,
                    email, phone,
                    // #47: null stays null — "not asked" is a different fact from "declined",
                    // and only an explicit answer may be recorded as consent.
                    req.allowMarketingEmails(), req.allowSmsNotifications(),
                    Timestamp.valueOf(LocalDateTime.now()), Timestamp.valueOf(LocalDateTime.now()));
            if (clientId == null) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create client");
            idempotency.record("client", idemKey, clientId);   // #160
            // ENG-2: staff ticked a marketing box on the customer's behalf; keep that on record
            // as such (source hub_staff), so it is never mistaken for the customer's own opt-in.
            if (consentLog != null) {
                if (req.allowMarketingEmails() != null) consentLog.record(null, email, (long) businessId, "marketing_email", req.allowMarketingEmails(), null, "hub_staff");
                if (req.allowSmsNotifications() != null) consentLog.record(null, email, (long) businessId, "marketing_sms", req.allowSmsNotifications(), null, "hub_staff");
            }
            // #55: ClientsPage asks "send an invitation?" and sends the answer. Act on it.
            if (Boolean.TRUE.equals(req.sendInvitation())) {
                Long invitationId = invitations.inviteToBusiness(
                        (long) businessId, email, (firstName.trim() + " " + (lastName == null ? "" : lastName)).trim(), null);
                log.info("Client id={} invite requested, invitationId={}", clientId, invitationId);
            }
            // sendInvite wins over the older sendInvitation; neither given = invite (when there is an email).
            Boolean wantInvite = req.sendInvite() != null ? req.sendInvite()
                    : req.sendInvitation() != null ? req.sendInvitation() : Boolean.TRUE;
            if (wantInvite) inviteToBooqi(clientId, businessId, firstName.trim(), lastName, email);
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM clients WHERE id = ?", clientId);
            return rows.isEmpty()
                    ? buildMinimalClient(clientId, businessId, firstName, lastName, email, phone)
                    : toClientDtoFromTable(rows.get(0));
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A client with these details already exists");
        } catch (Exception e) {
            // The clients table is Flyway-managed (V1), so a failure here is a real DB
            // error. Surface it instead of returning a fabricated client with a random
            // id — which would make the UI believe a client was saved when it was not,
            // breaking every later reference to that id.
            log.error("Failed to create client for business {}", businessId, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create client");
        }
    }

    /**
     * A salon added a client with an email: invite them to register as a booqi customer. Skipped when the address
     * already has an account or this client was invited in the last 7 days. Never throws: the client is saved.
     */
    void inviteToBooqi(long clientId, int businessId, String firstName, String lastName, String email) {
        try {
            if (platformMessages == null || email == null || email.isBlank()) return;
            String e = email.trim();
            if (!e.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) return;
            Boolean hasAccount = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM users WHERE LOWER(email) = LOWER(?))", Boolean.class, e);
            if (Boolean.TRUE.equals(hasAccount)) return;
            int claimed = jdbc.update("UPDATE clients SET invite_sent_at = NOW() WHERE id = ? "
                    + "AND (invite_sent_at IS NULL OR invite_sent_at < NOW() - INTERVAL '7 days')", clientId);
            if (claimed == 0) return;
            List<String> n = jdbc.queryForList("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
            String salon = n.isEmpty() || n.get(0) == null ? "booqi" : n.get(0);
            String full = (firstName + " " + (lastName == null ? "" : lastName)).trim();
            try {
                if (androidTesters != null) androidTesters.queueQuietly(e, full, "CUSTOMER", "OTHER");
            } catch (RuntimeException ex) {
                log.warn("Android tester auto-queue failed for client {}: {}", clientId, ex.toString());
            }
            if (!platformMessages.sendClientInvite(e, full, salon, (long) businessId)) {
                jdbc.update("UPDATE clients SET invite_sent_at = NULL WHERE id = ?", clientId);
            }
        } catch (Exception ex) {
            log.warn("Client invite email failed for client {}: {}", clientId, ex.toString());
        }
    }

    /** #298: partial update of a {@code clients}-table row. Null fields are left as-is. */
    public Map<String, Object> update(long id, ClientUpdateRequest req) {
        int n = jdbc.update(
                "UPDATE clients SET first_name = COALESCE(?, first_name), last_name = COALESCE(?, last_name), "
                + "email = COALESCE(?, email), phone = COALESCE(?, phone), notes = COALESCE(?, notes), "
                + "patch_test_date = COALESCE(?, patch_test_date), "
                + "vip = COALESCE(?, vip), "
                + "allow_marketing_emails = COALESCE(?, allow_marketing_emails), "
                + "allow_sms_notifications = COALESCE(?, allow_sms_notifications), "
                + "updated_at = NOW() WHERE id = ? AND status <> 'DELETED'",
                req.firstName(), req.lastName(), req.email(), req.phone(), req.notes(), req.patchTestDate(), req.vip(),
                req.allowMarketingEmails(), req.allowSmsNotifications(), id);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        return getById(id);
    }

    /** #298: soft-delete — the row is kept (appointments reference it) but hidden. */
    public void deactivate(long id) {
        int n = jdbc.update("UPDATE clients SET status = 'DELETED', updated_at = NOW() "
                + "WHERE id = ? AND status <> 'DELETED'", id);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
    }

    /**
     * #296 (GDPR export): everything held about a client — profile, appointment
     * history, sales, reviews, loyalty. Tenant-scoped by the /api/clients:clients
     * tenant mapping (the caller must own the client's business).
     */
    public Map<String, Object> export(long id) {
        List<Map<String, Object>> profile = jdbc.queryForList("SELECT * FROM clients WHERE id = ?", id);
        if (profile.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("profile", profile.get(0));
        out.put("appointments", jdbc.queryForList(
                "SELECT public_id AS id, business_id, staff_id, service_id, appointment_date, start_time, end_time, status, "
                + "payment_status, price, notes, created_at FROM appointments WHERE client_id = ? "
                + "ORDER BY appointment_date DESC", id));
        out.put("sales", jdbc.queryForList(
                "SELECT id, business_id, sale_date, sale_time, subtotal, total, payment_method, status, created_at "
                + "FROM sales WHERE client_id = ? ORDER BY sale_date DESC", id));
        out.put("reviews", safeList("SELECT id, business_id, staff_id, (SELECT ap.public_id FROM appointments ap WHERE ap.id = reviews.appointment_id) AS appointment_id, rating, comment, created_at "
                + "FROM reviews WHERE user_id = ? ORDER BY created_at DESC", id));
        out.put("loyalty", safeList("SELECT la.points_balance, l.delta, l.reason, l.created_at "
                + "FROM loyalty_accounts la LEFT JOIN loyalty_ledger l ON l.account_id = la.id "
                + "WHERE la.client_id = ? ORDER BY l.created_at DESC", id));
        out.put("exportedAt", java.time.Instant.now().toString());
        return out;
    }

    /**
     * #296 (right to erasure): strip personal data but keep the row and any financial
     * records (sales) for accounting. status -&gt; ERASED.
     */
    public void erasePersonalData(long id) {
        jdbc.update("DELETE FROM client_field_values WHERE client_id = ?", id);   // FG-W2-05: custom field answers are personal data
        int n = jdbc.update(
                "UPDATE clients SET first_name = 'Erased', last_name = NULL, email = NULL, phone = NULL, "
                + "birthday = NULL, gender = NULL, address = NULL, city = NULL, state = NULL, zip_code = NULL, "
                + "country = NULL, notes = NULL, avatar_url = NULL, preferred_language = NULL, "
                + "preferred_contact_method = NULL, allow_marketing_emails = FALSE, allow_sms_notifications = FALSE, "
                + "status = 'ERASED', updated_at = NOW() WHERE id = ?", id);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        // Also scrub the denormalised contact copy on this client's appointments.
        jdbc.update("UPDATE appointments SET client_name = 'Erased', client_email = NULL, client_phone = NULL "
                + "WHERE client_id = ?", id);
    }

    /** Tables from later migrations may not exist in an older DB — tolerate that. */
    private List<Map<String, Object>> safeList(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * #233: the {@code clients}-table id for this (business, email|phone), creating a
     * lightweight row if there is none. Returns null only on a DB error. Meant for the
     * booking-create path to call so appointments carry a real {@code client_id}
     * (wiring that in touches BookingController — a follow-up).
     */
    public Long resolveOrCreate(long businessId, String name, String email, String phone) {
        String e = email == null ? "" : email.trim();
        String p = phone == null ? "" : phone.trim();
        if (e.isEmpty() && p.isEmpty()) return null;
        Long existing = jdbc.query(
                "SELECT id FROM clients WHERE business_id = ? AND status <> 'DELETED' AND "
                + "((? <> '' AND LOWER(email) = LOWER(?)) OR (? <> '' AND phone = ?)) ORDER BY id LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, businessId, e, e, p, p);
        if (existing != null) return existing;
        String[] parts = (name == null || name.isBlank() ? "Client" : name.trim()).split("\\s+", 2);
        try {
            return jdbc.queryForObject(
                    "INSERT INTO clients (business_id, first_name, last_name, email, phone, status) "
                    + "VALUES (?, ?, ?, ?, ?, 'ACTIVE') RETURNING id",
                    Long.class, businessId, parts[0], parts.length > 1 ? parts[1] : null,
                    e.isEmpty() ? null : e, p.isEmpty() ? null : p);
        } catch (org.springframework.dao.DuplicateKeyException race) {
            return jdbc.query(
                    "SELECT id FROM clients WHERE business_id = ? AND LOWER(email) = LOWER(?) AND status <> 'DELETED' LIMIT 1",
                    rs -> rs.next() ? rs.getLong(1) : null, businessId, e);
        } catch (Exception other) {
            log.warn("resolveOrCreate client failed for business {}: {}", businessId, other.toString());
            return null;
        }
    }

    /** FG-W4-03: the salon marked this client VIP, so online booking may skip its minimum notice. */
    public boolean isVipClient(long businessId, String email) {
        String e = email == null ? "" : email.trim();
        if (e.isEmpty()) return false;
        Boolean vip = jdbc.queryForObject(
                "SELECT COALESCE(BOOL_OR(vip), FALSE) FROM clients WHERE business_id = ? AND status <> 'DELETED' "
                + "AND LOWER(email) = LOWER(?)", Boolean.class, businessId, e);
        return Boolean.TRUE.equals(vip);
    }

    /**
     * The signed-in user owns the salon or works in it. The team books walk-ins and phone calls on the
     * spot, so the minimum notice meant for online customers does not apply to its own slot list.
     */
    public boolean isTeamMember(long businessId, String email) {
        String e = email == null ? "" : email.trim();
        if (e.isEmpty()) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM businesses b JOIN users u ON u.id = b.owner_id "
                        + "WHERE b.id = ? AND LOWER(u.email) = LOWER(?)) "
                        + "OR EXISTS (SELECT 1 FROM staff s JOIN users u ON u.id = s.user_id "
                        + "WHERE s.business_id = ? AND LOWER(u.email) = LOWER(?))",
                Boolean.class, businessId, e, businessId, e));
    }

    // ── helpers ───────────────────────────────────────────────────────────
    // #153: the appointment-derived client DTO lives in BusinessClientDirectory.toDto

    private Map<String, Object> toClientDtoFromTable(Map<String, Object> row) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", row.get("id"));
        dto.put("businessId", row.get("business_id"));
        dto.put("firstName", row.get("first_name"));
        dto.put("lastName", row.get("last_name"));
        dto.put("email", row.get("email"));
        dto.put("phone", row.get("phone"));
        dto.put("birthday", row.get("birthday"));
        dto.put("gender", row.get("gender"));
        dto.put("address", row.get("address"));
        dto.put("city", row.get("city"));
        dto.put("state", row.get("state"));
        dto.put("zipCode", row.get("zip_code"));
        dto.put("country", row.get("country"));
        dto.put("notes", row.get("notes"));
        dto.put("patchTestDate", row.get("patch_test_date") == null ? null : row.get("patch_test_date").toString());
        dto.put("vip", Boolean.TRUE.equals(row.get("vip")));
        dto.put("avatarUrl", row.get("avatar_url"));
        dto.put("preferredLanguage", row.get("preferred_language"));
        dto.put("preferredContactMethod", row.get("preferred_contact_method"));
        dto.put("status", row.getOrDefault("status", "ACTIVE"));
        dto.put("allowMarketingEmails", row.get("allow_marketing_emails"));
        dto.put("allowSmsNotifications", row.get("allow_sms_notifications"));
        Object createdAt = row.get("created_at");
        dto.put("createdAt", createdAt != null ? createdAt.toString() : null);
        Object updatedAt = row.get("updated_at");
        dto.put("updatedAt", updatedAt != null ? updatedAt.toString() : null);
        dto.put("totalVisits", 0);
        dto.put("totalSpent", null);
        dto.put("lastVisitDate", null);
        dto.put("pendingAppointments", 0);
        dto.put("confirmedAppointments", 0);
        dto.put("completedAppointments", 0);
        dto.put("cancelledAppointments", 0);
        return dto;
    }

    private Map<String, Object> buildMinimalClient(Long id, int businessId, String firstName, String lastName, String email, String phone) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", id);
        dto.put("businessId", businessId);
        dto.put("firstName", firstName);
        dto.put("lastName", lastName);
        dto.put("email", email);
        dto.put("phone", phone);
        dto.put("birthday", null);
        dto.put("gender", null);
        dto.put("address", null);
        dto.put("city", null);
        dto.put("state", null);
        dto.put("zipCode", null);
        dto.put("country", null);
        dto.put("notes", null);
        dto.put("avatarUrl", null);
        dto.put("preferredLanguage", null);
        dto.put("preferredContactMethod", null);
        dto.put("status", "ACTIVE");
        dto.put("allowMarketingEmails", null);
        dto.put("allowSmsNotifications", null);
        dto.put("createdAt", LocalDateTime.now().toString());
        dto.put("updatedAt", LocalDateTime.now().toString());
        dto.put("totalVisits", 0);
        dto.put("totalSpent", null);
        dto.put("lastVisitDate", null);
        dto.put("pendingAppointments", 0);
        dto.put("confirmedAppointments", 0);
        dto.put("completedAppointments", 0);
        dto.put("cancelledAppointments", 0);
        return dto;
    }
}
