package com.booksy.payment;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.stripe.exception.StripeException;
import com.stripe.model.Account;
import com.stripe.model.AccountLink;
import com.stripe.param.AccountCreateParams;
import com.stripe.param.AccountLinkCreateParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.StripeGate;
import com.booksy.platform.web.RedirectUrlValidator;

/**
 * The salon's own Stripe account — the other end of every booking payment.
 *
 * <p>Until a salon has one, its takings have nowhere to go: {@code SavedCardService}
 * charges the customer's card onto the <em>platform</em> account and there it stops.
 * This is what gives that money a destination.
 *
 * <p>Onboarding is entirely Stripe-hosted (Express). We never see the salon's bank
 * details, its owner's ID document or its tax number — collecting any of that ourselves
 * would drag booqi into KYC obligations it has no reason to take on. All that comes back
 * is an account id.
 *
 * <p>{@code charges_enabled}/{@code payouts_enabled} are mirrored into our own table
 * rather than fetched when needed: the booking path has to decide in milliseconds whether
 * a salon can be paid, and a Stripe round-trip inside a booking transaction is how a
 * checkout ends up timing out because Stripe was slow. The {@code account.updated}
 * webhook keeps the mirror honest.
 */
@Service
@Slf4j
public class StripeConnectService {

    private final JdbcTemplate jdbc;
    private final StripeGate gate;
    private final RedirectUrlValidator redirectUrls;

    public StripeConnectService(JdbcTemplate jdbc, StripeGate gate,
                                RedirectUrlValidator redirectUrls) {
        this.jdbc = jdbc;
        this.gate = gate;
        this.redirectUrls = redirectUrls;
    }

    /**
     * What the salon's panel needs to render the payments card: whether it is connected,
     * and if so whether Stripe has actually cleared it to trade.
     *
     * <p>Never throws for an un-onboarded salon — "not connected yet" is the normal
     * state for every salon on the day it signs up, not an error.
     */
    public Map<String, Object> status(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT stripe_account_id, stripe_charges_enabled, stripe_payouts_enabled, "
                + "stripe_onboarded_at, country_code FROM businesses WHERE id = ?", businessId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
        Map<String, Object> row = rows.get(0);
        String accountId = (String) row.get("stripe_account_id");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", gate.isStripeEnabled());
        out.put("connected", accountId != null);
        out.put("chargesEnabled", Boolean.TRUE.equals(row.get("stripe_charges_enabled")));
        out.put("payoutsEnabled", Boolean.TRUE.equals(row.get("stripe_payouts_enabled")));
        out.put("onboardedAt", row.get("stripe_onboarded_at"));
        out.put("countryCode", row.get("country_code"));
        // The one field the UI should branch on. A salon that started onboarding and
        // abandoned it half way has an account id and no capabilities — it needs the
        // same "finish setting up" button as one that never started, not a green tick.
        out.put("needsOnboarding", accountId == null || !Boolean.TRUE.equals(row.get("stripe_charges_enabled")));
        return out;
    }

