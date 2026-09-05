package com.booksy.subscription.model;

import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** #295: platform subscription/billing — tracks whether a BUSINESS pays Booksy to use
 * the platform. Distinct from the existing Stripe integration in {@code booking},
 * which handles one-off payments a CUSTOMER makes to a business for a service. */
@Entity
@Table(name = "business_subscriptions")
@Getter
@Setter
@NoArgsConstructor
public class BusinessSubscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "business_id", nullable = false, unique = true)
    private Long businessId;

    // A string key, not an enum — new plans are a config change (stripe.billing.plans),
    // never a code change; the actual price point is a business decision deferred there.
    @Column(name = "plan_key", nullable = false)
    private String planKey;

    @Column(name = "status", nullable = false)
    private String status; // TRIALING, ACTIVE, PAST_DUE, CANCELLED

    @Column(name = "stripe_customer_id")
    private String stripeCustomerId;

    @Column(name = "stripe_subscription_id")
    private String stripeSubscriptionId;

    @Column(name = "current_period_end")
    private LocalDateTime currentPeriodEnd;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    public void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
