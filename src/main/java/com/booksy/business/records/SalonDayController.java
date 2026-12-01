package com.booksy.business.records;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * What the salon knows about its clients, what it spends, and the sheet it prints.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
@IdsOut(value = PublicIdKind.CLIENT, nested = {@IdsOut.Nest(key = "notes", kind = PublicIdKind.CLIENT_NOTE), @IdsOut.Nest(key = "photos", kind = PublicIdKind.CLIENT_PHOTO)})
public class SalonDayController {

    private final ClientRecordService clients;
    private final ExpenseService expenses;
    private final DaySheetService daySheet;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    private final com.booksy.platform.ids.api.PublicIds publicIds;

    public SalonDayController(ClientRecordService clients, ExpenseService expenses, DaySheetService daySheet,
                              com.booksy.booking.api.BookingRefs bookingRefs, com.booksy.platform.ids.api.PublicIds publicIds) {
        this.bookingRefs = bookingRefs;
        this.publicIds = publicIds;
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
    @IdsOut(PublicIdKind.CLIENT_NOTE)
    public List<Map<String, Object>> clientAlerts(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return clients.alerts(businessId, clientId);
    }

    @PostMapping("/clients/{clientId}/notes")
    @IdsOut(PublicIdKind.CLIENT_NOTE)
    public Map<String, Object> addNote(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                       @RequestBody NoteRequest body) {
        return clients.addNote(businessId, clientId, body.kind(), body.body(),
                Boolean.TRUE.equals(body.pinned()), bookingRefs.resolveOrNull(body.appointmentId()), body.authorId(), body.authorName());
    }

    public record NoteRequest(String kind, String body, Boolean pinned, String appointmentId,
                              @IdOf(PublicIdKind.USER) Long authorId, String authorName) {}

    @PutMapping("/client-notes/{noteId}")
    @IdsOut(PublicIdKind.CLIENT_NOTE)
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
    @IdsOut(PublicIdKind.CLIENT_PHOTO)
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
    @IdsOut(PublicIdKind.EXPENSE)
    public List<Map<String, Object>> expenses(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String category) {
        return expenses.list(businessId, from, to, category);
    }

    @PostMapping("/expenses")
    @IdsOut(PublicIdKind.EXPENSE)
    public Map<String, Object> addExpense(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return expenses.add(businessId, IdRefs.withId(publicIds, body, "supplierId", PublicIdKind.SUPPLIER));
    }

    @PutMapping("/expenses/{expenseId}")
    @IdsOut(PublicIdKind.EXPENSE)
    public Map<String, Object> updateExpense(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.EXPENSE) long expenseId, @RequestBody Map<String, Object> body) {
        return expenses.update(businessId, expenseId, body);
    }

    @DeleteMapping("/expenses/{expenseId}")
    public void deleteExpense(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.EXPENSE) long expenseId) {
        expenses.delete(businessId, expenseId);
    }

    @GetMapping("/profit-and-loss")
    @IdsOut(PublicIdKind.EXPENSE)
    public Map<String, Object> profitAndLoss(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return expenses.profitAndLoss(businessId, from, to);
    }

    /** HUB-V3: profit month by month (revenue − refunds − expenses − wages − booqi commission). */
    @GetMapping("/profit-and-loss/monthly")
    @IdsOut(PublicIdKind.EXPENSE)
    public Map<String, Object> profitByMonth(
            @PathVariable long businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
            @RequestParam(defaultValue = "12") int months) {
        return expenses.monthly(businessId, end != null ? end : LocalDate.now(), months);
    }

    // ----- the printed sheet -----

    @GetMapping("/day-sheet")
    @IdsOut(value = PublicIdKind.APPOINTMENT, nested = {@IdsOut.Nest(key = "working", kind = PublicIdKind.STAFF), @IdsOut.Nest(key = "business", kind = PublicIdKind.BUSINESS)})
    public Map<String, Object> daySheet(@PathVariable long businessId,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                        @org.springframework.web.bind.annotation.RequestAttribute(
                                                name = com.booksy.platform.security.TenantAuthorizationFilter.STAFF_SCOPE_ATTR,
                                                required = false) Long staffScope) {
        // ROLES-2026-12: a team member who sees only their own calendar gets only their appointments.
        return daySheet.forDate(businessId, date, staffScope);
    }
}
