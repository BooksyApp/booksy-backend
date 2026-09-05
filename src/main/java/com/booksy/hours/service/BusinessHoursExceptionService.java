package com.booksy.hours.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.hours.dto.BusinessHoursExceptionDto;
import com.booksy.hours.model.BusinessHoursException;
import com.booksy.hours.repository.BusinessHoursExceptionRepository;

/** #257: CRUD behind {@link com.booksy.hours.controller.BusinessHoursExceptionController}. */
@Service
@RequiredArgsConstructor
public class BusinessHoursExceptionService {

    private final BusinessHoursExceptionRepository repository;

    public List<BusinessHoursExceptionDto> listByBusiness(Long businessId) {
        return repository.findByBusinessIdOrderByStartDateDesc(businessId).stream()
                .map(BusinessHoursExceptionService::toDto)
                .toList();
    }

    @Transactional
    public BusinessHoursExceptionDto create(BusinessHoursExceptionDto req) {
        if (req.startDate().isAfter(req.endDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startDate must not be after endDate");
        }
        if (!req.closed() && (req.openTime() == null || req.closeTime() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "openTime and closeTime are required when the exception is not a full closure");
        }
        if (!req.closed() && req.openTime() != null && req.closeTime() != null
                && !req.openTime().isBefore(req.closeTime())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "openTime must be before closeTime");
        }

        BusinessHoursException entity = new BusinessHoursException();
        entity.setBusinessId(req.businessId());
        entity.setStartDate(req.startDate());
        entity.setEndDate(req.endDate());
        entity.setClosed(req.closed());
        if (!req.closed()) {
            entity.setOpenTime(req.openTime());
            entity.setCloseTime(req.closeTime());
        }
        entity.setNotes(req.notes());
        return toDto(repository.save(entity));
    }

    @Transactional
    public void delete(Long id, Long businessId) {
        BusinessHoursException entity = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Exception not found"));
        if (!entity.getBusinessId().equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This exception belongs to a different business");
        }
        repository.delete(entity);
    }

    private static BusinessHoursExceptionDto toDto(BusinessHoursException e) {
        return new BusinessHoursExceptionDto(e.getId(), e.getBusinessId(), e.getStartDate(), e.getEndDate(),
                e.isClosed(), e.getOpenTime(), e.getCloseTime(), e.getNotes());
    }
}
