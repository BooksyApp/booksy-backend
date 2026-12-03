package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** MULTI-ROLE: which apps an account may sign in to is decided by memberships, not by the single legacy role. */
class AppAudienceEligibleTest {

    @Test
    void nativeAccountsKeepTheirOwnApp() {
        assertThat(AppAudience.eligible("CUSTOMER", false, false, AppAudience.WEB)).isTrue();
        assertThat(AppAudience.eligible("BUSINESS_OWNER", false, false, AppAudience.HUB)).isTrue();
        assertThat(AppAudience.eligible("STAFF", false, false, AppAudience.HUB)).isTrue();
        assertThat(AppAudience.eligible("ADMIN", false, false, AppAudience.ADMIN)).isTrue();
    }

    @Test
    void adminIsNotCombinable() {
        assertThat(AppAudience.eligible("ADMIN", true, true, AppAudience.WEB)).isFalse();
        assertThat(AppAudience.eligible("ADMIN", true, true, AppAudience.HUB)).isFalse();
        assertThat(AppAudience.eligible("CUSTOMER", true, true, AppAudience.ADMIN)).isFalse();
        assertThat(AppAudience.eligible("BUSINESS_OWNER", true, true, AppAudience.ADMIN)).isFalse();
    }

    @Test
    void salonPeopleAreAlsoCustomers() {
        assertThat(AppAudience.eligible("BUSINESS_OWNER", true, false, AppAudience.WEB)).isTrue();
        assertThat(AppAudience.eligible("STAFF", true, false, AppAudience.WEB)).isTrue();
    }

    @Test
    void customerNeedsAMembershipOrTheCapabilityForTheSalonApp() {
        // An old build (no capability) with nothing to open keeps the ACCOUNT_IS_CUSTOMER refusal.
        assertThat(AppAudience.eligible("CUSTOMER", false, false, AppAudience.HUB)).isFalse();
        assertThat(AppAudience.eligible("CUSTOMER", true, false, AppAudience.HUB)).isTrue();   // staff row / invite / owned salon
        assertThat(AppAudience.eligible("CUSTOMER", false, true, AppAudience.HUB)).isTrue();   // new build shows "no salon yet"
    }

    @Test
    void unknownInputsAreNotEligible() {
        assertThat(AppAudience.eligible(null, true, true, AppAudience.WEB)).isFalse();
        assertThat(AppAudience.eligible("CUSTOMER", true, true, "mobile")).isFalse();
        assertThat(AppAudience.eligible("CUSTOMER", true, true, null)).isFalse();
    }
}
