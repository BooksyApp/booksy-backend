package com.booksy.booking.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.Test;

/** #284: the hand-rolled RFC 5545 subset this feature needs. */
class IcsWriterTest {

    @Test
    void producesAValidMinimalCalendarForOneEvent() {
        IcsWriter.Event e = new IcsWriter.Event(
                "appointment-1@booksy", "Haircut", "Client: Jane",
                LocalDate.of(2026, 9, 21), LocalTime.of(14, 0), LocalTime.of(14, 30));

        String ics = IcsWriter.write(List.of(e));

        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\n").endsWith("END:VCALENDAR\r\n");
        assertThat(ics).contains("BEGIN:VEVENT\r\n", "END:VEVENT\r\n");
        assertThat(ics).contains("UID:appointment-1@booksy\r\n");
        assertThat(ics).contains("SUMMARY:Haircut\r\n");
        assertThat(ics).contains("DESCRIPTION:Client: Jane\r\n");
        assertThat(ics).contains("DTSTART:20260921T140000\r\n");
        assertThat(ics).contains("DTEND:20260921T143000\r\n");
    }

    @Test
    void emptyEventListProducesAnEmptyButValidCalendar() {
        String ics = IcsWriter.write(List.of());

        assertThat(ics).isEqualTo("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Booksy//Appointments//EN\r\nCALSCALE:GREGORIAN\r\nEND:VCALENDAR\r\n");
    }

    @Test
    void escapesCommasSemicolonsAndNewlinesInTextFields() {
        IcsWriter.Event e = new IcsWriter.Event(
                "u1", "Cut, Color; Style\nnext line", null,
                LocalDate.of(2026, 1, 1), LocalTime.of(9, 0), LocalTime.of(10, 0));

        String ics = IcsWriter.write(List.of(e));

        assertThat(ics).contains("SUMMARY:Cut\\, Color\\; Style\\nnext line\r\n");
    }

    @Test
    void multipleEventsEachGetTheirOwnVevent() {
        IcsWriter.Event a = new IcsWriter.Event("a", "First", null, LocalDate.of(2026, 1, 1), LocalTime.of(9, 0), LocalTime.of(9, 30));
        IcsWriter.Event b = new IcsWriter.Event("b", "Second", null, LocalDate.of(2026, 1, 2), LocalTime.of(10, 0), LocalTime.of(10, 30));

        String ics = IcsWriter.write(List.of(a, b));

        assertThat(ics.split("BEGIN:VEVENT").length - 1).isEqualTo(2);
        assertThat(ics).contains("SUMMARY:First\r\n").contains("SUMMARY:Second\r\n");
    }
}
