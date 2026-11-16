package com.booksy.business.records;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * What the salon knows about its clients, what it spends, and the sheet it prints.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
public class SalonDayController {

    private final ClientRecordService clients;
    private final ExpenseService expenses;
    private final DaySheetService daySheet;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    public SalonDayController(ClientRecordService clients, ExpenseService expenses, DaySheetService daySheet,
                              com.booksy.booking.api.BookingRefs bookingRefs) {
        this.bookingRefs = bookingRefs;
        this.clients = clients;
        this.expenses = expenses;
        this.daySheet = daySheet;
    }

    // ----- client records -----

    @GetMapping("/clients/{clientId}/record")
    public Map<String, Object> clientRecord(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return clients.record(businessId, clientId);
    }

    @GetMapping("/clients/{clientId}/alerts")
    public List<Map<String, Object>> clientAlerts(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return clients.alerts(businessId, clientId);
    }

    @PostMapping("/clients/{clientId}/notes")
    public Map<String, Object> addNote(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                       @RequestBody NoteRequest body) {
        return clients.addNote(businessId, clientId, body.kind(), body.body(),
                Boolean.TRUE.equals(body.pinned()), bookingRefs.resolveOrNull(body.appointmentId()), body.authorId(), body.authorName());
    }

    public record NoteRequest(String kind, String body, Boolean pinned, String appointmentId,
                              Long authorId, String authorName) {}

    @PutMapping("/client-notes/{noteId}")
    public Map<String, Object> updateNote(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT_NOTE) long noteId,
                                          @RequestBody NoteUpdate body) {
        return clients.updateNote(businessId, noteId, body.body(), body.pinned());
    }

    public record NoteUpdate(String body, Boolean pinned) {}

    @DeleteMapping("/client-notes/{noteId}")
    public void deleteNote(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT_NOTE) long noteId) {
        clients.deleteNote(businessId, noteId);
    }

    @PostMapping("/clients/{clientId}/photos")
    public Map<String, Object> addPhoto(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                        @RequestBody PhotoRequest body) {
        return clients.addPhoto(businessId, clientId, body.url(), body.kind(), body.caption(), bookingRefs.resolveOrNull(body.appointmentId()));
    }

    public record PhotoRequest(String url, String kind, String caption, String appointmentId) {}

    @DeleteMapping("/client-photos/{photoId}")
    public void deletePhoto(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT_PHOTO) long photoId) {
        clients.deletePhoto(businessId, photoId);
    }

    // ----- expenses -----

    @GetMapping("/expenses")
    public List<Map<String, Object>> expenses(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String category) {
        return expenses.list(businessId, from, to, category);
    }

    @PostMapping("/expenses")
    public Map<String, Object> addExpense(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return expenses.add(businessId, body);
    }

    @DeleteMapping("/expenses/{expenseId}")
    public void deleteExpense(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.EXPENSE) long expenseId) {
        expenses.delete(businessId, expenseId);
    }

    @GetMapping("/profit-and-loss")
    public Map<String, Object> profitAndLoss(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return expenses.profitAndLoss(businessId, from, to);
    }

    // ----- the printed sheet -----

    @GetMapping("/day-sheet")
    public Map<String, Object> daySheet(@PathVariable long businessId,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return daySheet.forDate(businessId, date);
    }
}
