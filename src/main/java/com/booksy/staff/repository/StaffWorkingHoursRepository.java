package com.booksy.staff.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.booksy.staff.model.StaffWorkingHours;

@Repository
public interface StaffWorkingHoursRepository extends JpaRepository<StaffWorkingHours, Long> {

    List<StaffWorkingHours> findByStaffId(Long staffId);

    List<StaffWorkingHours> findByStaffIdIn(List<Long> staffIds);

    /**
     * Bulk DML on purpose, not a derived delete.
     *
     * staff_working_hours has UNIQUE (staff_id, day_of_week), and StaffService.update
     * replaces a schedule by deleting then re-saving. A derived deleteBy queues entity
     * removals in the persistence context, and Hibernate's action queue runs inserts
     * before deletes on flush — so the new MONDAY row hit the table while the old one was
     * still there and the save failed with a constraint violation, surfacing as a 409.
     * Every edit of an existing schedule failed that way; only the first save, with no
     * rows to replace, went through. A @Modifying query executes immediately, so the
     * delete is in the database before any insert is queued.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM StaffWorkingHours w WHERE w.staffId = :staffId")
    void deleteByStaffId(@Param("staffId") Long staffId);
}
