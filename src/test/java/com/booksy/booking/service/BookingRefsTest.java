package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.api.BookingRefs;

class BookingRefsTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BookingRefs refs = new com.booksy.booking.service.BookingRefsImpl(jdbc);

    @Test
    void nonUuidIsNotFoundWithoutTouchingTheDatabase() {
        for (String bad : new String[] {"42", "abc", "", " ", null}) {
            assertThatThrownBy(() -> refs.resolve(bad))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(e.getReason()).isEqualTo("Booking not found");
                    });
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void unknownUuidIsNotFound() {
        UUID id = UUID.randomUUID();
        when(jdbc.queryForList(any(String.class), eq(Long.class), eq(id))).thenReturn(List.of());
        assertThatThrownBy(() -> refs.resolve(id.toString()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void knownUuidResolvesToInternalId() {
        UUID id = UUID.randomUUID();
        when(jdbc.queryForList(any(String.class), eq(Long.class), eq(id))).thenReturn(List.of(77L));
        assertThat(refs.resolve(id.toString())).isEqualTo(77L);
    }

    @Test
    void blankRefResolvesToNullWhenOptional() {
        assertThat(refs.resolveOrNull(null)).isNull();
        assertThat(refs.resolveOrNull("  ")).isNull();
    }
}
