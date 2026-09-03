package com.booksy.auth.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Kept from auth-service's SecurityConfig, which was otherwise merged into
 * {@link com.booksy.platform.security.SecurityConfig}. Password hashing is an auth
 * concern, so the bean stays with the auth module.
 */
@Configuration
public class PasswordEncoderConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);  // #105: 10 -> 12
    }
}
