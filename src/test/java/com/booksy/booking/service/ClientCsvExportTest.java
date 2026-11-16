package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClientCsvExportTest {

    @Test
    void formulasAreDefusedButPhonesStayAsTheyAre() {
        assertThat(ClientCsvExport.cell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(ClientCsvExport.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(ClientCsvExport.cell("+cmd")).isEqualTo("'+cmd");
        assertThat(ClientCsvExport.cell("+994 50 123 45 67")).isEqualTo("+994 50 123 45 67");
    }

    @Test
    void commasAndQuotesAreQuoted() {
        assertThat(ClientCsvExport.cell("Əliyeva, Aysel")).isEqualTo("\"Əliyeva, Aysel\"");
        assertThat(ClientCsvExport.cell("")).isEmpty();
        assertThat(ClientCsvExport.cell(null)).isEmpty();
    }
}
