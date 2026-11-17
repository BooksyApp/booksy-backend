package com.booksy.booking.controller;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.WhatsAppReminderService;

/** FG-W1-01: hub "Sabahkı müştərilər" — manual WhatsApp reminders. Tenant-checked by the path. */
@RestController
public class WhatsAppReminderController {

    private final WhatsAppReminderService reminders;

    public WhatsAppReminderController(WhatsAppReminderService reminders) {
        this.reminders = reminders;
    }

    /** {date, rows:[{id, clientName, phone, serviceName, staffName, startTime, text, waUrl, sentAt}]}; default tomorrow. */
    @GetMapping("/api/businesses/{businessId}/whatsapp-reminders")
    public Map<String, Object> list(@PathVariable long businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return reminders.list(businessId, date);
    }

    /** Body {"sent": true|false}; the booking is addressed by its public id. */
    @PutMapping("/api/businesses/{businessId}/whatsapp-reminders/{appointmentId}")
    public ResponseEntity<Void> mark(@PathVariable long businessId, @PathVariable UUID appointmentId,
            @RequestBody(required = false) Map<String, Object> body) {
        reminders.markSent(businessId, appointmentId, body == null || !Boolean.FALSE.equals(body.get("sent")));
        return ResponseEntity.noContent().build();
    }
}
