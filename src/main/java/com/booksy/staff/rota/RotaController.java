package com.booksy.staff.rota;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Who is working, what they worked, and what to pay them.
 *
 * <p>Under {@code /api/businesses/{businessId}/…} because that prefix is already tenant
 * checked as {@code @self}; a rota is one of the more sensitive things a salon holds.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
@IdsOut(value = PublicIdKind.BUSINESS, nested = {@IdsOut.Nest(key = "staff", kind = PublicIdKind.STAFF)})
public class RotaController {

    private final RotaService rota;
    private final TimesheetService timesheets;
    private final PayrollService payroll;

    public RotaController(RotaService rota, TimesheetService timesheets, PayrollService payroll) {
        this.rota = rota;
        this.timesheets = timesheets;
        this.payroll = payroll;
    }

    // ----- the rota -----

    @GetMapping("/rota")
    public Map<String, Object> rota(@PathVariable long businessId,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart) {
        return rota.week(businessId, weekStart);
    }

    @PutMapping("/rota/shifts")
    @IdsOut(PublicIdKind.SHIFT)
    public Map<String, Object> setShift(@PathVariable long businessId, @RequestBody ShiftRequest body) {
        return rota.setShift(businessId, body.staffId(), body.date(), body.start(), body.end(), body.notes());
    }

    public record ShiftRequest(@IdOf(PublicIdKind.STAFF) long staffId,
                               @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                               String start, String end, String notes) {}

    @DeleteMapping("/rota/shifts")
    public void clearShift(@PathVariable long businessId, @RequestParam @IdOf(PublicIdKind.STAFF) long staffId,
                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        rota.clearShift(businessId, staffId, date);
    }

    @PostMapping("/rota/copy")
    public Map<String, Object> copyWeek(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return rota.copyWeek(businessId, from, to);
    }

    @GetMapping("/rota/blocks")
    @IdsOut(PublicIdKind.RECURRING_BLOCK)
    public List<Map<String, Object>> blocks(@PathVariable long businessId) {
        return rota.blocks(businessId);
    }

    @PostMapping("/rota/blocks")
    @IdsOut(PublicIdKind.RECURRING_BLOCK)
    public Map<String, Object> addBlock(@PathVariable long businessId, @RequestBody BlockRequest body) {
        return rota.addBlock(businessId, body.staffId(), body.label(), body.days(),
                body.start(), body.end(), body.validFrom(), body.validTo());
    }

    public record BlockRequest(@IdOf(PublicIdKind.STAFF) Long staffId, String label, List<Integer> days, String start, String end,
                               String validFrom, String validTo) {}

