package com.booksy.notification.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.booksy.notification.model.DeviceToken;

@Repository
public interface DeviceTokenRepository extends JpaRepository<DeviceToken, Long> {

    List<DeviceToken> findByOwnerEmailAndActiveTrue(String ownerEmail);

    List<DeviceToken> findByToken(String token);

    Optional<DeviceToken> findByOwnerEmailAndToken(String ownerEmail, String token);
}
