package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WhatsAppReminderServiceTest {

    @Test
    void phonesBecomeWaMeDigits() {
        assertThat(WhatsAppReminderService.e164Digits("050 123 45 67")).isEqualTo("994501234567");
        assertThat(WhatsAppReminderService.e164Digits("501234567")).isEqualTo("994501234567");
        assertThat(WhatsAppReminderService.e164Digits("+994 50 123-45-67")).isEqualTo("994501234567");
        assertThat(WhatsAppReminderService.e164Digits("0048 600 100 200")).isEqualTo("48600100200");
        assertThat(WhatsAppReminderService.e164Digits("12345")).isNull();
        assertThat(WhatsAppReminderService.e164Digits(null)).isNull();
    }

    @Test
    void textIsInTheClientsLanguage() {
        assertThat(WhatsAppReminderService.text("az", "Aysel", "Nərgiz", "Manikür", "10:30", null, "L"))
                .isEqualTo("Salam Aysel! Xatırlatma: sabah saat 10:30 — Nərgiz, Manikür. Ləğv etmək və ya dəyişmək üçün: L");
        assertThat(WhatsAppReminderService.text("ru", null, "S", "X", "09:00", null, "L")).startsWith("Здравствуйте! Напоминаем: завтра в 09:00");
        assertThat(WhatsAppReminderService.text("en", "Ann", "S", "X", "09:00", "20.11.2026", "L")).contains("20.11.2026 at 09:00");
        assertThat(WhatsAppReminderService.locale("ru-RU")).isEqualTo("ru");
        assertThat(WhatsAppReminderService.locale(null)).isEqualTo("az");
    }
}
