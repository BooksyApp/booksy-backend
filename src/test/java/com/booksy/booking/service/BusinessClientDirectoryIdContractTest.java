package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Contract of GET /api/clients/business/{id}: every row has an id (a client record), because the
 * id leaves as the client's public UUID and the hub calendar keys on it. A booking-only "client"
 * with no record must never surface as a row with id 0/null.
 */
class BusinessClientDirectoryIdContractTest {

    private static Map<String, Object> row(Object clientId, String key, String name) {
        Map<String, Object> r = new HashMap<>();
        r.put("client_id", clientId);
        r.put("client_key", key);
        r.put("client_name", name);
        r.put("business_id", 8L);
        return r;
    }

    @Test
    void everyListedClientHasARecordId() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("FROM appointments"), eq(8L), eq(8L), any(), any(), any(), eq(8L), eq(8L),
                any(), any()))
                .thenReturn(List.of(row(5, "c:5", "Ayan Ali"), row(0, "n:walk in", "Walk In"),
                        row(null, "e:x@y.az", "X"), row(7L, "c:7", "Leyla")));

        List<Map<String, Object>> out = new BusinessClientDirectory(jdbc)
                .listForBusiness(8L, com.booksy.platform.web.PageBounds.of(null, null));

        assertThat(out).extracting(m -> m.get("id")).containsExactly(5, 7L);
        assertThat(out).allSatisfy(m -> assertThat(((Number) m.get("id")).longValue()).isPositive());
    }

    @Test
    void everyNewBookingIsLinkedToAClientRecord() throws Exception {
        String v155 = Files.readString(Path.of("src/main/resources/db/migration/V155__appointments_always_have_a_client.sql"));
        assertThat(v155)
                .contains("CREATE TRIGGER trg_appointments_link_client")
                .contains("BEFORE INSERT ON appointments")
                .contains("WHERE client_id IS NULL OR client_id = 0");   // and the existing ones are backfilled
    }
}
