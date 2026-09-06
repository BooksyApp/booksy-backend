package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.ClientCreateRequest;
import com.booksy.platform.web.IdempotencyGuard;

/** #72: create + by-id branches moved out of ClientController. */
class ClientServiceTest {

    private JdbcTemplate jdbc;
    private IdempotencyGuard idempotency;
    private ClientService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        idempotency = mock(IdempotencyGuard.class);
        when(idempotency.lookup(any(), any())).thenReturn(Optional.empty());
        service = new ClientService(jdbc, mock(BusinessClientDirectory.class), idempotency, mock(com.booksy.invitation.api.InvitationApi.class));
    }

    private static ClientCreateRequest req(String first, String last) {
        return new ClientCreateRequest(first, last, "c@x.test", "555", null, null, null);
    }

    @Test
    void blankFirstNameIs400() {
        assertThatThrownBy(() -> service.create(1, req("  ", "Doe"), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void nullFirstNameIs400() {
        assertThatThrownBy(() -> service.create(1, req(null, "Doe"), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void duplicateClientIs409() {
        when(jdbc.queryForObject(contains("INSERT INTO clients"), eq(Long.class), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new DuplicateKeyException("dup"));
        assertThatThrownBy(() -> service.create(1, req("Ann", "Lee"), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }

    @Test
    void validCreateRecordsIdempotencyAndReturnsDto() {
        when(jdbc.queryForObject(contains("INSERT INTO clients"), eq(Long.class), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(12L);
        when(jdbc.queryForList(contains("FROM clients WHERE id = ?"), eq(12L)))
                .thenReturn(List.of(Map.of("id", 12L, "first_name", "Ann")));

        Map<String, Object> dto = service.create(3, req("Ann", "Lee"), "key-1");

        assertThat(dto).containsEntry("id", 12L).containsEntry("firstName", "Ann");
        verify(idempotency).record("client", "key-1", 12L);
    }

    @Test
    void getByIdFallsBackToAppointmentsThen404() {
        when(jdbc.queryForList(contains("FROM clients WHERE id = ?"), eq(99L))).thenReturn(List.of());
        when(jdbc.queryForList(contains("FROM appointments WHERE client_id = ?"), eq(99L))).thenReturn(List.of());

        assertThatThrownBy(() -> service.getById(99L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }
}
