package com.booksy.booking.service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.AvailableMaster;
import com.booksy.booking.dto.DailySlots;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;

/**
 * UX-2: short-lived slot holds. A hold keeps a time out of everybody else's availability
 * (and out of their bookings) for {@link #HOLD_MINUTES} minutes while its owner confirms
 * or signs in. The owner is a random {@code holderKey} the browser keeps in
 * sessionStorage; one live hold per key, a new one replaces the old.
 */
@Service
@Slf4j
public class SlotHoldService {

    public static final int HOLD_MINUTES = 5;
    public static final String BLOCKED_MESSAGE =
            "This time is being booked by someone else — try another time";

    /** A stored hold, as read back from slot_holds. */
    public record HoldRow(UUID id, long businessId, Long staffId, String serviceIds, LocalDate date,
                          LocalTime start, LocalTime end, String holderKey, Instant expiresAt) {
        public boolean liveAt(Instant now) {
            return expiresAt != null && expiresAt.isAfter(now);
        }

        public long firstServiceId() {
            try {
                return Long.parseLong(serviceIds.split(",")[0].trim());
            } catch (Exception e) {
                return 0L;
            }
        }
    }

    public record HoldResult(UUID holdId, Instant expiresAt) {}

    private final JdbcTemplate jdbc;
    private final AvailabilityCalculationService availability;
    private final ServiceCatalogApi catalog;
    private final Clock clock;
    // FG-W3-01: plans the segments of a package so every one of them can be held.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PackagePlanner packagePlanner;
    // A multi-service basket: every part is held with the master the planner picked.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BasketSearchService basketSearch;

    @org.springframework.beans.factory.annotation.Autowired
    public SlotHoldService(JdbcTemplate jdbc, AvailabilityCalculationService availability,
                           ServiceCatalogApi catalog) {
        this(jdbc, availability, catalog, Clock.systemUTC());
    }

    SlotHoldService(JdbcTemplate jdbc, AvailabilityCalculationService availability,
                    ServiceCatalogApi catalog, Clock clock) {
        this.jdbc = jdbc;
        this.availability = availability;
        this.catalog = catalog;
        this.clock = clock;
    }

    /** All holds for a salon on a date, live or not — callers filter with {@link HoldRow#liveAt}. */
    static List<HoldRow> holdsOn(JdbcTemplate jdbc, long businessId, LocalDate date) {
        return jdbc.query(
                "SELECT id, business_id, staff_id, service_ids, appointment_date, start_time, end_time, "
                        + "holder_key, expires_at FROM slot_holds WHERE business_id = ? AND appointment_date = ?",
                (rs, i) -> new HoldRow(
                        (UUID) rs.getObject("id"),
                        rs.getLong("business_id"),
                        (Long) rs.getObject("staff_id"),
                        rs.getString("service_ids"),
                        rs.getDate("appointment_date").toLocalDate(),
                        rs.getTime("start_time").toLocalTime(),
                        rs.getTime("end_time").toLocalTime(),
                        rs.getString("holder_key"),
                        rs.getTimestamp("expires_at").toInstant()),
                businessId, java.sql.Date.valueOf(date));
    }

    /** As below, for an ordinary client: the salon's minimum notice applies. */
    public HoldResult hold(int studioId, List<Long> serviceIds, Integer extraMinutes, Integer staffId,
                           LocalDate date, LocalTime start, String holderKey) {
        return hold(studioId, serviceIds, extraMinutes, staffId, date, start, holderKey, false);
    }

