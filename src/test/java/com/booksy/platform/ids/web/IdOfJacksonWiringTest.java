package com.booksy.platform.ids.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.staff.config.StaffJacksonConfig;
import com.booksy.timeoff.config.TimeoffJacksonConfig;

/**
 * Regression: two module-level Jackson2ObjectMapperBuilderCustomizers called
 * builder.modules(new JavaTimeModule()), which REPLACES Spring Boot's module list — the @IdOf
 * serializer (and IdOfJsonModule) never reached the application's ObjectMapper, so entities kept
 * leaving with numeric ids although every unit test passed. This test wires the real
 * auto-configuration together with those customizers.
 */
class IdOfJacksonWiringTest {

    private static final UUID STAFF = UUID.fromString("00000000-0000-4000-8000-000000000007");

    record Row(@IdOf(PublicIdKind.STAFF) long staffId, java.time.LocalTime at) {}

    @Test
    void appObjectMapperWritesPublicIdsAndStillHandlesJavaTime() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublic(PublicIdKind.STAFF, 7L)).thenReturn(STAFF);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withUserConfiguration(StaffJacksonConfig.class, TimeoffJacksonConfig.class, IdOfJsonSerialization.class)
                .withBean(PublicIds.class, () -> ids)
                .run(ctx -> {
                    String json = ctx.getBean(ObjectMapper.class).writeValueAsString(new Row(7, java.time.LocalTime.of(9, 30)));
                    assertThat(json).contains("\"staffId\":\"" + STAFF + "\"").contains("\"09:30:00\"");
                });
    }
}
