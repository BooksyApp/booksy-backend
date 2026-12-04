package com.booksy.platform.admin;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The fixing half of the back office.
 *
 * The rest of this package answers questions; this changes things when the answer is
 * "that is wrong". It is the deliberate escape hatch: a booking stuck in the wrong state,
 * an owner locked out of their own salon, a business whose address was typed wrong at
 * signup. Support could see all of it and change none of it, which meant every one of
 * those ended as a database query typed by hand in production.
 *
 * Three rules hold everywhere here:
 * <ul>
 *   <li>every write is audited, with the actor and enough detail to reconstruct it;</li>
 *   <li>nothing is deleted — a booking, a salon and a customer's history all survive
 *       their worst state change, because support undoing a mistake needs something left
 *       to undo it with;</li>
 *   <li>the one true erasure ({@link #anonymiseCustomer}) exists only because the law
 *       requires it, and it keeps the rows while destroying the identity.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformSupportService {

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.platform.security.UserSessionState sessionState;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionState(com.booksy.platform.security.UserSessionState sessionState) {
        this.sessionState = sessionState;
    }

    // A-04: the admin's cancel goes through the booking module so the customer and the salon
    // hear about it. Setter-injected for the same reason as above.
    private com.booksy.booking.api.PlatformBookingApi platformBookings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPlatformBookings(com.booksy.booking.api.PlatformBookingApi platformBookings) {
        this.platformBookings = platformBookings;
    }

    /** Columns support is allowed to correct. Anything not listed here is not editable. */
    private static final Map<String, String> BUSINESS_FIELDS = Map.ofEntries(
            Map.entry("name", "name"),
            Map.entry("address", "address"),
            Map.entry("phone", "phone"),
            Map.entry("website", "website"),
            Map.entry("description", "description"),
            Map.entry("category", "category"),
            Map.entry("currency", "currency"),
            Map.entry("timezone", "timezone"),
            Map.entry("onlineBookingEnabled", "online_booking_enabled"),
            Map.entry("depositPercent", "deposit_percent"),
            Map.entry("cancellationWindowHours", "cancellation_window_hours"),
            Map.entry("lateCancellationFee", "late_cancellation_fee"),
            Map.entry("minBookingNoticeMinutes", "min_booking_notice_minutes"),
            Map.entry("maxBookingDaysAhead", "max_booking_days_ahead"),
            Map.entry("acceptedPaymentMethods", "accepted_payment_methods"),
            Map.entry("coverImageUrl", "cover_image_url"),
            Map.entry("latitude", "latitude"),
            Map.entry("longitude", "longitude"));

    private static final List<String> BOOKING_STATUSES =
            List.of("PENDING", "CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW");

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;
    private final PasswordEncoder passwordEncoder;

    // ----- bookings -----

    /**
     * Move a booking to the state it should have been in.
     *
     * The salon's own app refuses to cancel a paid appointment, and rightly: that rule
     * stops a salon undoing money it has taken. Support is the exception to it — the call
     * that reaches us is usually exactly that case — so the guard here is the audit trail
     * rather than a refusal, and the reason is required when money has changed hands.
     */
    @Transactional
    public void setBookingStatus(String actor, long bookingId, String status, String reason) {
        String next = status == null ? "" : status.toUpperCase();
        if (!BOOKING_STATUSES.contains(next)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown booking status");
        }
        Map<String, Object> booking;
        try {
            booking = jdbc.queryForMap(
                    "SELECT id, business_id, status, payment_status, appointment_date, start_time FROM appointments WHERE id = ?", bookingId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
        }
        boolean paid = "PAID".equalsIgnoreCase(String.valueOf(booking.get("payment_status")));
        if (paid && (reason == null || reason.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This booking has been paid for. Say why it is being changed.");
        }
        if (next.equals("COMPLETED") || next.equals("NO_SHOW")) {
            java.time.ZoneId zone = java.time.ZoneId.of("UTC");
            try {
                String tz = jdbc.queryForObject(
                        "SELECT timezone FROM businesses WHERE id = ?", String.class, booking.get("business_id"));
                if (tz != null && !tz.isBlank()) zone = java.time.ZoneId.of(tz);
            } catch (Exception ignored) {
                // unknown salon clock: UTC
            }
            Object date = booking.get("appointment_date");
            Object time = booking.get("start_time");
            assertAlreadyStarted(
                    date instanceof java.sql.Date d ? d.toLocalDate() : null,
                    time instanceof java.sql.Time t ? t.toLocalTime() : null,
                    zone, next);
        }
        boolean cancelling = next.equals("CANCELLED") && !"CANCELLED".equals(String.valueOf(booking.get("status")));
        if (cancelling && platformBookings != null) {
            // A-04: same side effects as a salon cancellation (email, salon alert, live calendar, waitlist).
            platformBookings.cancelByPlatform(bookingId, reason);
        } else {
            jdbc.update("UPDATE appointments SET status = ?, updated_at = now() WHERE id = ?", next, bookingId);
        }
        admin.audit(actor, cancelling ? "booking.cancel" : "booking.status", "booking", String.valueOf(bookingId),
                booking.get("status") + " -> " + next + (reason == null || reason.isBlank() ? "" : " (" + reason + ")"));
    }

    /** 409 when the visit has not started yet in the salon's clock (COMPLETED/NO_SHOW are past-tense). */
    static void assertAlreadyStarted(
            java.time.LocalDate date, java.time.LocalTime time, java.time.ZoneId zone, String status) {
        if (date == null || time == null) return;
        if (java.time.LocalDateTime.of(date, time).isAfter(java.time.LocalDateTime.now(zone))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This appointment has not started yet, so it cannot be marked " + status + ".");
        }
    }

    /**
     * A refund we have recorded, not a refund we have taken.
     *
     * Stripe-collected money is refunded through Stripe and arrives back here on its
     * webhook. This is for the other half: cash handed back at the till, a bank transfer,
     * a goodwill credit — money that moved and would otherwise never appear in the books.
     */
    @Transactional
    public void recordRefund(String actor, Long bookingId, Long saleId, double amount, String reason) {
        if (amount <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A refund needs an amount");
        if (bookingId == null && saleId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say which booking or sale this refunds");
        }
        Long businessId = null;
        String currency = null;
        try {
            Map<String, Object> row = bookingId != null
                    ? jdbc.queryForMap("SELECT business_id FROM appointments WHERE id = ?", bookingId)
                    : jdbc.queryForMap("SELECT business_id FROM sales WHERE id = ?", saleId);
            businessId = ((Number) row.get("business_id")).longValue();
            currency = jdbc.queryForObject("SELECT currency FROM businesses WHERE id = ?", String.class, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That booking or sale does not exist");
        }
        jdbc.update(
                "INSERT INTO refunds (business_id, booking_id, sale_id, amount, currency, reason, status) "
                + "VALUES (?, ?, ?, ?, ?, ?, 'COMPLETED')",
                businessId, bookingId, saleId, amount, currency, reason);
        admin.audit(actor, "refund.record", bookingId != null ? "booking" : "sale",
                String.valueOf(bookingId != null ? bookingId : saleId), amount + " " + (currency == null ? "" : currency));
    }

    // ----- businesses -----

    /**
     * Correct a salon's details on its behalf.
     *
     * Only the columns in {@link #BUSINESS_FIELDS}, so a typo in a request body cannot
     * reach a column nobody meant to expose, and the previous value goes into the audit
     * trail — support editing someone else's business is exactly the change you want to
     * be able to read back later.
     */
    @Transactional
    public void updateBusiness(String actor, long id, Map<String, Object> body) {
        Map<String, Object> before;
        try {
            before = jdbc.queryForMap("SELECT * FROM businesses WHERE id = ?", id);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }

        StringBuilder changed = new StringBuilder();
        boolean touched = false;
        // Categories live in business_category_links (first = primary); businesses.category
        // mirrors the primary's name. A `categories` list (or a single `category`) goes through
        // the shared resolver so the two never drift apart.
        List<String> rawCats = null;
        if (body.get("categories") instanceof List<?> l) {
            rawCats = l.stream().map(String::valueOf).toList();
        } else if (body.get("category") instanceof String c && !c.isBlank()) {
            rawCats = List.of(c);
        }
        if (rawCats != null) {
            touched = true;
            var cats = com.booksy.platform.category.BusinessCategoryLinks.resolve(jdbc, rawCats);
            com.booksy.platform.category.BusinessCategoryLinks.replace(jdbc, id, cats);
            jdbc.update("UPDATE businesses SET category = ? WHERE id = ?", cats.get(0).name(), id);
            changed.append("categories: ").append(before.get("category")).append(" -> ")
                    .append(cats.stream().map(c -> c.name()).toList());
        }
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String column = BUSINESS_FIELDS.get(entry.getKey());
            if (column == null || "category".equals(column)) continue;
            touched = true;
            jdbc.update("UPDATE businesses SET " + column + " = ? WHERE id = ?", entry.getValue(), id);
            Object was = before.get(column);
            if (java.util.Objects.equals(String.valueOf(was), String.valueOf(entry.getValue()))
                    || (was instanceof Number a && entry.getValue() instanceof Number b2 && a.doubleValue() == b2.doubleValue())) {
                continue; // unchanged: keep the audit line short and meaningful
            }
            if (changed.length() > 0) changed.append("; ");
            changed.append(column).append(": ").append(was).append(" -> ").append(entry.getValue());
        }
        if (!touched) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nothing editable was sent");
        }
        if (changed.length() > 0) {
            admin.audit(actor, "business.update", "business", String.valueOf(id), changed.toString());
        }
    }

    /**
     * Hand a salon to a different account.
     *
     * The call behind this is always the same one: the person who registered the salon
     * has left, and whoever is running it now cannot get in. Without it the only fix is
     * an UPDATE typed into production.
     */
    @Transactional
    public void setBusinessOwner(String actor, long businessId, long userId) {
        Map<String, Object> user;
        try {
            user = jdbc.queryForMap("SELECT id, email, role FROM users WHERE id = ?", userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        int rows = jdbc.update("UPDATE businesses SET owner_id = ? WHERE id = ?", userId, businessId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        // The new owner has to be able to sign in to the manager app, which reads the role
        // and the business off the user row.
        jdbc.update("UPDATE users SET role = 'BUSINESS_OWNER', business_id = ? WHERE id = ? AND role <> 'ADMIN'",
                businessId, userId);
        admin.audit(actor, "business.owner", "business", String.valueOf(businessId), String.valueOf(user.get("email")));
    }

    // ----- accounts -----

    /**
     * A one-time password, shown once, for someone who cannot get into their account.
     *
     * Returned rather than emailed on purpose: support is usually already on the phone to
     * them, and a password sent to an address they have lost access to helps nobody. It
     * also clears the lockout, since an account that got here is usually locked as well.
     */
    @Transactional
    public Map<String, Object> resetPassword(String actor, long userId) {
        String email;
        try {
            email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        if (sessionState != null) sessionState.revokeAll(userId);
        String temporary = temporaryPassword();
        jdbc.update(
                "UPDATE users SET password_hash = ?, failed_login_count = 0, locked_until = NULL, "
                + "updated_at = now() WHERE id = ?",
                passwordEncoder.encode(temporary), userId);
        // Every existing session dies with the password: a reset that leaves the old
        // sessions alive has not locked anybody out of anything.
        try {
            jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        } catch (Exception e) {
            log.warn("Could not clear refresh tokens for {}: {}", userId, e.toString());
        }
        admin.audit(actor, "user.password_reset", "user", String.valueOf(userId), email);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("email", email);
        out.put("temporaryPassword", temporary);
        return out;
    }

    /** Failed sign-ins locked the account. Nothing is wrong with it; it just needs opening. */
    @Transactional
    public void unlockUser(String actor, long userId) {
        int rows = jdbc.update(
                "UPDATE users SET failed_login_count = 0, locked_until = NULL WHERE id = ?", userId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        admin.audit(actor, "user.unlock", "user", String.valueOf(userId), null);
    }

    /** For an address that works but whose verification mail never arrived. */
    @Transactional
    public void verifyEmail(String actor, long userId) {
        int rows = jdbc.update("UPDATE users SET email_verified = true WHERE id = ?", userId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        admin.audit(actor, "user.verify_email", "user", String.valueOf(userId), null);
    }

    /**
     * Correct the address on an account — a typo at signup, or a changed employer.
     *
     * The email is the identity here: bookings, gift cards and waitlist entries are joined
     * to a customer by it, so they are carried across in the same transaction. Leaving
     * them behind would silently empty someone's booking history.
     */
    @Transactional
    public void changeEmail(String actor, long userId, String email) {
        String next = com.booksy.platform.identity.IdentityNormalizer.email(email);
        if (next == null || !next.contains("@") || next.length() < 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That is not an email address");
        }
        String current;
        try {
            current = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        Long taken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE LOWER(email) = ? AND id <> ?", Long.class, next, userId);
        if (taken != null && taken > 0) {
            throw com.booksy.platform.identity.IdentityNormalizer.emailTaken();
        }
        try {
            jdbc.update("UPDATE users SET email = ?, updated_at = now() WHERE id = ?", next, userId);
        } catch (org.springframework.dao.DuplicateKeyException race) {
            throw com.booksy.platform.identity.IdentityNormalizer.emailTaken();
        }
        carryEmail("appointments", "client_email", current, next);
        carryEmail("sales", "client_email", current, next);
        carryEmail("gift_cards", "issued_to_email", current, next);
        carryEmail("waitlist_entries", "client_email", current, next);
        admin.audit(actor, "user.change_email", "user", String.valueOf(userId), current + " -> " + next);
    }

    /** Never at the cost of the account change itself; a missing table is not fatal here. */
    private void carryEmail(String table, String column, String from, String to) {
        try {
            jdbc.update("UPDATE " + table + " SET " + column + " = ? WHERE LOWER(" + column + ") = LOWER(?)", to, from);
        } catch (Exception e) {
            log.warn("Could not carry {}.{} from {}: {}", table, column, from, e.toString());
        }
    }

    /**
     * The erasure request, done properly.
     *
     * The rows stay — a salon's takings for last March cannot vanish because a customer
     * left — but every piece of identity in them is destroyed and the account can no
     * longer be signed into. This is the only irreversible action in the back office,
     * which is why it needs the account's own email typed back to confirm it.
     */
    @Transactional
    public void anonymiseCustomer(String actor, long userId, String confirmEmail) {
        String email;
        try {
            email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        if (confirmEmail == null || !confirmEmail.trim().equalsIgnoreCase(email)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Type the account's email address to confirm this. It cannot be undone.");
        }
        erase(actor, userId, email, "erased on request");
    }

    /**
     * Admin-console account removal: the same anonymisation as the erasure request (rows stay,
     * identity goes, sessions end) plus {@code deleted_at}, but with a reason instead of the
     * typed-back email. Never an ADMIN, and never an owner whose salon still exists: the salon
     * would be left without anyone who can run it, so ownership is handed over first.
     */
    @Transactional
    public void deleteCustomer(String actor, long userId, String reason) {
        Map<String, Object> user;
        try {
            user = jdbc.queryForMap("SELECT email, role FROM users WHERE id = ?", userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say why the account is being deleted.");
        }
        if (String.valueOf(user.get("role")).toUpperCase().contains("ADMIN")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Admin hesabı silinə bilməz");
        }
        Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE owner_id = ?", Integer.class, userId);
        if (owned != null && owned > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Bu istifadəçi hələ də salona sahibdir. Əvvəlcə salonun sahibini dəyişin");
        }
        if (sessionState != null) sessionState.revokeAll(userId);
        erase(actor, userId, String.valueOf(user.get("email")), "deleted by admin: " + reason.trim());
        jdbc.update("UPDATE users SET deleted_at = now() WHERE id = ?", userId);
    }

    private void erase(String actor, long userId, String email, String detail) {
        String placeholder = "erased+" + userId + "@booqi.invalid";
        jdbc.update(
                "UPDATE users SET email = ?, first_name = 'Erased', last_name = '', phone = NULL, "
                + "password_hash = '', is_active = false, referral_code = NULL, updated_at = now() WHERE id = ?",
                placeholder, userId);
        jdbc.update("UPDATE appointments SET client_name = 'Erased customer', client_email = ?, "
                + "client_phone = NULL, notes = NULL WHERE LOWER(client_email) = LOWER(?)", placeholder, email);
        jdbc.update("UPDATE sales SET client_name = 'Erased customer', client_email = ?, client_phone = NULL "
                + "WHERE LOWER(client_email) = LOWER(?)", placeholder, email);
        jdbc.update("UPDATE reviews SET comment = NULL WHERE user_id = ?", userId);
        try {
            jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
            // Keyed by email, not by id — the app registers a device before anything
            // knows which row in users it belongs to.
            jdbc.update("DELETE FROM device_tokens WHERE LOWER(owner_email) = LOWER(?)", email);
        } catch (Exception e) {
            log.warn("Could not clear sessions for erased user {}: {}", userId, e.toString());
        }
        admin.audit(actor, "user.erase", "user", String.valueOf(userId), detail);
    }

    // ----- gift cards -----

    /** A card sold in error, or one reported stolen. The balance goes; the record stays. */
    @Transactional
    public void voidGiftCard(String actor, String code, String reason) {
        int rows = jdbc.update(
                "UPDATE gift_cards SET status = 'VOID', balance = 0, updated_at = now() WHERE code = ?", code);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No gift card with that code");
        admin.audit(actor, "gift_card.void", "gift_card", code, reason);
    }

    /**
     * Readable, unambiguous, and long enough to be a real password.
     *
     * No letters that look like digits: this gets read out over the phone, and "1" versus
     * "l" costs a second call.
     */
    private static String temporaryPassword() {
        String alphabet = "ABCDEFGHJKMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder out = new StringBuilder(14);
        for (int i = 0; i < 14; i++) out.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return out.toString();
    }
}
