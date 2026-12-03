package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.booksy.staff.api.StaffInfo;
import com.booksy.staff.dto.StaffCreateRequest;
import com.booksy.staff.dto.StaffDto;
import com.booksy.staff.model.Staff;
import com.booksy.staff.repository.StaffRepository;
import com.booksy.staff.repository.StaffWorkingHoursRepository;

/** Founder rule: the owner's own profile is hidden by default; any member can be shown or hidden. */
class StaffVisibilityTest {

    private StaffRepository repo;
    private StaffWorkingHoursRepository hoursRepo;
    private StaffInviteService invites;
    private StaffService svc;

    @BeforeEach
    void setUp() {
        repo = mock(StaffRepository.class);
        hoursRepo = mock(StaffWorkingHoursRepository.class);
        invites = mock(StaffInviteService.class);
        svc = new StaffService(repo, hoursRepo, mock(com.booksy.booking.api.StaffAppointmentsApi.class), invites);
        lenient().when(repo.save(any())).thenAnswer(i -> {
            Staff s = i.getArgument(0);
            if (s.getId() == null) s.setId(50L);
            return s;
        });
        lenient().when(hoursRepo.saveAll(any()))
                .thenAnswer(i -> new java.util.ArrayList<>((java.util.Collection<?>) i.getArgument(0)));
    }

    private StaffCreateRequest req(Boolean visible) {
        return new StaffCreateRequest(3L, "Owner", "owner@x.test", null, null, null, null, false, null, null, visible);
    }

    @Test
    void newSalonOwnerRowIsHidden() {
        when(invites.linkOwnerIfSelf(50L)).thenReturn(true);
        StaffDto d = svc.create(req(null));
        assertThat(d.visible()).isFalse();
    }

    @Test
    void ownerCanAskToBeVisibleAtCreate() {
        when(invites.linkOwnerIfSelf(50L)).thenReturn(true);
        assertThat(svc.create(req(true)).visible()).isTrue();
    }

    @Test
    void ordinaryTeamMemberIsVisibleByDefaultAndCanBeCreatedHidden() {
        when(invites.linkOwnerIfSelf(50L)).thenReturn(false);
        assertThat(svc.create(req(null)).visible()).isTrue();
        assertThat(svc.create(req(false)).visible()).isFalse();
    }

    @Test
    void togglingVisibilityShowsAndHidesTheMember() {
        Staff owner = Staff.builder().id(1L).businessId(3L).name("Owner").visible(false).build();
        when(repo.findById(1L)).thenReturn(Optional.of(owner));
        assertThat(svc.setVisibility(1L, true).visible()).isTrue();
        assertThat(owner.getVisible()).isTrue();
        assertThat(svc.setVisibility(1L, false).visible()).isFalse();
    }

    @Test
    void hiddenMembersAreNotInTheBookablePoolButStayInTheTeamList() {
        Staff owner = Staff.builder().id(1L).businessId(3L).name("Owner").visible(false).build();
        Staff aysel = Staff.builder().id(2L).businessId(3L).name("Aysel").visible(true).build();
        when(repo.findByBusinessIdAndIsActiveTrue(3L)).thenReturn(List.of(owner, aysel));
        assertThat(svc.getAllByBusiness(3L)).extracting(StaffDto::id).containsExactly(1L, 2L);

        StaffDirectoryApiImpl api = new StaffDirectoryApiImpl(svc, null);
        assertThat(api.activeStaff(3L)).extracting(StaffInfo::id).containsExactly(2L);
    }
}
