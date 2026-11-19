package com.booksy.booking.model;

import java.time.LocalDate;
import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/** #279: "I want this service on this date, notify me if a slot opens." */
@Entity
@Table(name = "waitlist_entries")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
public class WaitlistEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.WAITLIST_ENTRY) // JSON: public UUID
    private Long id;

    /**
     * UUID migration (V147): the opaque id clients will see. Read-only — the database
     * default assigns it and Hibernate reads it back after insert. Not serialized yet
     * (phase 2 flips responses to it).
     */
    @jakarta.persistence.Column(name = "public_id", insertable = false, updatable = false)
    @org.hibernate.annotations.Generated
    @com.fasterxml.jackson.annotation.JsonIgnore
    private java.util.UUID publicId;

    @Column(name = "business_id", nullable = false)
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) // JSON: public UUID
    private Long businessId;

    @Column(name = "staff_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) // JSON: public UUID
    private Long staffId;   // null = any staff member for this service

    @Column(name = "service_id", nullable = false)
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) // JSON: public UUID
    private Long serviceId;

    @Column(name = "client_name", nullable = false)
    private String clientName;

    @Column(name = "client_email", nullable = false)
    private String clientEmail;

    @Column(name = "client_phone")
    private String clientPhone;

    @Column(name = "preferred_date", nullable = false)
    private LocalDate preferredDate;

    /** Optional time window (salon-local) the client can come in; null = any time that day. */
    @Column(name = "preferred_start_time")
    private java.time.LocalTime preferredStartTime;

    @Column(name = "preferred_end_time")
    private java.time.LocalTime preferredEndTime;

    /** The exact start time the client wanted when they joined; null = not stored (old rows). */
    @Column(name = "preferred_time")
    private java.time.LocalTime preferredTime;

    /** Salon switch: tell this client automatically when a matching slot frees up. */
    @Column(name = "auto_notify", nullable = false)
    private boolean autoNotify = true;

    /** Set when a cancellation/reschedule freed a slot that matches this entry. */
    @Column(name = "slot_freed_at")
    private LocalDateTime slotFreedAt;

    @Column(name = "freed_staff_id")
    private Long freedStaffId;

    @Column(name = "freed_start_time")
    private java.time.LocalTime freedStartTime;

    /** Soft hold: the client was told about the slot and gets first call until then. */
    @Column(name = "hold_until")
    private LocalDateTime holdUntil;

    /** JSON array of the times the salon offered: [{staffId,date,startTime}]. */
    @Column(name = "offer_slots", columnDefinition = "text")
    private String offerSlots;

    @Column(name = "offered_at")
    private LocalDateTime offeredAt;

    /** Last day they can come in; null = just {@link #preferredDate}. */
    @Column(name = "preferred_end_date")
    private LocalDate preferredEndDate;

    /** Comma list of MORNING, AFTERNOON, EVENING the customer can come in; null/blank = any time. */
    @Column(name = "time_of_day")
    private String timeOfDay;

    /** The date of the slot currently offered (freedStaffId / freedStartTime are the rest of it). */
    @Column(name = "freed_date")
    private LocalDate freedDate;

    /** "staff|date|start" of the last offer that ran out unclaimed: never offered the same slot twice. */
    @Column(name = "last_offer_key")
    private String lastOfferKey;

    /** The salon added this person by hand rather than the customer joining online. */
    @Column(name = "added_by_salon", nullable = false)
    private boolean addedBySalon = false;

    @Column(name = "status", nullable = false)
    private String status = "WAITING";

    @Column(name = "preferred_locale")   // #306
    private String preferredLocale = "";

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
