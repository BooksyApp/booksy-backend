package com.booksy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.oauth2.client.servlet.OAuth2ClientAutoConfiguration;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The single entry point for the whole backend.
 *
 * This replaces the 18 per-service {@code *ServiceApplication} classes. Their
 * annotations are hoisted here as the union of what each module needed:
 * {@code @EnableJpaAuditing} (auth, booking, catalog, staff, hours, timeoff,
 * payment, notification), {@code @EnableCaching} (business), {@code @EnableAsync}
 * (booking, notification) and {@code @EnableScheduling} (booking).
 *
 * Deliberately dropped: {@code @EnableDiscoveryClient} (Eureka is gone — there is
 * nothing left to discover) and {@code @EnableFeignClients} (auth-service declared
 * it but never had a single Feign client).
 *
 * The OAuth2 client auto-configuration exclusion is carried over verbatim from
 * AuthServiceApplication.
 */
@SpringBootApplication(exclude = {OAuth2ClientAutoConfiguration.class})
@EnableJpaAuditing
@EnableCaching
@EnableAsync(proxyTargetClass = true)
@EnableScheduling
public class BooksyApplication {

    public static void main(String[] args) {
        SpringApplication.run(BooksyApplication.class, args);
    }
}
