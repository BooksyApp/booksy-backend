package com.booksy.catalog.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "services")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ServiceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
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

    @jakarta.persistence.Version
    private Long version = 0L;

    @Column(name = "business_id", nullable = false)
    private Long businessId;

    @Column(name = "category_id")
    private Long categoryId;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "description")
    private String description;

    @Column(name = "duration", nullable = false)
    @Builder.Default
    private Integer duration = 60;

    @Column(name = "price", precision = 10, scale = 2, nullable = false)   // #120
    private BigDecimal price = BigDecimal.ZERO;

    @Column(name = "service_type")
    @Builder.Default
    private String serviceType = "standard";

    @Column(name = "color")
    private String color;

    @Column(name = "image_url")   // #179
    private String imageUrl;

    @Column(name = "available_from")   // #277
    private LocalDate availableFrom;

    @Column(name = "available_to")
    private LocalDate availableTo;

    @Column(name = "resource_type_id")   // #282: optional shared physical resource this service requires
    private Long resourceTypeId;

    @Column(name = "is_class", nullable = false)   // #280: multiple clients may book the same slot
    @Builder.Default
    private Boolean isClass = false;

    @Column(name = "max_participants")   // #280: capacity when isClass is true; null/ignored otherwise
    private Integer maxParticipants;

    @Column(name = "price_max")   // M-02: upper end of a RANGE price; null otherwise
    private java.math.BigDecimal priceMax;

    @Column(name = "price_type")
    @Builder.Default
    private String priceType = "FIXED";

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "is_visible")
    @Builder.Default
    private Boolean isVisible = true;

    @Column(name = "mobile_service")
    @Builder.Default
    private Boolean mobileService = false;

    @Column(name = "virtual_appointment")
    @Builder.Default
    private Boolean virtualAppointment = false;

    // FG-W3-02: mobile services only — the salon's fixed travel fee and its service area text.
    @Column(name = "travel_fee")
    private BigDecimal travelFee;

    // FG-W6-01: per-service override of the business deposit; null = inherit.
    @Column(name = "deposit_percent")
    private BigDecimal depositPercent;

    public BigDecimal getDepositPercent() { return depositPercent; }
    public void setDepositPercent(BigDecimal depositPercent) { this.depositPercent = depositPercent; }

    @Column(name = "service_area")
    private String serviceArea;

    @Column(name = "booking_interval")
    @Builder.Default
    private Integer bookingInterval = 0;

    @Column(name = "padding_before")
    @Builder.Default
    private Integer paddingBefore = 0;

    @Column(name = "padding_after")
    @Builder.Default
    private Integer paddingAfter = 0;

    @Column(name = "processing_during")
    @Builder.Default
    private Integer processingDuring = 0;

    @Column(name = "processing_after")
    @Builder.Default
    private Integer processingAfter = 0;

    /** JSON: [{"text": "...", "required": true}]. Read and written through the service. */
    @Column(name = "client_questions")
    private String clientQuestions;

    /** FG-W5-10: the central price list link (same id in every salon the service was pushed to). */
    private java.util.UUID centralLinkId;

    /** FG-W5-10: the owner locked this price; a salon cannot override it. */
    private Boolean centralPriceLocked = false;

    /** FG-W5-10: the price last pushed from the central list; a different price means a local override. */
    private BigDecimal centralPushedPrice;

    @Column(name = "message_to_client")
    private String messageToClient;

    /** Clients one staff member can take at once; 1 = one at a time, 0 = no limit. */
    @Column(name = "parallel_clients")
    @Builder.Default
    private Integer parallelClients = 1;

    /** Percent VAT for this service; null = the business's own rate. */
    @Column(name = "tax_rate")
    private BigDecimal taxRate;

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
