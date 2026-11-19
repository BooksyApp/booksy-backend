package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.SavedCardService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The customer's saved cards. Under {@code /api/customer}, so the tenant filter leaves it
 * alone and every route is scoped by the caller's own JWT instead — a card belongs to a
 * person, not to a salon.
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.CUSTOMER_PAYMENT_METHOD)
@RestController
@RequestMapping("/api/customer/payment-methods")
@RequiredArgsConstructor
public class SavedCardController {

    private final SavedCardService cards;
    private final com.booksy.platform.web.RedirectUrlValidator redirectUrls;

    @GetMapping
    public ResponseEntity<List<Map<String, Object>>> list(Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(cards.list(auth.getName()));
    }

    /** Step one: a client secret the app hands to Stripe's card sheet. */
    @PostMapping("/setup")
    public ResponseEntity<Map<String, Object>> beginSetup(Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(cards.beginSetup(auth.getName()));
    }

    /** Step two: the card sheet succeeded, save what came back. */
    @PostMapping
    public ResponseEntity<Map<String, Object>> confirmSetup(Authentication auth, @RequestBody SaveCardRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(cards.confirmSetup(auth.getName(), body.paymentMethodId(), body.makeDefault()));
    }

    /** Web: hosted Stripe Checkout in setup mode. Redirects are checked, never trusted. */
    @PostMapping("/setup-session")
    public ResponseEntity<Map<String, Object>> beginHostedSetup(Authentication auth, @RequestBody HostedSetupRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(cards.beginHostedSetup(auth.getName(),
                redirectUrls.sanitize(body.successUrl()), redirectUrls.sanitize(body.cancelUrl())));
    }

    @PostMapping("/setup-session/finish")
    public ResponseEntity<Map<String, Object>> finishHostedSetup(Authentication auth, @RequestBody FinishSetupRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(cards.finishHostedSetup(auth.getName(), body.sessionId()));
    }

    public record HostedSetupRequest(String successUrl, String cancelUrl) {}

    public record FinishSetupRequest(String sessionId) {}

    public record SaveCardRequest(String paymentMethodId, boolean makeDefault) {}

    @PutMapping("/{id}/default")
    public ResponseEntity<Void> makeDefault(Authentication auth, @PathVariable @IdOf(PublicIdKind.CUSTOMER_PAYMENT_METHOD) long id) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        cards.makeDefault(auth.getName(), id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> forget(Authentication auth, @PathVariable @IdOf(PublicIdKind.CUSTOMER_PAYMENT_METHOD) long id) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        cards.forget(auth.getName(), id);
        return ResponseEntity.noContent().build();
    }
}
