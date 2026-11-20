package com.booksy.payment.wallet;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.web.RedirectUrlValidator;

/**
 * The customer's booqi balance and the salon's payout view. With {@code wallet.enabled} off every
 * method here answers 404, as if the routes did not exist. Nothing here can change a balance
 * except a provider-confirmed top-up and a code the customer generated.
 */
@RestController
public class BooqiWalletController {

    public record TopupBody(BigDecimal amount, String successUrl, String cancelUrl) {}

    private final WalletFlag flag;
    private final BooqiWalletService wallets;
    private final SettlementService settlement;
    private final RedirectUrlValidator redirects;

    public BooqiWalletController(WalletFlag flag, BooqiWalletService wallets, SettlementService settlement,
                            RedirectUrlValidator redirects) {
        this.flag = flag;
        this.wallets = wallets;
        this.settlement = settlement;
        this.redirects = redirects;
    }

    private static String email(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }

    @GetMapping("/api/customer/booqi-balance")
    public Map<String, Object> view(Authentication auth) {
        flag.require();
        return wallets.view(email(auth));
    }

    @GetMapping("/api/customer/booqi-balance/transactions")
    public Map<String, Object> history(Authentication auth, @RequestParam(defaultValue = "0") int page) {
        flag.require();
        return wallets.history(email(auth), page);
    }

    @PostMapping("/api/customer/booqi-balance/topup")
    public Map<String, String> topup(Authentication auth, @RequestBody TopupBody body) {
        flag.require();
        return wallets.startTopup(email(auth), body.amount(),
                redirects.sanitize(body.successUrl()), redirects.sanitize(body.cancelUrl()));
    }

    public record ConfirmBody(String sessionId) {}

    /** After the payment page: verify with the provider and credit once. */
    @PostMapping("/api/customer/booqi-balance/topup/confirm")
    public Map<String, Object> confirm(Authentication auth, @RequestBody ConfirmBody body) {
        flag.require();
        return wallets.confirmTopup(email(auth), body.sessionId());
    }

    @PostMapping("/api/customer/booqi-balance/pay-code")
    public Map<String, Object> payCode(Authentication auth) {
        flag.require();
        return wallets.newPayCode(email(auth));
    }

    /** The salon's pending payout from booqi (Money section). Tenant filter scopes this path to the salon. */
    @GetMapping("/api/businesses/{businessId}/wallet/payouts")
    public Map<String, Object> salonPayouts(@PathVariable long businessId) {
        flag.require();
        return settlement.forSalon(businessId);
    }
}