    /**
     * Hold {@code start} on {@code date}. {@code serviceIds} are the services of the visit
     * (first one drives the slot step); {@code extraMinutes} is the combined length of the
     * rest when only that is known. Without a staff member one who is free then is picked
     * and stored, so the hold really takes somebody out of the pool. {@code skipNotice} is
     * the VIP exemption (FG-W4-03) from the salon's minimum notice.
     */
    @Transactional
    public HoldResult hold(int studioId, List<Long> serviceIds, Integer extraMinutes, Integer staffId,
                           LocalDate date, LocalTime start, String holderKey, boolean skipNotice) {
        requireHolderKey(holderKey);
        if (serviceIds == null || serviceIds.isEmpty() || serviceIds.get(0) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "serviceId is required");
        }
        int first = serviceIds.get(0).intValue();
        int extra = extraMinutes != null ? Math.max(0, Math.min(extraMinutes, 720))
                : extraMinutesOf(serviceIds, staffId);

        // One writer per salon at a time, so two customers cannot both pass the check below.
        jdbc.query("SELECT pg_advisory_xact_lock(?)",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> { }, (long) studioId);

        // Replace: drop this holder's previous hold first, so it does not block itself.
        jdbc.update("DELETE FROM slot_holds WHERE holder_key = ?", holderKey);

