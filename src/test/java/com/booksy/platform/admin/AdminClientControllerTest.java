package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;

import com.booksy.platform.security.AdminAccess;

/** Client edit / merge is for platform admins only: a salon (business) token must get 403. */
class AdminClientControllerTest {

    @Test
    void lockedToAdminRoleUnderTheAdminPrefix() {
        PreAuthorize pre = AdminClientController.class.getAnnotation(PreAuthorize.class);
        assertThat(pre).isNotNull();
        assertThat(pre.value()).isEqualTo("hasRole('ADMIN')");
        assertThat(AdminClientController.class.getAnnotation(RequestMapping.class).value()[0]).startsWith("/api/admin/");
    }

    @Test
    void supportLevelAdminsCannotEditOrMerge() {
        assertThat(AdminAccess.allowed("SUPPORT", "PUT", "/api/admin/clients/5")).isFalse();
        assertThat(AdminAccess.allowed("SUPPORT", "POST", "/api/admin/clients/merge")).isFalse();
        assertThat(AdminAccess.allowed("FULL", "POST", "/api/admin/clients/merge")).isTrue();
    }
}
