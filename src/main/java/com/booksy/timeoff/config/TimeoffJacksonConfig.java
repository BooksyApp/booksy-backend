package com.booksy.timeoff.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TimeoffJacksonConfig {
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer timeoffJacksonCustomizer() {
        return builder -> builder
            .serializationInclusion(JsonInclude.Include.NON_NULL)
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);  // UUID phase 2: never .modules(...) here — it REPLACES Boot\'s module list
            // (JavaTimeModule is registered by Boot anyway); it silently dropped the @IdOf JSON modules.
    }
}
