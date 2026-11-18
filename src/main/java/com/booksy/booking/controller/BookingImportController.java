package com.booksy.booking.controller;

import java.util.List;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.BookingImport;

/**
 * FG-W2-03: future-booking import from another calendar. The hub parses the file (ICS or CSV) and
 * maps staff and service names; these two calls classify the rows (preview, nothing written) and
 * apply them. Who may: BOOKINGS_ALL (TeamPermissions).
 */
@RestController
public class BookingImportController {

    public record ImportRequest(List<BookingImport.Row> rows) {}

    private final BookingImport imports;

    public BookingImportController(BookingImport imports) {
        this.imports = imports;
    }

    @PostMapping("/api/bookings/business/{businessId}/import/preview")
    public BookingImport.Plan preview(@PathVariable long businessId, @RequestBody ImportRequest body) {
        return imports.plan(businessId, body == null ? null : body.rows());
    }

    @PostMapping("/api/bookings/business/{businessId}/import")
    public BookingImport.Plan run(@PathVariable long businessId, @RequestBody ImportRequest body) {
        return imports.run(businessId, body == null ? null : body.rows());
    }
}
