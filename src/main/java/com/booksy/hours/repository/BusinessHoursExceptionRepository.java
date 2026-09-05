package com.booksy.hours.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.booksy.hours.model.BusinessHoursException;

public interface BusinessHoursExceptionRepository extends JpaRepository<BusinessHoursException, Long> {

    /**
     * The exception (if any) covering this exact date, for the availability/booking
     * lookup. Pass {@code date} for both bounds — {@code start_date <= date <= end_date}.
     */
    Optional<BusinessHoursException> findFirstByBusinessIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
            Long businessId, LocalDate date, LocalDate sameDate);

    List<BusinessHoursException> findByBusinessIdOrderByStartDateDesc(Long businessId);
}
