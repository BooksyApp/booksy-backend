package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.CartBookingCreateRequest;
import com.booksy.booking.dto.CartBookingItemRequest;
import com.booksy.booking.dto.CustomerBookingCreateRequest;
import com.booksy.booking.dto.CustomerBookingRescheduleRequest;
import com.booksy.booking.dto.DailySlots;
import com.booksy.booking.dto.RecurringBookingCreateRequest;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.business.api.BusinessPolicyApi;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.util.TimeParsing;

/**
 * #72: the logic behind {@link com.booksy.booking.controller.CustomerBookingController}
 * (the customer mobile app's /api/customer/bookings endpoints). The controller only
 * checks the JWT and maps to {@code ResponseEntity}; everything else — auto-assign,
 * conflict checks, the #189 reschedule delta, past-time rejection, the #187 state
 * transitions, the broadcast + notify side-effects — lives here.
 *
 * Time handling: appointments store naive salon wall-clock (LocalDate/LocalTime).
 * The container runs TZ=Europe/Warsaw so now() matches the salon, and both create +
 * reschedule reject past times server-side.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CustomerBookingService {

    /** FG-W2-02: the staff price, then the running offer (if any) on top of it. */
    private static void applyStaffPrice(Appointment appt, BigDecimal staffPrice, BigDecimal discountPercent) {
        if (discountPercent == null) {
            appt.setPrice(staffPrice);
            appt.setListPrice(null);
            return;
        }
        BigDecimal payable = staffPrice.multiply(new BigDecimal(100).subtract(discountPercent))
                .divide(new BigDecimal(100), 0, java.math.RoundingMode.HALF_UP);
        appt.setPrice(payable);
        appt.setListPrice(staffPrice.compareTo(payable) > 0 ? staffPrice : null);
    }

    /**
     * FG-W4-06: adds the salon's peak surcharge for the appointment's slot to the service price already
     * on it. Add-ons and the travel fee are added after this, at their own price.
     */
    private void applyPeakSurcharge(Appointment appt) {
        applyPeakSurcharge(appt, null);
    }

    /** FG-W3-01: a package segment takes the PACKAGE's peak rule at the package's start, not its own step's. */
    private void applyPeakSurcharge(Appointment appt, PackageSeg seg) {
        if (appt.getPrice() == null || appt.getAppointmentDate() == null || appt.getStartTime() == null) return;
        BigDecimal pct = seg == null
                ? PeakPricing.percentAt(jdbcTemplate, appt.getBusinessId(), appt.getServiceId(),
                        LocalDateTime.of(appt.getAppointmentDate(), appt.getStartTime()))
                : PeakPricing.percentAt(jdbcTemplate, appt.getBusinessId(), seg.packageServiceId(), seg.packageStart());
        if (pct == null) return;
        appt.setPrice(PeakPricing.surcharge(appt.getPrice(), pct));
        if (appt.getListPrice() != null && appt.getListPrice().compareTo(appt.getPrice()) <= 0) {
            appt.setListPrice(null);
        }
    }

    /**
     * FG-W4-06: the price quoted to a customer for a service at a slot, before add-ons and the travel
     * fee. Same order as createOccurrence: the service price, the slot offer when it is lower, the staff
     * member's own price (with the running discount) when one is set, then the peak surcharge.
     * Null when the service does not belong to this business.
     */
    public BigDecimal quotedServicePrice(long businessId, long serviceId, long staffId, LocalDateTime slot) {
        Map<String, Object> svc;
        try {
            svc = jdbcTemplate.queryForMap(
                    "SELECT " + com.booksy.platform.pricing.ServicePricing.PAYABLE_PRICE_UNALIASED
                            + " AS price, price AS list_price, "
                            + "CASE WHEN discount_percent IS NOT NULL "
                            + "AND (discount_starts_on IS NULL OR discount_starts_on <= CURRENT_DATE) "
                            + "AND (discount_ends_on IS NULL OR discount_ends_on >= CURRENT_DATE) "
                            + "THEN discount_percent END AS active_discount "
                            + "FROM services WHERE id = ? AND business_id = ?",
                    serviceId, businessId);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
        if (!(svc.get("price") instanceof BigDecimal servicePrice)) return null;
        BigDecimal price = servicePrice;
        BigDecimal listed = svc.get("list_price") instanceof BigDecimal l ? l : null;
        BigDecimal discount = svc.get("active_discount") instanceof BigDecimal ad && ad.signum() > 0 ? ad : null;
        if (listed != null) {
            BigDecimal slotPercent = SlotDiscounts.bestPercent(jdbcTemplate, businessId, slot,
                    LocalDateTime.now(SalonClock.zoneOf(jdbcTemplate, businessId)));
            if (slotPercent != null) {
                BigDecimal offer = listed.multiply(BigDecimal.valueOf(100).subtract(slotPercent))
                        .divide(BigDecimal.valueOf(100), 0, java.math.RoundingMode.HALF_UP);
                if (offer.compareTo(price) < 0) price = offer;
            }
        }
        if (staffId > 0) {
            Map<String, Object> own = staffOverrideRow(serviceId, staffId);
            if (own != null && own.get("price") instanceof BigDecimal p) {
                price = discount == null ? p : p.multiply(BigDecimal.valueOf(100).subtract(discount))
                        .divide(BigDecimal.valueOf(100), 0, java.math.RoundingMode.HALF_UP);
            }
        }
        BigDecimal pct = PeakPricing.percentAt(jdbcTemplate, businessId, serviceId, slot);
        return pct == null ? price : PeakPricing.surcharge(price, pct);
    }

    /**
     * FG-W4-06: the slots response with the peak information the customer needs before choosing a time:
     * the service's highest peak percent, and each slot's final price. Built only when the service has
     * peak rules, so other salons' responses are unchanged.
     */
    public DailySlots withPeakPricing(long businessId, long serviceId, LocalDate day, Integer staffId,
                                      DailySlots slots) {
        if (slots == null || slots.getAvailableSlots() == null) return slots;
        BigDecimal max = PeakPricing.maxPercent(jdbcTemplate, businessId, serviceId);
        if (max == null) return slots;
        Map<String, BigDecimal> prices = new java.util.LinkedHashMap<>();
        for (String hhmm : slots.getAvailableSlots()) {
            BigDecimal p = quotedServicePrice(businessId, serviceId, staffId == null ? 0 : staffId,
                    LocalDateTime.of(day, LocalTime.parse(hhmm)));
            if (p != null) prices.put(hhmm, p);
        }
        return new DailySlots(slots.getServiceId(), slots.getDate(), slots.getDurationMinutes(),
                slots.getAvailableSlots(), slots.getSeatsLeft(), max, prices,
                slots.getSlotIntervalMinutes(), slots.getNextAvailableDate());
    }

    /** FG-W2-02: the staff member's own price / duration for a service, or null if neither is set. */
    private Map<String, Object> staffOverrideRow(long serviceId, long staffId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT price, duration_minutes FROM service_staff_assignments "
                        + "WHERE service_id = ? AND staff_id = ? AND (price IS NOT NULL OR duration_minutes IS NOT NULL) "
                        + "LIMIT 1",
                serviceId, staffId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private final AppointmentRepository appointmentRepository;
    private final JdbcTemplate jdbcTemplate;
    private final SimpMessagingTemplate messagingTemplate;

    /** UUID phase 2 live-calendar push (public-id topics); null only in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AppointmentTopics appointmentTopics;
    private final BookingNotificationApi bookingNotifications;
    /** FG-W4-02: the consent-form link for the confirmation email (optional in tests). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ConsentFormService consentForms;
    private final BusinessPolicyApi businessPolicyApi;   // #308
    private final WaitlistService waitlistService;   // #279
    private final PaymentService paymentService;   // #302
    private final SavedCardService savedCards;   // #109
    private final com.booksy.growth.api.PlatformReferralApi platformReferrals;
    private final com.booksy.platform.web.RedirectUrlValidator redirectUrlValidator;   // #302
    private final ClientService clientService;   // customer-app: link the booking to a client
    private final com.booksy.growth.api.PromoApi promoApi;   // customer-app: promo code at booking
    private final com.booksy.growth.api.StoredValueApi storedValue;   // gift card / wallet paid at booking
    private final AvailabilityCalculationService availability;   // the same slots the apps are shown
    private final com.booksy.growth.api.LoyaltyApi loyaltyApi;   // UX-26: points spent at booking
    private final SlotHoldService slotHolds;   // UX-2: five-minute holds taken while a customer confirms
    private final com.booksy.growth.api.BookingEligibilityApi bookingEligibility;   // FG-W2-06: salon block
    /** ADS-01: credits a booking to the promotion its customer last clicked (optional in tests). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.growth.api.PromotionApi promotionApi;
    private final com.booksy.platform.audit.AuditLogService audit;   // booking history: record each new booking
    private final CancellationFeeService cancellationFees;   // FG-W6-02: deposit retained / fee charged
    private final PackagePlanner packagePlanner;   // FG-W3-01: availability and staffing of package services
    private final StaffAssignmentService staffAssignment;   // who gets a "no preference" booking
    private final BasketSearchService basketSearch;   // one combined search / plan for a multi-service basket
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.support.TransactionTemplate tx;   // null in unit tests: run directly

    private <T> T inTx(java.util.function.Supplier<T> work) {
        return tx == null ? work.get() : tx.execute(status -> work.get());
    }
   // one combined search / plan for a multi-service basket

    /** Masters an automatic assignment must skip because they lost a race for the slot (this thread only). */
    private static final ThreadLocal<java.util.Set<Long>> AUTO_EXCLUDED = ThreadLocal.withInitial(java.util.HashSet::new);
    private static final ThreadLocal<Long> LAST_AUTO = new ThreadLocal<>();

    /**
     * createOccurrence() results carry the booking's public UUID as "id" plus its numeric key
     * under this transient name, which the group-deposit and rollback paths need. It is
     * removed (publicResult) before anything is returned to a client.
     */
    private static final String INTERNAL_ID = "__internalId";

    private static long internalIdOf(Map<String, Object> occurrence) {
        return ((Number) occurrence.get(INTERNAL_ID)).longValue();
    }

    private static Map<String, Object> publicResult(Map<String, Object> occurrence) {
        occurrence.remove(INTERNAL_ID);
        return occurrence;
    }

    /** Rows for a set of ids, keyed by id. Empty in, empty out — an IN () is a syntax error. */
    private Map<Long, Map<String, Object>> lookupById(List<Long> ids, String sqlTemplate) {
        if (ids.isEmpty()) return Map.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        Map<Long, Map<String, Object>> byId = new HashMap<>();
        try {
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    String.format(sqlTemplate, placeholders), ids.toArray())) {
                byId.put(((Number) row.get("id")).longValue(), row);
            }
        } catch (Exception e) {
            // Decoration, not data. A booking list that loads without the salon's name is
            // worth far more than one that fails entirely.
            log.warn("Booking list lookup failed: {}", e.toString());
        }
        return byId;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper ANSWERS_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * The service's questions against what the customer sent: every required question needs
     * an answer. Returns the answers as the JSON stored on the appointment (question text
     * snapshotted, so editing the question later does not rewrite history), or null.
     */
    static String checkedAnswers(String questionsJson, List<com.booksy.booking.dto.BookingAnswer> given) {
        if (questionsJson == null || questionsJson.isBlank()) return null;
        List<Map<String, Object>> questions;
        try {
            questions = ANSWERS_JSON.readValue(questionsJson,
                    new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return null;   // an unreadable question list must not stop anyone booking
        }
        List<Map<String, String>> out = new ArrayList<>();
        for (Map<String, Object> q : questions) {
            String text = String.valueOf(q.get("text")).trim();
            String answer = given == null ? "" : given.stream()
                    .filter(a -> a != null && a.question() != null && a.question().trim().equalsIgnoreCase(text))
                    .map(a -> a.answer() == null ? "" : a.answer().trim())
                    .findFirst().orElse("");
            if (answer.isEmpty() && Boolean.TRUE.equals(q.get("required"))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please answer: " + text);
            }
            if (!answer.isEmpty()) out.add(Map.of("question", text, "answer", answer));
        }
        try {
            return out.isEmpty() ? null : ANSWERS_JSON.writeValueAsString(out);
        } catch (Exception e) {
            return null;
        }
    }

    /** All bookings for the authenticated customer (identified by JWT subject = email). */
    public List<Map<String, Object>> listForCustomer(String email) {
        log.info("GET /api/customer/bookings for {}", com.booksy.platform.LogMask.email(email));

        List<Appointment> appts =
                appointmentRepository.findByClientEmailOrderByAppointmentDateDescStartTimeDesc(email);

        // The list carried ids and nothing a person recognises: no salon name, no address,
        // no staff member, no photo. The app filled the gaps with "Salon #10" and the same
        // stock image on every card, so a customer's own history told them almost nothing
        // about where they had been or who they saw. Two lookups keyed by the ids already
        // in hand, rather than a join per row.
        Map<Long, Map<String, Object>> businesses = lookupById(appts.stream()
                .map(Appointment::getBusinessId).filter(id -> id > 0).distinct().toList(),
                "SELECT id, name, address, cover_image_url, phone, latitude, longitude, currency, google_review_url "
                + "FROM businesses WHERE id IN (%s)");
        // staffId is 0 for "no preference", which is a real answer and not a staff row.
        Map<Long, Map<String, Object>> staff = lookupById(appts.stream()
                .map(Appointment::getStaffId).filter(id -> id > 0).distinct().toList(),
                "SELECT id, name, position, avatar_url FROM staff WHERE id IN (%s)");
        // Whether this visit has been reviewed, and with what. The app could only find out
        // by asking per booking, so the history list had no way to show at a glance which
        // visits the customer had already rated.
        Map<Long, Map<String, Object>> reviews = lookupById(
                appts.stream().map(Appointment::getId).filter(java.util.Objects::nonNull).distinct().toList(),
                "SELECT appointment_id AS id, rating, comment FROM reviews WHERE appointment_id IN (%s)");

        // What the salon said to the customer about each service, and how it is delivered.
        Map<Long, Map<String, Object>> serviceInfo = lookupById(
                appts.stream().map(Appointment::getServiceId).filter(id -> id > 0).distinct().toList(),
                "SELECT id, message_to_client, mobile_service, virtual_appointment, price_type, price_max FROM services WHERE id IN (%s)");

        // FG-W4-02: the open consent forms of this customer's own visits (the owner's list only).
        Map<Long, List<String>> formLinks = consentForms == null ? Map.of()
                : consentForms.openFormLinks(appts.stream().map(Appointment::getId).filter(java.util.Objects::nonNull).toList());

        Map<java.util.UUID, List<Appointment>> byVisit = new HashMap<>();
        for (Appointment a : appts) if (a.getVisitId() != null) byVisit.computeIfAbsent(a.getVisitId(), k -> new ArrayList<>()).add(a);
        Map<Long, Integer> visitIndex = new HashMap<>();
        for (List<Appointment> rows : byVisit.values()) {
            rows.sort(java.util.Comparator.comparing(Appointment::getStartTime, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                    .thenComparing(Appointment::getId, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
            for (int i = 0; i < rows.size(); i++) visitIndex.put(rows.get(i).getId(), i);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Appointment a : appts) {
            Map<String, Object> row = new HashMap<>();
            row.put("formUrls", formLinks.getOrDefault(a.getId(), List.of()));
            row.put("id", a.getPublicId());
            row.put("businessId", a.getBusinessId());
            row.put("serviceId", a.getServiceId());
            row.put("staffId", a.getStaffId());
            row.put("staffName", staffNameOf(a.getStaffId()));
            row.put("staffAutoAssigned", a.isStaffAutoAssigned());
            row.put("serviceName", a.getServiceName() != null ? a.getServiceName() : "");
            row.put("appointmentDate", a.getAppointmentDate() != null ? a.getAppointmentDate().toString() : "");
            row.put("startTime", a.getStartTime() != null ? a.getStartTime().toString() : "");
            row.put("endTime", a.getEndTime() != null ? a.getEndTime().toString() : "");
            row.put("status", a.getStatus());
            row.put("price", a.getPrice() != null ? a.getPrice() : 0);
            // #302: surface the deposit/payment state so the customer app can show "deposit
            // due — pay now" (and the enforcement-cancel explanation) without another round-trip.
            row.put("depositAmount", a.getDepositAmount() != null ? a.getDepositAmount() : BigDecimal.ZERO);
            row.put("prepaidAmount", a.getPrepaidAmount());
            row.put("depositPaid", a.isDepositPaid());
            row.put("paymentStatus", a.getPaymentStatus() != null ? a.getPaymentStatus() : "PENDING");
            row.put("clientName", a.getClientName() != null ? a.getClientName() : "");
            row.put("clientEmail", a.getClientEmail() != null ? a.getClientEmail() : email);
            // #278/#281: the create response carries these, the list did not — so the app
            // could book a series or a multi-service visit and then had no way to know a
            // booking belonged to one, which is exactly what "cancel the whole series"
            // needs. Null for an ordinary single booking.
            row.put("seriesId", a.getSeriesId() != null ? a.getSeriesId().toString() : null);
            row.put("visitId", a.getVisitId() != null ? a.getVisitId().toString() : null);
            // M-11: the booking's place inside its visit (0-based, by start then id), so a client that groups the
            // rows into one card lists the services in the order they run, however the list itself is sorted.
            row.put("visitIndex", a.getVisitId() == null ? null : visitIndex.get(a.getId()));
            row.put("packageId", a.getPackageServiceId());   // B-05: set on the steps of a combo, null otherwise
            // Who cancelled, and what they said: a salon's reason is for the customer to read.
            row.put("cancelledBy", a.getCancelledBy());
            row.put("cancellationNote", a.getCancellationNote());
            // M-10: the same text under the name the apps look for (additive; cancellationNote stays).
            row.put("cancellationReason", a.getCancellationNote());
            row.put("lateMinutes", a.getLateMinutes());
            Map<String, Object> svcInfo = serviceInfo.get(a.getServiceId());
            row.put("messageToClient", svcInfo == null ? null : svcInfo.get("message_to_client"));
            row.put("mobileService", svcInfo != null && Boolean.TRUE.equals(svcInfo.get("mobile_service")));
            row.put("virtualAppointment", svcInfo != null && Boolean.TRUE.equals(svcInfo.get("virtual_appointment")));
            row.put("answers", a.getAnswers());

            Map<String, Object> biz = businesses.get(a.getBusinessId());
            row.put("businessName", biz == null ? null : biz.get("name"));
            row.put("businessAddress", biz == null ? null : biz.get("address"));
            row.put("businessPhone", biz == null ? null : biz.get("phone"));
            // The salon's currency: a customer's bookings can span salons in different countries.
            row.put("currency", biz == null ? null : biz.get("currency"));
            // FG-W4-13: the salon's Google review link, shown after a 4 or 5 star review.
            row.put("googleReviewUrl", biz == null ? null : biz.get("google_review_url"));
            row.put("coverImageUrl", biz == null ? null : biz.get("cover_image_url"));
            // Where the salon actually is. Without these the app pinned every booking to a
            // fixed point in Krakow and sent directions there — to a place the customer
            // has no reason to go.
            row.put("latitude", biz == null ? null : biz.get("latitude"));
            row.put("longitude", biz == null ? null : biz.get("longitude"));

            Map<String, Object> member = staff.get(a.getStaffId());
            // Null when the customer booked with no preference — which is a real answer,
            // not a missing one, and the app says so rather than inventing a name.
            row.put("staffName", member == null ? null : member.get("name"));
            row.put("staffPosition", member == null ? null : member.get("position"));
            row.put("staffAvatarUrl", member == null ? null : member.get("avatar_url"));

            row.put("promoCode", a.getPromoCode());
            row.put("notes", a.getNotes());
            row.put("paymentPreference", a.getPaymentPreference());
            java.math.BigDecimal promoDiscount = promoDiscountFor(a);
            row.put("promoDiscount", promoDiscount);
            java.math.BigDecimal pointsOff = pointsDiscountFor(a);
            row.put("pointsUsed", pointsOff.signum() > 0 ? pointsUsedOf(a) : 0L);
            row.put("pointsDiscount", pointsOff);
            row.put("priceAfterDiscount", a.getPrice() == null
                    ? null : a.getPrice().subtract(promoDiscount).subtract(pointsOff).max(java.math.BigDecimal.ZERO));
            // #114: what the service cost before the salon's offer, stored at booking time
            // and null when there was no offer. Without it the app can show a total but not
            // the saving, and a discount nobody can see is one the customer assumes was
            // never applied.
            row.put("listPrice", a.getListPrice());
            // FROM / RANGE: the price above is the minimum until the salon rings up the final one;
            // once paid it is what was charged (FIXED). The app says "from 30" / "30-50" meanwhile.
            boolean paid = "PAID".equalsIgnoreCase(a.getPaymentStatus());
            Object svcType = svcInfo == null ? null : svcInfo.get("price_type");
            String priceType = paid || svcType == null ? "FIXED" : svcType.toString();
            row.put("priceType", priceType);
            row.put("priceMax", "RANGE".equals(priceType) ? svcInfo.get("price_max") : null);

            Map<String, Object> review = reviews.get(a.getId());
            row.put("reviewRating", review == null ? null : review.get("rating"));
            row.put("reviewComment", review == null ? null : review.get("comment"));
            result.add(row);
        }
        return result;
    }

    /** Create a booking for the authenticated customer; clientEmail comes from the JWT. */
    public Map<String, Object> create(String email, CustomerBookingCreateRequest req) {
        Map<String, Object> result = publicResult(createOccurrence(email, req, null, null));
        slotHolds.consume(req.holdId(), req.holderKey());
        return result;
    }

    private static final int RECURRING_OCCURRENCE_COUNT = 12; // #278: fixed per-series count (v1 scope)

    /**
     * #278: book the first occurrence plus 11 more, stepping by 7 (WEEKLY) or 14
     * (BIWEEKLY) days, all sharing one series_id. Product decision: skip-and-continue
     * — an occurrence whose slot is unavailable is skipped (reported back), it never
     * fails the whole request; the request fails only if EVERY occurrence was skipped.
     */
    public Map<String, Object> createRecurring(String email, RecurringBookingCreateRequest req) {
        int stepDays = "BIWEEKLY".equalsIgnoreCase(req.recurrence()) ? 14 : 7;
        LocalDate firstDate = TimeParsing.parseDate(req.appointmentDate(), "appointmentDate");
        java.util.UUID seriesId = java.util.UUID.randomUUID();

        List<Map<String, Object>> created = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (int i = 0; i < RECURRING_OCCURRENCE_COUNT; i++) {
            LocalDate occurrenceDate = firstDate.plusDays((long) stepDays * i);
            CustomerBookingCreateRequest occurrenceReq = new CustomerBookingCreateRequest(
                    req.businessId(), req.serviceId(), req.staffId(), req.clientName(),
                    occurrenceDate.toString(), req.startTime(), req.endTime(), req.addonIds(), req.locale(),
                    null, null, null, req.notes(), req.paymentPreference(), req.giftCardCode(), null, null, null, null,
                    req.source(), req.clientAddress());
            try {
                created.add(createOccurrence(email, occurrenceReq, seriesId, null));
            } catch (ResponseStatusException e) {
                Map<String, Object> skip = new HashMap<>();
                skip.put("date", occurrenceDate.toString());
                skip.put("reason", e.getReason());
                skipped.add(skip);
                log.info("Recurring booking series {}: skipped {} ({})", seriesId, occurrenceDate, e.getReason());
            }
        }
        if (created.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "No occurrences could be booked for the requested recurrence");
        }

        // #115: one deposit for the series, not one per week.
        List<Long> seriesIds = created.stream()
                .map(CustomerBookingService::internalIdOf)
                .toList();
        String depositCheckoutUrl = collectGroupDeposit(seriesIds, email, null, null);

        Map<String, Object> resp = new HashMap<>();
        resp.put("seriesId", seriesId.toString());
        created.forEach(CustomerBookingService::publicResult);
        resp.put("created", created);
        resp.put("skippedDates", skipped);
        if (depositCheckoutUrl != null) {
            resp.put("depositCheckoutUrl", depositCheckoutUrl);
        }
        return resp;
    }

    /**
     * #278: cancel every not-yet-cancelled, not-yet-happened occurrence of a series
     * belonging to this customer. Past occurrences (already happened) are left alone.
     * Reuses {@link #cancel(String, Long)} per occurrence so the late-cancellation-fee
     * and waitlist-notify side effects are identical to cancelling one by one; one
     * occurrence's failure (e.g. already cancelled) never blocks the rest.
     */
    public Map<String, Object> cancelSeries(String email, java.util.UUID seriesId) {
        List<Appointment> remaining =
                appointmentRepository.findRemainingInSeries(seriesId, email, LocalDate.now());
        if (remaining.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "No cancellable occurrences found for this series");
        }
        List<Long> cancelledIds = new ArrayList<>();
        List<Long> failedIds = new ArrayList<>();
        for (Appointment occurrence : remaining) {
            try {
                cancel(email, occurrence.getId(), "SERIES_CANCELLED", null);
                cancelledIds.add(occurrence.getId());
            } catch (ResponseStatusException e) {
                failedIds.add(occurrence.getId());
                log.warn("Series {} cancel: occurrence {} failed: {}", seriesId, occurrence.getId(), e.getReason());
            }
        }
        Map<String, Object> resp = new HashMap<>();
        resp.put("seriesId", seriesId.toString());
        resp.put("cancelledIds", cancelledIds);
        resp.put("failedIds", failedIds);
        return resp;
    }

    /**
     * #281: book several DIFFERENT services back-to-back in one visit (item 2 starts
     * when item 1's — including its addons' — duration ends, etc), each with its own
     * selectable staff member. Product decision: all-or-nothing — unlike #278's
     * recurring series (independent occurrences), a visit's services are usually
     * causally linked, so if any item can't be scheduled the whole visit is undone
     * rather than silently booking a partial visit.
     *
     * <p>Note: undoing means deleting the appointment rows already created for this
     * visit; it cannot un-send an async confirmation notification that may already be
     * in flight for an earlier item (see {@link #notifyCustomer}) — a rare, harmless
     * edge case (an extra email for a booking that's since been removed), not a
     * correctness issue with the booking data itself.
     */
    public Map<String, Object> createCart(String email, CartBookingCreateRequest req) {
        // The apps show a slot from /basket/slots (per item: master, start, end, back to back or parallel) and send
        // it here. Chaining item 2 from item 1's end below booked something else than that slot whenever the plan
        // ran items in parallel, left a gap or kept a master's cleanup buffer, and it skipped the opening-hours
        // check for every item. Without add-ons (which the planner does not model) the visit is booked by the
        // basket planner, so what was shown is what is booked.
        boolean addons = req.items().stream().anyMatch(i -> i.addonIds() != null && !i.addonIds().isEmpty());
        if (!addons && req.appointmentDate() != null && req.startTime() != null
                && req.items().size() <= BasketPlanner.MAX_ITEMS) {
            Map<String, Object> booked = createBasket(email, new com.booksy.booking.dto.BasketRequests.Book(
                    req.businessId(), req.clientName(), req.appointmentDate(), req.startTime(), req.locale(),
                    req.items(), req.notes(), req.paymentPreference(), req.giftCardCode(), req.holderKey(),
                    req.source(), req.clientAddress()));
            slotHolds.consume(req.holdId(), req.holderKey());
            return booked;
        }
        // B-05: this path books each item as ONE service. A combo must be booked as its steps (basket planner),
        // which does not model add-ons, so a cart with a combo and add-ons is refused rather than booked wrong.
        if (basketSearch.expand(req.businessId(), req.items().stream().map(i -> new BasketPlanner.Item(
                i.serviceId(), i.staffId() == null || i.staffId() <= 0 ? null : i.staffId().longValue())).toList())
                .hasCombo()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A combo cannot be booked together with add-ons. Remove the add-ons and try again.");
        }
        java.util.UUID visitId = java.util.UUID.randomUUID();
        LocalTime nextStart = TimeParsing.parseTime(req.startTime(), "startTime");

        List<Map<String, Object>> createdItems = new ArrayList<>();
        List<Long> createdIds = new ArrayList<>();
        for (int i = 0; i < req.items().size(); i++) {
            CartBookingItemRequest item = req.items().get(i);
            CustomerBookingCreateRequest occurrenceReq = new CustomerBookingCreateRequest(
                    req.businessId(), item.serviceId(), item.staffId(), req.clientName(),
                    req.appointmentDate(), nextStart.toString(), null, item.addonIds(), req.locale(),
                    null, null, null, req.notes(), req.paymentPreference(), req.giftCardCode(),
                    req.holdId(), req.holderKey(), null, item.answers(), req.source(), req.clientAddress());
            Map<String, Object> result;
            try {
                result = createOccurrence(email, occurrenceReq, null, visitId);
            } catch (ResponseStatusException e) {
                for (Long id : createdIds) {
                    appointmentRepository.deleteById(id);
                }
                log.info("Visit {} rolled back: item {} of {} (service {}) failed: {}",
                        visitId, i + 1, req.items().size(), item.serviceId(), e.getReason());
                throw new ResponseStatusException(e.getStatusCode(),
                        "Service " + (i + 1) + " of " + req.items().size() + " could not be scheduled: "
                                + e.getReason());
            }
            createdIds.add(internalIdOf(result));
            createdItems.add(result);
            nextStart = TimeParsing.parseTime((String) result.get("endTime"), "endTime");
        }

        slotHolds.consume(req.holdId(), req.holderKey());

        // #115: one deposit for the visit, not one per service.
        String depositCheckoutUrl = collectGroupDeposit(createdIds, email, null, null);

        Map<String, Object> resp = new HashMap<>();
        if (depositCheckoutUrl != null) {
            resp.put("depositCheckoutUrl", depositCheckoutUrl);
        }
        resp.put("visitId", visitId.toString());
        createdItems.forEach(CustomerBookingService::publicResult);
        resp.put("items", createdItems);
        return resp;
    }

    /**
     * FG-W3-01: book a package (several specialists in one visit, optionally for a party of up to
     * six). The plan is recomputed here with the same calculator the slot list uses; the request
     * only says which package, when and how many. One visit is created with a child appointment
     * per step and person, priced as the sum of the steps, with the PACKAGE's deposit and peak
     * rules. All-or-nothing, like a cart.
     */
    public Map<String, Object> createPackage(String email, com.booksy.booking.dto.PackageBookingCreateRequest req) {
        requireOnlineBookingOpen(req.businessId());
        PackagePlanner.Def def = packagePlanner.load(req.businessId(), req.serviceId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "That service is not a package of this salon"));
        Boolean visible = jdbcTemplate.queryForObject(
                "SELECT COALESCE(is_visible, true) FROM services WHERE id = ?", Boolean.class, req.serviceId());
        if (Boolean.FALSE.equals(visible)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "This service cannot be booked online. Please contact the salon.");
        }
        int party = req.partySize() == null ? 1 : req.partySize();
        LocalDate date = TimeParsing.parseDate(req.appointmentDate(), "appointmentDate");
        LocalTime start = TimeParsing.parseTime(req.startTime(), "startTime");
        boolean vip = clientService.isVipClient(req.businessId(), email);
        requireWithinBookingWindow(req.businessId(), LocalDateTime.of(date, start), vip);
        PackagePlanner.Plan plan = packagePlanner.plan(def, date, start, party, req.holderKey(), vip)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "That time is not available for this package. Please pick one of the times offered."));

        java.util.UUID visitId = java.util.UUID.randomUUID();
        LocalDateTime packageStart = LocalDateTime.of(date, start);
        List<Map<String, Object>> createdItems = new ArrayList<>();
        List<Long> createdIds = new ArrayList<>();
        List<PackagePlanner.Segment> segments = plan.segments();
        for (int i = 0; i < segments.size(); i++) {
            PackagePlanner.Segment sg = segments.get(i);
            String guest = null;
            if (sg.party() > 0 && req.guestNames() != null && req.guestNames().size() >= sg.party()) {
                String g = req.guestNames().get(sg.party() - 1);
                guest = g == null || g.isBlank() ? null : g.trim();
            }
            CustomerBookingCreateRequest segReq = new CustomerBookingCreateRequest(
                    req.businessId(), sg.serviceId(), (int) sg.staffId(), req.clientName(),
                    date.toString(), sg.start().toString(), sg.end().toString(), null, req.locale(),
                    null, null, null, req.notes(), req.paymentPreference(), req.giftCardCode(),
                    null, req.holderKey(), null, null, req.source(), null);
            PackageSeg seg = new PackageSeg(req.serviceId(), sg.step(), sg.party(), i == 0, guest, packageStart);
            try {
                Map<String, Object> result = createOccurrence(email, segReq, null, visitId, seg);
                createdIds.add(internalIdOf(result));
                createdItems.add(result);
            } catch (ResponseStatusException e) {
                for (Long id : createdIds) {
                    appointmentRepository.deleteById(id);
                }
                log.info("Package visit {} rolled back at segment {} of {}: {}", visitId, i + 1,
                        segments.size(), e.getReason());
                throw e;
            }
        }
        String depositCheckoutUrl = collectGroupDeposit(createdIds, email, req.depositSuccessUrl(),
                req.depositCancelUrl());
        slotHolds.consumeAll(req.holderKey());   // the package hold set is used up
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> item : createdItems) {
            if (item.get("price") instanceof BigDecimal b) total = total.add(b);
        }
        Map<String, Object> resp = new HashMap<>();
        if (depositCheckoutUrl != null) resp.put("depositCheckoutUrl", depositCheckoutUrl);
        resp.put("visitId", visitId.toString());
        resp.put("partySize", party);
        resp.put("price", total);
        resp.put("startTime", plan.start().toString());
        resp.put("endTime", plan.end().toString());
        createdItems.forEach(CustomerBookingService::publicResult);
        resp.put("items", createdItems);
        return resp;
    }

    private int visitSize(java.util.UUID visitId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE visit_id = ? AND status <> 'CANCELLED'", Integer.class, visitId);
        return n == null ? 0 : n;
    }

    /**
     * Multi-service basket: several services, each with its own master or "any", planned as one chain
     * (back to back, or in parallel when the salon allows it) and booked as ONE visit, all or nothing.
     * The plan is recomputed here with the same planner the slot list uses. When a master the system
     * picked is taken by someone else in the meantime, the visit is undone and planned again without
     * that master (three more tries) before the customer hears that the time is gone.
     */
    public Map<String, Object> createBasket(String email, com.booksy.booking.dto.BasketRequests.Book req) {
        requireOnlineBookingOpen(req.businessId());
        List<BasketPlanner.Item> askedRaw = new ArrayList<>();
        for (CartBookingItemRequest it : req.items()) {
            Boolean visible = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(is_visible, true) FROM services WHERE id = ? AND business_id = ?",
                    Boolean.class, it.serviceId(), req.businessId());
            if (!Boolean.TRUE.equals(visible)) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "A service in the basket cannot be booked online. Please contact the salon.");
            }
            Long staff = it.staffId() == null || it.staffId() <= 0 ? null : it.staffId().longValue();
            askedRaw.add(new BasketPlanner.Item(it.serviceId(), staff,
                    staff == null || Boolean.TRUE.equals(it.staffAutoAssigned())));
        }
        // B-05: a combo is booked as its steps, chained in order, each by a master who can do that step.
        final ComboExpander.Expanded ex = basketSearch.expand(req.businessId(), askedRaw);
        if (!ex.problems().isEmpty()) {
            throw new com.booksy.platform.web.CodedStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A combo in the basket cannot be booked online. Please contact the salon.",
                    ex.problems().get(0).code());
        }
        final List<BasketPlanner.Item> asked = ex.items();
        LocalDate date = TimeParsing.parseDate(req.appointmentDate(), "appointmentDate");
        LocalTime start = TimeParsing.parseTime(req.startTime(), "startTime");
        boolean vip = clientService.isVipClient(req.businessId(), email);
        requireWithinBookingWindow(req.businessId(), LocalDateTime.of(date, start), vip);
        boolean pinnedAuto = asked.stream().anyMatch(i -> i.auto() && i.staffId() != null);

        java.util.Set<String> banned = new java.util.HashSet<>();
        for (int attempt = 0; ; attempt++) {
            // First try: exactly the masters the slot showed. From the second on, a master the system chose may
            // change (the customer said "any"); one the customer picked never does.
            final List<BasketPlanner.Item> items = attempt == 0 ? asked : unpinAuto(asked);
            BasketPlanner.Ctx ctx = basketSearch.ctx(req.businessId(), date, req.holderKey(), vip, banned);
            List<BasketPlanner.Issue> issues = basketSearch.planner().issues(ctx, items);
            if (!issues.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Service " + (issues.get(0).index() + 1) + " cannot be done by the chosen specialist. "
                                + "Pick another specialist or no preference.");
            }
            java.util.Optional<BasketPlanner.Plan> planned = basketSearch.planner().plan(ctx, items, start, BasketSearchService.groupsOf(ex), true);
            if (planned.isEmpty()) {
                if (attempt == 0 && pinnedAuto) continue;   // the shown master is gone: let "any" find another
                throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                        "That time is not available for this basket. Please pick one of the times offered.",
                        "SLOT_TAKEN");
            }
            BasketPlanner.Plan plan = planned.get();
            java.util.UUID visitId = java.util.UUID.randomUUID();
            List<BasketPlanner.Segment> segs = plan.segments();
            int[] failedAt = {-1};
            Map<String, Object> created;
            try {
                // ONE transaction for every part: any failure rolls all of them back, nothing is left to delete
                // and nothing is sent (notifications and live-calendar pushes wait for the commit).
                created = inTx(() -> {
                    // Serialise against every other booking write for these masters on this day (same lock as the
                    // single-booking path, taken in id order so two baskets cannot deadlock), then plan again with
                    // what is committed now. Only the identical plan is booked; anything else is re-planned.
                    new java.util.TreeSet<>(segs.stream().map(BasketPlanner.Segment::staffId).toList())
                            .forEach(id -> lockStaffDay(jdbcTemplate, id, date));
                    BasketPlanner.Plan fresh = basketSearch.planner()
                            .plan(basketSearch.ctx(req.businessId(), date, req.holderKey(), vip, banned), items, start,
                                    BasketSearchService.groupsOf(ex), true)
                            .orElse(null);
                    if (fresh == null || !fresh.segments().equals(segs)) throw new StaleBasketPlan();
                    List<Map<String, Object>> createdItems = new ArrayList<>();
                    List<Long> createdIds = new ArrayList<>();
                    for (int i = 0; i < segs.size(); i++) {
                        BasketPlanner.Segment sg = segs.get(i);
                        failedAt[0] = i;
                        ComboExpander.Origin origin = ex.origins().get(sg.index());
                        CartBookingItemRequest item = req.items().get(origin.index());
                        CustomerBookingCreateRequest segReq = new CustomerBookingCreateRequest(
                                req.businessId(), sg.serviceId(), (int) sg.staffId(), req.clientName(),
                                date.toString(), sg.start().toString(), sg.end().toString(), null, req.locale(),
                                null, null, null, req.notes(), req.paymentPreference(), req.giftCardCode(),
                                null, req.holderKey(), null, item.answers(), req.source(), req.clientAddress());
                        // A combo step is a package segment (price per step, the package's deposit and peak rule,
                        // one confirmation per visit), exactly as a package booked through the package endpoint.
                        PackageSeg pkg = origin.packageId() == null ? null
                                : new PackageSeg(origin.packageId(), origin.step(), 0, origin.step() == 0, null,
                                        LocalDateTime.of(date, comboStart(segs, ex, origin.packageId())));
                        Map<String, Object> result = createOccurrence(email, segReq, null, visitId, pkg);
                        Long id = internalIdOf(result);
                        createdIds.add(id);
                        if (origin.packageId() != null) {
                            result.put("packageId", origin.packageId());
                            result.put("packageName", origin.packageName());
                        }
                        if (sg.autoAssigned()) {
                            jdbcTemplate.update("UPDATE appointments SET staff_auto_assigned = true WHERE id = ?", id);
                            result.put("staffAutoAssigned", true);
                        }
                        createdItems.add(result);
                    }
                    Map<String, Object> out = new HashMap<>();
                    out.put("ids", createdIds);
                    out.put("items", createdItems);
                    return out;
                });
            } catch (StaleBasketPlan e) {
                log.info("Basket visit {}: the plan changed under the lock (attempt {})", visitId, attempt + 1);
                if (attempt < 3) continue;
                throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                        "This time slot is already booked. Please pick one of the times offered.", "SLOT_TAKEN");
            } catch (ResponseStatusException e) {
                BasketPlanner.Segment sg = segs.get(Math.max(0, failedAt[0]));
                log.info("Basket visit {} rolled back at item {} of {}: {}", visitId, failedAt[0] + 1, segs.size(), e.getReason());
                if (attempt < 3 && sg.autoAssigned() && e.getStatusCode().value() == 409) {
                    banned.add(sg.index() + ":" + sg.staffId());
                    continue;
                }
                throw new ResponseStatusException(e.getStatusCode(),
                        "Service " + (sg.index() + 1) + " of " + segs.size() + " could not be scheduled: " + e.getReason());
            }
            @SuppressWarnings("unchecked") List<Long> createdIds = (List<Long>) created.get("ids");
            @SuppressWarnings("unchecked") List<Map<String, Object>> createdItems = (List<Map<String, Object>>) created.get("items");
            // The money part runs after the commit: the rows exist, then one deposit is asked for the whole visit.
            String depositCheckoutUrl = collectGroupDeposit(createdIds, email, null, null);
            if (req.holderKey() != null && !req.holderKey().isBlank()) slotHolds.consumeAll(req.holderKey());
            BigDecimal total = BigDecimal.ZERO;
            for (Map<String, Object> item : createdItems) {
                if (item.get("price") instanceof BigDecimal b) total = total.add(b);
            }
            Map<String, Object> resp = new HashMap<>();
            if (depositCheckoutUrl != null) resp.put("depositCheckoutUrl", depositCheckoutUrl);
            resp.put("visitId", visitId.toString());
            resp.put("price", total);
            resp.put("startTime", plan.start().toString());
            resp.put("endTime", plan.end().toString());
            resp.put("parallel", plan.parallel());
            createdItems.forEach(CustomerBookingService::publicResult);
            resp.put("items", createdItems);
            return resp;
        }
    }

    /** m-12: may this person see slots as if booking {@code id} (of this salon) were already moved? Its customer, or the salon's team. */
    public boolean mayMoveBooking(long businessId, long id, String email) {
        if (email == null || email.isBlank()) return false;
        Boolean mine = jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM appointments WHERE id = ? AND business_id = ? "
                + "AND LOWER(COALESCE(client_email, '')) = LOWER(?))", Boolean.class, id, businessId, email.trim());
        return Boolean.TRUE.equals(mine) || clientService.isTeamMember(businessId, email);
    }

    /**
     * m-12: what a reschedule search may treat as free: every live row of the booking's visit (just the booking when
     * it has no visit), when {@link #mayMoveBooking} allows it; empty otherwise.
     */
    public java.util.Set<Long> ownRowsToIgnore(long businessId, long bookingId, String email) {
        if (!mayMoveBooking(businessId, bookingId, email)) return java.util.Set.of();
        java.util.Set<Long> out = new java.util.HashSet<>(jdbcTemplate.queryForList(
                "SELECT b.id FROM appointments a JOIN appointments b ON a.visit_id IS NOT NULL AND b.visit_id = a.visit_id "
                + "WHERE a.id = ? AND b.business_id = ? AND b.status NOT IN ('CANCELLED', 'COMPLETED', 'NO_SHOW')",
                Long.class, bookingId, businessId));
        out.add(bookingId);
        return java.util.Set.copyOf(out);
    }

    /** Start of the earliest planned step of a combo (the package's own start, for its peak rule). */
    private static LocalTime comboStart(List<BasketPlanner.Segment> segs, ComboExpander.Expanded ex, long packageId) {
        LocalTime first = null;
        for (BasketPlanner.Segment s : segs) {
            if (!java.util.Objects.equals(ex.origins().get(s.index()).packageId(), packageId)) continue;
            if (first == null || s.start().isBefore(first)) first = s.start();
        }
        return first;
    }

    /** The plan made before the staff-day locks no longer holds once they are taken: plan again. */
    private static final class StaleBasketPlan extends RuntimeException {
        StaleBasketPlan() {
            super(null, null, false, false);
        }
    }

    /** The basket with every system-chosen master released back to "any" (customer-picked ones stay). */
    private static List<BasketPlanner.Item> unpinAuto(List<BasketPlanner.Item> items) {
        List<BasketPlanner.Item> out = new ArrayList<>();
        for (BasketPlanner.Item i : items) out.add(i.auto() ? new BasketPlanner.Item(i.serviceId(), null, true) : i);
        return out;
    }

    /**
     * Move a whole multi-service visit to a new start: the chain is planned again (the visit's own rows count as
     * free) and the SAME appointments are updated in place, in one transaction, so deposits and payments stay
     * attached. "any" parts may get a different master; a part the customer pinned keeps theirs. 409 when the
     * chain no longer fits. {@code owner} is the customer's email, or null for the salon (businessId given).
     */
    public Map<String, Object> rescheduleVisit(String ownerEmail, Long salonId, java.util.UUID visitId,
                                               String newDate, String newStart) {
        List<Appointment> rows = new ArrayList<>(appointmentRepository.findAllById(
                jdbcTemplate.queryForList("SELECT id FROM appointments WHERE visit_id = ?", Long.class, visitId)));
        rows.removeIf(a -> "CANCELLED".equals(a.getStatus()) || "COMPLETED".equals(a.getStatus()));
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Visit not found");
        long businessId = rows.get(0).getBusinessId();
        for (Appointment a : rows) {
            boolean mine = ownerEmail != null
                    ? a.getClientEmail() != null && a.getClientEmail().equalsIgnoreCase(ownerEmail)
                    : salonId != null && a.getBusinessId() == salonId;
            if (!mine || a.getBusinessId() != businessId) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This visit does not belong to you");
            }
            if (a.getPackageServiceId() != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A package visit cannot be moved. Cancel it and book a new time.");
            }
        }
        rows.sort(java.util.Comparator.comparing(Appointment::getStartTime).thenComparing(Appointment::getId));
        LocalDate date = TimeParsing.parseDate(newDate, "appointmentDate");
        LocalTime start = TimeParsing.parseTime(newStart, "startTime");
        boolean vip = ownerEmail != null && clientService.isVipClient(businessId, ownerEmail);
        LocalDateTime when = LocalDateTime.of(date, start);
        if (when.isBefore(SalonClock.nowAt(jdbcTemplate, businessId))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot reschedule to a time in the past");
        }
        if (ownerEmail != null) requireWithinBookingWindow(businessId, when, vip);
        List<BasketPlanner.Item> items = new ArrayList<>();
        for (Appointment a : rows) {
            items.add(new BasketPlanner.Item(a.getServiceId(), a.isStaffAutoAssigned() ? null : a.getStaffId()));
        }
        java.util.Set<Long> own = new java.util.HashSet<>();
        for (Appointment a : rows) own.add(a.getId());
        java.util.Set<String> banned = new java.util.HashSet<>();
        AvailabilityCalculationService.IGNORED_APPOINTMENTS.set(own);
        try {
            for (int attempt = 0; ; attempt++) {
                BasketPlanner.Ctx ctx = basketSearch.ctx(businessId, date, null, vip, banned);
                BasketPlanner.Plan plan = basketSearch.planner().plan(ctx, items, start)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "That time is not available for the whole visit. Please pick another."));
                List<LocalDate> oldDates = new ArrayList<>();
                List<LocalTime> oldStarts = new ArrayList<>();
                List<Long> oldStaff = new ArrayList<>();
                for (Appointment a : rows) { oldDates.add(a.getAppointmentDate()); oldStarts.add(a.getStartTime()); oldStaff.add(a.getStaffId()); }
                int[] at = {-1};
                try {
                    inTx(() -> {
                        // Park every row far away first so moving one never collides with a sibling that has not moved yet.
                        for (int i = 0; i < rows.size(); i++) {
                            jdbcTemplate.update("UPDATE appointments SET appointment_date = DATE '2999-01-01' + ? WHERE id = ?",
                                    i, rows.get(i).getId());
                        }
                        for (int i = 0; i < rows.size(); i++) {
                            at[0] = i;
                            BasketPlanner.Segment sg = plan.segments().get(i);
                            jdbcTemplate.update("UPDATE appointments SET appointment_date = ?, start_time = ?, end_time = ?, "
                                            + "staff_id = ?, reminder_sent = false WHERE id = ?",
                                    date, sg.start(), sg.end(), sg.staffId(), rows.get(i).getId());
                        }
                        return null;
                    });
                } catch (org.springframework.dao.DataIntegrityViolationException e) {
                    BasketPlanner.Segment sg = plan.segments().get(Math.max(0, at[0]));
                    if (attempt < 3 && sg.autoAssigned()) {
                        banned.add(sg.index() + ":" + sg.staffId());
                        continue;
                    }
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked");
                }
                // Committed. Tell the customer once, free the old times for the waitlist, refresh the calendar.
                List<Map<String, Object>> out = new ArrayList<>();
                for (int i = 0; i < rows.size(); i++) {
                    Appointment fresh = appointmentRepository.findById(rows.get(i).getId()).orElse(rows.get(i));
                    broadcast(fresh);
                    if (i == 0) notifyCustomer(fresh, "RESCHEDULED");
                    waitlistService.onSlotFreed(fresh.getBusinessId(), fresh.getServiceId(), oldDates.get(i),
                            oldStaff.get(i), oldStarts.get(i));
                    Map<String, Object> m = basketSearch.segmentRow(plan.segments().get(i));
                    m.put("id", fresh.getPublicId());
                    out.add(m);
                }
                Map<String, Object> resp = new HashMap<>();
                resp.put("visitId", visitId.toString());
                resp.put("appointmentDate", date.toString());
                resp.put("startTime", plan.start().toString());
                resp.put("endTime", plan.end().toString());
                resp.put("items", out);
                log.info("Visit {} rescheduled to {} {} ({} parts)", visitId, date, start, rows.size());
                return resp;
            }
        } finally {
            AvailabilityCalculationService.IGNORED_APPOINTMENTS.remove();
        }
    }

    private String staffNameOf(long staffId) {
        if (staffId <= 0) return null;
        try {
            List<String> n = jdbcTemplate.queryForList("SELECT name FROM staff WHERE id = ?", String.class, staffId);
            return n == null || n.isEmpty() ? null : n.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    /** UX-26: money value of the points still held on this booking; zero once released. */
    private BigDecimal pointsDiscountFor(Appointment a) {
        if (a.getId() == null) return BigDecimal.ZERO;
        try {
            BigDecimal v = jdbcTemplate.query(
                    "SELECT points_value FROM appointments WHERE id = ? AND points_reserved > 0 AND NOT points_released",
                    rs -> rs.next() ? rs.getBigDecimal(1) : null, a.getId());
            return v == null ? BigDecimal.ZERO : v;
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private long pointsUsedOf(Appointment a) {
        try {
            Long p = jdbcTemplate.query("SELECT points_reserved FROM appointments WHERE id = ?",
                    rs -> rs.next() ? rs.getLong(1) : null, a.getId());
            return p == null ? 0L : p;
        } catch (Exception e) {
            return 0L;
        }
    }

    /** Zero when there is no code, or when it has since stopped applying. */
    /**
     * Take what this booking costs (after any promo) from the customer's gift card — the one
     * they named, or for "My wallet" their own cards at this salon, soonest-expiring first —
     * and record each card's share so a cancellation can put it back (V114's trigger).
     *
     * @return the total taken; what is left is paid at the salon
     */
    private BigDecimal prepayFromGiftCards(Appointment saved, String email) {
        String pref = saved.getPaymentPreference();
        if (!"GIFT_CARD".equals(pref) && !"WALLET".equals(pref)) return BigDecimal.ZERO;
        if (saved.getPrice() == null) return BigDecimal.ZERO;
        BigDecimal due = saved.getPrice().subtract(promoDiscountFor(saved))
                .subtract(pointsDiscountFor(saved)).max(BigDecimal.ZERO);
        List<String> cards = "GIFT_CARD".equals(pref)
                ? List.of(saved.getGiftCardCode())
                : storedValue.spendableGiftCards(saved.getBusinessId(), email);
        BigDecimal taken = BigDecimal.ZERO;
        for (String code : cards) {
            if (due.signum() <= 0) break;
            BigDecimal t = storedValue.chargeGiftCardUpTo(saved.getBusinessId(), code, due);
            if (t.signum() > 0) {
                jdbcTemplate.update("INSERT INTO appointment_prepayments (appointment_id, gift_card_code, amount) "
                        + "VALUES (?,?,?)", saved.getId(), code, t);
                taken = taken.add(t);
                due = due.subtract(t);
            }
        }
        log.info("Booking {} prepaid {} from gift cards ({}), {} left to pay at the salon",
                saved.getId(), taken, pref, due);
        return taken;
    }

    /** The waiting client who was told a slot opened books it under their waitlist hold (see SlotHoldService). */
    private String holderKeyOf(Appointment appt, String email, String requested) {
        return slotHolds.holderKeyFor(appt.getBusinessId(), email, requested);
    }

    private void requireOfferedSlot(Appointment appt, String holderKey, boolean vip) {
        requireOfferedSlot(appt, holderKey, vip, 0);
    }

    /**
     * The create-path re-validation: the same engine and the same inputs as the slot list (add-on minutes
     * included), so an offered time is accepted and anything else is refused with a machine-readable 409
     * code (SLOT_TAKEN, OUTSIDE_HOURS, TIME_OFF, BELOW_LEAD_TIME, ...). See docs/availability-algorithm.md.
     */
    private void requireOfferedSlot(Appointment appt, String holderKey, boolean vip, int extraMinutes) {
        if (appt.getAppointmentDate() == null || appt.getStartTime() == null
                || appt.getBusinessId() <= 0 || appt.getServiceId() <= 0) {
            return;
        }
        Integer staff = appt.getStaffId() <= 0 ? null : (int) appt.getStaffId();
        int extra = Math.max(0, extraMinutes);
        com.booksy.booking.dto.DailySlots offered;
        try {
            offered = availability.calculateDailySlots((int) appt.getBusinessId(),
                    (int) appt.getServiceId(), appt.getAppointmentDate(), staff, extra, holderKey, vip);
        } catch (Exception e) {
            // Cannot tell — do not turn our own failure into a refused booking (the GiST constraint still guards).
            log.warn("Slot check failed for business {}: {}", appt.getBusinessId(), e.toString());
            return;
        }
        if (offered == null || offered.getAvailableSlots() == null) return;
        String start = appt.getStartTime().toString().substring(0, 5);
        if (offered.getAvailableSlots().contains(start)) return;
        com.booksy.booking.availability.SlotEngine.Reason why = null;
        try {
            why = availability.explain((int) appt.getBusinessId(), (int) appt.getServiceId(),
                    appt.getAppointmentDate(), staff, extra, holderKey, vip, appt.getStartTime());
        } catch (Exception e) {
            log.debug("Slot refusal reason lookup failed: {}", e.toString());
        }
        if (why == null || why == com.booksy.booking.availability.SlotEngine.Reason.OK) {
            why = com.booksy.booking.availability.SlotEngine.Reason.SLOT_TAKEN;
        }
        throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT, slotRefusal(why), why.name());
    }

    private static String slotRefusal(com.booksy.booking.availability.SlotEngine.Reason why) {
        return switch (why) {
            case SLOT_TAKEN -> "This time slot is already booked. Please pick one of the times offered.";
            case TIME_OFF -> "The stylist is not available then (time off or a break).";
            case OUTSIDE_HOURS -> "That time is outside the salon's working hours.";
            case CLOSED_DAY -> "The salon is closed on that day.";
            case STAFF_NOT_WORKING -> "The stylist does not work on that day.";
            case BELOW_LEAD_TIME -> "That time is too soon — the salon needs more notice.";
            case BEYOND_MAX_ADVANCE -> "That date is too far ahead for this salon.";
            case OFF_GRID -> "That time is not one of the salon's start times. Please pick one of the times offered.";
            case OK -> "OK";
        };
    }

    /**
     * Serialises every booking write for one staff member on one day (transaction-scoped Postgres advisory
     * lock), so the re-check and the insert are atomic against each other. The GiST constraint already stops
     * a raw overlap; this also closes the cleanup-buffer race it cannot see.
     */
    public static void lockStaffDay(org.springframework.jdbc.core.JdbcTemplate jdbc, long staffId, java.time.LocalDate date) {
        if (jdbc == null || staffId <= 0 || date == null) return;
        try {
            jdbc.query("SELECT pg_advisory_xact_lock(?, ?)", rs -> null, (int) staffId, (int) date.toEpochDay());
        } catch (Exception e) {
            log.warn("Staff-day lock failed for staff {} on {}: {}", staffId, date, e.toString());
        }
    }

    private java.math.BigDecimal promoDiscountFor(Appointment appt) {
        if (appt.getPromoCode() == null || appt.getPromoCode().isBlank()
                || appt.getPrice() == null || appt.getBusinessId() <= 0) {
            return java.math.BigDecimal.ZERO;
        }
        try {
            // The booking holds a use of the code: show the price it was promised, even once
            // the code has since run out for everyone else.
            return promoApi.discountForReserved(appt.getBusinessId(), appt.getPromoCode(), appt.getPrice());
        } catch (Exception e) {
            // A code that expired between booking and now is worth nothing, and saying so
            // is better than failing the read it appears in.
            return java.math.BigDecimal.ZERO;
        }
    }

    /** Setup > Online booking: "I confirm bookings myself" (businesses.require_confirmation). Fails to automatic. */
    private boolean requiresManualConfirmation(Long businessId) {
        if (businessId == null) return false;
        try {
            java.util.List<Boolean> rows = jdbcTemplate.queryForList(
                    "SELECT require_confirmation FROM businesses WHERE id = ?", Boolean.class, businessId);
            return !rows.isEmpty() && Boolean.TRUE.equals(rows.get(0));
        } catch (Exception e) {
            log.warn("Confirmation-mode lookup failed for business {}: {}", businessId, e.toString());
            return false;
        }
    }

    private void requireOnlineBookingOpen(Long businessId) {
        if (businessId == null) return;
        try {
            java.util.List<Boolean> rows = jdbcTemplate.queryForList(
                    "SELECT online_booking_enabled AND approval_status = 'APPROVED' FROM businesses WHERE id = ?",
                    Boolean.class, businessId);
            // A salon booqi has not approved yet (or turned down) takes no bookings either.
            if (!rows.isEmpty() && Boolean.FALSE.equals(rows.get(0))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This salon is not taking online bookings right now. Please call them.");
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            // Failing open: a lookup error must not stop a salon taking bookings.
            log.warn("Online-booking check failed for business {}: {}", businessId, e.toString());
        }
    }

    /** FG-W4-08: one of this customer's memberships at the salon is frozen right now. */
    private boolean isMembershipFrozen(long businessId, String email) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM client_memberships cm JOIN memberships m ON m.id = cm.membership_id "
                + "JOIN clients c ON c.id = cm.client_id WHERE m.business_id = ? AND LOWER(c.email) = LOWER(?) "
                + "AND cm.frozen_until > now() AND cm.status <> 'EXPIRED'", Integer.class, businessId, email);
        return n != null && n > 0;
    }

    /**
     * The salon's booking window, checked on the server.
     *
     * Both ends of it were a client-side courtesy: the app hid slots that were too soon
     * and stopped its calendar at maxBookingDaysAhead, and a request that ignored the app
     * was accepted anyway. A salon that set "no bookings inside 2 hours" was still getting
     * them.
     */
    private void requireWithinBookingWindow(Long businessId, java.time.LocalDateTime start, boolean vip) {
        if (businessId == null || start == null) return;
        try {
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT min_booking_notice_minutes, max_booking_days_ahead FROM businesses WHERE id = ?",
                    businessId);
            Object noticeRaw = row.get("min_booking_notice_minutes");
            Object aheadRaw = row.get("max_booking_days_ahead");

            // The salon's own clock. "Two hours' notice" means two hours where the salon
            // is, not where the server happens to run.
            java.time.LocalDateTime now = SalonClock.nowAt(jdbcTemplate, businessId);

            if (noticeRaw != null) {
                long notice = ((Number) noticeRaw).longValue();
                if (notice > 0 && !vip && start.isBefore(now.plusMinutes(notice))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            notice >= 60
                                    ? "This salon needs at least " + (notice / 60) + " hours' notice."
                                    : "This salon needs at least " + notice + " minutes' notice.");
                }
            }
            if (aheadRaw != null) {
                long ahead = ((Number) aheadRaw).longValue();
                if (ahead > 0 && start.toLocalDate().isAfter(now.toLocalDate().plusDays(ahead))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "This salon takes bookings up to " + ahead + " days ahead.");
                }
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            // Failing open, as the online-booking check does: a lookup error must not stop
            // a salon taking bookings.
            log.warn("Booking-window check failed for business {}: {}", businessId, e.toString());
        }
    }

    /** FG-W3-01: what a package segment adds to an ordinary booking (null for everything else). */
    record PackageSeg(long packageServiceId, int step, int party, boolean lead, String guestName,
                      LocalDateTime packageStart) {}

    private Map<String, Object> createOccurrence(
            String email, CustomerBookingCreateRequest req, java.util.UUID seriesId, java.util.UUID visitId) {
        return createOccurrence(email, req, seriesId, visitId, null);
    }

    /**
     * "No preference" with a race: the database's no_overlap_booking constraint is the final word, so when
     * the automatically chosen master was taken in the meantime the next candidate (by the salon's rule)
     * is tried, up to three more times, before the customer is told the time is gone.
     */
    private Map<String, Object> createOccurrence(
            String email, CustomerBookingCreateRequest req, java.util.UUID seriesId, java.util.UUID visitId,
            PackageSeg seg) {
        if (req.staffId() != null && req.staffId() > 0) {
            return createOccurrenceOnce(email, req, seriesId, visitId, seg);
        }
        java.util.Set<Long> excluded = AUTO_EXCLUDED.get();
        excluded.clear();
        try {
            for (int attempt = 0; ; attempt++) {
                LAST_AUTO.remove();
                try {
                    return createOccurrenceOnce(email, req, seriesId, visitId, seg);
                } catch (ResponseStatusException e) {
                    Long tried = LAST_AUTO.get();
                    if (attempt < 3 && tried != null && e.getStatusCode().value() == 409
                            && e.getReason() != null && e.getReason().contains("already booked")) {
                        excluded.add(tried);
                        continue;
                    }
                    throw e;
                }
            }
        } finally {
            excluded.clear();
            LAST_AUTO.remove();
        }
    }

    private Map<String, Object> createOccurrenceOnce(
            String email, CustomerBookingCreateRequest req, java.util.UUID seriesId, java.util.UUID visitId,
            PackageSeg seg) {
        Appointment appt = new Appointment();
        if (seg != null) {
            appt.setPackageServiceId(seg.packageServiceId());
            appt.setPackageStep(seg.step());
            appt.setPackageParty(seg.party());
            appt.setPackageLead(seg.lead());
            appt.setGuestName(seg.guestName());
        }
        appt.setSeriesId(seriesId);   // #278: null for a normal, non-recurring booking
        appt.setVisitId(visitId);   // #281: null unless this is one item of a multi-service visit
        appt.setBookingSource(BookingSources.customer(req.source()));   // A-25 / R02: online, by channel
        // #131: businessId/serviceId must be present and > 0 — defaulting to 0 produced
        // orphaned appointment rows that referenced no business or service.
        appt.setBusinessId(req.businessId());
        appt.setServiceId(req.serviceId());
        appt.setStaffId(req.staffId() != null ? req.staffId() : 0);
        appt.setClientEmail(email);
        // The salon sees whoever booked, by name. Falling straight back to the email put
        // "someone@gmail.com" in the calendar and on the client record, for an account
        // that has had a first and last name since registration.
        appt.setClientName(req.clientName() != null && !req.clientName().isBlank()
                ? req.clientName()
                : nameOfUser(email));
        appt.setClientPhone(phoneOfUser(email));   // UX-5: asked at the first booking, kept on the profile
        appt.setStatus("CONFIRMED");
        // Setup > Booking policy. A salon closed for a month, or one that only takes
        // bookings by phone, previously had no way to stop the app taking them short of
        // deleting its services — and a booking it never agreed to is worse than no
        // booking at all.
        requireOnlineBookingOpen(req.businessId());
        // The salon approves online bookings by hand: the request waits at PENDING until it confirms or declines.
        final boolean manualConfirm = requiresManualConfirmation(req.businessId());
        if (manualConfirm) {
            appt.setStatus("PENDING");
        }
        // FG-W2-06: the salon blocked this client. Neutral wording: the client is not told why.
        if (req.businessId() != null && bookingEligibility.clientBlocked(req.businessId(), email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu salonda onlayn rezerv hazırda mümkün deyil");
        }

        // A language the customer chose in App settings beats the one the device happened
        // to be set to: the setting is worthless if the confirmation ignores it.
        if (req.notes() != null && !req.notes().isBlank()) {
            appt.setNotes(req.notes().trim());
        }
        if (req.paymentPreference() != null && !req.paymentPreference().isBlank()) {
            appt.setPaymentPreference(req.paymentPreference().trim().toUpperCase());
        }
        if (req.giftCardCode() != null && !req.giftCardCode().isBlank()) {
            appt.setGiftCardCode(req.giftCardCode().trim().toUpperCase());
        }
        // Checked now, before the slot is taken: a made-up code used to be accepted here
        // and only failed at the till, after the customer had made the trip.
        if ("GIFT_CARD".equals(appt.getPaymentPreference())) {
            if (appt.getGiftCardCode() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the gift card code to pay with it.");
            }
            storedValue.requireUsableGiftCard(req.businessId(), appt.getGiftCardCode());
        } else if ("WALLET".equals(appt.getPaymentPreference())
                && storedValue.spendableGiftCards(req.businessId(), email).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "There is no gift card balance in your wallet for this salon. Choose to pay at the salon.");
        }
        // #306: the customer's saved language, else the one they booked in. Empty when neither is
        // known, so emails fall back to the salon country's language instead of assuming English.
        String bookedIn = preferredLocaleOf(email) != null ? preferredLocaleOf(email) : req.locale();
        appt.setPreferredLocale(bookedIn == null || bookedIn.isBlank() ? ""
                : com.booksy.util.LocaleSupport.normalize(bookedIn));
        if (req.promoCode() != null && !req.promoCode().isBlank()) {
            // Validated here, not only at the till: a customer told at checkout that the
            // code they booked with does not apply has already made the trip. validate()
            // throws a 4xx with the reason (unknown, expired, fully used), which surfaces
            // in the booking response.
            String code = req.promoCode().trim().toUpperCase();
            promoApi.discountFor(req.businessId(), code, java.math.BigDecimal.ZERO);
            appt.setPromoCode(code);
        }
        boolean vip = clientService.isVipClient(appt.getBusinessId(), email);   // FG-W4-03: VIP skips minimum notice
        // FG-W4-08: a frozen membership at this salon closes online booking until the freeze ends.
        if (isMembershipFrozen(appt.getBusinessId(), email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Your membership here is frozen, so online booking is closed until it ends.");
        }
        if (req.appointmentDate() != null) {
            appt.setAppointmentDate(TimeParsing.parseDate(req.appointmentDate(), "appointmentDate"));
        }
        if (req.startTime() != null) {
            appt.setStartTime(TimeParsing.parseTime(req.startTime(), "startTime"));
            requireWithinBookingWindow(req.businessId(),
                    java.time.LocalDateTime.of(appt.getAppointmentDate(), appt.getStartTime()), vip);
        }
        // The stored end is what blocks the stylist for everyone after this booking, so it must be the
        // span the slot check validated: service (or this stylist's own) duration plus add-ons. The apps
        // send an end computed from the base duration only, which stored a 60-minute visit for a stylist
        // who takes 90 and left the last 30 minutes bookable. Only a visit's planned segments (package,
        // basket: visitId set, end placed by the planner) keep the end they were given.
        if (req.endTime() != null && visitId != null) {
            appt.setEndTime(TimeParsing.parseTime(req.endTime(), "endTime"));
        }

        // #173: date + start are mandatory. Fetch the service (name/price/duration)
        // once, up front — the duration is what lets us derive a missing endTime, and
        // without endTime the auto-assign and conflict checks below were silently
        // skipped and the insert then failed the NOT NULL on end_time with a 500.
        if (appt.getAppointmentDate() == null || appt.getStartTime() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "appointmentDate and startTime are required");
        }
        Integer serviceDuration = null;
        BigDecimal activeDiscount = null;   // FG-W2-02: the running offer's percent, applied on a staff price too
        final boolean endDerived = appt.getEndTime() == null;   // FG-W2-02: per-staff duration applies to a derived end only
        String serviceMessage = null;
        int parallelClients = 1;   // 1 = one client at a time, 0 = no limit
        boolean mobileService = false;   // FG-W3-02
        BigDecimal travelFee = null;
        boolean isClassService = false;   // #280
        Integer maxParticipants = null;
        try {
            Map<String, Object> svc = jdbcTemplate.queryForMap(
                    "SELECT name, " + com.booksy.platform.pricing.ServicePricing.PAYABLE_PRICE_UNALIASED
                            + " AS price, price AS list_price, "
                            + "duration, resource_type_id, is_class, max_participants, "
                            + "COALESCE(is_visible, true) AS is_visible, COALESCE(is_active, true) AS is_active, "
                            + "CASE WHEN discount_percent IS NOT NULL "
                            + "AND (discount_starts_on IS NULL OR discount_starts_on <= CURRENT_DATE) "
                            + "AND (discount_ends_on IS NULL OR discount_ends_on >= CURRENT_DATE) "
                            + "THEN discount_percent END AS active_discount, "
                            + "client_questions, message_to_client, COALESCE(parallel_clients, 1) AS parallel_clients, "
                            + "COALESCE(mobile_service, false) AS mobile_service, travel_fee "
                            + "FROM services WHERE id = ? AND business_id = ?",
                    appt.getServiceId(), appt.getBusinessId());
            // "Allow self-booking" off (is_visible = false) and deactivated services are hidden
            // from the booking screens, but hiding is not enforcement: a caller who knows the
            // id could still book one. Refuse it here.
            if (Boolean.FALSE.equals(svc.get("is_visible")) || Boolean.FALSE.equals(svc.get("is_active"))) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "This service cannot be booked online. Please contact the salon.");
            }
            serviceMessage = (String) svc.get("message_to_client");
            mobileService = Boolean.TRUE.equals(svc.get("mobile_service"));
            travelFee = svc.get("travel_fee") instanceof BigDecimal tf ? tf : null;
            activeDiscount = svc.get("active_discount") instanceof BigDecimal ad && ad.signum() > 0 ? ad : null;
            parallelClients = svc.get("parallel_clients") instanceof Number pc ? pc.intValue() : 1;
            appt.setAllowsParallel(parallelClients != 1);
            appt.setClientAnswers(checkedAnswers((String) svc.get("client_questions"), req.answers()));
            appt.setServiceName((String) svc.get("name"));
            // The salon's offer, applied where the booking is priced rather than where it
            // is displayed — a discount shown on the card and charged in full at the
            // counter is worse than no discount at all.
            Object price = svc.get("price");
            if (price instanceof BigDecimal) {
                appt.setPrice((BigDecimal) price);
            }
            // Only when the offer actually changed the number, so most rows stay null and
            // "was this discounted" is a null check rather than a comparison.
            Object listPrice = svc.get("list_price");
            if (listPrice instanceof BigDecimal listed
                    && price instanceof BigDecimal charged
                    && listed.compareTo(charged) > 0) {
                appt.setListPrice(listed);
            }
            // FG-W2-09: the salon's quiet-hour or last-minute offer for this slot. It replaces the
            // service price only when it is the lower price, so the two never stack.
            BigDecimal listed = (BigDecimal) svc.get("list_price");
            BigDecimal slotPercent = listed == null ? null : SlotDiscounts.bestPercent(jdbcTemplate,
                    appt.getBusinessId(), appt.getAppointmentDate().atTime(appt.getStartTime()),
                    LocalDateTime.now(SalonClock.zoneOf(jdbcTemplate, appt.getBusinessId())));
            if (slotPercent != null) {
                BigDecimal slotPrice = listed.multiply(BigDecimal.valueOf(100).subtract(slotPercent))
                        .divide(BigDecimal.valueOf(100), 0, java.math.RoundingMode.HALF_UP);
                BigDecimal charged = price instanceof BigDecimal p ? p : listed;
                if (slotPrice.compareTo(charged) < 0) {
                    appt.setPrice(slotPrice);
                    appt.setListPrice(listed);
                }
            }
            Object d = svc.get("duration");
            if (d instanceof Number) {
                serviceDuration = ((Number) d).intValue();
            }
            Object resourceTypeId = svc.get("resource_type_id");   // #282
            if (resourceTypeId instanceof Number n) {
                appt.setResourceTypeId(n.longValue());
            }
            isClassService = Boolean.TRUE.equals(svc.get("is_class"));   // #280
            Object mp = svc.get("max_participants");
            if (mp instanceof Number n) {
                maxParticipants = n.intValue();
            }
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Unknown service " + appt.getServiceId() + " for this business");
        }
        // FG-W2-02: a chosen specialist's own price / duration replace the service's.
        if (appt.getStaffId() > 0) {
            Map<String, Object> own = staffOverrideRow(appt.getServiceId(), appt.getStaffId());
            if (own != null) {
                if (own.get("price") instanceof BigDecimal p) {
                    applyStaffPrice(appt, p, activeDiscount);
                }
                if (own.get("duration_minutes") instanceof Number n && n.intValue() > 0) {
                    serviceDuration = n.intValue();
                }
            }
        }
        applyPeakSurcharge(appt, seg);   // FG-W4-06: the salon's peak surcharge for this slot, on the service price
        appt.setIsClass(isClassService);   // #280: snapshot for the no_overlap_booking exemption (V68)
        // #280: a class is a specific advertised staff+date+time session a client joins,
        // not a generic slot the system should auto-assign staff for — "least busy" has
        // no meaning here, so require the caller to name which session (staff) to join.
        if (isClassService && appt.getStaffId() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "staffId is required to join a class");
        }

        // FG-W3-02: a mobile (at-home) service needs the address the salon travels to, and its
        // travel fee is charged on top of the service price and stored on the booking.
        if (mobileService) {
            String address = req.clientAddress() == null ? "" : req.clientAddress().trim();
            if (address.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "clientAddress is required for a mobile service");
            }
            appt.setClientAddress(address);
            if (travelFee != null && travelFee.signum() > 0) {
                appt.setTravelFee(travelFee);
                appt.setPrice((appt.getPrice() != null ? appt.getPrice() : BigDecimal.ZERO).add(travelFee));
            }
        }

        // #272: an Addon's price/duration were never consulted anywhere in booking —
        // the CRUD API worked, but selecting an addon changed nothing about what a
        // customer was charged or how long the slot was blocked. Resolve the selected
        // addons one at a time (the list is always small — a handful at most) scoped
        // to this business, so a caller can't reference another tenant's addon; add
        // their combined price to the appointment total and fold their combined
        // duration into the derived end time below.
        List<Map<String, Object>> resolvedAddons = new ArrayList<>();
        int addonDurationMinutes = 0;
        if (req.addonIds() != null && !req.addonIds().isEmpty()) {
            for (Long addonId : req.addonIds()) {
                try {
                    Map<String, Object> addon = jdbcTemplate.queryForMap(
                            "SELECT id, name, price, duration FROM addons WHERE id = ? AND business_id = ? AND is_active = true",
                            addonId, appt.getBusinessId());
                    resolvedAddons.add(addon);
                    Object dur = addon.get("duration");
                    if (dur instanceof Number n) addonDurationMinutes += n.intValue();
                    Object addonPrice = addon.get("price");
                    if (addonPrice instanceof BigDecimal bd) {
                        appt.setPrice((appt.getPrice() != null ? appt.getPrice() : BigDecimal.ZERO).add(bd));
                    }
                } catch (EmptyResultDataAccessException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Unknown addon " + addonId + " for this business");
                }
            }
        }

        // #244: BusinessPolicyApi.depositPercent() has correctly resolved the effective
        // deposit (service override, else business default, else 0) since it was written
        // — nothing ever called it. Compute and record the required deposit here so it's
        // visible on the appointment and in this response; deposit_amount/deposit_paid
        // have existed as columns since V41 with nothing ever populating them. If the
        // deposit is positive, #302 then creates a real Stripe Checkout session for just
        // that amount below (createDepositCheckout) — deposit_amount is the single source
        // of truth both for the checkout amount and the later enforcement auto-cancel.
        if (appt.getPrice() != null) {
            BigDecimal depositPct = businessPolicyApi.depositPercent(appt.getBusinessId(),
                    seg != null ? seg.packageServiceId() : appt.getServiceId());   // FG-W3-01: the package's own deposit rule
            if (depositPct != null && depositPct.signum() > 0) {
                // #113: on the discounted price, not the list price.
                //
                // The promo code was applied at the till and nowhere else, so a customer
                // with 20% off still paid a deposit calculated on the full amount — and on
                // a big enough discount the "deposit" could exceed what was actually owed.
                // The code is already on the appointment by this point (set above), so the
                // discount is knowable here; it was simply never asked for.
                BigDecimal payable = appt.getPrice().subtract(promoDiscountFor(appt)).max(BigDecimal.ZERO);
                appt.setDepositAmount(payable
                        .multiply(depositPct)
                        .divide(new BigDecimal(100), 2, java.math.RoundingMode.HALF_UP));
            }
        }

        if (appt.getEndTime() == null) {
            int mins = (serviceDuration != null && serviceDuration > 0) ? serviceDuration : 30;
            appt.setEndTime(appt.getStartTime().plusMinutes(mins + addonDurationMinutes));   // #272
        }
        if (!appt.getStartTime().isBefore(appt.getEndTime())) {
            // #263: the model (LocalDate + LocalTime start/end) has no way to represent a
            // booking that crosses midnight — a service whose duration pushes the derived
            // endTime past 23:59 wraps around to a time before startTime, and an
            // explicitly-given endTime <= startTime means the same thing. Either way this
            // is always "would span two calendar days" in this domain, never a genuine
            // input mistake, so say that plainly instead of a generic validation error.
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Overnight bookings that cross midnight are not supported yet — "
                            + "this service must start early enough to end before midnight");
        }

        // Reject bookings in the past, on the salon's clock (LR-09; the server runs UTC),
        // so this holds even for direct API calls that bypass the app's slot list.
        LocalDateTime when = LocalDateTime.of(appt.getAppointmentDate(), appt.getStartTime());
        if (when.isBefore(SalonClock.nowAt(jdbcTemplate, appt.getBusinessId()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot book a time in the past");
        }

        // "No preference": the app promises auto-assignment but sends no staffId.
        // Resolve a concrete, least-busy eligible staff member here — storing 0
        // would make the appointment belong to no staff column and vanish from the
        // admin calendar (the actual bug a customer hit). Eligible = assigned to the
        // service, active, working that weekday over the whole slot, and free.
        if (appt.getStaffId() <= 0
                && appt.getAppointmentDate() != null
                && appt.getStartTime() != null
                && appt.getEndTime() != null) {
            Integer chosen = null;
            {
                // "Any staff" = exactly the staff the slot list offered this time for: the same calculator,
                // staff member by staff member, each on their own duration (FG-W2-02), add-ons, padding,
                // shifts, breaks and part-day time off. The SQL pre-pick that used to run first only knew
                // weekly hours and raw overlaps, so it could choose somebody at lunch or inside a cleanup
                // buffer and the booking was refused while a colleague was free.
                String hhmm = String.format("%02d:%02d", appt.getStartTime().getHour(), appt.getStartTime().getMinute());
                List<Long> calcOk = new ArrayList<>();
                for (com.booksy.booking.dto.AvailableMaster m
                        : availability.staffForService((int) appt.getBusinessId(), (int) appt.getServiceId())) {
                    try {
                        com.booksy.booking.dto.DailySlots ds = availability.calculateDailySlots(
                                (int) appt.getBusinessId(), (int) appt.getServiceId(), appt.getAppointmentDate(),
                                m.getId(), addonDurationMinutes, holderKeyOf(appt, email, req.holderKey()), vip);
                        if (ds != null && ds.getAvailableSlots() != null && ds.getAvailableSlots().contains(hhmm)
                                && !AUTO_EXCLUDED.get().contains((long) m.getId())) {
                            calcOk.add((long) m.getId());
                        }
                    } catch (Exception e) {
                        log.warn("Slot check failed for staff {}: {}", m.getId(), e.toString());
                    }
                }
                if (!calcOk.isEmpty()) {
                    chosen = staffAssignment.rank(appt.getBusinessId(), appt.getAppointmentDate(), calcOk)
                            .get(0).intValue();
                }
            }
            if (chosen == null) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "No staff is available for this time. Please pick another slot.");
            }
            appt.setStaffId(chosen);
            appt.setStaffAutoAssigned(true);
            LAST_AUTO.set(chosen.longValue());
            Map<String, Object> own = staffOverrideRow(appt.getServiceId(), chosen);   // FG-W2-02
            if (own != null) {
                if (own.get("price") instanceof BigDecimal p) {
                    applyStaffPrice(appt, p, activeDiscount);
                    applyPeakSurcharge(appt, seg);   // FG-W4-06: the staff price replaced the one peaked above
                }
                if (endDerived && own.get("duration_minutes") instanceof Number n && n.intValue() > 0) {
                    appt.setEndTime(appt.getStartTime().plusMinutes(n.intValue() + addonDurationMinutes));
                    if (!appt.getStartTime().isBefore(appt.getEndTime())) {
                        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Overnight bookings that cross midnight are not supported yet — "
                                        + "this service must start early enough to end before midnight");
                    }
                }
            }
            log.info(
                    "Auto-assigned staff {} for no-preference booking (service {}, {} {})",
                    chosen,
                    appt.getServiceId(),
                    appt.getAppointmentDate(),
                    appt.getStartTime());
        }

        // UX-2: another customer's live hold on this time is a 409; the booker's own is fine.
        slotHolds.assertNotHeldByOther(appt.getBusinessId(), appt.getStaffId(), appt.getAppointmentDate(),
                appt.getStartTime(), appt.getEndTime(), holderKeyOf(appt, email, req.holderKey()));

        // Double-booking check
        if (appt.getStaffId() > 0
                && appt.getAppointmentDate() != null
                && appt.getStartTime() != null
                && appt.getEndTime() != null) {
            if (isClassService) {
                // #280: multiple clients may share this EXACT session (same service,
                // staff, date, start, end) up to capacity — that must not count as a
                // conflict with itself. The staff member having some OTHER, genuinely
                // overlapping appointment is still a real conflict, so exclude only
                // sibling rows of this same session from the overlap count.
                Integer otherConflicts = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? "
                                + "AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') AND start_time < ? AND end_time > ? "
                                + "AND NOT (service_id = ? AND start_time = ? AND end_time = ?)",
                        Integer.class,
                        appt.getStaffId(), appt.getAppointmentDate(), appt.getEndTime(), appt.getStartTime(),
                        appt.getServiceId(), appt.getStartTime(), appt.getEndTime());
                if (otherConflicts != null && otherConflicts > 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked");
                }
                int capacity = maxParticipants != null && maxParticipants > 0 ? maxParticipants : 1;
                Integer enrolled = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? "
                                + "AND service_id = ? AND start_time = ? AND end_time = ? AND status NOT IN ('CANCELLED', 'NO_SHOW')",
                        Integer.class,
                        appt.getStaffId(), appt.getAppointmentDate(), appt.getServiceId(), appt.getStartTime(),
                        appt.getEndTime());
                if (enrolled != null && enrolled >= capacity) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "This class is full");
                }
            } else {
                Integer conflicts = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') AND start_time < ? AND end_time > ?",
                        Integer.class,
                        appt.getStaffId(),
                        appt.getAppointmentDate(),
                        appt.getEndTime(),
                        appt.getStartTime());
                if (conflicts != null && conflicts > 0) {
                    if (parallelClients == 1) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked");
                    }
                    // Parallel clients: overlapping is fine while everyone it overlaps also
                    // allows it and the staff member is under this service's limit (0 = none).
                    Integer strict = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') "
                                    + "AND start_time < ? AND end_time > ? AND NOT allows_parallel",
                            Integer.class, appt.getStaffId(), appt.getAppointmentDate(), appt.getEndTime(), appt.getStartTime());
                    if ((strict != null && strict > 0) || (parallelClients > 0 && conflicts >= parallelClients)) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked");
                    }
                }
            }
        }

        // #282: the service requires a shared physical resource (a room, equipment) —
        // block (like a staff conflict) if every unit of that resource type is already
        // reserved for an overlapping window. A resource being double-booked is a harder
        // physical constraint than a staff scheduling ambiguity (contrast #286's walk-in
        // staff-conflict, which only warns), so this fails the booking outright.
        assertResourceCapacityAvailable(appt.getResourceTypeId(), appt.getStaffId(), appt.getServiceId(),
                appt.getAppointmentDate(), appt.getStartTime(), appt.getEndTime(), null);

        // (service name/price/duration were resolved up front — see #173 block above)

        // The COUNT check above is a fast-path only (TOCTOU under concurrency). The
        // real guard is the DB exclusion constraint (V4__no_double_booking_constraint):
        // a racing booking for the same slot trips it here — surface as 409, not 500.
        // A customer booking used to save with client_id NULL, so the appointment was not
        // attached to any client record. Everything keyed on client_id then missed it:
        // loyalty could not credit the visit, referral qualification could not see it, and
        // the client's history was scattered across rows matched only by name and email.
        //
        // ClientService.resolveOrCreate was written for exactly this and had no callers —
        // its own javadoc called the wiring "a follow-up". This is that follow-up.
        if (appt.getClientId() == null || appt.getClientId() == 0) {
            Long clientId = clientService.resolveOrCreate(
                    appt.getBusinessId(), appt.getClientName(), appt.getClientEmail(), appt.getClientPhone());
            if (clientId != null) appt.setClientId(clientId);
        }

        // UX-26: points the customer wants to spend. Checked here, before anything is saved,
        // so a balance that is too small is a clean 422 and not a half-made booking.
        final long pointsToUse = req.pointsToUse() == null ? 0L : req.pointsToUse();
        if (pointsToUse > 0) {
            if (appt.getClientId() == null || appt.getClientId() == 0) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "You have no points at this salon");
            }
            long balance = loyaltyApi.pointsBalance(appt.getBusinessId(), appt.getClientId());
            if (pointsToUse > balance) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "You have " + balance + " points at this salon, not " + pointsToUse);
            }
            BigDecimal promoOff = BigDecimal.ZERO;
            if (appt.getPromoCode() != null && appt.getPrice() != null) {
                promoOff = promoApi.discountFor(appt.getBusinessId(), appt.getPromoCode(), appt.getPrice());
            }
            BigDecimal payable = (appt.getPrice() == null ? BigDecimal.ZERO : appt.getPrice())
                    .subtract(promoOff).max(BigDecimal.ZERO);
            BigDecimal worth = loyaltyApi.pointsWorth(pointsToUse);
            if (worth.compareTo(payable) > 0) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Those points are worth " + worth + ", more than the " + payable + " this booking costs");
            }
            // A deposit is a share of what is owed; points lower what is owed.
            if (appt.getDepositAmount() != null && appt.getDepositAmount().signum() > 0) {
                appt.setDepositAmount(appt.getDepositAmount().min(payable.subtract(worth)).max(BigDecimal.ZERO));
            }
        }

        // A customer may only take a time the salon actually offers: within opening hours,
        // inside the stylist's shift, not on their day off, not inside the notice window.
        // Only the overlap with other bookings was enforced here (by the database), so a
        // request for 03:00, or for a stylist on holiday, was accepted. Checked against the
        // very slots the apps show, so the two cannot disagree. A multi-service visit's
        // later items start where the previous one ends and are placed by createCart.
        Appointment saved;
        if (visitId == null) {
            // Lock, re-check and insert in one transaction (joins the caller's when there is one).
            final int addonMins = addonDurationMinutes;
            final String hk = holderKeyOf(appt, email, req.holderKey());
            final boolean vipF = vip;
            try {
                saved = inTx(() -> {
                    lockStaffDay(jdbcTemplate, appt.getStaffId(), appt.getAppointmentDate());
                    requireOfferedSlot(appt, hk, vipF, addonMins);
                    return appointmentRepository.save(appt);
                });
            } catch (DataIntegrityViolationException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked");
            }
        } else {
            try {
                saved = inTx(() -> {
                    lockStaffDay(jdbcTemplate, appt.getStaffId(), appt.getAppointmentDate());
                    return appointmentRepository.save(appt);
                });
            } catch (DataIntegrityViolationException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked");
            }
        }
        log.info("Customer booking created id={} for {}", saved.getId(), com.booksy.platform.LogMask.email(email));
        audit.record(saved.getBusinessId(), null, "POST", "bookings", String.valueOf(saved.getPublicId()),
                "/api/bookings", 201, "POST bookings (customer)");
        if (promotionApi != null) promotionApi.attributeBooking(saved.getBusinessId(), saved.getId(), email);   // ADS-01
        // They have their appointment: off the waiting list, and the slot held for them is spent.
        waitlistService.closeForBooking(saved.getBusinessId(), email, saved.getServiceId());

        // The code's use is taken now, with the booking. Counting it only at the till let
        // any number of customers book with a 5-use code, and the sixth payment was then
        // refused at the counter. A code used up in the meantime undoes the booking.
        if (saved.getPromoCode() != null && !saved.getPromoCode().isBlank()) {
            if (!promoApi.reserve(saved.getBusinessId(), saved.getPromoCode())) {
                appointmentRepository.delete(saved);
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This promo code has just been used up. Book without it or try another code.");
            }
            jdbcTemplate.update("UPDATE appointments SET promo_reserved = TRUE WHERE id = ?", saved.getId());
        }

        // UX-26: the points leave the balance with the booking. A balance spent in the meantime
        // undoes the booking, as a used-up promo code does.
        if (pointsToUse > 0) {
            try {
                loyaltyApi.reservePointsForBooking(
                        saved.getBusinessId(), saved.getClientId(), pointsToUse, saved.getId());
            } catch (RuntimeException e) {
                appointmentRepository.delete(saved);
                throw e;
            }
            jdbcTemplate.update("UPDATE appointments SET points_reserved = ?, points_value = ? WHERE id = ?",
                    pointsToUse, loyaltyApi.pointsWorth(pointsToUse), saved.getId());
        }

        // Gift card / wallet: the money is taken now, while the slot is held, not at the
        // till. A recurring series is the exception — twelve future visits are not charged
        // up front; each one is settled when it happens.
        BigDecimal prepaid = BigDecimal.ZERO;
        if (seriesId == null) {
            prepaid = prepayFromGiftCards(saved, email);
            if (prepaid.signum() > 0 && saved.getDepositAmount() != null
                    && saved.getDepositAmount().signum() > 0
                    && prepaid.compareTo(saved.getDepositAmount()) >= 0) {
                // The card already covers the deposit: asking for it again by card is a double charge.
                saved.setDepositPaid(true);
                saved = appointmentRepository.save(saved);
            }
        }

        // A referral pays out when the invited person actually books, not when they sign
        // up: a registration that never becomes a customer is not worth rewarding. This is
        // a no-op for everyone who was not referred, and it never throws.
        platformReferrals.qualifyOnFirstBooking(email, req.businessId());
        // #302/#111: a required deposit is taken now — from the saved card if there is one,
        // and otherwise through a checkout session the app opens immediately.
        // #115: one occurrence of a group does not collect its own deposit.
        //
        // createCart and the recurring-series builder both call this in a loop, and each
        // call used to take a deposit of its own — so a two-service visit produced two
        // separate charges on two appointment ids, and a twelve-week series produced
        // twelve. With a saved card every one of them went through silently, and the app,
        // which reports the FIRST appointment, named an id that did not match the charge
        // the customer could see in their statement.
        //
        // The group's caller collects once, for the total, against the first appointment —
        // see collectGroupDeposit.
        boolean grouped = visitId != null || seriesId != null;
        String depositCheckoutUrl = null;
        boolean depositDue = saved.getDepositAmount() != null && saved.getDepositAmount().signum() > 0
                && !saved.isDepositPaid();
        if (depositDue && !grouped) {
            depositCheckoutUrl = createDepositCheckout(saved, req.depositSuccessUrl(), req.depositCancelUrl(), email);
        }

        // #111: an unpaid deposit means an unconfirmed booking.
        //
        // This used to auto-confirm regardless, on the reasoning that holding the slot at
        // all was the protection. It is not: a salon that asks for a deposit is asking
        // precisely because a held slot with no money behind it is what it keeps losing. So
        // the booking sits at PENDING until the money arrives, and
        // DepositEnforcementService releases the slot if it does not.
        //
        // Only when the deposit was actually requested (PENDING_DEPOSIT). With no payment
        // provider configured, createDepositCheckout collects nothing — and a booking held
        // hostage for a payment the platform cannot take would never confirm at all.
        boolean heldForDeposit = depositDue
                && !saved.isDepositPaid()
                // A group is held for the deposit the group asks for once, after every item
                // exists — but only when a provider can take it. Without one, a two-service
                // visit or a weekly series was held PENDING and the sweep cancelled it.
                && ("PENDING_DEPOSIT".equals(saved.getPaymentStatus())
                        || (grouped && paymentService.isStripeEnabled()));
        if (heldForDeposit) {
            saved.setStatus("PENDING");
            // A grouped occurrence has not been asked for money yet — the group asks once,
            // after every item exists. Stamping it here starts the enforcement clock at the
            // right moment: the sweep measures from depositRequestedAt, and a booking that
            // is never stamped is never released.
            if (grouped) {
                saved.setPaymentStatus("PENDING_DEPOSIT");
                saved.setDepositRequestedAt(LocalDateTime.now());
            }
            saved = appointmentRepository.save(saved);
        }

        broadcast(saved); // push to the dashboard's live calendar (same topic admin bookings use)
        // Told what actually happened: "confirmed" on a booking that is one unpaid deposit
        // away from being cancelled is the message that generates the support email.
        notifyCustomer(saved, manualConfirm && !heldForDeposit ? "REQUESTED" : saved.getStatus());

        // #272: record which addons were selected, with a price/duration SNAPSHOT — an
        // addon's price changing later must never retroactively change what this
        // appointment was charged.
        for (Map<String, Object> addon : resolvedAddons) {
            jdbcTemplate.update(
                    "INSERT INTO appointment_addons (appointment_id, addon_id, addon_name, price, duration) VALUES (?,?,?,?,?)",
                    saved.getId(), addon.get("id"), addon.get("name"), addon.get("price"), addon.get("duration"));
        }

        Map<String, Object> resp = new HashMap<>();
        resp.put("id", saved.getPublicId());
        resp.put(INTERNAL_ID, saved.getId());
        resp.put("businessId", saved.getBusinessId());
        resp.put("serviceId", saved.getServiceId());
        resp.put("staffId", saved.getStaffId());
        resp.put("staffName", staffNameOf(saved.getStaffId()));
        resp.put("staffAutoAssigned", saved.isStaffAutoAssigned());
        resp.put("appointmentDate", saved.getAppointmentDate() != null ? saved.getAppointmentDate().toString() : "");
        resp.put("startTime", saved.getStartTime() != null ? saved.getStartTime().toString() : "");
        resp.put("endTime", saved.getEndTime() != null ? saved.getEndTime().toString() : "");
        resp.put("status", saved.getStatus());
        if (serviceMessage != null && !serviceMessage.isBlank()) {
            resp.put("messageToClient", serviceMessage);
        }
        resp.put("price", saved.getPrice());   // #272: reflects addon prices now folded in
        // What the code is worth on this booking, and what is left to pay. The discount
        // was only ever applied at the till, so a customer who entered a code saw the
        // full price everywhere until they were standing at the counter.
        java.math.BigDecimal discount = promoDiscountFor(saved);
        resp.put("promoCode", saved.getPromoCode());
        resp.put("promoDiscount", discount);
        java.math.BigDecimal pointsOff = pointsToUse > 0 ? loyaltyApi.pointsWorth(pointsToUse) : BigDecimal.ZERO;
        resp.put("pointsUsed", pointsToUse);
        resp.put("pointsDiscount", pointsOff);
        resp.put("priceAfterDiscount", saved.getPrice() == null
                ? null : saved.getPrice().subtract(discount).subtract(pointsOff).max(java.math.BigDecimal.ZERO));
        resp.put("depositAmount", saved.getDepositAmount() != null ? saved.getDepositAmount() : BigDecimal.ZERO);
        // Taken from the customer's gift card just now; the rest is paid at the salon.
        resp.put("prepaidAmount", prepaid);
        resp.put("depositPaid", saved.isDepositPaid());
        if (depositCheckoutUrl != null) {
            resp.put("depositCheckoutUrl", depositCheckoutUrl); // #302
        }
        if (saved.getSeriesId() != null) {
            resp.put("seriesId", saved.getSeriesId().toString()); // #278
        }
        if (saved.getVisitId() != null) {
            resp.put("visitId", saved.getVisitId().toString()); // #281
        }
        return resp;
    }

    /**
     * Cancel a booking that belongs to the authenticated customer. Ownership is
     * enforced by matching the appointment's clientEmail to the JWT subject, so a
     * customer can never cancel someone else's booking.
     */
    public Map<String, Object> cancel(String email, Long id) {
        return cancel(email, id, null, null);
    }

    /**
     * Cancel, and record why.
     *
     * <p>The salon could see that somebody had cancelled and never why, which is the half
     * that tells them anything: three "too expensive" in a week is a pricing problem,
     * three "booked somewhere else" is a competitor, and three "I picked the wrong time"
     * is a problem with the app itself.
     *
     * <p>Both arguments are optional — a customer who does not want to say still cancels.
     */
    public Map<String, Object> cancel(String email, Long id, String reason, String note) {
        Appointment appt = appointmentRepository
                .findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
        if (appt.getClientEmail() == null || !appt.getClientEmail().equalsIgnoreCase(email)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }
        BookingStateMachine.assertCanTransition(appt.getStatus(), "CANCELLED"); // #187
        if (appt.getVisitId() != null) {   // package or basket: the whole visit goes
            return cancelPackageVisit(email, appt, reason, note);   // FG-W3-01
        }

        // #308: BusinessPolicyApi.cancellationFee() has always computed the correct
        // late-cancellation fee (business's cancellation_window_hours + late_cancellation_fee)
        // but nothing ever called it — cancellation was unconditional, free, at any notice.
        // Cancellation itself always stays allowed (matching Fresha/Booksy); a late fee is
        // now computed and recorded on the appointment for the business to see/collect —
        // this does not auto-charge a stored card, which is a separate capability.
        // LR-09: hours of notice on the salon's clock — on UTC a Baku cancellation looked
        // four hours earlier than it was and could escape the late fee.
        long hoursBeforeStart = java.time.Duration.between(
                SalonClock.nowAt(jdbcTemplate, appt.getBusinessId()),
                LocalDateTime.of(appt.getAppointmentDate(), appt.getStartTime())).toHours();
        BigDecimal fee = businessPolicyApi.cancellationFee(appt.getBusinessId(), Math.max(0, hoursBeforeStart));
        if (fee.signum() > 0) {
            appt.setCancellationFee(fee);
        }

        appt.setStatus("CANCELLED");
        appt.setCancelledAt(LocalDateTime.now());
        appt.setCancelledBy("CUSTOMER");
        if (reason != null && !reason.isBlank()) {
            appt.setCancellationReason(trimTo(reason, 40));
        }
        if (note != null && !note.isBlank()) {
            appt.setCancellationNote(trimTo(note, 500));
        }
        Appointment saved = appointmentRepository.save(appt);
        log.info("Customer booking id={} cancelled by {}{}", saved.getId(), com.booksy.platform.LogMask.email(email),
                fee.signum() > 0 ? " (late-cancellation fee: " + fee + ")" : "");
        // FG-W6-02: settle the deposit and collect the fee per the salon's policy (never throws).
        BigDecimal feeCollected = cancellationFees.settle(saved.getId(), email, fee);
        broadcast(saved); // let the dashboard drop it from the live calendar in realtime
        notifyCustomer(saved, "CANCELLED");
        // #279: this cancellation just freed up a slot for this business/service/date —
        // tell anyone waiting for exactly that. Never lets a notification failure affect
        // the cancellation itself (see WaitlistService.onSlotFreed).
        waitlistService.onSlotFreed(saved.getBusinessId(), saved.getServiceId(), saved.getAppointmentDate(),
                saved.getStaffId(), saved.getStartTime());

        Map<String, Object> resp = new HashMap<>();
        resp.put("id", saved.getPublicId());
        resp.put("status", saved.getStatus());
        resp.put("cancellationFee", fee);
        resp.put("cancellationFeeCollected", feeCollected);
        resp.put("cancellationReason", saved.getCancellationReason());
        return resp;
    }

    /**
     * M-11: cancel a whole visit by its id: the same rules, fee and single notification as cancelling any one of its
     * bookings (that already takes the visit with it). 404 when the caller has no live booking in that visit.
     */
    public Map<String, Object> cancelVisit(String email, java.util.UUID visitId, String reason, String note) {
        List<Long> live = jdbcTemplate.queryForList(
                "SELECT id FROM appointments WHERE visit_id = ? AND client_email IS NOT NULL "
                + "AND LOWER(client_email) = LOWER(?) AND status IN ('PENDING', 'CONFIRMED') ORDER BY id",
                Long.class, visitId, email);
        if (live.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Visit not found");
        Appointment first = appointmentRepository.findById(live.get(0))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Visit not found"));
        BookingStateMachine.assertCanTransition(first.getStatus(), "CANCELLED");
        Map<String, Object> resp = cancelPackageVisit(email, first, reason, note);
        resp.put("visitId", visitId.toString());
        return resp;
    }

    /**
     * FG-W3-01: cancelling any segment of a package cancels the whole visit. The late fee is worked
     * out once, from the visit's first start, and settled on the lead segment (where the group
     * deposit was collected, so it temporarily carries the visit's whole deposit for the refund).
     */
    private Map<String, Object> cancelPackageVisit(String email, Appointment clicked, String reason, String note) {
        java.util.UUID visitId = clicked.getVisitId();
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM appointments WHERE visit_id = ? AND client_email IS NOT NULL "
                + "AND LOWER(client_email) = LOWER(?) AND status IN ('PENDING', 'CONFIRMED') ORDER BY id",
                Long.class, visitId, email);
        if (ids.isEmpty()) ids = List.of(clicked.getId());
        Long leadId = null;
        try {
            leadId = jdbcTemplate.queryForObject(
                    "SELECT id FROM appointments WHERE visit_id = ? AND package_lead ORDER BY id LIMIT 1",
                    Long.class, visitId);
        } catch (EmptyResultDataAccessException e) {
            leadId = ids.get(0);
        }
        LocalDateTime firstStart = null;
        for (Appointment a : appointmentRepository.findAllById(ids)) {
            LocalDateTime st = LocalDateTime.of(a.getAppointmentDate(), a.getStartTime());
            if (firstStart == null || st.isBefore(firstStart)) firstStart = st;
        }
        long hoursBeforeStart = java.time.Duration.between(
                SalonClock.nowAt(jdbcTemplate, clicked.getBusinessId()), firstStart).toHours();
        BigDecimal fee = businessPolicyApi.cancellationFee(clicked.getBusinessId(), Math.max(0, hoursBeforeStart));
        Appointment lead = null;
        for (Appointment a : appointmentRepository.findAllById(ids)) {
            a.setStatus("CANCELLED");
            a.setCancelledAt(LocalDateTime.now());
            a.setCancelledBy("CUSTOMER");
            if (reason != null && !reason.isBlank()) a.setCancellationReason(trimTo(reason, 40));
            if (note != null && !note.isBlank()) a.setCancellationNote(trimTo(note, 500));
            if (a.getId().equals(leadId) && fee.signum() > 0) a.setCancellationFee(fee);
            Appointment saved = appointmentRepository.save(a);
            if (saved.getId().equals(leadId)) lead = saved;
            broadcast(saved);
            waitlistService.onSlotFreed(saved.getBusinessId(), saved.getServiceId(), saved.getAppointmentDate(),
                saved.getStaffId(), saved.getStartTime());
        }
        if (lead == null) lead = appointmentRepository.findById(ids.get(0)).orElse(clicked);
        // The visit's deposit was charged as one payment against the lead: settle it as one.
        jdbcTemplate.update("UPDATE appointments SET deposit_amount = (SELECT COALESCE(SUM(deposit_amount), 0) "
                + "FROM appointments WHERE visit_id = ? AND deposit_paid) WHERE id = ? AND deposit_paid",
                visitId, lead.getId());
        BigDecimal feeCollected = cancellationFees.settle(lead.getId(), email, fee);
        log.info("Customer cancelled package visit {} ({} segments){}", visitId, ids.size(),
                fee.signum() > 0 ? " (late-cancellation fee: " + fee + ")" : "");
        notifyCustomer(lead, "CANCELLED");

        Map<String, Object> resp = new HashMap<>();
        resp.put("id", clicked.getPublicId());
        resp.put("status", "CANCELLED");
        resp.put("cancellationFee", fee);
        resp.put("cancellationFeeCollected", feeCollected);
        resp.put("cancellationReason", clicked.getCancellationReason());
        resp.put("cancelledSegments", ids.size());
        return resp;
    }

    /** Client-supplied text goes in a sized column; truncate rather than 500 on a long note. */
    private static String trimTo(String value, int max) {
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }

    /**
     * Reschedule the authenticated customer's own booking to a new date/time.
     * Business/service/staff stay the same; only the slot moves. Ownership is
     * enforced by clientEmail, and the slot is conflict-checked (excluding this
     * appointment itself).
     */
    public Map<String, Object> reschedule(String email, Long id, CustomerBookingRescheduleRequest req) {
        Appointment appt = appointmentRepository
                .findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
        if (appt.getClientEmail() == null || !appt.getClientEmail().equalsIgnoreCase(email)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }
        if (appt.getPackageServiceId() != null || (appt.getVisitId() != null && visitSize(appt.getVisitId()) > 1)) {
            // FG-W3-01: moving one segment would tear the visit apart; the whole package is re-planned
            // by cancelling and booking again.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A multi-service visit cannot be moved one part at a time. Cancel it and book a new time.");
        }

        LocalDate newDate = req.appointmentDate() != null
                ? TimeParsing.parseDate(req.appointmentDate(), "appointmentDate")
                : appt.getAppointmentDate();
        LocalTime newStart = appt.getStartTime();
        LocalTime newEnd = appt.getEndTime();
        if (req.startTime() != null) {
            newStart = TimeParsing.parseTime(req.startTime(), "startTime");
            // #189: the booking keeps its own length (service or stylist duration plus add-ons). The app's
            // endTime is ignored: it is computed from the base duration and stored a shorter visit than
            // the one the slot check validated, leaving the rest of the stylist's time bookable.
            if (appt.getStartTime() != null && appt.getEndTime() != null) {
                long durationMin = ChronoUnit.MINUTES.between(appt.getStartTime(), appt.getEndTime());
                newEnd = newStart.plusMinutes(durationMin);
            }
        }

        // Reject rescheduling into the past, on the salon's clock (LR-09).
        if (newDate != null && newStart != null) {
            LocalDateTime when = LocalDateTime.of(newDate, newStart);
            if (when.isBefore(SalonClock.nowAt(jdbcTemplate, appt.getBusinessId()))) {
                throw new com.booksy.platform.web.CodedStatusException(
                        HttpStatus.BAD_REQUEST, "Cannot reschedule to a time in the past", "BELOW_LEAD_TIME");
            }
        }

        // #187: a CANCELLED or COMPLETED booking cannot be rescheduled back into life.
        BookingStateMachine.assertCanTransition(appt.getStatus(), "CONFIRMED");

        final LocalDate oldDate = appt.getAppointmentDate();
        final LocalTime oldStart = appt.getStartTime();
        final LocalDate toDate = newDate;
        final LocalTime toStart = newStart;
        final LocalTime toEnd = newEnd;
        Appointment saved;
        try {
            // Lock, re-check and save in one transaction, like create: two moves (or a move and a new
            // booking) into the same stylist's day are serialised, so the check cannot go stale.
            saved = inTx(() -> {
                lockStaffDay(jdbcTemplate, appt.getStaffId(), toDate);
                checkRescheduleTarget(appt, email, toDate, toStart, toEnd);
                appt.setAppointmentDate(toDate);
                appt.setStartTime(toStart);
                appt.setEndTime(toEnd);
                appt.setStatus("CONFIRMED");
                return appointmentRepository.save(appt);
            });
        } catch (DataIntegrityViolationException e) {
            throw slotTaken();
        }
        return afterReschedule(saved, email, oldDate, oldStart, newDate, newStart);
    }

    private static com.booksy.platform.web.CodedStatusException slotTaken() {
        return new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                slotRefusal(com.booksy.booking.availability.SlotEngine.Reason.SLOT_TAKEN), "SLOT_TAKEN");
    }

    /** The reschedule target is a time the salon offers (the moved booking not blocking itself) and free. */
    private void checkRescheduleTarget(Appointment appt, String email, LocalDate newDate, LocalTime newStart,
                                       LocalTime newEnd) {
        long id = appt.getId();
        // The new time has to be one the salon offers, exactly as for a new booking —
        // otherwise moving a booking to 03:00 or onto the stylist's day off went through.
        if (newDate != null && newStart != null) {
            Appointment probe = new Appointment();
            probe.setBusinessId(appt.getBusinessId());
            probe.setServiceId(appt.getServiceId());
            probe.setStaffId(appt.getStaffId());
            probe.setAppointmentDate(newDate);
            probe.setStartTime(newStart);
            int addonMins = 0;
            try {
                Integer sum = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(SUM(duration), 0) FROM appointment_addons WHERE appointment_id = ?",
                        Integer.class, appt.getId());
                addonMins = sum == null ? 0 : sum;
            } catch (Exception e) {
                log.debug("Add-on minutes lookup failed for booking {}: {}", appt.getId(), e.toString());
            }
            // The booking being moved must not block its own new time.
            AvailabilityCalculationService.IGNORED_APPOINTMENTS.set(java.util.Set.of(appt.getId()));
            try {
                requireOfferedSlot(probe, null, clientService.isVipClient(appt.getBusinessId(), email), addonMins);
            } finally {
                AvailabilityCalculationService.IGNORED_APPOINTMENTS.remove();
            }
        }

        // Conflict check — exclude THIS appointment so moving within its own window is fine.
        if (appt.getStaffId() > 0 && newDate != null && newStart != null && newEnd != null) {
            Integer conflicts = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') AND id <> ? AND start_time < ? AND end_time > ?",
                    Integer.class, appt.getStaffId(), newDate, id, newEnd, newStart);
            if (conflicts != null && conflicts > 0) {
                throw slotTaken();
            }
        }
        // #282: same resource-capacity guard as create(), excluding this appointment's
        // own current reservation so moving within its own window is fine.
        if (appt.getResourceTypeId() != null && newDate != null && newStart != null && newEnd != null) {
            assertResourceCapacityAvailable(
                    appt.getResourceTypeId(), appt.getStaffId(), appt.getServiceId(), newDate, newStart, newEnd, id);
        }
    }

    private Map<String, Object> afterReschedule(Appointment saved, String email, LocalDate oldDate, LocalTime oldStart,
                                                LocalDate newDate, LocalTime newStart) {
        log.info("Customer booking id={} rescheduled by {}", saved.getId(), com.booksy.platform.LogMask.email(email));
        broadcast(saved);
        notifyCustomer(saved, "RESCHEDULED"); // #266: a reschedule notice, not a fresh confirmation
        // The time they left is free again: same flow as a cancellation for anyone waiting for it.
        if (oldDate != null && oldStart != null && (!oldDate.equals(newDate) || !oldStart.equals(newStart))) {
            waitlistService.onSlotFreed(saved.getBusinessId(), saved.getServiceId(), oldDate,
                    saved.getStaffId(), oldStart);
        }

        Map<String, Object> resp = new HashMap<>();
        resp.put("id", saved.getPublicId());
        resp.put("appointmentDate", saved.getAppointmentDate() != null ? saved.getAppointmentDate().toString() : "");
        resp.put("startTime", saved.getStartTime() != null ? saved.getStartTime().toString() : "");
        resp.put("endTime", saved.getEndTime() != null ? saved.getEndTime().toString() : "");
        resp.put("status", saved.getStatus());
        return resp;
    }

    /**
     * #282: block if every unit of {@code resourceTypeId} is already reserved for an
     * overlapping window. No-op when the service requires no resource
     * (resourceTypeId == null) — the vast majority of bookings.
     */
    /**
     * #302: create a Stripe Checkout session for JUST the deposit amount (never the
     * full price) and flip the appointment to PENDING_DEPOSIT so
     * {@link DepositEnforcementService} knows to watch it. A failure here must never
     * un-confirm the booking — the slot stays held either way; the caller just won't
     * get a checkout link and can retry via a future "pay my deposit" endpoint.
     *
     * <p>The flip to PENDING_DEPOSIT only happens when a real session URL came back.
     * With Stripe disabled (or a blank URL) the booking simply stays CONFIRMED with
     * the deposit recorded (#244) — no provider means no collectable deposit, so
     * nothing may auto-cancel the booking for non-payment either.
     */
    /**
     * Pay the FULL price of one booking, or of every service of one visit, online now.
     *
     * <p>One Stripe Checkout session covers them all (the webhook marks each appointment
     * paid from the session metadata). The customer must own every booking, none may be
     * paid or cancelled already, and Stripe must be on — otherwise 503, so a client that
     * somehow offered the option fails loudly instead of redirecting to a mock URL.
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Map<String, Object> payOnline(String email, List<Long> bookingIds, String successUrl, String cancelUrl) {
        if (!paymentService.isOnlineEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Online payment is not available");
        }
        List<Appointment> group = appointmentRepository.findAllById(bookingIds);
        if (group.isEmpty() || group.size() != bookingIds.size()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Appointment a : group) {
            if (a.getClientEmail() == null || !a.getClientEmail().equalsIgnoreCase(email)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
            }
            if (a.getBusinessId() != group.get(0).getBusinessId()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bookings are from different salons");
            }
            if ("PAID".equals(a.getPaymentStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking is already paid");
            }
            if ("CANCELLED".equalsIgnoreCase(a.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking was cancelled");
            }
            if (a.getPrice() != null) {
                // What the customer actually owes: the price after any promo, as at the till.
                total = total.add(a.getPrice().subtract(promoDiscountFor(a))
                        .subtract(pointsDiscountFor(a)).max(BigDecimal.ZERO));
            }
        }
        if (total.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing to pay for this booking");
        }
        Appointment first = group.get(0);
        String currency = "usd";
        try {
            String c = jdbcTemplate.queryForObject(
                    "SELECT currency FROM businesses WHERE id = ?", String.class, first.getBusinessId());
            if (c != null && !c.isBlank()) currency = c.toLowerCase();
        } catch (Exception ignored) { /* unknown business - fall back to usd */ }
        String safeSuccess = redirectUrlValidator.sanitize(successUrl);
        String safeCancel = redirectUrlValidator.sanitize(cancelUrl);
        List<Long> ids = group.stream().map(Appointment::getId).toList();
        String url = paymentService.createCheckoutSession(first.getId(), first.getBusinessId(), total, currency,
                safeSuccess, safeCancel, email, null, ids);
        Map<String, Object> out = new HashMap<>();
        out.put("checkoutUrl", url);
        out.put("amount", total);
        out.put("currency", currency.toUpperCase());
        return out;
    }

    /**
     * A fresh checkout session for a deposit that is still owed.
     *
     * The session created at booking time was returned once, in the create response, and
     * nowhere else. A customer who dismissed it — or closed the app, or came back the next
     * day — had no way back to it, and the booking sat unconfirmed until
     * DepositEnforcementService cancelled it. Stripe sessions expire anyway, so handing
     * back the old URL would not have worked; this makes a new one.
     */
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> depositCheckout(String email, Long bookingId) {
        Appointment appt = appointmentRepository.findById(bookingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
        if (appt.getClientEmail() == null || !appt.getClientEmail().equalsIgnoreCase(email)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }
        if (appt.getDepositAmount() == null || appt.getDepositAmount().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking does not require a deposit");
        }
        if (appt.isDepositPaid()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This deposit is already paid");
        }
        String url = createDepositCheckout(appt, null, null, email);
        Map<String, Object> out = new HashMap<>();
        out.put("bookingId", appt.getPublicId());
        out.put("depositAmount", appt.getDepositAmount());
        // #109: no URL and a paid deposit means the saved card covered it — the customer
        // asked for a payment page and does not need one. Answering 503 here, as this did
        // before the saved-card path existed, would report a failure for money that has
        // just been taken successfully.
        if (url == null && appt.isDepositPaid()) {
            out.put("depositPaid", true);
            out.put("depositCheckoutUrl", null);
            return out;
        }
        if (url == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Online deposit payment is not available right now. Please contact the salon.");
        }
        out.put("depositPaid", false);
        out.put("depositCheckoutUrl", url);
        return out;
    }

    /**
     * Take the deposit off the customer's saved card, without showing them anything.
     *
     * <p>This is the whole point of saving a card: no browser, no redirect, no re-typing.
     * The charge is merchant-initiated, so the salon's Stripe account is the destination
     * and the platform fee comes off it — {@code PaymentSplitService} decides both.
     *
     * <p>Returns false for every outcome that is not "paid", and the caller then builds a
     * Checkout session as before. That covers a declined card, a card the bank wants
     * authenticated (Checkout runs 3-D Secure itself, which is the simplest correct answer
     * until the app can confirm an intent in place), and Stripe being unreachable. Failing
     * over to a payment page is always better than failing the booking.
     */
    private boolean chargeStoredCard(Appointment saved, String email) {
        if (email == null || email.isBlank() || !savedCards.hasSavedCard(email)) return false;
        try {
            Map<String, Object> result = savedCards.chargeSaved(
                    email, saved.getId(), saved.getDepositAmount(), null);
            if (!Boolean.TRUE.equals(result.get("paid"))) {
                log.info("Deposit for booking {} not taken from the saved card ({}) — falling back to checkout",
                        saved.getId(), result.get("status"));
                return false;
            }

            // Mirrors what the checkout.session.completed webhook writes for a deposit, so
            // a booking paid this way is indistinguishable from one paid through the page.
            // Done here rather than left to a webhook because the answer is already known:
            // waiting for payment_intent.succeeded would leave the customer looking at
            // "deposit due" on a booking they have just paid for.
            saved.setDepositPaid(true);
            saved.setPaymentStatus("PENDING");
            // #111: the deposit is what confirms the booking. Paying it from the Activity
            // screen — a booking already sitting at PENDING — has to promote it, or the
            // customer pays and the sweep cancels the slot anyway.
            if ("PENDING".equals(saved.getStatus())) {
                BookingStateMachine.assertCanTransition(saved.getStatus(), "CONFIRMED");
                saved.setStatus("CONFIRMED");
            }
            appointmentRepository.save(saved);

            // stripe_payment_intent is a column the entity does not map — the webhook writes
            // it the same way. Kept because a refund needs the intent to refund against.
            Object intentId = result.get("paymentIntentId");
            if (intentId != null) {
                jdbcTemplate.update("UPDATE appointments SET stripe_payment_intent = ? WHERE id = ?",
                        String.valueOf(intentId), saved.getId());
            }

            log.info("Deposit for booking {} taken from a saved card ({})", saved.getId(), result.get("status"));
            return true;
        } catch (Exception e) {
            // Never fatal: the fallback is the page the customer would have seen anyway.
            log.warn("Saved-card deposit for booking {} failed, falling back to checkout: {}",
                    saved.getId(), e.getMessage());
            return false;
        }
    }

    /**
     * #115: one deposit for a whole visit or series.
     *
     * <p>Charged against the first appointment — the one the app reports back and the one
     * the customer will quote — for the sum of every item's deposit. What used to happen
     * instead was a charge per item: two services meant two PaymentIntents on two ids, a
     * twelve-week series meant twelve, and since a saved card is charged without a prompt,
     * nobody found out until they read a statement.
     *
     * <p>When it succeeds, every appointment in the group is marked paid — they were all
     * held at PENDING and DepositEnforcementService would otherwise cancel the siblings
     * minutes after the money arrived.
     *
     * <p>When it does not, one checkout session covers the same total, and the group id
     * travels in the session metadata so the webhook can release the whole group at once.
     *
     * @return the checkout URL when the customer still has to pay, null when it is settled
     *         or when there is nothing to collect
     */
    private String collectGroupDeposit(List<Long> appointmentIds, String email,
                                       String successUrl, String cancelUrl) {
        if (appointmentIds.isEmpty()) return null;
        List<Appointment> group = appointmentRepository.findAllById(appointmentIds);
        BigDecimal total = group.stream()
                .map(a -> a.getDepositAmount() == null ? BigDecimal.ZERO : a.getDepositAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() <= 0) return null;

        Appointment first = group.stream()
                .filter(a -> a.getId().equals(appointmentIds.get(0)))
                .findFirst()
                .orElse(group.get(0));

        // The charge is for the group, so the first appointment temporarily carries the
        // whole amount: chargeStoredCard and createDepositCheckout both read
        // depositAmount, and asking for one item's share would collect a fraction of what
        // is owed. Its own share is restored below, whatever the outcome.
        BigDecimal ownShare = first.getDepositAmount();
        first.setDepositAmount(total);
        try {
            if (chargeStoredCard(first, email)) {
                markGroupDepositPaid(appointmentIds);
                return null;
            }
            return createDepositCheckout(first, successUrl, cancelUrl, email);
        } finally {
            // Re-read: chargeStoredCard and createDepositCheckout both save it, so the
            // in-memory object is stale and writing the old amount back over the top would
            // undo their status changes.
            appointmentRepository.findById(first.getId()).ifPresent(fresh -> {
                fresh.setDepositAmount(ownShare);
                appointmentRepository.save(fresh);
            });
        }
    }

    /** Every appointment in a group, settled together. */
    private void markGroupDepositPaid(List<Long> appointmentIds) {
        for (Appointment a : appointmentRepository.findAllById(appointmentIds)) {
            a.setDepositPaid(true);
            a.setPaymentStatus("PENDING");
            if ("PENDING".equals(a.getStatus())) {
                a.setStatus("CONFIRMED");
            }
            appointmentRepository.save(a);
        }
    }

    private String createDepositCheckout(Appointment saved, String successUrl, String cancelUrl, String email) {
        if (!paymentService.isStripeEnabled()) {
            log.info("Stripe disabled — deposit for booking {} is recorded but not enforced", saved.getId());
            return null;
        }

        // #109: the card the customer already saved, before falling back to a web page.
        // SavedCardService could charge off-session since it was written and nothing ever
        // called it, so every deposit — including one from somebody who had saved a card
        // precisely to avoid this — opened Stripe Checkout in a browser.
        //
        // Returning null here is what tells the caller no page is needed: the deposit is
        // already paid, and both callers read that off the appointment.
        if (chargeStoredCard(saved, email)) return null;

        try {
            String currency = "usd";
            try {
                String c = jdbcTemplate.queryForObject(
                        "SELECT currency FROM businesses WHERE id = ?", String.class, saved.getBusinessId());
                if (c != null && !c.isBlank()) currency = c.toLowerCase();
            } catch (Exception ignored) { /* unknown business — fall back to usd */ }

            String safeSuccess = redirectUrlValidator.sanitize(successUrl);
            String safeCancel = redirectUrlValidator.sanitize(cancelUrl);

            String url = paymentService.createCheckoutSession(saved.getId(), saved.getBusinessId(),
                    saved.getDepositAmount(), currency, safeSuccess, safeCancel, email, "deposit");

            if (url == null || url.isBlank()) {
                log.warn("Deposit checkout for booking {} returned no URL — deposit recorded, not enforced",
                        saved.getId());
                return null;
            }

            saved.setPaymentStatus("PENDING_DEPOSIT");
            saved.setDepositRequestedAt(LocalDateTime.now());
            appointmentRepository.save(saved);
            return url;
        } catch (Exception ex) {
            log.error("Failed to create deposit checkout for appointment {}: {}", saved.getId(), ex.getMessage());
            return null;
        }
    }

    private void assertResourceCapacityAvailable(
            Long resourceTypeId, long staffId, long serviceId, LocalDate date, LocalTime start, LocalTime end,
            Long excludeAppointmentId) {
        if (resourceTypeId == null || date == null || start == null || end == null) {
            return;
        }
        Integer quantity;
        try {
            quantity = jdbcTemplate.queryForObject(
                    "SELECT quantity FROM resource_types WHERE id = ? AND is_active = true",
                    Integer.class, resourceTypeId);
        } catch (EmptyResultDataAccessException e) {
            quantity = null;
        }
        if (quantity == null || quantity <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "The required resource is not available for this business");
        }
        // #280/#282 interaction: count DISTINCT OTHER SESSIONS (staff + service + exact
        // time window), not raw rows — a class of N participants joining the SAME
        // session shares ONE room reservation, not N, so this session's own rows are
        // excluded: joining an existing class must never look like it's consuming a
        // fresh unit of the resource. A brand-new session (or a normal, non-class
        // booking, which can never share a session with anything else because the
        // staff-conflict check already forbids two rows with an identical window) is
        // unaffected — there's nothing of its own to exclude.
        Integer reserved = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT (staff_id, service_id, start_time, end_time)) FROM appointments "
                        + "WHERE resource_type_id = ? AND appointment_date = ? "
                        + "AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') AND id <> ? AND start_time < ? AND end_time > ? "
                        + "AND NOT (staff_id = ? AND service_id = ? AND start_time = ? AND end_time = ?)",
                Integer.class, resourceTypeId, date, excludeAppointmentId != null ? excludeAppointmentId : -1L, end,
                start, staffId, serviceId, start, end);
        if (reserved != null && reserved >= quantity) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "The required resource is fully booked for this time");
        }
    }

    /**
     * Push an appointment change to the dashboard's live calendar over WebSocket,
     * using the same topics the admin BookingController publishes to, so a booking
     * made from the customer app appears without a manual refresh.
     */
    /** True while an after-commit callback runs, so what it triggers is sent now, not queued again. */
    private static final ThreadLocal<Boolean> IN_AFTER_COMMIT = ThreadLocal.withInitial(() -> false);

    /** Inside a transaction a booking's side effects wait for the commit (a rollback must send nothing). */
    private static boolean deferToCommit(Runnable r) {
        if (!IN_AFTER_COMMIT.get()
                && org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            IN_AFTER_COMMIT.set(true);
                            try { r.run(); } finally { IN_AFTER_COMMIT.set(false); }
                        }
                    });
            return true;
        }
        return false;
    }

    private void broadcast(Appointment appt) {
        if (appt == null) {
            return;
        }
        if (deferToCommit(() -> broadcast(appt))) return;
        if (appointmentTopics != null) appointmentTopics.publish(appt);
        else com.booksy.booking.service.AppointmentTopics.legacy(messagingTemplate, appt);
    }

    /**
     * Fire the same booking notification the admin BookingController sends, so a
     * self-service booking made from the customer app also reaches the salon (and
     * the client). Fire-and-forget inside NotificationClient — a notification
     * failure never breaks the booking. staffName/businessName are left null and
     * resolved downstream, matching the admin path.
     */
    private void notifyCustomer(Appointment appt, String kind) {
        if (appt == null) {
            return;
        }
        if (deferToCommit(() -> notifyCustomer(appt, kind))) return;
        // FG-W3-01: one message per package visit, sent for its lead segment, naming the package
        // and spanning the whole visit; the other segments stay quiet.
        if (appt.getPackageServiceId() != null) {
            if (!appt.isPackageLead()) return;
            notifyPackageVisit(appt, kind);
            return;
        }
        String formLink = "CONFIRMED".equals(kind) && consentForms != null ? consentForms.fillLinkForAppointment(appt.getId()) : null;
        BookingNotification n = new BookingNotification(
                appt.getId(), appt.getClientEmail(), appt.getClientName(), null,
                appt.getServiceName(), null, null,
                appt.getAppointmentDate(), appt.getStartTime(), appt.getEndTime(), appt.getPrice(),
                appt.getPreferredLocale(), !kind.equals("CANCELLED") && !kind.equals("RESCHEDULED") ? serviceMessageOf(appt.getServiceId()) : null,
                null, formLink).byCustomer();   // their own action: e-mail, no push to their own phone
        switch (kind) {
            case "CANCELLED" -> bookingNotifications.bookingCancelled(n);
            case "RESCHEDULED" -> bookingNotifications.bookingRescheduled(n);   // #266
            case "REQUESTED" -> bookingNotifications.bookingPending(n);   // manual confirmation: "waiting for the salon"
            default -> bookingNotifications.bookingConfirmed(n);
        }
        alertSalon(appt, kind);
    }

    /** FG-W3-01: the visit-wide confirmation / cancellation for a package, sent once. */
    private void notifyPackageVisit(Appointment lead, String kind) {
        String name = lead.getServiceName();
        java.time.LocalTime from = lead.getStartTime();
        java.time.LocalTime to = lead.getEndTime();
        BigDecimal total = lead.getPrice();
        try {
            name = jdbcTemplate.queryForObject("SELECT name FROM services WHERE id = ?", String.class,
                    lead.getPackageServiceId());
            if (lead.getVisitId() != null) {
                Map<String, Object> agg = jdbcTemplate.queryForMap(
                        "SELECT MIN(start_time) AS s, MAX(end_time) AS e, SUM(COALESCE(price, 0)) AS p "
                        + "FROM appointments WHERE visit_id = ?", lead.getVisitId());
                if (agg.get("s") instanceof java.sql.Time t) from = t.toLocalTime();
                if (agg.get("e") instanceof java.sql.Time t) to = t.toLocalTime();
                if (agg.get("p") instanceof BigDecimal p) total = p;
            }
        } catch (Exception e) {
            log.warn("Package visit summary for booking {} failed: {}", lead.getId(), e.toString());
        }
        BookingNotification n = new BookingNotification(
                lead.getId(), lead.getClientEmail(), lead.getClientName(), null,
                name, null, null, lead.getAppointmentDate(), from, to, total,
                lead.getPreferredLocale(),
                !kind.equals("CANCELLED") && !kind.equals("RESCHEDULED") ? serviceMessageOf(lead.getPackageServiceId()) : null,
                null, null).byCustomer();
        switch (kind) {
            case "CANCELLED" -> bookingNotifications.bookingCancelled(n);
            case "RESCHEDULED" -> bookingNotifications.bookingRescheduled(n);
            case "REQUESTED" -> bookingNotifications.bookingPending(n);
            default -> bookingNotifications.bookingConfirmed(n);
        }
        alertSalon(lead, kind);
    }

    /**
     * LR-01: the salon is emailed about what the customer did themselves (this service is the
     * customer's path only — the hub's own bookings never get here). Sent after the commit when
     * a transaction is open, so the notification thread sees the saved rows.
     */
    private void alertSalon(Appointment appt, String kind) {
        if (appt.getId() == null) {
            return;
        }
        String alertKind = switch (kind) {
            case "CANCELLED" -> com.booksy.notification.api.SalonBookingAlert.CANCELLED;
            case "RESCHEDULED" -> com.booksy.notification.api.SalonBookingAlert.RESCHEDULED;
            case "REQUESTED" -> com.booksy.notification.api.SalonBookingAlert.PENDING;
            default -> com.booksy.notification.api.SalonBookingAlert.NEW;
        };
        com.booksy.notification.api.SalonBookingAlert alert = new com.booksy.notification.api.SalonBookingAlert(
                appt.getId(), appt.getBusinessId(), alertKind, appt.getClientName(), appt.getServiceName(),
                appt.getStaffId(), appt.getAppointmentDate(), appt.getStartTime(), appt.getEndTime(), appt.getPrice(),
                "CANCELLED".equals(kind) ? cancelTextOf(appt) : null);
        Runnable send = () -> bookingNotifications.salonAlert(alert);
        if (!IN_AFTER_COMMIT.get() && org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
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
    }

    /**
     * "Running late": the customer tells the salon they will arrive {@code minutes} late. Stored on
     * the booking (so the hub reads it) and sent to the salon as a SALON_LATE alert. Only the
     * caller's own, still-standing booking, and only on its day: a note for next week is noise.
     */
    public Map<String, Object> markLate(String email, Long id, int minutes) {
        if (minutes < 1 || minutes > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minutes must be between 1 and 120");
        }
        Appointment appt = appointmentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
        if (appt.getClientEmail() == null || !appt.getClientEmail().equalsIgnoreCase(email)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }
        String st = appt.getStatus() == null ? "" : appt.getStatus().toUpperCase(java.util.Locale.ROOT);
        if (st.equals("CANCELLED") || st.equals("COMPLETED") || st.equals("NO_SHOW")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking is not upcoming");
        }
        java.time.LocalDate today = SalonClock.nowAt(jdbcTemplate, appt.getBusinessId()).toLocalDate();
        if (!today.equals(appt.getAppointmentDate())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You can tell the salon you are late on the day of the booking");
        }
        jdbcTemplate.update("UPDATE appointments SET late_minutes = ?, late_noted_at = NOW(), updated_at = NOW() WHERE id = ?",
                minutes, id);
        appt.setLateMinutes(minutes);
        com.booksy.notification.api.SalonBookingAlert alert = new com.booksy.notification.api.SalonBookingAlert(
                appt.getId(), appt.getBusinessId(), com.booksy.notification.api.SalonBookingAlert.LATE,
                appt.getClientName(), appt.getServiceName(), appt.getStaffId(), appt.getAppointmentDate(),
                appt.getStartTime(), appt.getEndTime(), appt.getPrice(), String.valueOf(minutes));
        bookingNotifications.salonAlert(alert);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("id", appt.getId());
        out.put("lateMinutes", minutes);
        return out;
    }

    /**
     * "When do I leave": minutes until the booking starts (salon-local clock) and, when the caller sends
     * their position, the straight-line distance to the salon and a rough travel time (city average
     * 25 km/h) with a leave-by time. Own booking only.
     */
    public Map<String, Object> eta(String email, Long id, Double lat, Double lng) {
        Appointment appt = appointmentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
        if (appt.getClientEmail() == null || !appt.getClientEmail().equalsIgnoreCase(email)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }
        if (appt.getAppointmentDate() == null || appt.getStartTime() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking has no start time");
        }
        java.time.LocalDateTime now = SalonClock.nowAt(jdbcTemplate, appt.getBusinessId());
        java.time.LocalDateTime starts = java.time.LocalDateTime.of(appt.getAppointmentDate(), appt.getStartTime());
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("bookingId", appt.getId());
        out.put("status", appt.getStatus());
        out.put("startsAt", starts.toString());
        out.put("minutesUntilStart", java.time.Duration.between(now, starts).toMinutes());
        out.put("lateMinutes", appt.getLateMinutes());
        List<Map<String, Object>> biz = jdbcTemplate.queryForList(
                "SELECT name, address, latitude, longitude FROM businesses WHERE id = ?", appt.getBusinessId());
        Double sLat = null;
        Double sLng = null;
        if (!biz.isEmpty()) {
            out.put("salonName", biz.get(0).get("name"));
            out.put("salonAddress", biz.get(0).get("address"));
            sLat = biz.get(0).get("latitude") instanceof Number n ? n.doubleValue() : null;
            sLng = biz.get(0).get("longitude") instanceof Number n ? n.doubleValue() : null;
        }
        out.put("salonLatitude", sLat);
        out.put("salonLongitude", sLng);
        out.put("distanceKm", null);
        out.put("travelMinutes", null);
        out.put("leaveBy", null);
        if (lat != null && lng != null && sLat != null && sLng != null) {
            double km = Math.round(haversineKm(lat, lng, sLat, sLng) * 10d) / 10d;
            int travel = travelMinutes(km);
            out.put("distanceKm", km);
            out.put("travelMinutes", travel);
            out.put("leaveBy", starts.minusMinutes(travel).toString());
        }
        return out;
    }

    static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6371d * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** City average of 25 km/h, at least one minute. */
    static int travelMinutes(double km) {
        return Math.max(1, (int) Math.ceil(km / 25d * 60d));
    }

    /** The customer's own words when they gave any; a reason code (e.g. CHANGE_OF_PLANS) is not shown. */
    private static String cancelTextOf(Appointment appt) {
        if (appt.getCancellationNote() != null && !appt.getCancellationNote().isBlank()) {
            return appt.getCancellationNote();
        }
        String r = appt.getCancellationReason();
        return r == null || r.isBlank() || r.matches("[A-Z0-9_]+") ? null : r;
    }

    private String serviceMessageOf(Long serviceId) {
        try {
            java.util.List<String> m = jdbcTemplate.queryForList(
                    "SELECT message_to_client FROM services WHERE id = ?", String.class, serviceId);
            return m.isEmpty() ? null : m.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    /** The customer's chosen language, or null if they never chose one. */
    private String preferredLocaleOf(String email) {
        try {
            java.util.List<String> found = jdbcTemplate.queryForList(
                    "SELECT preferred_locale FROM users WHERE LOWER(email) = LOWER(?)", String.class, email);
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private String phoneOfUser(String email) {
        try {
            java.util.List<String> phones = jdbcTemplate.queryForList(
                    "SELECT phone FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", String.class, email);
            return phones == null || phones.isEmpty() || phones.get(0) == null || phones.get(0).isBlank()
                    ? null : phones.get(0);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** The account holder's name, or the email's local part when they have not given one yet. */
    private String nameOfUser(String email) {
        try {
            java.util.List<String> names = jdbcTemplate.queryForList(
                    "SELECT TRIM(CONCAT(COALESCE(first_name, ''), ' ', COALESCE(last_name, ''))) "
                    + "FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", String.class, email);
            if (!names.isEmpty() && names.get(0) != null && !names.get(0).isBlank()) return names.get(0);
        } catch (Exception ignored) {
            // Fall through to the email: a missing name must not stop a booking.
        }
        int at = email == null ? -1 : email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }
}
