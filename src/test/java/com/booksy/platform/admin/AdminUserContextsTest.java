package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** MULTI-ROLE: the derived {@code contexts} object of the admin user DTOs. */
class AdminUserContextsTest {

    @Test
    void ownerWhoIsAlsoStaffElsewhereKeepsCustomerAndBothSalonLists() {
        var c = AdminUserContexts.build("BUSINESS_OWNER",
                List.of(Map.of("id", 1L, "name", "Studio", "status", "APPROVED")),
                List.of(Map.of("id", 2L, "name", "Other", "roleName", "Stylist", "active", true)));
        assertThat(c).containsEntry("customer", true).containsEntry("isAdmin", false);
        assertThat((List<?>) c.get("ownedSalons")).hasSize(1);
        assertThat((List<?>) c.get("teamSalons")).hasSize(1);
    }

    @Test
    void plainCustomerHasEmptyLists() {
        var c = AdminUserContexts.build("CUSTOMER", null, null);
        assertThat(c).containsEntry("customer", true).containsEntry("isAdmin", false);
        assertThat((List<?>) c.get("ownedSalons")).isEmpty();
        assertThat((List<?>) c.get("teamSalons")).isEmpty();
    }

    @Test
    void adminIsNotACustomerAndHasNoSalons() {
        var c = AdminUserContexts.build("ADMIN", List.of(Map.of("id", 1L)), List.of(Map.of("id", 2L)));
        assertThat(c).containsEntry("customer", false).containsEntry("isAdmin", true);
        assertThat((List<?>) c.get("ownedSalons")).isEmpty();
        assertThat((List<?>) c.get("teamSalons")).isEmpty();
    }
}
