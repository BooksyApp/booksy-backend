package com.booksy.auth.service;

import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;

/**
 * Closing an account, from inside the app.
 *
 * Apple refuses an app that creates accounts and offers no way to delete them, so this is
 * the difference between shipping and not. It was missing on both sides: no screen and no
 * route.
 *
 * Deleting the row is the wrong shape. A past appointment is the salon's record of work it
 * did and money it took, and a business cannot lose its own books because a customer left.
 * So the person is unlinked from the history instead: the identifying columns are
 * overwritten, `deleted_at` is stamped, and every session ends. What remains is an
 * appointment that happened, attached to nobody.
 *
 * A business owner is refused here on purpose. Their account is attached to a salon with
 * staff, a calendar and other people's bookings in it, and closing that is not a thing to
 * do from a phone in one tap.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountDeletionService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbc;

    /**
     * @param email    who is asking, from the token rather than the request body
     * @param password confirmation, because a mis-tap must not be able to do this
     */
    @Transactional
    public void deleteCustomerAccount(String email, String password) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));

        if (!"CUSTOMER".equalsIgnoreCase(user.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Business accounts are closed by contacting support, so the salon's bookings can be handed over first.");
        }
        if (password == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Password is incorrect");
        }
        if (user.getDeletedAt() != null) return;   // already closed; saying so twice helps nobody

        long id = user.getId();

        // The things that are only about this person, and that no salon needs to keep.
        // Both of these key on the address, not the id — favourites and device tokens were
        // built before there was a customer-id concept to key on.
        jdbc.update("DELETE FROM client_favorites WHERE user_email = ?", user.getEmail());
        jdbc.update("DELETE FROM device_tokens WHERE owner_email = ?", user.getEmail());

        // Reviews stay: a salon's rating is built from them, and removing one silently
        // rewrites its score. They carry no name of their own — the author is read through
        // this row, so overwriting the name below is what anonymises them.

        // Unlinked, not erased: the appointment is the salon's record.
        String tombstone = "deleted+" + UUID.randomUUID() + "@booqi.invalid";
        user.setEmail(tombstone);
        user.setFirstName("Deleted");
        user.setLastName("account");
        user.setPhone(null);
        user.setIsActive(false);
        user.setDeletedAt(java.time.LocalDateTime.now());
        // A hash nothing can match, so the account cannot be signed into even by accident.
        user.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        userRepository.save(user);

        refreshTokenRepository.deleteByUserId(id);
        log.info("Customer account {} closed at the customer's request", id);
    }
}
