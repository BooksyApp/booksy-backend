package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

/** FG-W5-07 / FG-W5-11: who may use the report builder, API keys and webhooks. */
class TeamPermissionsIntegrationRulesTest {

    @Test
    void apiKeysAndWebhooksAreTheOwnersAlone() {
        Set<String> everything = Set.of("SETTINGS", "ANALYTICS", "TEAM", "MARKETING", "MONEY");
        for (String path : new String[] {"/api/businesses/0/api-keys", "/api/businesses/0/api-keys/0",
                "/api/businesses/0/webhooks", "/api/businesses/0/webhooks/0/deliveries",
                "/api/businesses/0/custom-domain", "/api/businesses/0/custom-domain/verify",
                "/api/businesses/0/integrations", "/api/businesses/0/integrations/tracking"}) {
            assertThat(TeamPermissions.denial(PermissionEquivalenceTest.migrated(everything), "GET", path)).as(path).isNotNull();
            assertThat(TeamPermissions.denial(PermissionEquivalenceTest.migrated(everything), "POST", path)).as(path).isNotNull();
        }
    }

    @Test
    void reportBuilderNeedsTheReportsPermission() {
        assertThat(TeamPermissions.denial(PermissionEquivalenceTest.migrated(Set.of("ANALYTICS")), "POST", "/api/businesses/0/custom-reports/run")).isNull();
        assertThat(TeamPermissions.denial(PermissionEquivalenceTest.migrated(Set.of("ANALYTICS")), "POST", "/api/businesses/0/custom-reports")).isNull();
        assertThat(TeamPermissions.denial(PermissionEquivalenceTest.migrated(Set.of("CLIENTS_VIEW")), "GET", "/api/businesses/0/custom-reports")).isNotNull();
        assertThat(TeamPermissions.denial(PermissionEquivalenceTest.migrated(Set.of("CLIENTS_VIEW")), "POST", "/api/businesses/0/custom-reports/run")).isNotNull();
    }
}
