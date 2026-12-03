package com.booksy.auth.controller;

import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.auth.dto.*;
import com.booksy.auth.service.AccountDeletionService;
import com.booksy.auth.service.AuthService;
import com.booksy.auth.service.PasswordResetService;

@Slf4j
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
@RestController
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final PasswordResetService passwordReset;
    private final AccountDeletionService accountDeletion;
    private final com.booksy.auth.service.OAuthTokenVerifier oauthVerifier;

    // -------------------------------------------------------------------------
    // Public endpoints — no auth required
    // -------------------------------------------------------------------------

    /**
     * POST /api/public/auth/register
     * Registers a new user account (defaults to BUSINESS_OWNER if role is omitted).
     * Returns 201 Created on success, 409 Conflict if email is taken.
     */
    @PostMapping("/api/public/auth/register")
    public ResponseEntity<Object> register(@Valid @RequestBody RegisterRequest request,
                                           jakarta.servlet.http.HttpServletRequest http) {
        log.info("POST /api/public/auth/register — email [{}]", com.booksy.platform.LogMask.email(request.email()));
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.signUp(request, clientIp(http)));
    }

    /**
     * POST /api/public/auth/oauth/{provider} — "Continue with Google / Apple".
     * 404 when the provider is not configured on this deployment.
     */
    @PostMapping("/api/public/auth/oauth/{provider}")
    public ResponseEntity<AuthResponse> oauth(@PathVariable String provider, @RequestBody OAuthRequest request) {
        if (!oauthVerifier.isConfigured(provider)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "not configured");
        }
        var identity = oauthVerifier.verify(provider, request.idToken());
        return ResponseEntity.ok(authService.oauthLogin(identity, request.firstName(), request.lastName(), request.app()));
    }

    /**
     * POST /api/auth/change-password — for the signed-in user.
     *
     * Setup listed "Password" under Security with nothing behind it, so a salon owner who
     * believed their password was exposed had no way to change it.
     */
    @PostMapping("/api/auth/change-password")
    public ResponseEntity<Map<String, Object>> changePassword(
            Authentication auth, @RequestBody Map<String, String> body) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        authService.changePassword(auth.getName(), body.get("currentPassword"), body.get("newPassword"));
        return ResponseEntity.ok(Map.of("changed", true,
                "message", "Password changed. Other devices have been signed out."));
    }

    /**
     * POST /api/public/auth/password/forgot — ask for a reset link.
     *
     * Always 200, whatever the address. An endpoint that says "no such account" is a tool
     * for finding out who has one.
     */
    @PostMapping("/api/public/auth/password/forgot")
    public ResponseEntity<Map<String, Object>> forgotPassword(@RequestBody Map<String, String> body,
                                                              jakarta.servlet.http.HttpServletRequest http) {
        // The apps ask for a six-digit code ("method":"code"); without it, the emailed link as before.
        if ("code".equalsIgnoreCase(body.get("method"))) {
            var issue = passwordReset.requestCode(body.get("email"), clientIp(http));
            if (issue.throttled()) throw com.booksy.auth.service.EmailOtpService.throttled(issue);
            return ResponseEntity.ok(Map.of("sent", true, "method", "code",
                    "resendAfterSeconds", issue.retryAfterSeconds(),
                    "message", "If that address has an account, a code is on its way."));
        }
        passwordReset.request(body.get("email"));
        return ResponseEntity.ok(Map.of("sent", true,
                "message", "If that address has an account, a reset link is on its way."));
    }

    /**
     * POST /api/public/auth/password/reset — use the link.
     *
     * Public because the whole point is that the caller cannot sign in; the token in the
     * body is the credential.
     */
    @PostMapping("/api/public/auth/password/reset")
    public ResponseEntity<Map<String, Object>> resetPassword(@RequestBody Map<String, String> body) {
        passwordReset.reset(body.get("token"), body.get("newPassword"));
        return ResponseEntity.ok(Map.of("reset", true,
                "message", "Password changed. Sign in with the new one."));
    }

    /**
     * POST /api/public/auth/password/reset-code — the app's reset: email + six-digit code +
     * new password. Wrong codes count; five end the code (OTP_TOO_MANY_ATTEMPTS).
     */
    @PostMapping("/api/public/auth/password/reset-code")
    public ResponseEntity<Map<String, Object>> resetPasswordWithCode(@RequestBody Map<String, String> body) {
        passwordReset.resetWithCode(body.get("email"), body.get("code"), body.get("newPassword"));
        return ResponseEntity.ok(Map.of("reset", true, "message", "Password changed. Sign in with the new one."));
    }

    /**
     * POST /api/public/auth/email/verify — the sign-up code. Marks the address verified and
     * returns tokens, like a login. 400 OTP_INVALID (attemptsLeft) / OTP_EXPIRED, 429 OTP_TOO_MANY_ATTEMPTS.
     */
    @PostMapping("/api/public/auth/email/verify")
    public ResponseEntity<AuthResponse> verifyEmail(@RequestBody Map<String, String> body) {
        log.info("POST /api/public/auth/email/verify — [{}]", com.booksy.platform.LogMask.email(body.get("email")));
        return ResponseEntity.ok(authService.verifyEmail(body.get("email"), body.get("code"), body.get("app")));
    }

    /**
     * POST /api/public/auth/email/resend — another sign-up code. Same answer whether or not the
     * address has an unverified account; 429 OTP_RESEND_COOLDOWN (retryAfterSeconds) when too soon.
     */
    @PostMapping("/api/public/auth/email/resend")
    public ResponseEntity<Map<String, Object>> resendEmailCode(@RequestBody Map<String, String> body,
                                                               jakarta.servlet.http.HttpServletRequest http) {
        var issue = authService.resendVerification(body.get("email"), clientIp(http));
        if (issue.throttled()) throw com.booksy.auth.service.EmailOtpService.throttled(issue);
        return ResponseEntity.ok(Map.of("sent", true, "resendAfterSeconds", issue.retryAfterSeconds()));
    }

    /** The caller's address as the rate limiter sees it (first X-Forwarded-For hop behind the proxy). */
    private static String clientIp(jakarta.servlet.http.HttpServletRequest r) {
        if (r == null) return null;
        String xff = r.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int c = xff.indexOf(',');
            return (c > 0 ? xff.substring(0, c) : xff).trim();
        }
        return r.getRemoteAddr();
    }

    /**
     * DELETE /api/auth/me — close this account.
     *
     * Apple refuses an app that creates accounts and offers no way to delete them, so this
     * is the difference between shipping and not. The password in the body is confirmation:
     * a mis-tap must not be able to do this.
     */
    @DeleteMapping("/api/auth/me")
    public ResponseEntity<Map<String, Object>> deleteMe(
            Authentication auth, @RequestBody(required = false) Map<String, String> body) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        AccountDeletionService.Result r =
                accountDeletion.deleteAccount(auth.getName(), body == null ? null : body.get("password"));
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("deleted", r.deleted());
        out.put("businessesClosed", r.businessesClosed());
        out.put("appointmentsCancelled", r.appointmentsCancelled());
        if (r.billingNote() != null) out.put("billingNote", r.billingNote());
        out.put("message", "Your account is closed. Past appointments stay with the salons that took them.");
        return ResponseEntity.ok(out);
    }

    /**
     * POST /api/public/auth/register/customer
     * Dedicated customer registration endpoint for the mobile app.
     * Forces role to CUSTOMER regardless of what is in the request body.
     * Returns 201 Created on success, 409 Conflict if email is taken.
     */
    @PostMapping("/api/public/auth/register/customer")
    public ResponseEntity<Object> registerCustomer(@Valid @RequestBody RegisterRequest request,
                                                   jakarta.servlet.http.HttpServletRequest http) {
        log.info("POST /api/public/auth/register/customer — email [{}]", com.booksy.platform.LogMask.email(request.email()));
        // Force role to CUSTOMER regardless of what the body contains
        RegisterRequest customerRequest = new RegisterRequest(
                request.firstName(),
                request.lastName(),
                request.email(),
                request.password(),
                request.phone(),
                "CUSTOMER",
                null,
                request.consent(),
                request.referralCode()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.signUp(customerRequest, clientIp(http)));
    }

    /**
     * POST /api/public/auth/login
     * Authenticates a user and returns access + refresh tokens.
     * Returns 200 OK, 401 Unauthorized on bad credentials.
     */
    @PostMapping("/api/public/auth/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        log.info("POST /api/public/auth/login — [{}]", com.booksy.platform.LogMask.email(request.emailOrPhone()));
        AuthResponse response = authService.login(request);
        return ResponseEntity.ok(response);
    }

    // -------------------------------------------------------------------------
    // Protected endpoints — require valid JWT
    // -------------------------------------------------------------------------

    /**
     * POST /api/auth/login
     * Login alias for the admin dashboard. Dashboard sends {email, password} but
     * LoginRequest uses emailOrPhone — accept both field names via raw map.
     */
    @PostMapping("/api/auth/login")
    public ResponseEntity<?> loginAlias(@RequestBody java.util.Map<String, Object> body) {
        String emailOrPhone = str(body.getOrDefault("emailOrPhone", body.get("email")));
        String password = str(body.get("password"));
        if (emailOrPhone == null || emailOrPhone.isBlank() || password == null) {
            return ResponseEntity.badRequest().build();
        }
        log.info("POST /api/auth/login (alias) — [{}]", com.booksy.platform.LogMask.email(emailOrPhone));
        try {
            AuthResponse response = authService.login(new LoginRequest(emailOrPhone, password, str(body.get("app")), caps(body.get("caps"))));
            return ResponseEntity.ok(response);
        } catch (org.springframework.web.server.ResponseStatusException ex) {
            // A real auth failure — return its status (401), don't let Security turn it into 403.
            // ISO: a wrong-app refusal keeps its code so the app can point to the right one.
            if (ex.getStatusCode().value() == 403 && ex.getReason() != null) {
                return ResponseEntity.status(ex.getStatusCode()).body(java.util.Map.of("detail", ex.getReason()));
            }
            return ResponseEntity.status(ex.getStatusCode()).build();
        }
        // #103: anything else is a server error — let it propagate as 500, not a fake 401.
    }

    private static String str(Object o) {
        return o instanceof String s ? s : null;
    }

    /** MULTI-ROLE: the optional {@code caps} array of a sign-in body (strings only; anything else is ignored). */
    private static java.util.List<String> caps(Object o) {
        if (!(o instanceof java.util.List<?> l)) return null;
        return l.stream().filter(String.class::isInstance).map(String.class::cast).toList();
    }

    /**
     * POST /api/auth/register/business
     * Business owner registration — called by the admin dashboard on the sign-up page.
     * Permitted without a JWT (whitelisted in SecurityConfig).
     * Forces role to BUSINESS_OWNER regardless of request body.
     */
    @PostMapping("/api/auth/register/business")
    public ResponseEntity<Object> registerBusiness(@Valid @RequestBody RegisterRequest request,
                                                   jakarta.servlet.http.HttpServletRequest http) {
        log.info("POST /api/auth/register/business — email [{}]", com.booksy.platform.LogMask.email(request.email()));
        RegisterRequest ownerRequest = new RegisterRequest(
                request.firstName(),
                request.lastName(),
                request.email(),
                request.password(),
                request.phone(),
                "BUSINESS_OWNER",
                request.businessName(),
                request.consent(),
                request.referralCode()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.signUp(ownerRequest, clientIp(http)));
    }

    /**
     * POST /api/auth/refresh
     * Exchanges a valid refresh token for a new access token (with refresh token rotation).
     * Returns 200 OK, 401 Unauthorized if the refresh token is unknown or expired.
     */
    @PostMapping("/api/auth/refresh")
    public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        log.info("POST /api/auth/refresh");
        AuthResponse response = authService.refresh(request.refreshToken());
        return ResponseEntity.ok(response);
    }

    /**
     * GET /api/auth/validate
     * Validates the Bearer token in the Authorization header.
     * Returns {valid: true, user: {...}} or {valid: false, user: null}.
     */
    @GetMapping("/api/auth/validate")
    public ResponseEntity<ValidateResponse> validate(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        log.info("GET /api/auth/validate");
        ValidateResponse response = authService.validate(authHeader);
        return ResponseEntity.ok(response);
    }

    // Dashboard calls POST /api/auth/validate — support both methods
    @PostMapping("/api/auth/validate")
    public ResponseEntity<ValidateResponse> validatePost(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        log.info("POST /api/auth/validate");
        ValidateResponse response = authService.validate(authHeader);
        return ResponseEntity.ok(response);
    }

    /**
     * GET /api/auth/me
     * Returns the authenticated user's own profile. Used by the customer app's
     * Personal info screen. Principal (JWT subject) is the user's email.
     */
    @GetMapping("/api/auth/me")
    public ResponseEntity<Map<String, Object>> getMe(Authentication auth, jakarta.servlet.http.HttpServletRequest http) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        log.info("GET /api/auth/me — [{}]", auth.getName());
        return ResponseEntity.ok(authService.getProfile(auth.getName(), http.getHeader("X-User-App")));
    }

    /**
     * GET /api/auth/contexts (any app): everything this one account can be. {@code customer}, the salons it can open
     * (owner or team, with the role name and permissions), open team invitations addressed to its email, and whether
     * it may open a salon of its own. {@code app} echoes the calling token's app.
     */
    @GetMapping("/api/auth/contexts")
    public ResponseEntity<ContextsResponse> contexts(Authentication auth, jakarta.servlet.http.HttpServletRequest http) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(authService.contexts(auth.getName(), http.getHeader("X-User-App")));
    }

    /**
     * POST /api/auth/switch {"app":"web|hub"} (any app): a new session (access + refresh) for another context of the
     * same account, with no password. 403 ACCOUNT_IS_CUSTOMER / ACCOUNT_IS_BUSINESS when the account is not eligible.
     */
    @PostMapping("/api/auth/switch")
    public ResponseEntity<AuthResponse> switchContext(Authentication auth, @RequestBody Map<String, String> body) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(authService.switchContext(auth.getName(), body.get("app")));
    }

    /**
     * POST /api/auth/me/salon {"businessName","consent":{...}} (any app): the signed-in account opens a salon of its own
     * (it waits for booqi's approval like any new salon). Answers a hub session for it. 409 ALREADY_OWNS_SALON.
     */
    @PostMapping("/api/auth/me/salon")
    public ResponseEntity<AuthResponse> openOwnSalon(Authentication auth, @RequestBody OpenSalonRequest body) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(authService.openOwnSalon(auth.getName(), body.businessName(), body.consent()));
    }

    /**
     * POST /api/auth/invites/{inviteId}/accept (any app): accept a team invitation (id from /api/auth/contexts)
     * while signed in. The invitation must be addressed to this account's own email. Answers a hub session.
     */
    @PostMapping("/api/auth/invites/{inviteId}/accept")
    public ResponseEntity<AuthResponse> acceptInvite(Authentication auth, @PathVariable long inviteId) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(authService.acceptInvite(auth.getName(), inviteId));
    }

    /**
     * GET /api/auth/salon-approval — founder rule 2026-12-02: where the signed-in owner's salon application
     * stands. Always reachable (the approval gate lets /api/auth/** through), so the apps poll it from the
     * "under review" screen. status null = the account has no salon.
     */
    @GetMapping("/api/auth/salon-approval")
    public ResponseEntity<Map<String, Object>> salonApproval(Authentication auth) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        var a = authService.salonApproval(auth.getName());
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("status", a.status());
        out.put("rejectedReason", a.rejectedReason());
        out.put("businessName", a.businessName());
        out.put("submittedAt", a.submittedAt());
        out.put("decidedAt", a.decidedAt());
        return ResponseEntity.ok(out);
    }

    /**
     * PUT /api/auth/me
     * Updates the authenticated user's editable profile fields (firstName,
     * lastName, phone, preferredLocale). Email/role are immutable. Returns the updated
     * profile.
     */
    @PutMapping("/api/auth/me")
    public ResponseEntity<Map<String, Object>> updateMe(Authentication auth, @RequestBody Map<String, Object> body) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        log.info("PUT /api/auth/me — [{}]", auth.getName());
        String firstName = body.get("firstName") != null ? body.get("firstName").toString() : null;
        String lastName = body.get("lastName") != null ? body.get("lastName").toString() : null;
        String phone = body.get("phone") != null ? body.get("phone").toString() : null;
        String locale = body.get("preferredLocale") != null ? body.get("preferredLocale").toString() : null;
        return ResponseEntity.ok(authService.updateProfile(auth.getName(), firstName, lastName, phone, locale));
    }

    /**
     * POST /api/auth/logout
     * Revokes the given refresh token.
     * Body: {"refreshToken": "..."}
     * Returns 204 No Content.
     */
    @PostMapping("/api/auth/logout")
    public ResponseEntity<Void> logout(@RequestBody Map<String, String> body,
                                       @RequestHeader(value = "Authorization", required = false) String authHeader) {
        String refreshToken = body.get("refreshToken");
        log.info("POST /api/auth/logout");
        // #77: also add the caller's access-token jti to the denylist so the session
        // dies now, not at the token's 24h expiry.
        authService.logout(refreshToken, authHeader);
        return ResponseEntity.noContent().build();
    }
}
