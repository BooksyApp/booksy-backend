package com.booksy.business.repository;

import com.booksy.business.model.Review;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ReviewRepository extends JpaRepository<Review, Long> {

    @Query("SELECT r FROM Review r WHERE r.businessId = :businessId ORDER BY r.createdAt DESC")
    List<Review> findByBusinessId(@Param("businessId") Long businessId);

    @Query("SELECT COUNT(r) FROM Review r WHERE r.businessId = :businessId")
    long countByBusinessId(@Param("businessId") Long businessId);
}
