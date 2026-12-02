package com.booksy.booking.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "appointments")
@Getter
@Setter
@ToString
@NoArgsConstructor
@AllArgsConstructor
public class Appointment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @JsonIgnore
    private Long id;

    /** Opaque identifier exposed to clients (JSON "id"); the numeric id never leaves the API. */
    @Column(name = "public_id", nullable = false, updatable = false)
    @JsonIgnore
    private java.util.UUID publicId;

    @PrePersist
    void assignPublicId() {
        if (publicId == null) publicId = java.util.UUID.randomUUID();
    }

    // #116 / #127: BIGINT keys with real FKs (V18), consistent with every other module.
    // staff_id / service_id are nullable at the DB level (unassigned booking / removed
    // service); the primitive getters return 0 for a SQL NULL, which is the same
    // "unassigned" sentinel the code has always used on the read path.
    @Column(name = "business_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) // JSON: public UUID
    private long businessId;

    @Column(name = "staff_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) // JSON: public UUID
    private long staffId;

    @Column(name = "client_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.CLIENT) // JSON: public UUID
    private Long clientId;

    @Column(name = "service_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) // JSON: public UUID
    // nullable column (legacy rows): a primitive made Hibernate throw on load, which poisoned the caller's tx
    private Long serviceId;

    @Column(name = "appointment_date", nullable = false)   // #129
    private LocalDate appointmentDate;

    @Column(name = "start_time", nullable = false)         // #129
    private LocalTime startTime;

    @Column(name = "end_time", nullable = false)           // #129
    private LocalTime endTime;

    @Column(nullable = false)                              // #129
    private String status; // PENDING, CONFIRMED, COMPLETED, CANCELLED

    @Column(name = "service_name")
    private String serviceName;

    @Column(name = "client_name")
    private String clientName;

    @Column(name = "client_email")
    private String clientEmail;

    @Column(name = "client_phone")
    private String clientPhone;

    @Column(name = "payment_status")
    // A booking that has not been paid for is pending payment. Left null, it was invisible
    // to every query that asks what is still owed — salon-hub's "TO BE SETTLED" list
    // matched nothing at all (V77).
    private String paymentStatus = "PENDING";

    private String color;

    private String notes;

    // FG-W3-02: a mobile (at-home) service — the address the customer gave, and the salon's
    // travel fee, which is already part of price.
    @Column(name = "client_address")
    private String clientAddress;

    @Column(name = "travel_fee")
    private BigDecimal travelFee;

    /** FG-W4-01: read-only, set from the query (allergy note or patch-test date); not a column. */
    @jakarta.persistence.Transient
    private boolean clientAlert;

    // customer-app: what they said they would pay with when booking (SALON / GIFT_CARD /
    // WALLET), and the card they named if it was a gift card.
    @Column(name = "payment_preference")
    private String paymentPreference;

    @Column(name = "gift_card_code")
    private String giftCardCode;

    // Taken from gift cards when the booking was made (V114) and not put back. Read-only:
    // written through appointment_prepayments, never through this entity.
    @org.hibernate.annotations.Formula("(SELECT COALESCE(SUM(p.amount), 0) FROM appointment_prepayments p "
            + "WHERE p.appointment_id = id AND p.refunded_at IS NULL)")
    private BigDecimal prepaidAmount;

    public BigDecimal getPrepaidAmount() { return prepaidAmount == null ? BigDecimal.ZERO : prepaidAmount; }

    // UX-26: money value of the loyalty points the customer spent when booking, while the till
    // has not yet applied them (V124). The till takes this off what is due; the backend applies
    // the points itself at checkout. Read-only.
    @org.hibernate.annotations.Formula("(SELECT CASE WHEN a2.points_reserved > 0 AND NOT a2.points_settled "
            + "AND NOT a2.points_released THEN a2.points_value ELSE 0 END FROM appointments a2 WHERE a2.id = id)")
    private BigDecimal pointsDiscount;

    public BigDecimal getPointsDiscount() { return pointsDiscount == null ? BigDecimal.ZERO : pointsDiscount; }

    // What the till took for this visit, net of tip — filled by the manager-app reads so a
    // refund offers what was paid (a promo makes it less than the price). Not a column.
    @jakarta.persistence.Transient
    private BigDecimal paidAmount;

    private BigDecimal price;

    /**
     * FIXED / FROM / RANGE: how to read {@link #price}. For FROM / RANGE it is the minimum until the
     * visit is paid (then FIXED: the till's final price). Read from the service; not a column.
     */
    @jakarta.persistence.Transient
    private String priceType;

    /** The upper end of a RANGE price while not yet paid; null otherwise. Not a column. */
    @jakarta.persistence.Transient
    private BigDecimal priceMax;

    public String getPriceType() { return priceType; }
    public void setPriceType(String priceType) { this.priceType = priceType; }
    public BigDecimal getPriceMax() { return priceMax; }
    public void setPriceMax(BigDecimal priceMax) { this.priceMax = priceMax; }

    /**
     * What this would have cost without the salon's offer. Null when none was running.
     *
     * Written at the moment the booking is priced rather than derived later: comparing
     * against today's service price would let a March price rise rewrite what a January
     * sale appears to have cost.
     */
    @Column(name = "list_price")
    private BigDecimal listPrice;

    @Column(name = "cancellation_fee")   // #308
    private BigDecimal cancellationFee;

    /**
     * Why it was cancelled. The salon saw that somebody had cancelled and never why,
     * which is the half worth having: three "too expensive" in a week is a pricing
     * problem, three "booked somewhere else" is a competitor, and three "I picked the
     * wrong time" is a problem with the app.
     *
     * A short code the client picks from, plus whatever they chose to type.
     */
    @Column(name = "cancellation_reason")
    private String cancellationReason;

    @Column(name = "cancellation_note")
    private String cancellationNote;

    /** CUSTOMER, SALON or SYSTEM. A salon cancelling on a customer is not the same event. */
    @Column(name = "cancelled_by")
    private String cancelledBy;

    /** A-25: web | hub | admin | api — set once at creation; NULL for bookings older than V142. */
    @Column(name = "booking_source", updatable = false)
    private String bookingSource;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    /** "Running late": minutes the customer said they will be late by, and when they said so. */
    @Column(name = "late_minutes")
    private Integer lateMinutes;

    @Column(name = "late_noted_at")
    private LocalDateTime lateNotedAt;

    // #244: these columns have existed since V41 (deposit_amount DECIMAL NOT NULL
    // DEFAULT 0, deposit_paid BOOLEAN NOT NULL DEFAULT false) — the entity never had
    // Java fields for them, so nothing could ever read or write either one.
    @Column(name = "deposit_amount")
    private BigDecimal depositAmount = BigDecimal.ZERO;

    @Column(name = "deposit_paid")
    private boolean depositPaid = false;

    // #302: when the deposit checkout session was created — the enforcement job's
    // expiry window is measured from here.
    @Column(name = "deposit_requested_at")
    private LocalDateTime depositRequestedAt;

    @Column(name = "reminder_sent")   // #241
    private boolean reminderSent = false;

    @Column(name = "preferred_locale")   // #306
    private String preferredLocale = "";   // unknown: emails use the salon country's language

    @Column(name = "series_id")   // #278: shared across every occurrence of a recurring booking, else null
    private java.util.UUID seriesId;

    @Column(name = "staff_auto_assigned")   // true when the system picked the master ("any master")
    private boolean staffAutoAssigned;

    @Column(name = "visit_id")   // #281: shared across every service booked in one multi-service visit, else null
    private java.util.UUID visitId;

    // FG-W3-01: a segment of a package visit (null/false for an ordinary booking).
    @Column(name = "package_service_id")
    @JsonIgnore
    private Long packageServiceId;

    @Column(name = "package_step")
    private Integer packageStep;

    @Column(name = "package_party")
    private Integer packageParty;

    @Column(name = "package_lead", nullable = false)
    private boolean packageLead = false;

    @Column(name = "guest_name")
    private String guestName;

    /** JSON snapshot of the customer's answers: [{"question": "...", "answer": "..."}]. */
    @Column(name = "client_answers")
    private String clientAnswers;

    /** Snapshot of the service allowing parallel clients, so V125's exclusion constraint can exempt the row. */
    @Column(name = "allows_parallel", nullable = false)
    private boolean allowsParallel = false;

    /** Salon override: saved despite schedule conflicts, after a confirm by a user with BOOKING_OVERRIDE (V129). */
    @Column(name = "override_applied", nullable = false)
    private boolean overrideApplied = false;

    @Column(name = "override_reason")
    private String overrideReason;

    @Column(name = "override_by")
    private Long overrideBy;

    @Column(name = "override_by_name")
    private String overrideByName;

    @Column(name = "override_at")
    private LocalDateTime overrideAt;

    @Column(name = "promo_code")   // customer-app: the code the customer booked with, applied at checkout (#303)
    private String promoCode;

    @Column(name = "resource_type_id")   // #282: which shared physical resource this appointment reserved, if any
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.RESOURCE_TYPE) // JSON: public UUID
    private Long resourceTypeId;

    // #280: snapshot of the service's isClass flag, so the no_overlap_booking
    // exclusion constraint (V68) can exempt this row — a GiST WHERE predicate can't
    // reference another table's column, so it has to live on appointments itself.
    @Column(name = "is_class", nullable = false)
    private boolean isClass = false;

    public Appointment(Long id, long businessId, long staffId, Long clientId, long serviceId, LocalDate appointmentDate, LocalTime startTime, LocalTime endTime, String status) {
        this.id = id;
        this.businessId = businessId;
        this.staffId = staffId;
        this.clientId = clientId;
        this.serviceId = serviceId;
        this.appointmentDate = appointmentDate;
        this.startTime = startTime;
        this.endTime = endTime;
        this.status = status;
    }

    // Explicit methods for environments where Lombok annotation processing is disabled.
    public void setId(Long id) { this.id = id; }
    public void setBusinessId(long businessId) { this.businessId = businessId; }
    public void setStaffId(long staffId) { this.staffId = staffId; }
    public void setClientId(Long clientId) { this.clientId = clientId; }
    public void setServiceId(long serviceId) { this.serviceId = serviceId; }
    public void setAppointmentDate(LocalDate appointmentDate) { this.appointmentDate = appointmentDate; }
    public void setStartTime(LocalTime startTime) { this.startTime = startTime; }
    public void setEndTime(LocalTime endTime) { this.endTime = endTime; }
    public void setStatus(String status) { this.status = status; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }
    public void setClientName(String clientName) { this.clientName = clientName; }
    public void setClientEmail(String clientEmail) { this.clientEmail = clientEmail; }
    public void setClientPhone(String clientPhone) { this.clientPhone = clientPhone; }
    public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }
    public void setColor(String color) { this.color = color; }
    public void setNotes(String notes) { this.notes = notes; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public void setCancellationFee(BigDecimal cancellationFee) { this.cancellationFee = cancellationFee; }
    public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }
    public void setCancellationNote(String cancellationNote) { this.cancellationNote = cancellationNote; }
    public void setCancelledBy(String cancelledBy) { this.cancelledBy = cancelledBy; }
    public void setCancelledAt(LocalDateTime cancelledAt) { this.cancelledAt = cancelledAt; }
    public void setDepositAmount(BigDecimal depositAmount) { this.depositAmount = depositAmount; }
    public void setDepositPaid(boolean depositPaid) { this.depositPaid = depositPaid; }
    public void setDepositRequestedAt(LocalDateTime depositRequestedAt) { this.depositRequestedAt = depositRequestedAt; }
    public void setReminderSent(boolean reminderSent) { this.reminderSent = reminderSent; }
    public void setPreferredLocale(String preferredLocale) { this.preferredLocale = preferredLocale; }
    public void setSeriesId(java.util.UUID seriesId) { this.seriesId = seriesId; }
    public void setStaffAutoAssigned(boolean v) { this.staffAutoAssigned = v; }
    public boolean isStaffAutoAssigned() { return staffAutoAssigned; }
    public void setVisitId(java.util.UUID visitId) { this.visitId = visitId; }
    public void setPackageServiceId(Long v) { this.packageServiceId = v; }
    public void setPackageStep(Integer v) { this.packageStep = v; }
    public void setPackageParty(Integer v) { this.packageParty = v; }
    public void setPackageLead(boolean v) { this.packageLead = v; }
    public void setGuestName(String v) { this.guestName = v; }
    public void setPromoCode(String promoCode) { this.promoCode = promoCode; }
    public void setResourceTypeId(Long resourceTypeId) { this.resourceTypeId = resourceTypeId; }
    public void setIsClass(boolean isClass) { this.isClass = isClass; }
    public void setClientAnswers(String clientAnswers) { this.clientAnswers = clientAnswers; }
    public void setAllowsParallel(boolean allowsParallel) { this.allowsParallel = allowsParallel; }
    @JsonIgnore
    public String getClientAnswers() { return clientAnswers; }
    public boolean isAllowsParallel() { return allowsParallel; }

    /** The customer's answers to the service's questions, for the salon's booking sheet. */
    @JsonProperty("answers")
    public java.util.List<java.util.Map<String, String>> getAnswers() {
        if (clientAnswers == null || clientAnswers.isBlank()) return java.util.List.of();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(clientAnswers,
                    new com.fasterxml.jackson.core.type.TypeReference<java.util.List<java.util.Map<String, String>>>() {});
        } catch (Exception e) {
            return java.util.List.of();
        }
    }

    @JsonIgnore
    public Long getId() { return id; }

    @JsonIgnore
    public java.util.UUID getPublicId() { return publicId; }

    @JsonProperty(value = "id", access = JsonProperty.Access.READ_ONLY)
    public java.util.UUID getPublicIdJson() { return publicId; }
    public long getBusinessId() { return businessId; }
    public long getStaffId() {
        return staffId;
    }
    public Long getClientId() { return clientId; }
    public long getServiceId() { return serviceId == null ? 0L : serviceId; }

    public LocalDate getAppointmentDate() {
        return appointmentDate;
    }
    public LocalTime getStartTime() { return startTime; }
    public LocalTime getEndTime() { return endTime; }

    public String getStatus() {
        return status;
    }
    public String getServiceName() { return serviceName; }
    public String getClientName() { return clientName; }
    public String getClientEmail() { return clientEmail; }
    public String getClientPhone() { return clientPhone; }
    public String getPaymentStatus() { return paymentStatus; }
    public String getColor() { return color; }
    public String getNotes() { return notes; }
    public BigDecimal getPrice() { return price; }
    public BigDecimal getCancellationFee() { return cancellationFee; }
    public String getCancellationReason() { return cancellationReason; }
    public String getCancellationNote() { return cancellationNote; }
    public String getCancelledBy() { return cancelledBy; }
    public String getBookingSource() { return bookingSource; }
    public void setBookingSource(String bookingSource) { this.bookingSource = bookingSource; }
    public LocalDateTime getCancelledAt() { return cancelledAt; }
    public Integer getLateMinutes() { return lateMinutes; }
    public void setLateMinutes(Integer lateMinutes) { this.lateMinutes = lateMinutes; }
    public LocalDateTime getLateNotedAt() { return lateNotedAt; }
    public void setLateNotedAt(LocalDateTime lateNotedAt) { this.lateNotedAt = lateNotedAt; }
    public BigDecimal getDepositAmount() { return depositAmount; }
    public boolean isDepositPaid() { return depositPaid; }
    public LocalDateTime getDepositRequestedAt() { return depositRequestedAt; }
    public boolean isReminderSent() { return reminderSent; }
    public String getPreferredLocale() { return preferredLocale; }
    public java.util.UUID getSeriesId() { return seriesId; }
    public java.util.UUID getVisitId() { return visitId; }
    public Long getPackageServiceId() { return packageServiceId; }
    public Integer getPackageStep() { return packageStep; }
    public Integer getPackageParty() { return packageParty; }
    public boolean isPackageLead() { return packageLead; }
    public String getGuestName() { return guestName; }
    /** True for a segment of a package visit; the calendar badges and links these by visitId. */
    @com.fasterxml.jackson.annotation.JsonProperty("isPackage")
    public boolean isPackageSegment() { return packageServiceId != null; }
    public String getPromoCode() { return promoCode; }
    public Long getResourceTypeId() { return resourceTypeId; }
    @com.fasterxml.jackson.annotation.JsonProperty("isClass")
    public boolean isClass() { return isClass; }

    // #31: entities compare by identity (id), never by mutable fields. hashCode is
    // constant so an entity added to a HashSet before it is persisted stays findable
    // after Hibernate assigns its id.
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Appointment other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return Appointment.class.hashCode();
    }
}
