package com.booksy.staff.service;

import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.staff.dto.StaffDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

/**
 * In-process implementation of {@link StaffDirectoryApi}, adapting {@link StaffService}
 * (which already assembles the working-hours maps) to the published shape.
 */
@Service
@RequiredArgsConstructor
public class StaffDirectoryApiImpl implements StaffDirectoryApi {

    private final StaffService staffService;

    @Override
    @Transactional(readOnly = true)
    public Optional<StaffInfo> findStaff(long staffId) {
        try {
            return Optional.of(toInfo(staffService.getById(staffId)));
        } catch (ResponseStatusException notFound) {
            return Optional.empty();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffInfo> activeStaff(long businessId) {
        return staffService.getAllByBusiness(businessId).stream().map(StaffDirectoryApiImpl::toInfo).toList();
    }

    private static StaffInfo toInfo(StaffDto d) {
        return new StaffInfo(d.id(), d.businessId(), d.name(), d.workingHoursStart(), d.workingHoursEnd());
    }
}
