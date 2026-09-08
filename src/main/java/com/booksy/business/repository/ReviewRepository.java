package com.booksy.business.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.booksy.business.model.Review;

@Repository
public interface ReviewRepository extends JpaRepository<Review, Long> {

    @Query("SELECT r FROM Review r WHERE r.businessId = :businessId AND r.hidden = false ORDER BY r.createdAt DESC")
    List<Review> findByBusinessId(@Param("businessId") Long businessId);

    @Query("SELECT r FROM Review r WHERE r.staffId = :staffId AND r.hidden = false ORDER BY r.createdAt DESC")
    List<Review> findByStaffId(@Param("staffId") Long staffId);

    @Query("SELECT COUNT(r) FROM Review r WHERE r.businessId = :businessId AND r.hidden = false")
    long countByBusinessId(@Param("businessId") Long businessId);

    boolean existsByAppointmentId(Long appointmentId);

    /** At most one review per appointment — existsByAppointmentId guards that on submit. */
    java.util.Optional<Review> findByAppointmentId(Long appointmentId);

    /** {@code [count, averageRating]} for a business — average is null when there are no reviews. */
    @Query("SELECT COUNT(r), AVG(r.rating) FROM Review r WHERE r.businessId = :businessId AND r.hidden = false")
    Object[] aggregateByBusinessId(@Param("businessId") Long businessId);

    @Query("SELECT COUNT(r), AVG(r.rating) FROM Review r WHERE r.staffId = :staffId AND r.hidden = false")
    Object[] aggregateByStaffId(@Param("staffId") Long staffId);
}
