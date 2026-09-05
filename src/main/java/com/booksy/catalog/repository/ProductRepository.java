package com.booksy.catalog.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.booksy.catalog.model.Product;

public interface ProductRepository extends JpaRepository<Product, Long> {
    List<Product> findByBusinessIdAndIsActiveTrue(Long businessId);

    /** #290: each product's OWN threshold, not one fixed cutoff across all products. */
    @Query("SELECT p FROM Product p WHERE p.businessId = :businessId AND p.isActive = true "
            + "AND p.quantityOnHand <= p.lowStockThreshold")
    List<Product> findLowStockByBusinessId(@Param("businessId") Long businessId);
}