    @DeleteMapping("/rota/blocks/{blockId}")
    public void removeBlock(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.RECURRING_BLOCK) long blockId) {
        rota.removeBlock(businessId, blockId);
    }

    // ----- timesheets -----

    @GetMapping("/timesheets")
    @IdsOut(value = PublicIdKind.BUSINESS, nested = {@IdsOut.Nest(key = "entries", kind = PublicIdKind.TIME_ENTRY)})
    public Map<String, Object> timesheets(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return timesheets.summary(businessId, from, to);
    }

    @GetMapping("/timesheets/open")
    @IdsOut(PublicIdKind.TIME_ENTRY)
    public List<Map<String, Object>> clockedIn(@PathVariable long businessId) {
        return timesheets.open(businessId);
    }

    @PostMapping("/timesheets/clock-in")
    @IdsOut(PublicIdKind.TIME_ENTRY)
    public Map<String, Object> clockIn(@PathVariable long businessId, @RequestBody ClockRequest body) {
        return timesheets.clockIn(businessId, body.staffId());
    }

    @PostMapping("/timesheets/clock-out")
    @IdsOut(PublicIdKind.TIME_ENTRY)
    public Map<String, Object> clockOut(@PathVariable long businessId, @RequestBody ClockRequest body) {
        return timesheets.clockOut(businessId, body.staffId(),
                body.breakMinutes() != null ? body.breakMinutes() : 0);
    }

    public record ClockRequest(@IdOf(PublicIdKind.STAFF) long staffId, Integer breakMinutes) {}

    @PutMapping("/timesheets/{entryId}")
    @IdsOut(PublicIdKind.TIME_ENTRY)
    public Map<String, Object> correctEntry(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.TIME_ENTRY) long entryId,
                                            @RequestBody CorrectionRequest body) {
        return timesheets.correct(businessId, entryId, body.clockIn(), body.clockOut(),
                body.breakMinutes(), body.note(), body.editorId());
    }

    public record CorrectionRequest(String clockIn, String clockOut, Integer breakMinutes,
                                    String note, @IdOf(PublicIdKind.USER) Long editorId) {}

    // ----- payroll -----

    @GetMapping("/payroll")
    @IdsOut(PublicIdKind.PAYROLL_RUN)
    public List<Map<String, Object>> payrollRuns(@PathVariable long businessId) {
        return payroll.list(businessId);
    }

    @GetMapping("/payroll/{runId}")
    @IdsOut(value = PublicIdKind.PAYROLL_RUN, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PAYROLL_LINE)})
    public Map<String, Object> payrollRun(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId) {
        return payroll.get(businessId, runId);
    }

    @PostMapping("/payroll")
    @IdsOut(value = PublicIdKind.PAYROLL_RUN, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PAYROLL_LINE)})
    public Map<String, Object> buildPayroll(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return payroll.build(businessId, from, to);
    }

    /** Deletes a DRAFT run (409 once approved or paid). Needs payroll.run (any non-read /payroll/** write). */
    @DeleteMapping("/payroll/{runId}")
    public void deletePayrollDraft(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId) {
        payroll.deleteDraft(businessId, runId);
    }

    @PutMapping("/payroll/{runId}/lines/{lineId}")
    // Returns the whole run (like approve/paid), so its own id is a run id and its lines nest.
    @IdsOut(value = PublicIdKind.PAYROLL_RUN, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PAYROLL_LINE)})
    public Map<String, Object> adjustLine(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId,
                                          @PathVariable @IdOf(PublicIdKind.PAYROLL_LINE) long lineId, @RequestBody AdjustRequest body) {
        return payroll.adjust(businessId, runId, lineId, body.amount(), body.note());
    }

    public record AdjustRequest(BigDecimal amount, String note) {}

    @PostMapping("/payroll/{runId}/approve")
    @IdsOut(value = PublicIdKind.PAYROLL_RUN, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PAYROLL_LINE)})
    public Map<String, Object> approvePayroll(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId,
                                              @RequestBody(required = false) ApproveRequest body) {
        return payroll.approve(businessId, runId, body != null ? body.approverId() : null);
    }

    public record ApproveRequest(@IdOf(PublicIdKind.USER) Long approverId) {}

    @PostMapping("/payroll/{runId}/paid")
    @IdsOut(value = PublicIdKind.PAYROLL_RUN, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PAYROLL_LINE)})
    public Map<String, Object> markPayrollPaid(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId,
                                               @RequestBody(required = false) PaidRequest body) {
        return payroll.markPaid(businessId, runId, body != null ? body.paidOn() : null, body != null ? body.method() : null);
    }

    public record PaidRequest(@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate paidOn, String method) {}

    // ----- advances (taken off the next pay run) -----

    @GetMapping("/payroll/advances")
    @IdsOut(PublicIdKind.STAFF_ADVANCE)
    public List<Map<String, Object>> advances(@PathVariable long businessId,
                                              @RequestParam(required = false) @IdOf(PublicIdKind.STAFF) Long staffId) {
        return payroll.advances(businessId, staffId);
    }

    @PostMapping("/payroll/advances")
    @IdsOut(PublicIdKind.STAFF_ADVANCE)
    public Map<String, Object> addAdvance(@PathVariable long businessId, @RequestBody AdvanceRequest body) {
        return payroll.addAdvance(businessId, body.staffId(), body.amount(), body.givenOn(), body.note());
    }

    @DeleteMapping("/payroll/advances/{advanceId}")
    public void deleteAdvance(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF_ADVANCE) long advanceId) {
        payroll.deleteAdvance(businessId, advanceId);
    }

    public record AdvanceRequest(@IdOf(PublicIdKind.STAFF) long staffId, BigDecimal amount,
                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate givenOn, String note) {}

}
