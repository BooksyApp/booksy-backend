package com.booksy.booking.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.WaitlistRequest;
import com.booksy.booking.model.WaitlistEntry;
import com.booksy.booking.repository.WaitlistEntryRepository;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.notification.api.WaitlistNotification;

/**
 * #279: without a waitlist, a fully-booked business silently loses demand instead of
 * capturing it. A customer joins the waitlist for a service/date (optionally a
 * specific staff member); when an appointment for that business/service/date is
 * cancelled, every matching WAITING entry is notified (email) and marked NOTIFIED —
 * this does not auto-book them, since committing someone to a slot without their
 * real-time confirmation is a correctness risk of its own.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WaitlistService {

    private final WaitlistEntryRepository repository;
    private final JdbcTemplate jdbc;
    private final BookingNotificationApi bookingNotifications;

    /** table is one of two constants passed by join(), never user input. */
    private void requireOfBusiness(String table, Long id, Long businessId, String message) {
        if (id == null || businessId == null) return;
        Long owner = jdbc.query("SELECT business_id FROM " + table + " WHERE id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, id);
        if (owner == null || !owner.equals(businessId)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, message);
        }
    }

    @Transactional
    public WaitlistEntry join(String clientEmail, WaitlistRequest req) {
        // The stylist and service asked for must be this salon's; another salon's ids made an
        // entry the salon could see but never place.
        requireOfBusiness("staff", req.staffId(), req.businessId(), "Unknown staff member for this salon");
        requireOfBusiness("services", req.serviceId(), req.businessId(), "Unknown service for this salon");
        WaitlistEntry entry = new WaitlistEntry();
        entry.setBusinessId(req.businessId());
        entry.setStaffId(req.staffId());
        entry.setServiceId(req.serviceId());
        entry.setClientEmail(clientEmail);
        entry.setClientName(req.clientName() != null && !req.clientName().isBlank() ? req.clientName()
                : (clientEmail != null && clientEmail.indexOf('@') > 0
                        ? clientEmail.substring(0, clientEmail.indexOf('@')) : clientEmail));
        entry.setClientPhone(req.clientPhone());
        entry.setPreferredDate(req.preferredDate());
        entry.setStatus("WAITING");
        entry.setPreferredLocale(req.locale() == null || req.locale().isBlank() ? "" // unknown: salon country decides
                : com.booksy.util.LocaleSupport.normalize(req.locale())); // #306
        return repository.save(entry);
    }

    /**
     * The entries plus the salon and service they are for. The rows carry ids only, so a
     * customer's own waitlist read back as "business 9, service 4" — which is not a
     * waiting list, it is a debugging dump.
     */
    public List<Map<String, Object>> listForCustomerDetailed(String clientEmail) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (WaitlistEntry e : repository.findByClientEmailOrderByCreatedAtDesc(clientEmail)) {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", e.getId());
            row.put("businessId", e.getBusinessId());
            row.put("serviceId", e.getServiceId());
            row.put("staffId", e.getStaffId());
            row.put("preferredDate", e.getPreferredDate() == null ? null : e.getPreferredDate().toString());
            row.put("status", e.getStatus());
            row.put("businessName", nameOf("businesses", e.getBusinessId()));
            row.put("serviceName", nameOf("services", e.getServiceId()));
            out.add(row);
        }
        return out;
    }

    /** Null rather than a failure: a waitlist entry without a name still reads fine. */
    private String nameOf(String table, Long id) {
        if (id == null) return null;
        try {
            List<String> names = jdbc.queryForList(
                    "SELECT name FROM " + table + " WHERE id = ?", String.class, id);
            return names.isEmpty() ? null : names.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    public List<WaitlistEntry> listForCustomer(String clientEmail) {
        return repository.findByClientEmailOrderByCreatedAtDesc(clientEmail);
    }

    /**
     * salon-hub #45: everyone waiting on this business, for the manager app.
     *
     * With the service they are waiting for and whether they have already been emailed:
     * the panel listed names and a date, so a salon could not tell who still needed
     * contacting from who had already been told a slot opened.
     */
    public List<Map<String, Object>> listForBusinessDetailed(Long businessId) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (WaitlistEntry e : repository.findByBusinessIdOrderByCreatedAtDesc(businessId)) {
            // A finished entry is not a waiting one: BOOKED means they got their
            // appointment, CANCELLED that they gave up. Neither belongs on the list.
            if ("CANCELLED".equalsIgnoreCase(e.getStatus()) || "BOOKED".equalsIgnoreCase(e.getStatus())) continue;
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", e.getId());
            row.put("businessId", e.getBusinessId());
            row.put("serviceId", e.getServiceId());
            row.put("staffId", e.getStaffId());
            row.put("clientName", e.getClientName());
            row.put("clientEmail", e.getClientEmail());
            row.put("clientPhone", e.getClientPhone());
            row.put("preferredDate", e.getPreferredDate() == null ? null : e.getPreferredDate().toString());
            row.put("status", e.getStatus());
            row.put("serviceName", nameOf("services", e.getServiceId()));
            row.put("staffName", nameOf("staff", e.getStaffId()));
            out.add(row);
        }
        return out;
    }

    /**
     * They have their appointment, so they are no longer waiting.
     *
     * Called when a booking is made for someone who was on the list — usually the salon
     * placing them from the calendar. Without it they stayed on it and were emailed "a
     * slot opened" on every later cancellation, for an appointment they already have.
     */
    @Transactional
    public void closeForBooking(long businessId, String clientEmail, Long serviceId) {
        if (clientEmail == null || clientEmail.isBlank()) return;
        try {
            jdbc.update(
                    "UPDATE waitlist_entries SET status = 'BOOKED' "
                    + "WHERE business_id = ? AND LOWER(client_email) = LOWER(?) "
                    + "AND status IN ('WAITING','NOTIFIED') "
                    + "AND (? IS NULL OR service_id IS NULL OR service_id = ?)",
                    businessId, clientEmail, serviceId, serviceId);
        } catch (Exception e) {
            // Never at the cost of the booking that triggered it.
            log.warn("Could not close waitlist for {} at business {}: {}", com.booksy.platform.LogMask.email(clientEmail), businessId, e.toString());
        }
    }

    /** The salon taking someone off its own list — booked elsewhere, or no longer waiting. */
    @Transactional
    public void removeForBusiness(Long businessId, Long id) {
        WaitlistEntry entry = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Waitlist entry not found"));
        if (!entry.getBusinessId().equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This entry belongs to another business");
        }
        entry.setStatus("CANCELLED");
        repository.save(entry);
    }

    public List<WaitlistEntry> listForBusiness(Long businessId) {
        return repository.findByBusinessIdOrderByCreatedAtDesc(businessId);
    }

    @Transactional
    public void cancel(Long id, String clientEmail) {
        WaitlistEntry entry = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Waitlist entry not found"));
        if (!entry.getClientEmail().equalsIgnoreCase(clientEmail)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This waitlist entry does not belong to you");
        }
        entry.setStatus("CANCELLED");
        repository.save(entry);
    }

    /**
     * Called after a cancellation frees up a slot for (businessId, serviceId, date).
     * Never throws — a notification-side failure must never affect the cancellation
     * that triggered it.
     */
    @Transactional
    public void notifyWaitingClients(Long businessId, Long serviceId, LocalDate date) {
        try {
            List<WaitlistEntry> waiting = repository.findByBusinessIdAndServiceIdAndPreferredDateAndStatus(
                    businessId, serviceId, date, "WAITING");
            if (waiting.isEmpty()) return;

            String serviceName = "your service";
            String businessName = null;
            try {
                Map<String, Object> svc = jdbc.queryForMap("SELECT name FROM services WHERE id = ?", serviceId);
                serviceName = String.valueOf(svc.getOrDefault("name", serviceName));
            } catch (Exception ignored) { /* keep the generic fallback */ }
            try {
                Map<String, Object> biz = jdbc.queryForMap("SELECT name FROM businesses WHERE id = ?", businessId);
                businessName = (String) biz.get("name");
            } catch (Exception ignored) { /* leave null — notification renders a generic fallback */ }

            for (WaitlistEntry entry : waiting) {
                bookingNotifications.waitlistSlotOpened(new WaitlistNotification(
                        entry.getId(), entry.getClientEmail(), entry.getClientName(),
                        entry.getClientPhone(),   // #287
                        serviceName, businessName, entry.getPreferredDate(), entry.getPreferredLocale()));
                entry.setStatus("NOTIFIED");
                repository.save(entry);
            }
        } catch (Exception e) {
            log.warn("Failed to notify waitlist for business {} service {} date {}: {}",
                    businessId, serviceId, date, e.toString());
        }
    }
}
