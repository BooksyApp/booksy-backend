package com.booksy.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.support.model.AuthorType;
import com.booksy.support.model.RequesterType;
import com.booksy.support.model.SupportMessage;
import com.booksy.support.model.SupportTicket;
import com.booksy.support.model.TicketCategory;
import com.booksy.support.repository.SupportTicketRepository;

/** Regression: addMessage's RETURNING must include every column the row mapper reads (public_id). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class SupportMessageInsertTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired SupportTicketRepository repo;

    @Test
    void addMessageReturnsPublicIdWithAndWithoutAuthorId() {
        SupportTicket t = repo.insert(RequesterType.GUEST, null, null, "a@b.az", "A",
                TicketCategory.valueOf(TicketCategory.values()[0].name()), "Subject", null, "az");

        SupportMessage guest = repo.addMessage(t.id(), AuthorType.values()[0], null, "A", "hello", false);
        SupportMessage withId = repo.addMessage(t.id(), AuthorType.values()[0], 5L, "A", "hi", true);

        assertThat(guest.publicId()).isNotNull();
        assertThat(guest.authorId()).isNull();
        assertThat(withId.publicId()).isNotNull().isNotEqualTo(guest.publicId());
    }
}
