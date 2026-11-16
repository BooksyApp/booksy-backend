package com.booksy.staff.rota;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Who is working, what they worked, and what to pay them.
 *
 * <p>Under {@code /api/businesses/{businessId}/…} because that prefix is already tenant
 * checked as {@code @self}; a rota is one of the more sensitive things a salon holds.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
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
    public Map<String, Object> setShift(@PathVariable long businessId, @RequestBody ShiftRequest body) {
        return rota.setShift(businessId, body.staffId(), body.date(), body.start(), body.end(), body.notes());
    }

    public record ShiftRequest(long staffId,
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
    public List<Map<String, Object>> blocks(@PathVariable long businessId) {
        return rota.blocks(businessId);
    }

    @PostMapping("/rota/blocks")
    public Map<String, Object> addBlock(@PathVariable long businessId, @RequestBody BlockRequest body) {
        return rota.addBlock(businessId, body.staffId(), body.label(), body.days(),
                body.start(), body.end(), body.validFrom(), body.validTo());
    }

    public record BlockRequest(Long staffId, String label, List<Integer> days, String start, String end,
                               String validFrom, String validTo) {}

    @DeleteMapping("/rota/blocks/{blockId}")
    public void removeBlock(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.RECURRING_BLOCK) long blockId) {
        rota.removeBlock(businessId, blockId);
    }

    // ----- timesheets -----

    @GetMapping("/timesheets")
    public Map<String, Object> timesheets(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return timesheets.summary(businessId, from, to);
    }

    @GetMapping("/timesheets/open")
    public List<Map<String, Object>> clockedIn(@PathVariable long businessId) {
        return timesheets.open(businessId);
    }

    @PostMapping("/timesheets/clock-in")
    public Map<String, Object> clockIn(@PathVariable long businessId, @RequestBody ClockRequest body) {
        return timesheets.clockIn(businessId, body.staffId());
    }

    @PostMapping("/timesheets/clock-out")
    public Map<String, Object> clockOut(@PathVariable long businessId, @RequestBody ClockRequest body) {
        return timesheets.clockOut(businessId, body.staffId(),
                body.breakMinutes() != null ? body.breakMinutes() : 0);
    }

    public record ClockRequest(long staffId, Integer breakMinutes) {}

    @PutMapping("/timesheets/{entryId}")
    public Map<String, Object> correctEntry(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.TIME_ENTRY) long entryId,
                                            @RequestBody CorrectionRequest body) {
        return timesheets.correct(businessId, entryId, body.clockIn(), body.clockOut(),
                body.breakMinutes(), body.note(), body.editorId());
    }

    public record CorrectionRequest(String clockIn, String clockOut, Integer breakMinutes,
                                    String note, Long editorId) {}

    // ----- payroll -----

    @GetMapping("/payroll")
    public List<Map<String, Object>> payrollRuns(@PathVariable long businessId) {
        return payroll.list(businessId);
    }

    @GetMapping("/payroll/{runId}")
    public Map<String, Object> payrollRun(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId) {
        return payroll.get(businessId, runId);
    }

    @PostMapping("/payroll")
    public Map<String, Object> buildPayroll(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return payroll.build(businessId, from, to);
    }

    @PutMapping("/payroll/{runId}/lines/{lineId}")
    public Map<String, Object> adjustLine(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId,
                                          @PathVariable @IdOf(PublicIdKind.PAYROLL_LINE) long lineId, @RequestBody AdjustRequest body) {
        return payroll.adjust(businessId, runId, lineId, body.amount(), body.note());
    }

    public record AdjustRequest(BigDecimal amount, String note) {}

    @PostMapping("/payroll/{runId}/approve")
    public Map<String, Object> approvePayroll(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId,
                                              @RequestBody(required = false) ApproveRequest body) {
        return payroll.approve(businessId, runId, body != null ? body.approverId() : null);
    }

    public record ApproveRequest(Long approverId) {}

    @PostMapping("/payroll/{runId}/paid")
    public Map<String, Object> markPayrollPaid(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYROLL_RUN) long runId) {
        return payroll.markPaid(businessId, runId);
    }

}
