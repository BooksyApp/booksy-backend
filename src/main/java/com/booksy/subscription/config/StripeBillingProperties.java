package com.booksy.subscription.config;

import java.util.HashMap;
import java.util.Map;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * #295: honest-disabled by default, mirroring {@code stripe.enabled} elsewhere in this
 * codebase. {@code plans} maps a plan key (e.g. "STARTER") to a Stripe Price ID — the
 * business/pricing decision (what a plan costs, what it's called) is a config entry
 * here, never a code change.
 */
@Component
@ConfigurationProperties(prefix = "stripe.billing")
@Getter
@Setter
public class StripeBillingProperties {

    private boolean enabled = false;
    private String webhookSecret;
    private Map<String, String> plans = new HashMap<>();
}
