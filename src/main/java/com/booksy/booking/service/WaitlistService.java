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
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.api.SalonPushApi salonPush;

    /** Live ping to the salon panel; optional so the service still builds without Spring in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WaitlistTopics topics;

    private void ping(Long businessId, String event) {
        if (topics != null) topics.publish(businessId, event);
    }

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
        // Pressing the button twice must not put someone on the list twice.
        for (WaitlistEntry same : repository.findByBusinessIdAndServiceIdAndPreferredDateAndStatus(
                req.businessId(), req.serviceId(), req.preferredDate(), "WAITING")) {
            if (clientEmail != null && clientEmail.equalsIgnoreCase(same.getClientEmail())
                    && java.util.Objects.equals(same.getStaffId(), req.staffId())) {
                return same;
            }
        }
        WaitlistEntry entry = new WaitlistEntry();
        entry.setBusinessId(req.businessId());
        entry.setStaffId(req.staffId());
        entry.setServiceId(req.serviceId());
        entry.setClientEmail(clientEmail);
        entry.setClientName(req.clientName() != null && !req.clientName().isBlank() ? req.clientName()
                : "");
        entry.setClientPhone(req.clientPhone());
        applyPreferences(entry, req.preferredDate(), req.preferredEndDate(), req.timeOfDay(),
                req.preferredStartTime(), req.preferredEndTime(), req.preferredTime());
        entry.setStatus("WAITING");
        entry.setPreferredLocale(req.locale() == null || req.locale().isBlank() ? "" // unknown: salon country decides
                : com.booksy.util.LocaleSupport.normalize(req.locale())); // #306
        WaitlistEntry saved = repository.save(entry);
        if (salonPush != null) {
            try {
                salonPush.notifyTeam(req.businessId(), req.staffId(), com.booksy.notification.api.SalonPushApi.WAITLIST_NEW, "Gözləmə siyahısında yeni müştəri",
                        java.util.stream.Stream.of(entry.getClientName(), String.valueOf(req.preferredDate())).filter(s -> s != null && !s.isBlank() && !"null".equals(s)).collect(java.util.stream.Collectors.joining(" · ")),
                        java.util.Map.of("route", "/notifications"));
            } catch (Exception e) { log.warn("Waitlist push failed: {}", e.toString()); }
        }
        announceJoin(saved);
        return saved;
    }

    /** Date range, time-of-day and time window, validated the same way for customer and salon. */
    private static void applyPreferences(WaitlistEntry entry, LocalDate date, LocalDate endDate, List<String> parts,
                                         java.time.LocalTime start, java.time.LocalTime end, java.time.LocalTime exact) {
        entry.setPreferredDate(date);
        if (endDate != null && date != null && endDate.isAfter(date)) {
            entry.setPreferredEndDate(endDate.isAfter(date.plusDays(MAX_RANGE_DAYS)) ? date.plusDays(MAX_RANGE_DAYS) : endDate);
        }
        if (start != null && end != null && end.isAfter(start)) {
            entry.setPreferredStartTime(start);
            entry.setPreferredEndTime(end);
        }
        entry.setPreferredTime(exact);
        if (parts != null) {
            java.util.LinkedHashSet<String> ok = new java.util.LinkedHashSet<>();
            for (String p : parts) {
                if (p == null) continue;
                String u = p.trim().toUpperCase(java.util.Locale.ROOT);
                if (u.equals("MORNING") || u.equals("AFTERNOON") || u.equals("EVENING")) ok.add(u);
            }
            if (!ok.isEmpty() && ok.size() < 3) entry.setTimeOfDay(String.join(",", ok));
        }
    }

    static final int MAX_RANGE_DAYS = 30;

    /** Customer confirmation, salon notification and the live ping. Never throws: the join already happened. */
    private void announceJoin(WaitlistEntry e) {
        try {
            String lang = e.getPreferredLocale() == null ? "" : e.getPreferredLocale();
            String detail = describe(e, lang);
            String service = nameOf("services", e.getServiceId());
            String salon = nameOf("businesses", e.getBusinessId());
            Runnable send = () -> {
                try {
                    if (!e.isAddedBySalon() && e.getClientEmail() != null && !e.getClientEmail().isBlank()) {
                        bookingNotifications.waitlistSlotOpened(new WaitlistNotification(
                                e.getId(), e.getClientEmail(), e.getClientName(), e.getClientPhone(),
                                service == null ? "your service" : service, salon, e.getPreferredDate(),
                                e.getPreferredLocale(), detail, WaitlistNotification.JOINED, e.getBusinessId()));
                    }
                    if (!e.isAddedBySalon()) {
                        bookingNotifications.waitlistSlotOpened(new WaitlistNotification(
                                e.getId(), e.getClientEmail(), e.getClientName(), e.getClientPhone(),
                                service == null ? "" : service, salon, e.getPreferredDate(),
                                e.getPreferredLocale(), detail, WaitlistNotification.SALON_JOINED, e.getBusinessId()));
                    }
                } catch (Exception ex) {
                    log.warn("Waitlist join notifications for entry {} failed: {}", e.getId(), ex.toString());
                }
                ping(e.getBusinessId(), "JOINED");
            };
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                send.run();
                            }
                        });
            } else {
                send.run();
            }
        } catch (Exception ex) {
            log.warn("Waitlist join announcement for entry {} failed: {}", e.getId(), ex.toString());
        }
    }

    /** "21 Nov - 23 Nov, morning, any master": what the customer asked for, in their language. */
    static String describe(WaitlistEntry e, String lang) {
        String l = lang == null ? "" : lang;
        java.util.function.Function<LocalDate, String> d = x -> x == null ? "" : x.getDayOfMonth() + "." + String.format("%02d", x.getMonthValue());
        StringBuilder b = new StringBuilder();
        b.append(d.apply(e.getPreferredDate()));
        if (e.getPreferredEndDate() != null) b.append(" - ").append(d.apply(e.getPreferredEndDate()));
        if (e.getTimeOfDay() != null && !e.getTimeOfDay().isBlank()) {
            List<String> names = new java.util.ArrayList<>();
            for (String p : e.getTimeOfDay().split(",")) {
                names.add(switch (p) {
                    case "MORNING" -> switch (l) { case "az" -> "səhər"; case "ru" -> "утро"; default -> "morning"; };
                    case "AFTERNOON" -> switch (l) { case "az" -> "gündüz"; case "ru" -> "день"; default -> "afternoon"; };
                    default -> switch (l) { case "az" -> "axşam"; case "ru" -> "вечер"; default -> "evening"; };
                });
            }
            b.append(", ").append(String.join("/", names));
        } else if (e.getPreferredStartTime() != null && e.getPreferredEndTime() != null) {
            b.append(", ").append(e.getPreferredStartTime().toString(), 0, 5).append("-").append(e.getPreferredEndTime().toString(), 0, 5);
        }
        return b.toString();
    }

    /** The salon puts someone on its own waitlist (a phone call, a walk-in). No customer message is sent. */
    public record SalonAdd(Long serviceId, Long staffId, String clientName, String clientEmail, String clientPhone,
                           LocalDate preferredDate, LocalDate preferredEndDate, List<String> timeOfDay,
                           java.time.LocalTime preferredTime) {}

    @Transactional
    public WaitlistEntry addBySalon(Long businessId, SalonAdd req) {
        if (req.serviceId() == null || req.preferredDate() == null || req.clientName() == null || req.clientName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Client name, service and date are required");
        }
        requireOfBusiness("staff", req.staffId(), businessId, "Unknown staff member for this salon");
        requireOfBusiness("services", req.serviceId(), businessId, "Unknown service for this salon");
        WaitlistEntry entry = new WaitlistEntry();
        entry.setBusinessId(businessId);
        entry.setStaffId(req.staffId());
        entry.setServiceId(req.serviceId());
        entry.setClientName(req.clientName().trim());
        entry.setClientEmail(req.clientEmail() == null ? "" : req.clientEmail().trim());
        entry.setClientPhone(req.clientPhone());
        entry.setAddedBySalon(true);
        entry.setAutoNotify(req.clientEmail() != null && !req.clientEmail().isBlank());
        applyPreferences(entry, req.preferredDate(), req.preferredEndDate(), req.timeOfDay(), null, null, req.preferredTime());
        entry.setStatus("WAITING");
        entry.setPreferredLocale("");
        WaitlistEntry saved = repository.save(entry);
        ping(businessId, "JOINED");
        return saved;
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
            row.put("staffName", nameOf("staff", e.getStaffId()));
            row.put("preferredEndDate", e.getPreferredEndDate() == null ? null : e.getPreferredEndDate().toString());
            row.put("timeOfDay", e.getTimeOfDay());
            row.put("preferredTime", e.getPreferredTime() == null ? null : e.getPreferredTime().toString());
            row.put("holdUntil", e.getHoldUntil() == null ? null : instant(e.getHoldUntil()));
            boolean offer = isClaimable(e, java.time.LocalDateTime.now());
            row.put("claimable", offer);
            if (offer) {
                row.put("offerDate", e.getFreedDate().toString());
                row.put("offerStartTime", e.getFreedStartTime().toString());
                row.put("offerStaffName", nameOf("staff", e.getFreedStaffId()));
            }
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
            if ("CANCELLED".equalsIgnoreCase(e.getStatus()) || "BOOKED".equalsIgnoreCase(e.getStatus())
                    || "EXPIRED".equalsIgnoreCase(e.getStatus())) continue;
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
            row.put("preferredStartTime", e.getPreferredStartTime() == null ? null : e.getPreferredStartTime().toString());
            row.put("preferredEndTime", e.getPreferredEndTime() == null ? null : e.getPreferredEndTime().toString());
            row.put("preferredTime", e.getPreferredTime() == null ? null : e.getPreferredTime().toString());
            row.put("preferredEndDate", e.getPreferredEndDate() == null ? null : e.getPreferredEndDate().toString());
            row.put("timeOfDay", e.getTimeOfDay());
            row.put("addedBySalon", e.isAddedBySalon());
            row.put("autoNotify", e.isAutoNotify());
            row.put("slotFreedAt", e.getSlotFreedAt() == null ? null : e.getSlotFreedAt().toString());
            row.put("freedStaffId", e.getFreedStaffId());
            row.put("freedStartTime", e.getFreedStartTime() == null ? null : e.getFreedStartTime().toString());
            row.put("holdUntil", e.getHoldUntil() == null ? null : e.getHoldUntil().toString());
            row.put("offeredAt", e.getOfferedAt() == null ? null : e.getOfferedAt().toString());
            row.put("offerSlots", e.getOfferSlots());
            row.put("createdAt", e.getCreatedAt() == null ? null : e.getCreatedAt().toString());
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
            releaseHolds("business_id = ? AND LOWER(client_email) = LOWER(?) AND status IN ('WAITING','NOTIFIED')",
                    businessId, clientEmail);
            jdbc.update(
                    "UPDATE waitlist_entries SET status = 'BOOKED' "
                    + "WHERE business_id = ? AND LOWER(client_email) = LOWER(?) "
                    + "AND status IN ('WAITING','NOTIFIED') "
                    + "AND (? IS NULL OR service_id IS NULL OR service_id = ?)",
                    businessId, clientEmail, serviceId, serviceId);
            ping(businessId, "BOOKED");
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
        releaseHolds("id = ?", id);
        ping(businessId, "LEFT");
    }

    /** Salon switch: whether this client is told automatically when a matching slot frees up. */
    @Transactional
    public void setAutoNotify(Long businessId, Long id, boolean autoNotify) {
        WaitlistEntry entry = ownedEntry(businessId, id);
        entry.setAutoNotify(autoNotify);
        repository.save(entry);
    }

    private WaitlistEntry ownedEntry(Long businessId, Long id) {
        WaitlistEntry entry = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Waitlist entry not found"));
        if (!entry.getBusinessId().equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This entry belongs to another business");
        }
        return entry;
    }

    /** One time the salon offers a waiting client. */
    public record OfferSlot(Long staffId, LocalDate date, java.time.LocalTime startTime) {}

    /**
     * "Boş vaxt təklif et": the salon proposes up to 3 concrete times. They go to the client over
     * the existing waitlist channels (email, push, SMS) with the times in the text; the client
     * books one through the salon's page. The entry stays on the list until a booking is made
     * (closeForBooking) so nothing is lost if the client ignores it.
     */
    @Transactional
    public WaitlistEntry offerSlots(Long businessId, Long id, List<OfferSlot> slots) {
        WaitlistEntry entry = ownedEntry(businessId, id);
        if (slots == null || slots.isEmpty() || slots.size() > 3) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Offer 1 to 3 times");
        }
        for (OfferSlot s : slots) {
            if (s.date() == null || s.startTime() == null) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Each offer needs a date and time");
            }
            if (s.staffId() != null) requireOfBusiness("staff", s.staffId(), businessId, "Unknown staff member for this salon");
        }
        StringBuilder json = new StringBuilder("[");
        StringBuilder note = new StringBuilder();
        String lang = entry.getPreferredLocale() == null ? "" : entry.getPreferredLocale();
        note.append(switch (lang) {
            case "az" -> "Salonun təklif etdiyi vaxtlar: ";
            case "ru" -> "Салон предлагает время: ";
            case "pl" -> "Salon proponuje terminy: ";
            default -> "Times the salon can offer: ";
        });
        for (int i = 0; i < slots.size(); i++) {
            OfferSlot s = slots.get(i);
            if (i > 0) { json.append(','); note.append(", "); }
            json.append("{\"staffId\":").append(s.staffId()).append(",\"date\":\"").append(s.date())
                    .append("\",\"startTime\":\"").append(s.startTime()).append("\"}");
            note.append(s.date()).append(' ').append(s.startTime());
        }
        json.append(']');
        entry.setOfferSlots(json.toString());
        entry.setOfferedAt(java.time.LocalDateTime.now());
        entry.setHoldUntil(java.time.LocalDateTime.now().plusMinutes(HOLD_MINUTES));
        repository.save(entry);
        bookingNotifications.waitlistSlotOpened(notificationFor(entry, note.toString()));
        return entry;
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
        releaseHolds("id = ?", id);
        ping(entry.getBusinessId(), "LEFT");
    }

    /** How long the first matching client has the freed slot to themselves (soft hold). */
    static final int HOLD_MINUTES = 15;

    private WaitlistNotification notificationFor(WaitlistEntry entry, String offerNote) {
        String serviceName = nameOf("services", entry.getServiceId());
        return new WaitlistNotification(
                entry.getId(), entry.getClientEmail(), entry.getClientName(), entry.getClientPhone(),
                serviceName == null ? "your service" : serviceName, nameOf("businesses", entry.getBusinessId()),
                entry.getPreferredDate(), entry.getPreferredLocale(), offerNote);
    }

    /** holder_key of the slot_holds row that keeps a freed slot for this waiting client. */
    static String holdKey(Long entryId) {
        return "waitlist:" + entryId;
    }

    /**
     * Soft hold becomes a real one: the freed slot is written to slot_holds (the table public
     * availability already reads) for the first waiter, so every other public booking sees it as
     * busy. The held client is let through by SlotHoldService.holderKeyFor. Never throws.
     */
    private void holdSlot(WaitlistEntry e, Long staffId, LocalDate date, java.time.LocalTime start,
                          java.time.LocalDateTime now) {
        if (staffId == null || start == null || date == null) return;
        try {
            Integer dur = jdbc.query("SELECT COALESCE(duration, 60) FROM services WHERE id = ?",
                    rs -> rs.next() ? rs.getInt(1) : null, e.getServiceId());
            java.time.LocalTime end = start.plusMinutes(dur == null || dur <= 0 ? 30 : dur);
            if (!end.isAfter(start)) return;   // crosses midnight: no hold rather than a wrong one
            jdbc.update("DELETE FROM slot_holds WHERE holder_key = ?", holdKey(e.getId()));
            jdbc.update("INSERT INTO slot_holds (id, business_id, staff_id, service_ids, appointment_date, "
                            + "start_time, end_time, holder_key, expires_at) VALUES (?,?,?,?,?,?,?,?,?)",
                    java.util.UUID.randomUUID(), e.getBusinessId(), staffId, String.valueOf(e.getServiceId()),
                    java.sql.Date.valueOf(date), java.sql.Time.valueOf(start), java.sql.Time.valueOf(end),
                    holdKey(e.getId()), java.sql.Timestamp.valueOf(now.plusMinutes(HOLD_MINUTES)));
        } catch (Exception ex) {
            log.warn("Could not hold freed slot for waitlist entry {}: {}", e.getId(), ex.toString());
        }
    }

    private void releaseHolds(String whereSql, Object... args) {
        try {
            jdbc.update("DELETE FROM slot_holds WHERE holder_key IN (SELECT 'waitlist:' || id FROM waitlist_entries WHERE "
                    + whereSql + ")", args);
        } catch (Exception ex) {
            log.warn("Could not release waitlist holds: {}", ex.toString());
        }
    }

    /** MORNING before 12:00, AFTERNOON 12:00-16:59, EVENING from 17:00. */
    static String partOfDay(java.time.LocalTime t) {
        return t.getHour() < 12 ? "MORNING" : t.getHour() < 17 ? "AFTERNOON" : "EVENING";
    }

    /** Does a freed slot (staff, start) suit this entry? Unknown staff/time never excludes. */
    static boolean matches(WaitlistEntry e, Long freedStaffId, java.time.LocalTime freedStart) {
        if (e.getStaffId() != null && freedStaffId != null && !e.getStaffId().equals(freedStaffId)) return false;
        if (freedStart != null && e.getPreferredStartTime() != null && e.getPreferredEndTime() != null) {
            return !freedStart.isBefore(e.getPreferredStartTime()) && freedStart.isBefore(e.getPreferredEndTime());
        }
        if (freedStart != null && e.getTimeOfDay() != null && !e.getTimeOfDay().isBlank()) {
            return java.util.Arrays.asList(e.getTimeOfDay().split(",")).contains(partOfDay(freedStart));
        }
        return true;
    }

    static String offerKey(Long staffId, LocalDate date, java.time.LocalTime start) {
        return staffId + "|" + date + "|" + start;
    }

    /** A live offer: a slot was freed for this entry, it is held, and the hold has not run out. */
    static boolean isClaimable(WaitlistEntry e, java.time.LocalDateTime now) {
        return "NOTIFIED".equals(e.getStatus()) && e.getHoldUntil() != null && e.getHoldUntil().isAfter(now)
                && e.getFreedStaffId() != null && e.getFreedStartTime() != null && e.getFreedDate() != null;
    }

    /**
     * A cancellation or reschedule freed (staff, start) on (business, service, date). Every matching
     * entry is remembered as "slot opened" so the calendar can highlight it; of those, only the
     * FIRST in line (oldest, auto-notify on, still WAITING, nobody else holding the slot) is
     * messaged and given a {@value #HOLD_MINUTES}-minute soft hold. The rest are left for the
     * salon, or for the next freed slot, instead of all racing for one chair. Never throws.
     */
    @Transactional
    public void onSlotFreed(Long businessId, Long serviceId, LocalDate date, Long staffId, java.time.LocalTime start) {
        offerFreedSlot(businessId, serviceId, date, staffId, start);
    }

    /** Returns true when somebody was offered the slot. */
    private boolean offerFreedSlot(Long businessId, Long serviceId, LocalDate date, Long staffId, java.time.LocalTime start) {
        try {
            java.util.List<String> live = List.of("WAITING", "NOTIFIED");
            java.util.LinkedHashMap<Long, WaitlistEntry> byId = new java.util.LinkedHashMap<>();
            for (WaitlistEntry e : repository.findByBusinessIdAndServiceIdAndPreferredDateAndStatusInOrderByCreatedAtAsc(
                    businessId, serviceId, date, live)) byId.put(e.getId(), e);
            List<WaitlistEntry> ranged = repository.findRangeCandidates(businessId, serviceId, date, live);
            if (ranged != null) for (WaitlistEntry e : ranged) byId.putIfAbsent(e.getId(), e);
            String key = offerKey(staffId, date, start);
            List<WaitlistEntry> candidates = byId.values().stream()
                    .filter(e -> matches(e, staffId, start))
                    .sorted(java.util.Comparator.comparing(WaitlistEntry::getCreatedAt,
                            java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                    .toList();
            if (candidates.isEmpty()) return false;
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            boolean held = candidates.stream().anyMatch(e -> e.getHoldUntil() != null && e.getHoldUntil().isAfter(now));
            boolean messaged = held;
            for (WaitlistEntry e : candidates) {
                e.setSlotFreedAt(now);
                e.setFreedStaffId(staffId);
                e.setFreedStartTime(start);
                e.setFreedDate(date);
                if (!messaged && e.isAutoNotify() && "WAITING".equals(e.getStatus()) && !key.equals(e.getLastOfferKey())) {
                    e.setStatus("NOTIFIED");
                    e.setHoldUntil(now.plusMinutes(HOLD_MINUTES));
                    holdSlot(e, staffId, date, start, now);
                    String slotText = (start == null ? "" : date.getDayOfMonth() + "." + String.format("%02d", date.getMonthValue())
                            + " " + start.toString().substring(0, 5))
                            + (staffId == null || nameOf("staff", staffId) == null ? "" : " · " + nameOf("staff", staffId));
                    String serviceName = nameOf("services", e.getServiceId());
                    bookingNotifications.waitlistSlotOpened(new WaitlistNotification(
                            e.getId(), e.getClientEmail(), e.getClientName(), e.getClientPhone(),
                            serviceName == null ? "your service" : serviceName, nameOf("businesses", e.getBusinessId()),
                            date, e.getPreferredLocale(), slotText, WaitlistNotification.OFFER, e.getBusinessId()));
                    messaged = true;
                    ping(businessId, "OFFERED");
                }
                repository.save(e);
            }
            return messaged && !held;
        } catch (Exception e) {
            log.warn("Failed to process freed slot for business {} service {} date {}: {}",
                    businessId, serviceId, date, e.toString());
            return false;
        }
    }

    // ---------------------------------------------------------------- claim, rollover, expiry

    /** A server wall-clock time as an absolute instant (ends in Z), so the browser shows its own local time. */
    private static String instant(java.time.LocalDateTime t) {
        return t.atZone(java.time.ZoneId.systemDefault()).toInstant().toString();
    }

    /** The entry if it is this customer's; 404 otherwise (not 403: do not confirm that an id exists). */
    public WaitlistEntry ownedByCustomer(Long id, String clientEmail) {
        WaitlistEntry e = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Waitlist entry not found"));
        if (e.getClientEmail() == null || !e.getClientEmail().equalsIgnoreCase(clientEmail)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Waitlist entry not found");
        }
        return e;
    }

    /** What the claim page shows: the salon, the service, the held slot and when the hold ends. */
    public Map<String, Object> offerDetails(Long id, String clientEmail) {
        WaitlistEntry e = ownedByCustomer(id, clientEmail);
        boolean live = isClaimable(e, java.time.LocalDateTime.now());
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("status", e.getStatus());
        row.put("claimable", live);
        row.put("businessId", e.getBusinessId());
        row.put("serviceId", e.getServiceId());
        row.put("businessName", nameOf("businesses", e.getBusinessId()));
        row.put("serviceName", nameOf("services", e.getServiceId()));
        if (e.getFreedDate() != null) row.put("date", e.getFreedDate().toString());
        if (e.getFreedStartTime() != null) row.put("startTime", e.getFreedStartTime().toString());
        row.put("staffName", nameOf("staff", e.getFreedStaffId()));
        row.put("holdUntil", e.getHoldUntil() == null || !live ? null : instant(e.getHoldUntil()));
        return row;
    }

    /** The held slot as a customer booking, or a clear 410 when the hold has run out. */
    public com.booksy.booking.dto.CustomerBookingCreateRequest claimRequest(WaitlistEntry e) {
        if (!isClaimable(e, java.time.LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "This offer has expired or was already used");
        }
        Integer dur = jdbc.query("SELECT COALESCE(duration, 60) FROM services WHERE id = ?",
                rs -> rs.next() ? rs.getInt(1) : null, e.getServiceId());
        java.time.LocalTime end = e.getFreedStartTime().plusMinutes(dur == null || dur <= 0 ? 30 : dur);
        return new com.booksy.booking.dto.CustomerBookingCreateRequest(
                e.getBusinessId(), e.getServiceId(), e.getFreedStaffId().intValue(), e.getClientName(),
                e.getFreedDate().toString(), e.getFreedStartTime().toString(), end.toString(), null,
                e.getPreferredLocale(), null, null, null, null, null, null, null, holdKey(e.getId()),
                null, null, "waitlist", null);
    }

    /** Called when a booking was made out of the waitlist (claim or the salon placing them). */
    public void announceBooked(Long businessId) {
        ping(businessId, "BOOKED");
    }

    /**
     * Every minute: an offer nobody claimed in {@value #HOLD_MINUTES} minutes goes to the next
     * waiter (never the same slot to the same person twice), and entries whose last wanted day
     * is behind us expire.
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${booking.waitlist-sweep-ms:60000}", initialDelay = 50000)
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "waitlistSweep", lockAtMostFor = "PT5M", lockAtLeastFor = "PT20S")
    public void sweep() {
        try {
            rollOverExpiredOffers();
            expireOld();
        } catch (Exception ex) {
            log.warn("Waitlist sweep failed: {}", ex.toString());
        }
    }

    @Transactional
    public void rollOverExpiredOffers() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        List<WaitlistEntry> lapsed = repository.findByStatusAndHoldUntilBefore("NOTIFIED", now).stream()
                .filter(e -> e.getFreedStartTime() != null && e.getFreedDate() != null && e.getFreedStaffId() != null)
                .toList();
        for (WaitlistEntry e : lapsed) {
            e.setLastOfferKey(offerKey(e.getFreedStaffId(), e.getFreedDate(), e.getFreedStartTime()));
            e.setStatus("WAITING");
            e.setHoldUntil(null);
            repository.save(e);
            releaseHolds("id = ?", e.getId());
            ping(e.getBusinessId(), "EXPIRED");
            if (slotStillFree(e)) {
                offerFreedSlot(e.getBusinessId(), e.getServiceId(), e.getFreedDate(), e.getFreedStaffId(), e.getFreedStartTime());
            }
        }
    }

    private boolean slotStillFree(WaitlistEntry e) {
        try {
            Integer dur = jdbc.query("SELECT COALESCE(duration, 60) FROM services WHERE id = ?",
                    rs -> rs.next() ? rs.getInt(1) : null, e.getServiceId());
            java.time.LocalTime end = e.getFreedStartTime().plusMinutes(dur == null || dur <= 0 ? 30 : dur);
            Long busy = jdbc.queryForObject("SELECT COUNT(*) FROM appointments WHERE business_id = ? AND staff_id = ? "
                    + "AND appointment_date = ? AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') AND start_time < ? AND end_time > ?",
                    Long.class, e.getBusinessId(), e.getFreedStaffId(), java.sql.Date.valueOf(e.getFreedDate()),
                    java.sql.Time.valueOf(end), java.sql.Time.valueOf(e.getFreedStartTime()));
            return busy == null || busy == 0;
        } catch (Exception ex) {
            return false;   // cannot tell: do not offer a slot that may be gone
        }
    }

    @Transactional
    public void expireOld() {
        List<Long> ids = jdbc.queryForList("SELECT id FROM waitlist_entries WHERE status IN ('WAITING','NOTIFIED') "
                + "AND COALESCE(preferred_end_date, preferred_date) < CURRENT_DATE", Long.class);
        for (Long id : ids) {
            releaseHolds("id = ?", id);
            jdbc.update("UPDATE waitlist_entries SET status = 'EXPIRED', hold_until = NULL, updated_at = now() WHERE id = ?", id);
        }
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
