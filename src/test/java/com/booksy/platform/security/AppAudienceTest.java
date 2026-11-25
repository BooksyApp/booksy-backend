package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AppAudienceTest {

    @Test
    void customerNamesMapToWeb() {
        for (String n : new String[] {"web", "WEB_CUSTOMER", "ANDROID_CUSTOMER", "IOS_CUSTOMER",
                "ANDRIOD_CUSTOMER", "IOS_CUTOMER"}) {
            assertThat(AppAudience.parse(n)).as(n).isEqualTo(AppAudience.WEB);
        }
    }

    @Test
    void businessNamesMapToHub() {
        for (String n : new String[] {"hub", "WEB_BUSINESS", "ANDROID_BUSINESS", "IOS_BUSINESS"}) {
            assertThat(AppAudience.parse(n)).as(n).isEqualTo(AppAudience.HUB);
        }
    }

    @Test
    void adminNamesMapToAdmin() {
        for (String n : new String[] {"admin", "SUPER_ADMIN", "WEB_SUPER_ADMIN"}) {
            assertThat(AppAudience.parse(n)).as(n).isEqualTo(AppAudience.ADMIN);
        }
    }

    @Test
    void caseInsensitiveAndTrimmed() {
        assertThat(AppAudience.parse("  Android_Customer ")).isEqualTo(AppAudience.WEB);
        assertThat(AppAudience.parse("HUB")).isEqualTo(AppAudience.HUB);
        assertThat(AppAudience.parse("super_admin")).isEqualTo(AppAudience.ADMIN);
    }

    @Test
    void blankIsNullAndUnknownRejected() {
        assertThat(AppAudience.parse(null)).isNull();
        assertThat(AppAudience.parse("  ")).isNull();
        assertThatThrownBy(() -> AppAudience.parse("app")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AppAudience.parse("bogus")).isInstanceOf(IllegalArgumentException.class);
    }
}
