package com.booksy.platform.security;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Whether this person is allowed to create an account.
 *
 * A ban attached only to an email address is not a ban: signing up again with a new
 * address takes ten seconds. The phone number is the cheapest thing a person cannot
 * change for free, so it is what the blocklist mostly holds — plus whole domains, for
 * the throwaway-mailbox services that exist to defeat exactly this.
 *
 * Lives in the platform kernel rather than a module, because registration is not the only
 * door: anything that creates or restores an account should be able to ask.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BlocklistGuard {

    private final JdbcTemplate jdbc;

    /**
     * True when this email or phone is blocked. Never throws: a broken check must not shut
     * signups. It runs in its own transaction for the same reason — a failed statement
     * inside the caller's transaction aborts it, and the registration then failed on its
     * next query anyway (every sign-up without a phone number answered 500).
     */
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW, readOnly = true)
    public boolean isBlocked(String email, String phone) {
        try {
            String normalisedEmail = email == null ? null : email.trim().toLowerCase();
            String domain = normalisedEmail != null && normalisedEmail.contains("@")
                    ? normalisedEmail.substring(normalisedEmail.indexOf('@') + 1)
                    : null;
            // Digits only: "+48 600 100 200" and "0048600100200" are the same phone, and a
            // blocklist that misses that is decoration.
            String digits = phone == null ? null : phone.replaceAll("\\D", "");
            if (digits != null && digits.length() < 6) digits = null;

            List<Integer> hits = jdbc.queryForList(
                    "SELECT 1 FROM blocklist WHERE active AND ("
                    + "  (kind = 'email'  AND LOWER(value) = ?::text) "
                    + "  OR (kind = 'domain' AND LOWER(value) = ?::text) "
                    // Typed: with no phone, an untyped NULL here was "could not determine
                    // data type of parameter $3".
                    + "  OR (kind = 'phone'  AND ?::text IS NOT NULL AND right(regexp_replace(value, '\\D', '', 'g'), 9) = right(?::text, 9))"
                    + ") LIMIT 1",
                    Integer.class, normalisedEmail, domain, digits, digits);
            return !hits.isEmpty();
        } catch (Exception e) {
            log.warn("Blocklist check failed, allowing: {}", e.toString());
            return false;
        }
    }
}
