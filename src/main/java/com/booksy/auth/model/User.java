package com.booksy.auth.model;

import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "users")
@Getter
@Setter
@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.USER) // JSON: public UUID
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

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "first_name")
    private String firstName;

    @Column(name = "last_name")
    private String lastName;

    private String phone;

    @Column(name = "photo_url")
    private String photoUrl;

    // The language this customer wants to be written to in. Null means "never chose",
    // which is not the same as English: the notification falls back to the request locale
    // before it falls back to the default.
    @Column(name = "preferred_locale")
    private String preferredLocale;

    // The platform referral programme: one code per account, assigned at registration.
    @Column(name = "referral_code")
    private String referralCode;

    // #113: the user's primary owned business, so login / the JWT carry a verified
    // businessId instead of 0. An owner may have several businesses; this is the
    // default one and TenantAuthorizationFilter still verifies ownership for others.
    @Column(name = "business_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) // JSON: public UUID
    private Long businessId;

    @Column(nullable = false)
    @Builder.Default
    private String role = "BUSINESS_OWNER";

    @Column(name = "is_active")
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "email_verified")
    @Builder.Default
    private Boolean emailVerified = false;

    // #80/#88: per-account brute-force lockout, independent of the IP rate limiter.
    @Column(name = "failed_login_count", nullable = false)
    @Builder.Default
    private int failedLoginCount = 0;

    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;

    /**
     * When the customer closed this account, if they did.
     *
     * The row survives deletion because a past appointment is the salon's record of work
     * it did; the person is unlinked from it rather than erased. This stamp is what every
     * later query reads as "gone".
     */
    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    // "google" / "apple" when the account was created by that sign-in; null otherwise.
    @Column(name = "oauth_provider")
    private String oauthProvider;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }

    // #31: entities compare by identity (id), never by mutable fields. hashCode is
    // constant so an entity added to a HashSet before it is persisted stays findable
    // after Hibernate assigns its id.
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof User other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return User.class.hashCode();
    }
}
