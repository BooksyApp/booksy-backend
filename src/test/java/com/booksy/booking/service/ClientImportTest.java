package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

class ClientImportTest {

    @Test
    void phonesBecomeE164WithTheSalonCountry() {
        assertThat(ClientImport.e164("050 123 45 67", "AZ")).isEqualTo("+994501234567");
        assertThat(ClientImport.e164("501234567", "AZ")).isEqualTo("+994501234567");
        assertThat(ClientImport.e164("+994 50 123-45-67", "AZ")).isEqualTo("+994501234567");
        assertThat(ClientImport.e164("00994501234567", "AZ")).isEqualTo("+994501234567");
        assertThat(ClientImport.e164("994501234567", "AZ")).isEqualTo("+994501234567");
        assertThat(ClientImport.e164("512 345 678", "PL")).isEqualTo("+48512345678");
        assertThatThrownBy(() -> ClientImport.e164("12", "AZ")).hasMessageContaining("Invalid phone");
    }

    @Test
    void birthdaysInCommonFormats() {
        assertThat(ClientImport.birthday("1990-05-17")).isEqualTo(LocalDate.of(1990, 5, 17));
        assertThat(ClientImport.birthday("17.05.1990")).isEqualTo(LocalDate.of(1990, 5, 17));
        assertThat(ClientImport.birthday("17/5/1990")).isEqualTo(LocalDate.of(1990, 5, 17));
        assertThat(ClientImport.birthday("32874")).isEqualTo(LocalDate.of(1990, 1, 1));   // Excel serial
        assertThatThrownBy(() -> ClientImport.birthday("next tuesday")).hasMessageContaining("Invalid birthday");
    }

    @Test
    @SuppressWarnings("unchecked")
    void duplicatesAgainstTheSalonAndWithinTheFile() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), eq(7L))).thenReturn("AZ");
        // existing client: Aytən, +994501112233 (fed through the RowCallbackHandler)
        org.mockito.Mockito.doAnswer(inv -> {
            java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
            when(rs.getLong(1)).thenReturn(1L);
            when(rs.getString(2)).thenReturn("Aytən M");
            when(rs.getString(3)).thenReturn("+994501112233");
            when(rs.getString(4)).thenReturn(null);
            ((org.springframework.jdbc.core.RowCallbackHandler) inv.getArgument(1)).processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(org.springframework.jdbc.core.RowCallbackHandler.class), eq(7L));

        ClientImport.Plan p = new ClientImport(jdbc).plan(7L, List.of(
                new ClientImport.Row("Aytən Məmmədova", null, null, "050 111 22 33", null, null, null, null),
                new ClientImport.Row("Leyla", null, null, "0551234567", "LEYLA@x.az", null, null, "VIP"),
                new ClientImport.Row("Leyla K", null, null, null, "leyla@x.az", null, null, null),
                new ClientImport.Row(null, null, null, null, "bad-email", null, null, null)));

        assertThat(p.rows()).extracting(ClientImport.Outcome::status)
                .containsExactly("MERGE_EXISTING", "NEW", "MERGE_IN_FILE", "ERROR");
        assertThat(p.rows().get(0).matchedName()).isEqualTo("Aytən M");
        assertThat(p.rows().get(3).reason()).contains("Invalid e-mail");
        assertThat(p.counts()).containsEntry("NEW", 1).containsEntry("ERROR", 1);
    }
}