    /**
     * A one-time link into Stripe's hosted onboarding, creating the account first if this
     * salon has never started.
     *
     * <p>Both URLs are run through the redirect allow-list. They are handed to Stripe,
     * which will send a browser to them, so an unchecked value here is an open redirect
     * with booqi's name on it.
     */
    @Transactional
    public Map<String, Object> onboardingLink(long businessId, String returnUrl, String refreshUrl) {
        gate.requireStripe();

        Map<String, Object> business = business(businessId);
        String accountId = (String) business.get("stripe_account_id");

        try {
            if (accountId == null) {
                accountId = createAccount(businessId, business);
            }
            String safeReturn = redirectUrls.sanitizeForHub(returnUrl);
            AccountLink link = AccountLink.create(AccountLinkCreateParams.builder()
                    .setAccount(accountId)
                    .setReturnUrl(safeReturn)
                    // Stripe sends the salon here when the link has expired rather than
                    // failing in its face; the panel's job is to ask for a fresh one.
                    .setRefreshUrl(redirectUrls.sanitize(refreshUrl, safeReturn))
                    .setType(AccountLinkCreateParams.Type.ACCOUNT_ONBOARDING)
                    .build());

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("accountId", accountId);
            out.put("url", link.getUrl());
            out.put("expiresAt", link.getExpiresAt());
            return out;
        } catch (StripeException e) {
            log.error("Stripe onboarding link failed for business {}: {}", businessId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Could not start Stripe onboarding: " + e.getMessage());
        }
    }

    /**
     * Re-read a Connect account's capabilities from Stripe and store them.
     *
     * <p>Called from the {@code account.updated} webhook, and from the panel when the
     * salon lands back on it — the webhook is authoritative but arrives whenever it
     * arrives, and a salon that has just finished onboarding is looking at the screen
     * right now.
     */
    @Transactional
    public Map<String, Object> refresh(long businessId) {
        Map<String, Object> business = business(businessId);
        String accountId = (String) business.get("stripe_account_id");
        if (accountId == null || !gate.isStripeEnabled()) return status(businessId);

        try {
            Account account = Account.retrieve(accountId);
            applyCapabilities(account.getId(),
                    Boolean.TRUE.equals(account.getChargesEnabled()),
                    Boolean.TRUE.equals(account.getPayoutsEnabled()));
        } catch (StripeException e) {
            // A failed refresh must not break the panel: the mirror is simply as stale as
            // it already was, and the webhook will correct it.
            log.warn("Could not refresh Stripe account {} for business {}: {}",
                    accountId, businessId, e.getMessage());
        }
        return status(businessId);
    }

    /** The {@code account.updated} path: Stripe tells us what the account can do, we mirror it. */
    @Transactional
    public boolean applyCapabilities(String accountId, boolean charges, boolean payouts) {
        if (accountId == null || accountId.isBlank()) return false;
        int rows = jdbc.update(
                "UPDATE businesses SET stripe_charges_enabled = ?, stripe_payouts_enabled = ?, "
                // Stamped once, the first time Stripe says the salon can trade. Re-stamping
                // on every webhook would turn "connected since March" into "connected 20
                // seconds ago" every time Stripe touches the account.
                + "stripe_onboarded_at = COALESCE(stripe_onboarded_at, CASE WHEN ? THEN now() END) "
                + "WHERE stripe_account_id = ?",
                charges, payouts, charges, accountId);
        if (rows == 0) {
            // Another platform's account, or one whose salon was deleted. Not ours to act on.
            log.debug("account.updated for unknown Stripe account {}", accountId);
        }
        return rows > 0;
    }

    // ------------------------------------------------------------------

    private String createAccount(long businessId, Map<String, Object> business) throws StripeException {
        String country = (String) business.get("country_code");
        if (country == null || country.isBlank()) {
            // Stripe fixes an account's country at creation and it can never be changed.
            // Guessing it would mean deleting and re-onboarding the salon to correct it.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Set the salon's country before connecting Stripe");
        }
        Account account = Account.create(AccountCreateParams.builder()
                .setType(AccountCreateParams.Type.EXPRESS)
                .setCountry(country.toUpperCase())
                .setEmail((String) business.get("email"))
                .setBusinessType(AccountCreateParams.BusinessType.COMPANY)
                .setCapabilities(AccountCreateParams.Capabilities.builder()
                        .setCardPayments(AccountCreateParams.Capabilities.CardPayments.builder()
                                .setRequested(true).build())
                        .setTransfers(AccountCreateParams.Capabilities.Transfers.builder()
                                .setRequested(true).build())
                        .build())
                .putMetadata("businessId", String.valueOf(businessId))
                .build());

        // Claim the id before the salon is sent to Stripe. If this write is lost, the next
        // click creates a second Connect account for the same salon and the first one --
        // which may already have a bank account attached -- is orphaned.
        jdbc.update("UPDATE businesses SET stripe_account_id = ? WHERE id = ?", account.getId(), businessId);
        log.info("Created Stripe Connect account {} for business {} ({})",
                account.getId(), businessId, country);
        return account.getId();
    }

    private Map<String, Object> business(long businessId) {
        // businesses has no email of its own (V1); the owner's is what Stripe should
        // address onboarding to. LEFT JOIN because owner_id is nullable and a missing
        // owner must not hide the salon — Stripe simply asks for the email itself.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.id, b.name, u.email, b.country_code, b.stripe_account_id "
                + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id WHERE b.id = ?",
                businessId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
        return rows.get(0);
    }
}
