package com.booksy.platform.security;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** A-01: only an admin can mint an impersonation code; exchanging one needs no session. */
@SpringJUnitWebConfig(ImpersonationAccessTest.Config.class)
class ImpersonationAccessTest {

    @Configuration
    @EnableWebMvc
    @Import(SecurityConfig.class)
    static class Config {
        @Bean
        JwtAuthFilter jwtAuthFilter() {
            return new JwtAuthFilter(mock(AccessTokenDenylist.class));
        }

        @Bean
        UrlBasedCorsConfigurationSource corsSource() {
            return new UrlBasedCorsConfigurationSource();
        }

        @Bean
        Stub stub() {
            return new Stub();
        }
    }

    @RestController
    static class Stub {
        @PostMapping({"/api/admin/businesses/1/impersonation-code", "/api/admin/users/1/impersonation-code",
                "/api/public/impersonation/exchange"})
        String ok() {
            return "ok";
        }
    }

    @Autowired
    WebApplicationContext context;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void nonAdminCannotMintACode() throws Exception {
        mvc.perform(post("/api/admin/businesses/1/impersonation-code").with(user("o@x.test").roles("BUSINESS_OWNER")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/1/impersonation-code").with(user("c@x.test").roles("CUSTOMER")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/1/impersonation-code").with(user("a@x.test").roles("ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    void exchangeIsReachableWithoutASession() throws Exception {
        mvc.perform(post("/api/public/impersonation/exchange")).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(
                PublicRoutes.isPublic("POST", "/api/public/impersonation/exchange")).isTrue();
    }
}
