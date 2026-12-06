package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AdminAccessTest {

    private static boolean ok(String level, String method, String path) {
        return AdminAccess.allowed(level, method, "/api/admin" + path);
    }

    @Test
    void fullAdminMayDoEverything() {
        assertThat(ok("FULL", "PUT", "/settings")).isTrue();
        assertThat(ok(null, "POST", "/users/1/erase")).isTrue();
    }

    @Test
    void operatorIsReadOnlyAndCannotExportPersonalData() {
        assertThat(ok("OPERATOR", "GET", "/finance")).isTrue();
        assertThat(ok("OPERATOR", "GET", "/audit")).isTrue();
        assertThat(ok("OPERATOR", "PUT", "/businesses/1/suspended")).isFalse();
        assertThat(ok("OPERATOR", "POST", "/refunds")).isFalse();
        assertThat(ok("OPERATOR", "GET", "/users/5/export")).isFalse();
        assertThat(ok("OPERATOR", "POST", "/users/5/impersonate")).isFalse();
    }

    @Test
    void supportAnswersPeopleButCannotTouchMoneyOrSettings() {
        assertThat(ok("SUPPORT", "GET", "/customers")).isTrue();
        assertThat(ok("SUPPORT", "GET", "/settings")).isFalse();
        assertThat(ok("SUPPORT", "GET", "/billing/plans")).isFalse();
        assertThat(ok("SUPPORT", "GET", "/finance")).isFalse();
        assertThat(ok("SUPPORT", "POST", "/support/tickets/ABC/replies")).isTrue();
        assertThat(ok("SUPPORT", "POST", "/cases/1/notes")).isTrue();
        assertThat(ok("SUPPORT", "POST", "/cases/1/block-account")).isFalse();
        assertThat(ok("SUPPORT", "PUT", "/users/3/unlock")).isTrue();
        assertThat(ok("SUPPORT", "POST", "/users/3/password")).isFalse();
        assertThat(ok("SUPPORT", "PUT", "/admins/3")).isFalse();
        assertThat(ok("SUPPORT", "POST", "/refunds")).isFalse();
        assertThat(ok("SUPPORT", "GET", "/users/3/export")).isFalse();
    }

    @Test
    void unknownLevelIsRefused() {
        assertThat(AdminAccess.normalise("root")).isNull();
        assertThat(AdminAccess.normalise("operator")).isEqualTo("OPERATOR");
        assertThat(ok("root", "GET", "/customers")).isFalse();
    }

    @Test
    void staffListIsForFullAdminsOnly() {
        assertThat(ok("FULL", "GET", "/staff")).isTrue();
        assertThat(ok("OPERATOR", "GET", "/staff")).isFalse();
        assertThat(ok("SUPPORT", "GET", "/staff")).isFalse();
    }

    @Test
    void funnelIsForFullAdminsOnly() {
        assertThat(ok("FULL", "GET", "/funnel")).isTrue();
        assertThat(ok("OPERATOR", "GET", "/funnel")).isFalse();
        assertThat(ok("SUPPORT", "GET", "/funnel")).isFalse();
    }

    @Test
    void assistedOnboardingIsForFullAdminsOnly() {
        assertThat(ok("FULL", "POST", "/assisted-salons")).isTrue();
        assertThat(ok("FULL", "POST", "/assisted-salons/abc/revoke")).isTrue();
        for (String level : new String[] {"OPERATOR", "SUPPORT"}) {
            assertThat(ok(level, "GET", "/assisted-salons")).isFalse();
            assertThat(ok(level, "POST", "/assisted-salons")).isFalse();
            assertThat(ok(level, "POST", "/assisted-salons/abc/resend")).isFalse();
        }
    }

    @Test
    void salonDeletePreviewAndDeleteAreFullAdminsOnly() {
        assertThat(ok("FULL", "GET", "/businesses/x/delete-preview")).isTrue();
        assertThat(ok("FULL", "DELETE", "/businesses/x")).isTrue();
        for (String level : new String[] {"OPERATOR", "SUPPORT"}) {
            assertThat(ok(level, "GET", "/businesses/x/delete-preview")).isFalse();
            assertThat(ok(level, "DELETE", "/businesses/x")).isFalse();
        }
    }
}
