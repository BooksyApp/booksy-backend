package com.booksy.staff.service;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.staff.dto.StaffCreateRequest;
import com.booksy.staff.dto.StaffDto;
import com.booksy.staff.model.Staff;
import com.booksy.staff.model.StaffWorkingHours;
import com.booksy.staff.repository.StaffRepository;
import com.booksy.staff.repository.StaffWorkingHoursRepository;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffService {

    private final StaffRepository staffRepository;
    private final StaffWorkingHoursRepository staffWorkingHoursRepository;
    private final com.booksy.booking.api.StaffAppointmentsApi bookingAppointments;  // #198
    private final StaffInviteService staffInvites; // #55

    /**
     * Fetch a single active staff member by ID, including their working hours.
     */
    // noRollbackFor: StaffDirectoryApiImpl.findStaff swallows the 404; it must not poison the caller's tx.
    @Transactional(readOnly = true, noRollbackFor = ResponseStatusException.class)
    public StaffDto getById(Long id) {
        log.debug("Fetching staff with id={}", id);
        Staff staff = staffRepository.findByIdAndIsActiveTrue(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Staff not found with id: " + id));
        List<StaffWorkingHours> hours = staffWorkingHoursRepository.findByStaffId(id);
        return toDto(staff, hours);
    }

    /**
     * Return all active staff. If {@code businessId} is provided, filter by business.
     */
    @Transactional(readOnly = true)
    public List<StaffDto> getAllActive(Long businessId) {
        log.debug("Fetching all active staff, businessId={}", businessId);
        // #199: without a businessId this returned every tenant's staff. Require it.
        if (businessId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");
        }
        List<Staff> staffList = staffRepository.findByBusinessIdAndIsActiveTrue(businessId);

        if (staffList.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> ids = staffList.stream().map(Staff::getId).collect(Collectors.toList());
        List<StaffWorkingHours> allHours = staffWorkingHoursRepository.findByStaffIdIn(ids);

        Map<Long, List<StaffWorkingHours>> hoursByStaffId = allHours.stream()
                .collect(Collectors.groupingBy(StaffWorkingHours::getStaffId));

        return staffList.stream()
                .map(s -> toDto(s, hoursByStaffId.getOrDefault(s.getId(), Collections.emptyList())))
                .collect(Collectors.toList());
    }

    /**
     * Return all active staff belonging to a specific business.
     */
    @Transactional(readOnly = true)
    public List<StaffDto> getAllByBusiness(Long businessId) {
        log.debug("Fetching staff for businessId={}", businessId);
        List<Staff> staffList = staffRepository.findByBusinessIdAndIsActiveTrue(businessId);
        if (staffList.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> ids = staffList.stream().map(Staff::getId).collect(Collectors.toList());
        List<StaffWorkingHours> allHours = staffWorkingHoursRepository.findByStaffIdIn(ids);
        Map<Long, List<StaffWorkingHours>> hoursByStaffId = allHours.stream()
                .collect(Collectors.groupingBy(StaffWorkingHours::getStaffId));
        return staffList.stream()
                .map(s -> toDto(s, hoursByStaffId.getOrDefault(s.getId(), Collections.emptyList())))
                .collect(Collectors.toList());
    }

    /** Create without a known caller (internal / tests). */
    @Transactional
    public StaffDto create(StaffCreateRequest request) {
        return create(request, null);
    }

    /**
     * Founder rule: a salon cannot add a team member silently. Every new member needs an email
     * and gets an invitation automatically. The only exemption is the owner's own profile
     * (linked to the owner's account, so there is nobody to invite).
     */
    @Transactional
    public StaffDto create(StaffCreateRequest request, Long callerUserId) {
        log.info("Creating staff member name='{}', businessId={}", request.name(), request.businessId());
        String email = request.email() == null ? null : request.email().trim();
        if (email == null || email.isEmpty()) {
            // "Just me" in the sign-up wizard: the owner's first profile, sent without an email.
            email = request.businessId() == null ? null
                    : staffInvites.ownerEmailForFirstSelfProfile(request.businessId(), callerUserId).orElse(null);
            if (email == null) {
                throw emailRequired();
            }
        }
        staffInvites.requireNoExistingAccount(request.businessId(), email);
        requireUniqueContact(request.businessId(), email, request.phone(), null);   // #271
        Staff staff = Staff.builder()
                .businessId(request.businessId())
                .name(request.name())
                .email(email)
                .phone(request.phone())
                .position(request.position())
                .avatarUrl(com.booksy.platform.storage.ImageStorage.requireUploadUrl(request.avatarUrl()))   // SEC-25
                .isActive(true)
                .visible(request.visible() == null || request.visible())
                .platform(StaffInviteService.normalizePlatform(request.platform()))
                .build();
        staff = staffRepository.save(staff);

        List<StaffWorkingHours> hours = saveWorkingHours(staff.getId(), request.schedule());
        log.info("Created staff id={} with {} working hour entries", staff.getId(), hours.size());
        // LR-03: the owner as their own staff. Already linked, so no invite: inviting the
        // owner's own account threw 409 ("already on this team") and rolled the row back (R-1).
        boolean ownerSelf = staffInvites.linkOwnerIfSelf(staff.getId());
        if (ownerSelf && request.visible() == null) {
            // Founder rule: the owner's own profile is not a specialist unless the owner says so.
            staff.setVisible(false);
        }
        StaffDto dto = toDto(staff, hours);
        if (ownerSelf) {
            return dto.withInvite(StaffInviteService.InviteStatus.ACCEPTED.name(), null, null);
        }
        // Always invite (inviteAndCreateAccount is no longer optional). A mail that cannot be
        // queued keeps the member and answers FAILED so the client can offer "resend".
        return withInviteResult(dto, staffInvites.invite(staff.getId(), request.platform()));
    }

    private static StaffDto withInviteResult(StaffDto dto, Map<String, Object> r) {
        if (r == null) return dto;
        Object st = r.get("status");
        return dto.withInvite(st == null ? StaffInviteService.InviteStatus.SENT.name() : String.valueOf(st),
                r.get("sentAt") == null ? null : String.valueOf(r.get("sentAt")),
                r.get("expiresAt") == null ? null : String.valueOf(r.get("expiresAt")));
    }

    private static com.booksy.platform.web.CodedStatusException emailRequired() {
        return new com.booksy.platform.web.CodedStatusException(HttpStatus.BAD_REQUEST,
                // AZ text on purpose: live apps show the problem "detail" as is; new
                // clients localize by the code.
                "Ustanın e-poçtu tələb olunur — dəvət e-poçtla göndərilir", "STAFF_EMAIL_REQUIRED");
    }

    /** Adds invite status / sentAt / expiresAt to the salon's own team views. */
    @Transactional(readOnly = true)
    public List<StaffDto> withInviteStatus(List<StaffDto> list) {
        if (list == null || list.isEmpty()) return list;
        Map<Long, StaffInviteService.InviteInfo> info =
                staffInvites.statusFor(list.stream().map(StaffDto::id).filter(Objects::nonNull).toList());
        return list.stream().map(d -> {
            StaffInviteService.InviteInfo i = info.get(d.id());
            return i == null ? d : d.withInvite(i.status().name(), i.sentAt(), i.expiresAt());
        }).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public StaffDto withInviteStatus(StaffDto dto) {
        return withInviteStatus(List.of(dto)).get(0);
    }

    /**
     * Return the businessId stored for a given staff member.
     * Used by the controller to verify ownership before update/delete.
     */
    @Transactional(readOnly = true)
    public Long getBusinessIdForStaff(Long staffId) {
        return staffRepository.findById(staffId)
                .map(Staff::getBusinessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Staff not found with id: " + staffId));
    }

    /**
     * Update an existing staff member and replace their schedule.
     * If both the stored businessId and the request businessId are present and differ,
     * the update is rejected to prevent cross-business data mutation.
     */
    @Transactional
    public StaffDto update(Long id, StaffCreateRequest request) {
        log.info("Updating staff id={}", id);
        Staff staff = staffRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Staff not found with id: " + id));

        // Ownership check: prevent moving a staff member to a different business
        if (staff.getBusinessId() != null && request.businessId() != null
                && !staff.getBusinessId().equals(request.businessId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Staff member does not belong to the specified business");
        }
        requireUniqueContact(staff.getBusinessId(), request.email(), request.phone(), id);   // #271
        String oldEmail = staff.getEmail() == null ? "" : staff.getEmail().trim();
        boolean hadEmail = !oldEmail.isEmpty();
        if (request.email() != null && request.email().isBlank() && hadEmail) {
            // The invitation goes to this address; it cannot be removed, only changed.
            throw emailRequired();
        }
        boolean emailChanged = request.email() != null && !request.email().isBlank()
                && !request.email().trim().equalsIgnoreCase(oldEmail);
        if (emailChanged) {
            staffInvites.requireNoExistingAccount(staff.getBusinessId(), request.email());
        }

        // Partial-update safe: every field here is only overwritten when the request
        // actually provides it. This used to unconditionally overwrite email/phone/
        // position with whatever the request carried (null if simply omitted) — a
        // caller saving only the schedule (e.g. salon-hub#13: the staff detail page's
        // "SAVE WORKING HOURS" button) silently wiped a staff member's contact info as
        // a side effect. name already had this guard (a request that omits it must not
        // erase it — that raised a 500 before); the rest now match it.
        if (request.name() != null && !request.name().isBlank()) {
            staff.setName(request.name());
        }
        if (request.email() != null && !request.email().isBlank()) {
            staff.setEmail(request.email().trim());
        }
        if (request.phone() != null) {
            staff.setPhone(request.phone());
        }
        if (request.position() != null) {
            staff.setPosition(request.position());
        }
        if (request.avatarUrl() != null) {
            staff.setAvatarUrl(com.booksy.platform.storage.ImageStorage.requireUploadUrl(request.avatarUrl()));   // SEC-25
        }
        if (request.businessId() != null) {
            staff.setBusinessId(request.businessId());
        }
        if (request.isActive() != null) {
            staff.setIsActive(request.isActive());
        }
        if (request.visible() != null) {
            staff.setVisible(request.visible());
        }
        if (StaffInviteService.normalizePlatform(request.platform()) != null) {
            staff.setPlatform(StaffInviteService.normalizePlatform(request.platform()));
        }
        staff = staffRepository.save(staff);

        // #13 (salon-hub): only replace working hours when the request actually
        // carries a schedule — not on every update. This used to delete every existing
        // row unconditionally, so any update that didn't happen to include a schedule
        // (or sent it under the wrong field name, as salon-hub's StaffPage.tsx did)
        // silently deleted the staff member's entire working-hours history.
        List<StaffWorkingHours> hours = staffWorkingHoursRepository.findByStaffId(id);
        if (request.schedule() != null) {
            staffWorkingHoursRepository.deleteByStaffId(id);
            hours = saveWorkingHours(id, request.schedule());
        }
        log.info("Updated staff id={} with {} working hour entries", id, hours.size());
        StaffDto dto = toDto(staff, hours);
        // A new address for someone who has not joined yet: the old link is revoked and the
        // invitation goes to the new address. Members with a sign-in keep it.
        if (emailChanged && Boolean.TRUE.equals(staff.getIsActive())) {
            staffRepository.flush();   // invite() reads the row over JDBC
            if (!staffInvites.hasAccount(id)) {
                return withInviteResult(dto, staffInvites.invite(id, request.platform()));
            }
        }
        return dto;
    }

    /**
     * Soft-delete a staff member by marking them inactive, then cancel their future appointments
     * in the booking-service (best-effort, fire-and-forget).
     */
    @Transactional
    public void deactivate(Long id) {
        log.info("Deactivating staff id={}", id);
        Staff staff = staffRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Staff not found with id: " + id));
        Long businessId = staff.getBusinessId();
        staff.setIsActive(false);
        staffRepository.save(staff);

        // #198: cancel this staff member's future appointments in-process (the old
        // http://booking-service:8084/... call is a microservice relic that no longer
        // resolves, so bookings were silently left stranded on an inactive person).
        if (businessId != null) {
            int cancelled = bookingAppointments.cancelFutureAppointmentsForStaff(businessId, id);
            log.info("Deactivated staff id={}; cancelled {} future appointment(s)", id, cancelled);
        }
    }

    /**
     * Show or hide a team member as a specialist (calendar column, public page, online booking).
     * Hidden members stay in the team list and keep their history.
     */
    @Transactional
    public StaffDto setVisibility(Long id, boolean visible) {
        Staff staff = staffRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff not found with id: " + id));
        staff.setVisible(visible);
        staff = staffRepository.save(staff);
        return toDto(staff, staffWorkingHoursRepository.findByStaffId(id));
    }

    /** #293: assign a role tier (OWNER | MANAGER | STAFF) to a staff member. */
    @Transactional
    public StaffDto setRole(Long id, String role) {
        String r = role == null ? "" : role.trim().toUpperCase();
        if (!java.util.Set.of("OWNER", "MANAGER", "STAFF").contains(r)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "role must be OWNER, MANAGER or STAFF");
        }
        Staff staff = staffRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff not found with id: " + id));
        staff.setRole(r);
        staffRepository.save(staff);
        return toDto(staff, staffWorkingHoursRepository.findByStaffId(id));
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /** #271: reject a create/update whose email or phone already belongs to another active staff member of the business. */
    private void requireUniqueContact(Long businessId, String email, String phone, Long excludeId) {
        if (businessId == null) {
            return;
        }
        if (email != null && !email.isBlank()) {
            staffRepository.findFirstByBusinessIdAndEmailIgnoreCaseAndIsActiveTrue(businessId, email.trim())
                    .filter(s -> !s.getId().equals(excludeId))
                    .ifPresent(s -> {
                        throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                                "A staff member with this email already exists", "STAFF_EMAIL_EXISTS");
                    });
        }
        if (phone != null && !phone.isBlank()) {
            staffRepository.findFirstByBusinessIdAndPhoneAndIsActiveTrue(businessId, phone.trim())
                    .filter(s -> !s.getId().equals(excludeId))
                    .ifPresent(s -> {
                        throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                                "A staff member with this phone already exists", "STAFF_PHONE_EXISTS");
                    });
        }
    }

    List<StaffWorkingHours> saveWorkingHours(Long staffId, Map<String, String[]> schedule) {
        if (schedule == null || schedule.isEmpty()) {
            return Collections.emptyList();
        }
        List<StaffWorkingHours> toSave = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        for (Map.Entry<String, String[]> entry : schedule.entrySet()) {
            String day = entry.getKey().toUpperCase();
            String[] times = entry.getValue();
            if (times == null || times.length < 2 || times[0] == null || times[1] == null) {
                rejected.add(day + " (missing start/end)");
                continue;
            }
            LocalTime start, end;
            try {
                start = LocalTime.parse(times[0]);
                end = LocalTime.parse(times[1]);
            } catch (DateTimeParseException e) {
                rejected.add(day + " (unparseable time)");
                continue;
            }
            if (!start.isBefore(end)) {
                rejected.add(day + " (startTime must be before endTime)");
                continue;
            }
            toSave.add(StaffWorkingHours.builder()
                    .staffId(staffId)
                    .dayOfWeek(day)
                    .startTime(start)
                    .endTime(end)
                    .isWorking(true)
                    .build());
        }
        // #165: don't return 201 with entries quietly dropped — reject the whole
        // request and tell the caller which entries were invalid.
        if (!rejected.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Invalid schedule entries: " + String.join(", ", rejected));
        }
        return staffWorkingHoursRepository.saveAll(toSave);
    }

    private StaffDto toDto(Staff staff, List<StaffWorkingHours> hours) {
        Map<DayOfWeek, LocalTime> startMap = new LinkedHashMap<>();
        Map<DayOfWeek, LocalTime> endMap = new LinkedHashMap<>();

        for (StaffWorkingHours h : hours) {
            if (Boolean.FALSE.equals(h.getIsWorking())) {
                continue;
            }
            try {
                DayOfWeek day = DayOfWeek.valueOf(h.getDayOfWeek().toUpperCase());
                startMap.put(day, h.getStartTime());
                endMap.put(day, h.getEndTime());
            } catch (IllegalArgumentException e) {
                log.warn("Unknown day_of_week value '{}' for staffId={}", h.getDayOfWeek(), staff.getId());
            }
        }

        return new StaffDto(
                staff.getId(),
                staff.getBusinessId(),
                staff.getRole(),
                staff.getName(),
                staff.getEmail(),
                staff.getPhone(),
                staff.getPosition(),
                staff.getAvatarUrl(),
                startMap.isEmpty() ? null : startMap,
                endMap.isEmpty() ? null : endMap,
                null, null, null,
                staff.getPlatform(),
                !Boolean.FALSE.equals(staff.getVisible())
        );
    }
}
