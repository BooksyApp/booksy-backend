package com.booksy.staff.service;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.staff.dto.ShiftCreateRequest;
import com.booksy.staff.dto.ShiftUpdateRequest;
import com.booksy.util.TimeParsing;

/**
 * #72: SQL + validation for {@code /api/shifts/**}, moved out of {@code ShiftController}.
 *
 * Shifts are staff-level schedule overrides (different from recurring working hours).
 * They live in the {@code shifts} table (V1). Behaviour is unchanged — same queries,
 * same 400/403/409/404 responses.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ShiftService {

    private static final String SHIFT_SELECT =
            "SELECT s.id, s.business_id, s.staff_id, st.name AS staff_name, " +
            "s.shift_date, s.start_time, s.end_time, s.notes " +
            "FROM shifts s LEFT JOIN staff st ON st.id = s.staff_id ";

    private final JdbcTemplate jdbc;

    public List<Map<String, Object>> listByBusinessAndDate(Long businessId, LocalDate date) {
        log.debug("GET /api/shifts/business/{}/date/{}", businessId, date);
        return jdbc.queryForList(
                SHIFT_SELECT + "WHERE s.business_id = ? AND s.shift_date = ? ORDER BY s.start_time",
                businessId, date);
    }

    public List<Map<String, Object>> listByStaffAndDate(Long staffId, LocalDate date) {
        log.debug("GET /api/shifts/staff/{}/date/{}", staffId, date);
        return jdbc.queryForList(
                SHIFT_SELECT + "WHERE s.staff_id = ? AND s.shift_date = ? ORDER BY s.start_time",
                staffId, date);
    }

    public Map<String, Object> create(Long businessId, ShiftCreateRequest req) {
        if (req.staffId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "staffId is required");
        }
        Long staffId = req.staffId();

        String dateVal = req.shiftDate() != null ? req.shiftDate() : req.date();
        if (dateVal == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "shiftDate is required");
        }
        LocalDate shiftDate = TimeParsing.parseDate(dateVal, "shiftDate");

        if (req.startTime() == null || req.endTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startTime and endTime are required");
        }
        // #140: parse once through the shared helper (no substring truncation), then use
        // the canonical HH:mm[:ss] form for the ::time casts below.
        LocalTime st = TimeParsing.parseTime(req.startTime(), "startTime");
        LocalTime et = TimeParsing.parseTime(req.endTime(), "endTime");
        String startTime = st.toString();
        String endTime = et.toString();
        String notes = req.notes();

        if (!st.isBefore(et)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startTime must be before endTime");
        }
        Integer overlap = jdbc.queryForObject(
                "SELECT COUNT(*) FROM shifts WHERE staff_id = ? AND shift_date = ? AND start_time < ?::time AND end_time > ?::time",
                Integer.class, staffId, Date.valueOf(shiftDate), endTime, startTime);
        if (overlap != null && overlap > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This staff member already has a shift overlapping that time");
        }

        // The path businessId is owner-verified by the tenant filter; the staff member
        // must exist, belong to it, and be active (#267 — a shift can't be created
        // against another tenant's staff or a deactivated person).
        Object[] staffRow = jdbc.query("SELECT business_id, is_active FROM staff WHERE id = ?",
                rs -> rs.next()
                        ? new Object[] {rs.getObject("business_id", Long.class), rs.getObject("is_active", Boolean.class)}
                        : null,
                staffId);
        if (staffRow == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown staff member " + staffId);
        }
        Long staffBusinessId = (Long) staffRow[0];
        if (staffBusinessId != null && !staffBusinessId.equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Staff does not belong to business " + businessId);
        }
        if (!Boolean.TRUE.equals(staffRow[1])) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Staff member " + staffId + " is deactivated");
        }

        Long id = jdbc.queryForObject(
                "INSERT INTO shifts (business_id, staff_id, shift_date, start_time, end_time, notes, created_at, updated_at) " +
                "VALUES (?, ?, ?, ?::time, ?::time, ?, NOW(), NOW()) RETURNING id",
                Long.class,
                businessId, staffId, Date.valueOf(shiftDate), startTime, endTime, notes);

        return fetchShiftById(id);
    }

    public Map<String, Object> update(Long id, Long businessId, ShiftUpdateRequest req) {
        int rows = jdbc.update(
                "UPDATE shifts SET " +
                "shift_date = COALESCE(?::date, shift_date), " +
                "start_time = COALESCE(?::time, start_time), " +
                "end_time   = COALESCE(?::time, end_time), " +
                "notes      = COALESCE(?, notes), " +
                "updated_at = NOW() " +
                "WHERE id = ? AND business_id = ?",
                req.shiftDate() != null ? TimeParsing.parseDate(req.shiftDate(), "shiftDate").toString() : null,
                req.startTime() != null ? TimeParsing.parseTime(req.startTime(), "startTime").toString() : null,
                req.endTime() != null ? TimeParsing.parseTime(req.endTime(), "endTime").toString() : null,
                req.notes(),
                id, businessId);

        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found: " + id);
        }
        return fetchShiftById(id);
    }

    public void delete(Long id, Long businessId) {
        int rows = jdbc.update("DELETE FROM shifts WHERE id = ? AND business_id = ?", id, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found: " + id);
        }
    }

    private Map<String, Object> fetchShiftById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(SHIFT_SELECT + "WHERE s.id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found: " + id);
        return rows.get(0);
    }
}
