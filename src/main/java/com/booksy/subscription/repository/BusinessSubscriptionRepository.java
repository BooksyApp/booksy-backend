package com.booksy.subscription.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.booksy.subscription.model.BusinessSubscription;

@Repository
public interface BusinessSubscriptionRepository extends JpaRepository<BusinessSubscription, Long> {

    Optional<BusinessSubscription> findByBusinessId(Long businessId);

    Optional<BusinessSubscription> findByStripeSubscriptionId(String stripeSubscriptionId);
}
