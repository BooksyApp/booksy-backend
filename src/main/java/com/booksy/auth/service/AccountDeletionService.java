package com.booksy.auth.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.booking.api.PlatformBookingApi;
import com.booksy.business.api.BusinessClosureApi;
import com.booksy.staff.api.TeamLoginApi;
import com.booksy.subscription.api.SalonSubscriptionApi;

/**
 * Closing an account, from inside the app.
 *
 * Apple refuses an app that creates accounts and offers no way to delete them (5.1.1(v)),
 * and that holds for the Business app as much as the customer one.
 *
 * Deleting the row is the wrong shape. A past appointment is the salon's record of work it
 * did and money it took, and a business cannot lose its own books because a person left.
 * So the person is unlinked from the history instead: the identifying columns are
 * overwritten, `deleted_at` is stamped, and every session ends. What remains is an
 * appointment that happened, attached to nobody.
 *
 * Who is asking decides what else happens:
 * - a customer: only their own account;
 * - a team member: their account, and their staff rows lose the login (the rows and the
 *   salon's history stay, and the salon can invite someone else to them);
 * - an owner: every salon they own is closed in the same transaction (suspended and off
 *   online booking, the admin's existing mechanism), its upcoming bookings are cancelled
 *   with the salon cancellation's notifications, and its team loses access to it. Team
 *   members keep their own accounts. A paid subscription is not cancelled from here (that
 *   is a live call to the billing provider); the response says support must close it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountDeletionService {

    /** Shown to the customer on the cancellation and recorded on the salon. */
    static final String CLOSED_REASON = "Salon fəaliyyətini dayandırdı";

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbc;
    private final BusinessClosureApi businesses;
    private final PlatformBookingApi bookings;
    private final TeamLoginApi teamLogins;
    private final SalonSubscriptionApi subscriptions;

    /** What happened, for the app to say. billingNote is null when nothing is left for support. */
    public record Result(boolean deleted, int businessesClosed, int appointmentsCancelled, String billingNote) {}

    /**
     * @param email    who is asking, from the token rather than the request body
     * @param password confirmation, because a mis-tap must not be able to do this
     */
    @Transactional
    public Result deleteAccount(String email, String password) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));

        if (user.getDeletedAt() != null) return new Result(true, 0, 0, null);   // already closed: a no-op
        String role = user.getRole() == null ? "" : user.getRole().toUpperCase();
        if (role.contains("ADMIN")) {
            // booqi's own back office is not closed from a phone.
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account is closed by booqi support.");
        }
        if (password == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Password is incorrect");
        }

        long id = user.getId();
        int closed = 0;
        int cancelled = 0;
        List<Long> billingOpen = new ArrayList<>();
        List<Long> closedIds = new ArrayList<>();

        // MULTI-ROLE: one account is one deletion, whatever it was. The role label no longer says what it owns (a
        // customer-born account may own a salon or sit on a team), so this reads the memberships themselves.
        // Salons first, while the owner is still the owner: off the marketplace and no new
        // bookings, then the bookings already made, then the team's way in.
        for (BusinessClosureApi.OwnedBusiness b : businesses.ownedBy(id)) {
            if (!businesses.closeByOwner(b.id(), CLOSED_REASON)) continue;
            closed++;
            closedIds.add(b.id());
            cancelled += bookings.cancelUpcomingForClosedSalon(b.id(), CLOSED_REASON);
            teamLogins.unlinkBusiness(b.id());
            if (subscriptions.willStillCharge(b.id())) billingOpen.add(b.id());
        }
        // Their own seats on any team, including another owner's salon.
        teamLogins.unlinkUser(id);

        anonymise(user);

        String billingNote = billingOpen.isEmpty() ? null
                : "The salon's paid booqi subscription is still active. booqi support will close the billing.";
        if (closed > 0) {
            String detail = "owner user " + id + "; bookings cancelled " + cancelled
                    + (billingOpen.isEmpty() ? "" : "; billing still active " + billingOpen);
            afterCommit(() -> closedIds.forEach(b -> audit(b, detail)));
            log.info("Business account {} closed by its owner: salons {} closed, {} booking(s) cancelled, "
                    + "billing open for {}", id, closedIds, cancelled, billingOpen);
        } else {
            log.info("{} account {} closed at the account holder's request", "CUSTOMER".equals(role) ? "Customer" : "Team", id);
        }
        return new Result(true, closed, cancelled, billingNote);
    }

    private void anonymise(User user) {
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
    }

    /** The back office's log, written after the commit so a failed write cannot undo the closure. No PII. */
    private void audit(long businessId, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, ?, ?, ?)", "owner-self-service", "business.closed_by_owner", "business",
                    String.valueOf(businessId), detail);
        } catch (Exception e) {
            log.warn("Could not write the closure audit row for business {}: {}", businessId, e.toString());
        }
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
