package com.booksy.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.api.StaffAccountApi;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.UserRepository;

@Service
@RequiredArgsConstructor
public class StaffAccountApiImpl implements StaffAccountApi {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    @Override
    public Account find(String email) {
        if (email == null) return null;
        return users.findByEmail(email.trim().toLowerCase())
                .filter(u -> u.getDeletedAt() == null)
                .map(u -> new Account(u.getId(), u.getEmail(), u.getRole()))
                .orElse(null);
    }

    @Override
    public boolean passwordMatches(String email, String password) {
        if (email == null || password == null) return false;
        return users.findByEmail(email.trim().toLowerCase())
                .filter(u -> u.getDeletedAt() == null && !Boolean.FALSE.equals(u.getIsActive()))
                .map(u -> passwordEncoder.matches(password, u.getPasswordHash()))
                .orElse(false);
    }

    @Override
    @Transactional
    public long createStaffAccount(String email, String firstName, String lastName, String password, long businessId) {
        String normalized = com.booksy.platform.identity.IdentityNormalizer.email(email);
        if (users.existsByEmail(normalized)) {
            throw com.booksy.platform.identity.IdentityNormalizer.emailTaken();
        }
        if (password == null || password.length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password must be at least 8 characters");
        }
        User user = User.builder()
                .email(normalized)
                .passwordHash(passwordEncoder.encode(password))
                .firstName(firstName)
                .lastName(lastName)
                .role("STAFF")
                .businessId(businessId)
                // They opened the link that was sent to this address.
                .emailVerified(true)
                .isActive(true)
                .build();
        try {
            return users.saveAndFlush(user).getId();
        } catch (org.springframework.dao.DataIntegrityViolationException race) {
            throw com.booksy.platform.identity.IdentityNormalizer.emailTaken();
        }
    }
}
