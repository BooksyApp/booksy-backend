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

    @Transactional
    public WaitlistEntry join(String clientEmail, WaitlistRequest req) {
        WaitlistEntry entry = new WaitlistEntry();
        entry.setBusinessId(req.businessId());
        entry.setStaffId(req.staffId());
        entry.setServiceId(req.serviceId());
        entry.setClientEmail(clientEmail);
        entry.setClientName(req.clientName() != null ? req.clientName() : clientEmail);
        entry.setClientPhone(req.clientPhone());
        entry.setPreferredDate(req.preferredDate());
        entry.setStatus("WAITING");
        entry.setPreferredLocale(com.booksy.util.LocaleSupport.normalize(req.locale())); // #306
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

    /** salon-hub #45: everyone waiting on this business, for the manager app. */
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
