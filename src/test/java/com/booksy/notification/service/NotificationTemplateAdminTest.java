package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class NotificationTemplateAdminTest {

    private static NotificationTemplateAdminService.Def def(String key) {
        return NotificationTemplateAdminService.CATALOGUE.stream().filter(d -> d.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void acceptsKnownVariablesAndRejectsOthers() {
        var d = def("email.confirmed.preheader");
        assertThat(NotificationTemplateAdminService.validate(d, "Rezerv {0} salonunda")).isEqualTo("Rezerv {0} salonunda");
        assertThatThrownBy(() -> NotificationTemplateAdminService.validate(d, "{1} yoxdur")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> NotificationTemplateAdminService.validate(d, "<b>hi</b> {0}")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> NotificationTemplateAdminService.validate(d, "  ")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> NotificationTemplateAdminService.validate(d, "broken {0")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void formatKeepsApostrophesAndFillsVariables() {
        assertThat(MessageOverrides.format("{0}'s booking", Locale.ENGLISH, "Aysel")).isEqualTo("Aysel's booking");
        assertThat(MessageOverrides.format("plain 'text'", Locale.ENGLISH)).isEqualTo("plain 'text'");
    }

    @Test
    void everyCatalogueKeyHasAsManySamplesAsVariables() {
        for (var d : NotificationTemplateAdminService.CATALOGUE) assertThat(d.sample()).hasSameSizeAs(d.vars());
    }
}
