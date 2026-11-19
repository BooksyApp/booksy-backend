package com.booksy.subscription.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Server-config fallbacks for salon billing. Plans are no longer configured here: they are rows in
 * {@code billing_plans}, managed per country in the ops admin.
 */
@Component
@ConfigurationProperties(prefix = "stripe.billing")
@Getter
@Setter
public class StripeBillingProperties {

    /** Billing's own switch (default on). The provider keys decide whether it can actually run. */
    private boolean enabled = true;
    private String webhookSecret;
}
