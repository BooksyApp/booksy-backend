package com.booksy.catalog.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "addons")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Addon {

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

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "description")
    private String description;

    @Column(name = "price", precision = 10, scale = 2, nullable = false)   // #120
    private BigDecimal price = BigDecimal.ZERO;

    @Column(name = "price_type")
    @Builder.Default
    private String priceType = "FIXED";

    @Column(name = "duration")   // #272: minutes this addon adds to the booked slot
    private int duration;

    @Column(name = "color")
    private String color;

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "is_visible")
    @Builder.Default
    private Boolean isVisible = true;

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
