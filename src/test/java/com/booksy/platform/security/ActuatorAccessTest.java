package com.booksy.platform.security;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** SEC-2026-11-15-05: actuator metrics are for platform admins, not any signed-in user. */
@SpringJUnitWebConfig(ActuatorAccessTest.Config.class)
class ActuatorAccessTest {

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
        @GetMapping({"/actuator/prometheus", "/actuator/metrics", "/actuator/health"})
        String ok() {
            return "ok";
        }

        @org.springframework.web.bind.annotation.PostMapping("/api/notifications/booking-event")
        String event() {
            return "sent";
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
    void customerCannotReadMetrics() throws Exception {
        mvc.perform(get("/actuator/prometheus").with(user("c@x.test").roles("CUSTOMER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics").with(user("o@x.test").roles("BUSINESS_OWNER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanReadMetricsAndHealthStaysPublic() throws Exception {
        mvc.perform(get("/actuator/prometheus").with(user("a@x.test").roles("ADMIN")))
                .andExpect(status().isOk());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void sec22_onlyAdminCanTriggerABookingEmail() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/notifications/booking-event")
                        .with(user("c@x.test").roles("CUSTOMER")))
                .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/notifications/booking-event")
                        .with(user("a@x.test").roles("ADMIN")))
                .andExpect(status().isOk());
    }
}