        String hhmm = String.format("%02d:%02d", start.getHour(), start.getMinute());
        Integer chosenStaff = null;
        DailySlots chosenSlots = null;
        if (staffId != null && staffId > 0) {
            DailySlots s = availability.calculateDailySlots(studioId, first, date, staffId, extra, holderKey, skipNotice);
            if (s.getAvailableSlots().contains(hhmm)) {
                chosenStaff = staffId;
                chosenSlots = s;
            }
        } else {
            for (AvailableMaster m : availability.staffForService(studioId, first)) {
                DailySlots s = availability.calculateDailySlots(studioId, first, date, m.getId(), extra, holderKey, skipNotice);
                if (s.getAvailableSlots().contains(hhmm)) {
                    chosenStaff = m.getId();
                    chosenSlots = s;
                    break;
                }
            }
        }
        if (chosenStaff == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, BLOCKED_MESSAGE);
        }

        UUID id = UUID.randomUUID();
        Instant expires = clock.instant().plusSeconds(HOLD_MINUTES * 60L);
        LocalTime end = start.plusMinutes(Math.max(1, chosenSlots.getDurationMinutes()));
        jdbc.update("INSERT INTO slot_holds (id, business_id, staff_id, service_ids, appointment_date, "
                        + "start_time, end_time, holder_key, expires_at) VALUES (?,?,?,?,?,?,?,?,?)",
                id, studioId, chosenStaff.longValue(),
                serviceIds.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse(""),
                java.sql.Date.valueOf(date), java.sql.Time.valueOf(start), java.sql.Time.valueOf(end),
                holderKey, Timestamp.from(expires));
        return new HoldResult(id, expires);
    }

    /**
     * FG-W3-01: hold EVERY segment of a package (each step, for each person, with the specialist the
     * planner picked) for the same five minutes, under one holder key. One live hold set per key: a new
     * one replaces the old. The returned id stands for the whole set; releasing or consuming it frees all
     * of the holder's rows.
     */
    @Transactional
    public HoldResult holdPackage(long studioId, long packageServiceId, int party, LocalDate date, LocalTime start,
                                  String holderKey, boolean skipNotice) {
        requireHolderKey(holderKey);
        if (packagePlanner == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not a package");
        PackagePlanner.Def def = packagePlanner.load(studioId, packageServiceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not a package"));
        jdbc.query("SELECT pg_advisory_xact_lock(?)",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> { }, studioId);
        jdbc.update("DELETE FROM slot_holds WHERE holder_key = ?", holderKey);   // so it does not block itself
        PackagePlanner.Plan plan = packagePlanner.plan(def, date, start, party, holderKey, skipNotice)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, BLOCKED_MESSAGE));
        Instant expires = clock.instant().plusSeconds(HOLD_MINUTES * 60L);
        UUID first = null;
        for (PackagePlanner.Segment sg : plan.segments()) {
            UUID id = UUID.randomUUID();
            if (first == null) first = id;
            jdbc.update("INSERT INTO slot_holds (id, business_id, staff_id, service_ids, appointment_date, "
                            + "start_time, end_time, holder_key, expires_at) VALUES (?,?,?,?,?,?,?,?,?)",
                    id, studioId, sg.staffId(), String.valueOf(sg.serviceId()),
                    java.sql.Date.valueOf(date), java.sql.Time.valueOf(sg.start()), java.sql.Time.valueOf(sg.end()),
                    holderKey, Timestamp.from(expires));
        }
        return new HoldResult(first, expires);
    }

    /**
     * Hold every part of a multi-service basket (the planner's masters, back to back) for the same five
     * minutes under one holder key; a new set replaces the old. The returned plan says who was held.
     */
    @Transactional
    public Object[] holdBasket(long studioId, List<BasketPlanner.Item> items, LocalDate date, LocalTime start,
                               String holderKey, boolean skipNotice) {
        requireHolderKey(holderKey);
        if (basketSearch == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No basket search");
        jdbc.query("SELECT pg_advisory_xact_lock(?)",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> { }, studioId);
        jdbc.update("DELETE FROM slot_holds WHERE holder_key = ?", holderKey);
        BasketPlanner.Ctx ctx = basketSearch.ctx(studioId, date, holderKey, skipNotice, java.util.Set.of());
        // B-05: a combo is held as its steps (the same chain the slot list showed).
        ComboExpander.Expanded ex = basketSearch.expand(studioId, items);
        if (!ex.problems().isEmpty()) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, BLOCKED_MESSAGE);
        BasketPlanner.Plan plan = basketSearch.planner().plan(ctx, ex.items(), start, BasketSearchService.groupsOf(ex), true)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, BLOCKED_MESSAGE));
        Instant expires = clock.instant().plusSeconds(HOLD_MINUTES * 60L);
        UUID first = null;
        for (BasketPlanner.Segment sg : plan.segments()) {
            UUID id = UUID.randomUUID();
            if (first == null) first = id;
            jdbc.update("INSERT INTO slot_holds (id, business_id, staff_id, service_ids, appointment_date, "
                            + "start_time, end_time, holder_key, expires_at) VALUES (?,?,?,?,?,?,?,?,?)",
                    id, studioId, sg.staffId(), String.valueOf(sg.serviceId()),
                    java.sql.Date.valueOf(date), java.sql.Time.valueOf(sg.start()), java.sql.Time.valueOf(sg.end()),
                    holderKey, Timestamp.from(expires));
        }
        return new Object[] {new HoldResult(first, expires), plan};
    }

    /** Release a hold; only its owner can. Idempotent. A package hold is a set: it goes together. */
    @Transactional
    public void release(UUID holdId, String holderKey) {
        requireHolderKey(holderKey);
        dropHolderSet(holdId, holderKey);
        jdbc.update("DELETE FROM slot_holds WHERE id = ? AND holder_key = ?", holdId, holderKey);
    }

    /** A booking made from this hold uses it up. */
    public void consume(String holdId, String holderKey) {
        if (holdId == null || holdId.isBlank() || holderKey == null || holderKey.isBlank()) return;
        try {
            UUID id = UUID.fromString(holdId.trim());
            dropHolderSet(id, holderKey);
            jdbc.update("DELETE FROM slot_holds WHERE id = ? AND holder_key = ?", id, holderKey);
        } catch (IllegalArgumentException e) {
            // A malformed id never matched anything.
        }
    }

    /** The package booking took its times: everything this holder still holds is used up. */
    public void consumeAll(String holderKey) {
        if (holderKey == null || holderKey.isBlank()) return;
        jdbc.update("DELETE FROM slot_holds WHERE holder_key = ?", holderKey);
    }

    /**
     * Deletes the OTHER rows of the holder's set when the named hold is theirs (the other segments of a
     * package hold; a single-service hold has none). A foreign id deletes nothing. Run before the named
     * row itself is deleted.
     */
    private void dropHolderSet(UUID holdId, String holderKey) {
        jdbc.update("DELETE FROM slot_holds WHERE holder_key = ? AND EXISTS "
                + "(SELECT 1 FROM slot_holds h WHERE h.id = ? AND h.holder_key = ?)", holderKey, holdId, holderKey);
    }

    /**
     * 409 when someone else holds part of this window for this staff member. The holder's
     * own hold never blocks it.
     */
    public void assertNotHeldByOther(long businessId, long staffId, LocalDate date, LocalTime start,
                                     LocalTime end, String holderKey) {
        if (date == null || start == null || end == null || staffId <= 0) return;
        Instant now = clock.instant();
        for (HoldRow h : holdsOn(jdbc, businessId, date)) {
            if (!h.liveAt(now)) continue;
            if (h.staffId() == null || h.staffId() != staffId) continue;
            if (holderKey != null && holderKey.equals(h.holderKey())) continue;
            if (h.start().isBefore(end) && start.isBefore(h.end())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, BLOCKED_MESSAGE);
            }
        }
    }

    /**
     * A waiting client the salon told "a slot opened" has that slot held under "waitlist:&lt;entry&gt;"
     * (WaitlistService). Everyone else sees it as busy; this lets the held client through: when the
     * signed-in customer owns a live waitlist hold at this salon, their requests use that key so the
     * hold shows as free to them and does not block their own booking.
     */
    public String holderKeyFor(long businessId, String email, String requested) {
        if (email == null || email.isBlank()) return requested;
        try {
            List<String> keys = jdbc.queryForList(
                    "SELECT h.holder_key FROM slot_holds h JOIN waitlist_entries w ON h.holder_key = 'waitlist:' || w.id "
                            + "WHERE h.business_id = ? AND LOWER(w.client_email) = LOWER(?) AND h.expires_at > ? "
                            + "ORDER BY h.expires_at DESC LIMIT 1",
                    String.class, businessId, email, Timestamp.from(clock.instant()));
            return keys.isEmpty() ? requested : keys.get(0);
        } catch (Exception e) {
            return requested;
        }
    }

    /** Expired holds are already ignored everywhere; this just keeps the table small. */
    @Scheduled(fixedDelayString = "${booking.slot-hold-sweep-ms:60000}", initialDelay = 45000)
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "slotHoldSweep", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    public void sweepExpired() {
        try {
            int n = jdbc.update("DELETE FROM slot_holds WHERE expires_at < ?",
                    Timestamp.from(clock.instant().minusSeconds(60)));
            if (n > 0) log.debug("Swept {} expired slot holds", n);
        } catch (Exception e) {
            log.warn("Slot hold sweep failed: {}", e.toString());
        }
    }

    /** FG-W2-02: with a chosen staff member, later services take that member's own duration. */
    private int extraMinutesOf(List<Long> serviceIds, Integer staffId) {
        java.util.Map<Long, Integer> own = new java.util.HashMap<>();
        if (staffId != null && staffId > 0) {
            for (Long sid : serviceIds.subList(1, serviceIds.size())) {
                if (sid == null) continue;
                for (var o : catalog.staffOverrides(sid)) {
                    if (o.staffId() == staffId && o.durationMinutes() != null && o.durationMinutes() > 0) {
                        own.put(sid, o.durationMinutes());
                    }
                }
            }
        }
        int extra = 0;
        List<Long> rest = new ArrayList<>(serviceIds.subList(1, serviceIds.size()));
        for (Long sid : rest) {
            if (sid == null) continue;
            extra += own.containsKey(sid) ? own.get(sid)
                    : catalog.findService(sid).map(ServiceInfo::durationMinutes).orElse(0);
        }
        return extra;
    }

    private static void requireHolderKey(String holderKey) {
        if (holderKey == null || holderKey.isBlank() || holderKey.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "holderKey is required");
        }
    }
}
