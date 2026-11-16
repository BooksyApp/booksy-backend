package com.booksy.platform.admin;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.auth.api.AccessTokenApi;
import com.booksy.platform.impersonation.ImpersonationCodeStore;
import com.booksy.platform.impersonation.ImpersonationService;

/** A-01: wires the one-time-code impersonation to the admin audit trail. */
@Configuration
class ImpersonationConfig {

    @Bean
    ImpersonationService impersonationService(ImpersonationCodeStore store, AccessTokenApi accessTokens,
                                              JdbcTemplate jdbc, PlatformAdminService admin,
                                              @Value("${booqi.hub-base-url:${HUB_BASE_URL:https://business.getbooqi.tech}}") String hubBaseUrl) {
        return new ImpersonationService(store, accessTokens, jdbc, admin::audit, Clock.systemUTC(), hubBaseUrl);
    }
}
