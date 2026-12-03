package com.booksy.staff.model;

import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "staff")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Staff {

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

    @Column(name = "email")
    private String email;

    @Column(name = "phone")
    private String phone;

    @Column(name = "position")
    private String position;

    @Column(name = "avatar_url")
    private String avatarUrl;

    @Column(name = "bio")
    private String bio;

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    // #293: OWNER | MANAGER | STAFF. Data model only for now — enforcement waits on staff login.
    @Column(name = "role")
    @Builder.Default
    private String role = "STAFF";

    /** Phone platform of the member (IOS | ANDROID), chosen when invited; null = legacy. */
    @Column(name = "platform", length = 7)
    private String platform;

    /**
     * Founder rule: false = not a calendar column, not bookable online, not on the public salon
     * page, not counted in readiness. History and the team list keep the member. The owner's
     * auto-created profile starts hidden ("I also work as a specialist" switches it on).
     */
    @Column(name = "visible", nullable = false)
    @Builder.Default
    private Boolean visible = true;

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
