package com.booksy.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.dto.*;
import com.booksy.auth.model.RefreshToken;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.platform.security.AppAudience;
import com.booksy.platform.security.BlocklistGuard;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.platform.settings.SignupGate signupGate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSignupGate(com.booksy.platform.settings.SignupGate signupGate) {
        this.signupGate = signupGate;
    }

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final BlocklistGuard blocklist;
    private final com.booksy.platform.security.AccessTokenDenylist accessTokenDenylist;   // #75/#77
    private final com.booksy.business.api.BusinessProvisioningApi businessProvisioning;   // #230

    /** UUID phase 2: the token's userId claim is public; tests without the bean keep numbers. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.ids.api.PublicIds publicIds;
    // ENG-2: optional so a bare AuthService (tests) still builds; null = nothing is logged.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.consent.ConsentLogService consentLog;

    // Back office: failed sign-ins (full e-mail, reason, origin label). Optional for bare tests.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private LoginAttemptService loginAttempts;

    // One referral code, carried in the sign-up body. Optional for the same reason.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.growth.api.PlatformReferralApi platformReferral;

    // Founder rule 2026-12-02: where a salon owner's application stands. Optional for bare tests.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.booksy.business.api.BusinessApprovalApi approvals;

    /** The salon approval of this user (status null = no salon, or not known here). */
    public com.booksy.business.api.BusinessApprovalApi.SalonApproval salonApproval(Long userId) {
        if (approvals == null || userId == null) return new com.booksy.business.api.BusinessApprovalApi.SalonApproval(null, null, null, null, null);
        try {
            return approvals.forUser(userId);
        } catch (RuntimeException e) {
            log.warn("Salon approval of user {} unreadable: {}", userId, e.toString());
            return new com.booksy.business.api.BusinessApprovalApi.SalonApproval(null, null, null, null, null);
        }
    }

    /** The salon approval of the signed-in user, by e-mail (the JWT subject). */
    public com.booksy.business.api.BusinessApprovalApi.SalonApproval salonApproval(String email) {
        return salonApproval(userRepository.findByEmail(email).map(User::getId).orElse(null));
    }

    // MULTI-ROLE: which app an account may sign in to, and what legacy role/salon each carries. Optional so a
    // bare AuthService (tests) keeps the single-role behaviour.
    private AccountContextService contexts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setContexts(AccountContextService contexts) {
        this.contexts = contexts;
    }

    // Modules that care when an owner's account signs in to the salon panel (assisted salons for an existing account).
    private java.util.List<com.booksy.platform.security.PasswordSetListener> signInListeners = java.util.List.of();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSignInListeners(java.util.List<com.booksy.platform.security.PasswordSetListener> l) {
        this.signInListeners = l == null ? java.util.List.of() : l;
    }

    // Email codes. Optional so a bare AuthService (tests) still builds; without it nothing is sent.
    private EmailOtpService otp;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOtp(EmailOtpService otp) {
        this.otp = otp;
    }

    /**
     * Email OTP: when on, a password sign-up creates an unverified account and gets a code, not
     * tokens; and an unverified account cannot sign in until it enters one (EMAIL_NOT_VERIFIED).
     */
    @org.springframework.beans.factory.annotation.Value("${auth.require-email-verified:false}")
    private boolean requireEmailVerified;

    // #80/#88: lock the account after this many consecutive failures; the cooldown
    // starts at base and doubles per further failure, capped at max.
    @org.springframework.beans.factory.annotation.Value("${auth.lockout.max-attempts:5}")
    private int lockoutMaxAttempts;
    @org.springframework.beans.factory.annotation.Value("${auth.lockout.base-cooldown-seconds:60}")
    private long lockoutBaseCooldownSeconds;
    @org.springframework.beans.factory.annotation.Value("${auth.lockout.max-cooldown-seconds:3600}")
    private long lockoutMaxCooldownSeconds;

    /** #117: expired refresh tokens accumulate forever; clear them nightly. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${auth.refresh-token-purge-cron:0 15 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "refreshTokenPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    @Transactional
    public void purgeExpiredRefreshTokens() {
        refreshTokenRepository.deleteByExpiresAtBefore(LocalDateTime.now());
        log.debug("Purged expired refresh tokens");
    }

    /**
     * Sign-up as the apps call it. With email verification on: the account is created
     * unverified, a SIGNUP_VERIFY code is mailed, and the answer says so instead of carrying
     * tokens ({@link #verifyEmail} hands them out). Off: exactly {@link #register}.
     */
    @Transactional
    public Object signUp(RegisterRequest request, String ip) {
        if (!requireEmailVerified || otp == null) {
            return register(request);
        }
        User user = createAccount(request);
        EmailOtpService.Issue issue = otp.issue(user.getEmail(), user.getId(), EmailOtpService.Purpose.SIGNUP_VERIFY, ip);
        return verificationRequired(user.getEmail(), issue);
    }

    /** The body an app gets instead of tokens: go to the code screen. */
    public Map<String, Object> verificationRequired(String email, EmailOtpService.Issue issue) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("verificationRequired", true);
        m.put("email", email);
        m.put("purpose", EmailOtpService.Purpose.SIGNUP_VERIFY.name());
        m.put("codeLength", otp == null ? 6 : otp.codeLength());
        m.put("expiresInSeconds", otp == null ? 600 : otp.ttlSeconds());
        m.put("resendAfterSeconds", issue == null ? 0 : issue.retryAfterSeconds());
        return m;
    }

    /**
     * POST /api/public/auth/email/verify: the right code marks the address verified and signs
     * the account in. Wrong codes are counted (noRollbackFor), five end the code.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public AuthResponse verifyEmail(String email, String code, String app) {
        if (otp == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Email codes are not enabled");
        long userId = otp.verify(email, EmailOtpService.Purpose.SIGNUP_VERIFY, code);
        User user = userRepository.findById(userId)
                .filter(u -> Boolean.TRUE.equals(u.getIsActive()) && u.getDeletedAt() == null)
                .orElseThrow(() -> new com.booksy.platform.web.CodedStatusException(HttpStatus.BAD_REQUEST,
                        "The code has expired. Ask for a new one.", "OTP_EXPIRED"));
        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            user.setEmailVerified(true);
            user = userRepository.save(user);
            log.info("Email verified for user [{}]", user.getId());
        }
        return buildAuthResponse(user, resolveApp(user, app, false));
    }

    /**
     * POST /api/public/auth/email/resend: a new sign-up code. Answers the same for an address
     * with no account, or one already verified (a ghost row keeps the throttling identical).
     */
    @Transactional
    public EmailOtpService.Issue resendVerification(String email, String ip) {
        if (otp == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Email codes are not enabled");
        String address = email == null ? "" : email.trim().toLowerCase();
        if (address.isBlank() || !address.contains("@")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email is required");
        }
        Long target = userRepository.findByEmail(address)
                .filter(u -> Boolean.TRUE.equals(u.getIsActive()) && u.getDeletedAt() == null)
                .filter(u -> !Boolean.TRUE.equals(u.getEmailVerified()))
                .map(User::getId)
                .orElse(null);
        return otp.issue(address, target, EmailOtpService.Purpose.SIGNUP_VERIFY, ip);
    }

    /**
     * Registers a new user. Returns access + refresh tokens.
     * Throws 409 if the email is already taken.
     */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        return buildAuthResponse(createAccount(request), null);
    }

    /** Everything a sign-up does except handing out tokens. */
    private User createAccount(RegisterRequest request) {
        String email = com.booksy.platform.identity.IdentityNormalizer.email(request.email());
        String phone = com.booksy.platform.identity.IdentityNormalizer.phone(request.phone());
        log.info("Registration attempt for [{}]", maskEmail(email));

        if (email == null || email.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email is required");
        }
        // #104: minimal password policy.
        String pw = request.password();
        if (pw == null || pw.length() < 8 || pw.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password must be 8–128 characters");
        }
        // A ban that only knows an email address is not a ban — the same person signs up
        // again in ten seconds. Checked before the duplicate-email check so a blocked
        // person gets the same generic answer either way, and learns nothing from it.
        if (blocklist.isBlocked(email, phone != null ? phone : request.phone())) {
            log.warn("Registration rejected — blocklisted [{}]", maskEmail(email));
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Registration could not be completed");
        }

        if (userRepository.existsByEmail(email)) {
            log.warn("Registration rejected — email already in use: [{}]", maskEmail(email));
            // #84: don't confirm to the caller that this specific email has an account —
            // that's an enumeration oracle. Generic message; the /api/public/auth/ path
            // is also throttled to the strict AUTH rate-limit bucket.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Registration could not be completed");
        }
        // One phone number, one account. Public endpoint: same generic answer as the email path.
        if (phone != null && userRepository.existsByPhone(phone)) {
            log.warn("Registration rejected — phone already in use");
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Registration could not be completed");
        }

        // Validate role — only CUSTOMER and BUSINESS_OWNER are permitted
        String role;
        if (request.role() == null || request.role().isBlank()) {
            role = "BUSINESS_OWNER";
        } else if (request.role().equals("CUSTOMER") || request.role().equals("BUSINESS_OWNER")) {
            role = request.role();
        } else {
            log.warn("Registration rejected — invalid role [{}] for [{}]", request.role(), maskEmail(email));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid role. Allowed values: CUSTOMER, BUSINESS_OWNER");
        }
        // A salon owner still gives a name at sign-up; a customer is asked at the first booking.
        if ("BUSINESS_OWNER".equals(role)) {
            if (request.firstName() == null || request.firstName().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "First name is required");
            }
            if (request.lastName() == null || request.lastName().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Last name is required");
            }
        }
        // The admin's "sign-ups closed" switch, enforced here and not only shown in the apps.
        if (signupGate != null) {
            signupGate.requireOpen(role);
        }

        User user = User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(request.password()))
                .firstName(blankToNull(request.firstName()))
                .lastName(blankToNull(request.lastName()))
                .phone(phone)
                .role(role)
                .isActive(true)
                .emailVerified(false)
                .build();

        try {
            user = userRepository.save(user);
        } catch (org.springframework.dao.DataIntegrityViolationException race) {
            // Two sign-ups with the same email/phone at once: the unique index decides. Same generic answer.
            log.warn("Registration rejected — unique index (race) for [{}]", maskEmail(email));
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Registration could not be completed");
        }
        // Every account is in the referral programme from the moment it exists, customer
        // or owner. Minting the code lazily meant a brand-new user opened the referral
        // screen and found nothing to share.
        user.setReferralCode(referralCode(user.getId()));
        user = userRepository.save(user);
        log.info("New user created with id [{}]", user.getId());

        // #230: a business owner gets a business straight away, so the dashboard has
        // something to configure and the JWT carries a real businessId from step one.
        if ("BUSINESS_OWNER".equals(role)) {
            long businessId = businessProvisioning.provisionForOwner(user.getId(), request.businessName());
            user.setBusinessId(businessId);
        }

        // Recorded as SALON or CUSTOMER by which sign-up completed. Never fails the sign-up.
        if (platformReferral != null && request.referralCode() != null && !request.referralCode().isBlank()) {
            platformReferral.recordSignup(user.getId(), request.referralCode(),
                    "BUSINESS_OWNER".equals(role), user.getBusinessId());
        }

        // ENG-2: keep the proof of what they agreed to, with the wording version and source.
        var consent = request.consent();
        if (consentLog != null && consent != null) {
            boolean salon = "BUSINESS_OWNER".equals(role);
            String source = consent.source() != null ? consent.source() : salon ? "hub_register" : "web_signup";
            if (Boolean.TRUE.equals(consent.acceptTerms())) {
                consentLog.recordTermsAcceptance(user.getId(), email, user.getBusinessId(), consent.termsVersion(), source, salon);
            }
            if (consent.marketingOptIn() != null) {
                consentLog.record(user.getId(), email, user.getBusinessId(), salon ? "owner_tips" : "marketing_email",
                        consent.marketingOptIn(), consent.termsVersion(), source);
            }
        }

        return user;
    }

    /**
     * Change the signed-in user's password.
     *
     * There was no way to do this at all: the Setup page listed "Password" under Security
     * with nothing behind it, and a salon owner who thought their password was exposed had
     * no route short of a database edit.
     *
     * The current password is required — a stolen access token must not be enough to take
     * an account over — and every refresh token is revoked, so a session someone else is
     * holding dies with the change.
     */
    @Transactional
    public void changePassword(String email, String currentPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must be at least 8 characters");
        }
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Current password is incorrect");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must be different from the current one");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        // Anyone else signed in as this account is signed out by the change.
        refreshTokenRepository.deleteByUserId(user.getId());
        log.info("Password changed for user {}", user.getId());
    }

    /**
     * Authenticates an existing user by email (or phone treated as email for now).
     * Throws 401 for any credential mismatch to avoid user enumeration.
     */
    // #88: a failed-login counter must persist even though this method then throws, so
    // ResponseStatusException must NOT roll the transaction back. Real errors still do.
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public AuthResponse login(LoginRequest request) {
        String key = request.emailOrPhone() == null ? "" : request.emailOrPhone().trim();
        log.info("Login attempt for [{}]", maskEmail(key));

        User user = userRepository.findByEmail(key.toLowerCase(java.util.Locale.ROOT))
                .or(() -> userRepository.findByPhone(key))
                .or(() -> key.contains("@") ? java.util.Optional.empty()
                        : java.util.Optional.ofNullable(com.booksy.platform.identity.IdentityNormalizer.phone(key))
                                .flatMap(userRepository::findByPhone))
                .orElseThrow(() -> {
                    log.warn("Login failed — no account for [{}]", maskEmail(key));
                    recordFailure(key, LoginAttemptService.NO_ACCOUNT, request.app(), null);
                    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
                });

        // #80/#88: account locked? Reject before even checking the password.
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(LocalDateTime.now())) {
            log.warn("Login blocked — account locked until {} for [{}]", user.getLockedUntil(), maskEmail(key));
            recordFailure(key, LoginAttemptService.LOCKED, request.app(), user.getId());
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Account temporarily locked due to repeated failed logins. Try again later.");
        }

        if (!Boolean.TRUE.equals(user.getIsActive())) {
            log.warn("Login failed — account inactive for [{}]", maskEmail(key));
            recordFailure(key, LoginAttemptService.INACTIVE, request.app(), user.getId());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            registerFailedLogin(user, key);   // #88: increment + maybe lock, then 401
            recordFailure(key, LoginAttemptService.WRONG_PASSWORD, request.app(), user.getId());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }

        // #88: successful auth clears the counter.
        if (user.getFailedLoginCount() != 0 || user.getLockedUntil() != null) {
            user.setFailedLoginCount(0);
            user.setLockedUntil(null);
            userRepository.save(user);
        }
        // ISO-01: after the password, so it reveals nothing to a guesser
        String app = resolveApp(user, request.app(), request.caps() != null && request.caps().contains(CAP_MULTI_CONTEXT));
        // #86 / email OTP: an unverified address signs in only after its code. Checked after the
        // password so it tells a guesser nothing; a fresh code goes out (unless one just did).
        if (requireEmailVerified && !Boolean.TRUE.equals(user.getEmailVerified())) {
            log.info("Login held — email not verified for user [{}]", user.getId());
            recordFailure(key, LoginAttemptService.EMAIL_NOT_VERIFIED, request.app(), user.getId());
            long retry = 0;
            if (otp != null) {
                EmailOtpService.Issue issue = otp.issue(user.getEmail(), user.getId(),
                        EmailOtpService.Purpose.SIGNUP_VERIFY, null);
                retry = issue.retryAfterSeconds();
            }
            throw new com.booksy.platform.web.CodedStatusException(HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED",
                    "EMAIL_NOT_VERIFIED", Map.of("email", user.getEmail(), "resendAfterSeconds", retry));
        }
        log.info("Login successful for user [{}]", user.getId());
        if (AppAudience.HUB.equals(app)) onHubSignIn(user.getId());
        return buildAuthResponse(user, app);
    }

    /** Back-office log of a failed sign-in. Optional bean; never lets a failure here touch the login. */
    private void recordFailure(String typed, String reason, String audience, Long userId) {
        if (loginAttempts == null) return;
        try {
            loginAttempts.record(typed, reason, audience, userId);
        } catch (RuntimeException e) {
            log.warn("Login attempt not recorded: {}", e.toString());
        }
    }

    /**
     * "Continue with Google/Apple": the identity is already verified. Finds the account by
     * email, or creates a CUSTOMER, then issues the same tokens as a password login.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public AuthResponse oauthLogin(OAuthIdentity id, String firstName, String lastName) {
        return oauthLogin(id, firstName, lastName, null);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public AuthResponse oauthLogin(OAuthIdentity id, String firstName, String lastName, String app) {
        String requestedApp = parseApp(app);
        String email = com.booksy.platform.identity.IdentityNormalizer.email(id.email());
        log.info("OAuth {} sign-in for [{}]", id.provider(), maskEmail(email));
        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null) {
            // Google/Apple only ever creates a customer; the salon panel and the back office do not.
            if (requestedApp != null && !AppAudience.WEB.equals(requestedApp)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "NO_ACCOUNT_FOR_APP");
            }
            if (blocklist.isBlocked(email, null)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Registration could not be completed");
            }
            if (signupGate != null) {
                signupGate.requireOpen("CUSTOMER");
            }
            String first = firstName != null && !firstName.isBlank() ? firstName.trim() : id.givenName();
            String last = lastName != null && !lastName.isBlank() ? lastName.trim() : id.familyName();
            if (first == null || first.isBlank()) first = email.substring(0, email.indexOf('@'));
            user = User.builder()
                    .email(email)
                    .passwordHash(unusablePasswordHash())
                    .firstName(first)
                    .lastName(last == null ? "" : last)
                    .role("CUSTOMER")
                    .isActive(true)
                    .emailVerified(true)
                    .oauthProvider(id.provider())
                    .build();
            user = userRepository.save(user);
            user.setReferralCode(referralCode(user.getId()));
            user = userRepository.save(user);
            log.info("New OAuth user created with id [{}]", user.getId());
            return buildAuthResponse(user, AppAudience.WEB);
        }
        if (!Boolean.TRUE.equals(user.getIsActive()) || user.getDeletedAt() != null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid sign-in token");
        }
        // ISO-01: before anything below changes the account (it may invalidate a password).
        String oauthApp = resolveApp(user, requestedApp, false);
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Account temporarily locked due to repeated failed logins. Try again later.");
        }
        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            // The provider just proved ownership of this address. Whoever registered it
            // earlier without proving that could know the password, so invalidate it.
            user.setEmailVerified(true);
            user.setPasswordHash(unusablePasswordHash());
        }
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        userRepository.save(user);
        if (AppAudience.HUB.equals(oauthApp)) onHubSignIn(user.getId());
        return buildAuthResponse(user, oauthApp);
    }

    /** A client-sent app name; 400 when it is not one of ours. */
    private static String parseApp(String app) {
        try {
            return AppAudience.parse(app);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown app");
        }
    }

    /** The capability a build sends when it can show the "no salon yet" screen (Business app, hub). */
    public static final String CAP_MULTI_CONTEXT = "multiContext";

    /**
     * ISO-01 + MULTI-ROLE: the app a sign-in is for. No app sent (a very old client): the account's own, as before.
     * An app sent: it must be one this account is eligible for ({@link AppAudience#eligible}); otherwise the reason
     * is a code the app turns into its own words and a link to the right app ("this is a business account ...").
     */
    private String resolveApp(User user, String app, boolean multiContext) {
        String requested = parseApp(app);
        String own = AppAudience.forRole(user.getRole());
        if (requested == null) return own;
        boolean ok = contexts == null ? requested.equals(own) : contexts.eligible(user, requested, multiContext);
        if (ok) return requested;
        String code = own == null ? "ACCOUNT_NOT_FOR_THIS_APP" : switch (own) {
            case AppAudience.WEB -> "ACCOUNT_IS_CUSTOMER";
            case AppAudience.HUB -> "ACCOUNT_IS_BUSINESS";
            default -> "ACCOUNT_IS_ADMIN";
        };
        log.info("Sign-in refused for user [{}]: {} account on the {} app", user.getId(), own, requested);
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, code);
    }

    private void onHubSignIn(long userId) {
        for (var l : signInListeners) {
            try {
                l.onHubSignIn(userId);
            } catch (RuntimeException e) {
                log.warn("Hub sign-in listener failed for user {}: {}", userId, e.toString());
            }
        }
    }

    private String unusablePasswordHash() {
        byte[] r = new byte[48];
        new java.security.SecureRandom().nextBytes(r);
        return passwordEncoder.encode(HexFormat.of().formatHex(r));
    }

    /** #88: bump the failed-attempt counter and, at the threshold, lock with a doubling cooldown. */
    private void registerFailedLogin(User user, String maskKey) {
        int count = user.getFailedLoginCount() + 1;
        user.setFailedLoginCount(count);
        if (count >= lockoutMaxAttempts) {
            long over = count - lockoutMaxAttempts;                 // 0 on the first lock
            long cooldown = Math.min(lockoutMaxCooldownSeconds,
                    lockoutBaseCooldownSeconds << Math.min(over, 20));   // base * 2^over, capped
            user.setLockedUntil(LocalDateTime.now().plusSeconds(cooldown));
            log.warn("Account locked for {}s after {} failed logins for [{}]", cooldown, count, maskEmail(maskKey));
        } else {
            log.warn("Login failed — wrong password ({}/{}) for [{}]", count, lockoutMaxAttempts, maskEmail(maskKey));
        }
        userRepository.save(user);
    }

    /**
     * Exchanges a valid DB refresh token for a fresh access token.
     * Issues a new refresh token (rotation) and deletes the old one.
     */
    @Transactional
    public AuthResponse refresh(String refreshTokenValue) {
        log.info("Refresh token exchange requested");
        if (refreshTokenValue == null || refreshTokenValue.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Refresh token is required");
        }

        // DB stores only the hash; compare against the hash of the incoming raw token
        RefreshToken storedToken = refreshTokenRepository.findByToken(hashToken(refreshTokenValue))
                .orElseThrow(() -> {
                    log.warn("Refresh token not found in DB");
                    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
                });

        // #76: a token that was already rotated away is being replayed — treat it as a
        // stolen token and revoke every session for this user, not just this one.
        if (storedToken.getUsedAt() != null) {
            log.warn("SECURITY: refresh-token reuse detected for userId [{}] — revoking all sessions",
                    storedToken.getUserId());
            refreshTokenRepository.deleteByUserId(storedToken.getUserId());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Refresh token reuse detected — please log in again");
        }

        if (storedToken.getExpiresAt().isBefore(LocalDateTime.now())) {
            log.warn("Refresh token expired for userId [{}]", storedToken.getUserId());
            refreshTokenRepository.delete(storedToken);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token has expired");
        }

        User user = userRepository.findById(storedToken.getUserId())
                .orElseThrow(() -> {
                    log.warn("User not found for refresh token userId [{}]", storedToken.getUserId());
                    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
                });

        // #76: rotation keeps the old token, marked used, so a later replay is detectable
        // for its full lifetime (the nightly purge clears it once expired).
        storedToken.setUsedAt(LocalDateTime.now());
        refreshTokenRepository.save(storedToken);
        log.info("Refresh token rotated for user [{}]", user.getId());

        // MULTI-ROLE: the new pair keeps the app this token family was issued for. Without this a customer-born
        // staff member's hub session would come back as a web token and loop on WRONG_APP.
        String app = storedToken.getApp() != null ? storedToken.getApp() : AppAudience.forRole(user.getRole());
        return buildAuthResponse(user, app);
    }

    /**
     * Validates a Bearer access token and returns the associated user info.
     * Returns valid=false (200 OK) rather than throwing, so callers can check the flag.
     */
    public ValidateResponse validate(String bearerToken) {
        String rawToken = jwtService.extractRawToken(bearerToken);

        if (rawToken == null || rawToken.isBlank()) {
            log.warn("Validate called with empty token");
            return new ValidateResponse(false, null);
        }

        if (!jwtService.isTokenValid(rawToken)) {
            return new ValidateResponse(false, null);
        }

        Claims claims = jwtService.parseToken(rawToken);
        if (accessTokenDenylist.isRevoked(claims.getId())) {   // #77
            return new ValidateResponse(false, null);
        }
        String email = claims.getSubject();
        String role = claims.get("role", String.class);
        Long userId = com.booksy.platform.security.TokenIdentity.internalId(
                claims.get("userId"), com.booksy.platform.ids.api.PublicIdKind.USER, publicIds);

        // Optionally fetch fresh user data to ensure account is still active
        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getIsActive())) {
            log.warn("Validate: user not found or inactive for email [{}]", maskEmail(email));
            return new ValidateResponse(false, null);
        }

        String fullName = displayName(user);
        ValidateResponse.UserInfo userInfo = new ValidateResponse.UserInfo(userId, email, fullName, role);
        log.info("Token validated for user [{}]", maskEmail(email));
        return new ValidateResponse(true, userInfo);
    }

    /**
     * Deletes the given refresh token from the DB (logout).
     */
    @Transactional
    public void logout(String refreshTokenValue, String accessTokenHeader) {
        log.info("Logout — revoking refresh token");
        if (refreshTokenValue == null || refreshTokenValue.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Refresh token is required");
        }
        // DB stores only the hash; look up by hash of the incoming raw token
        refreshTokenRepository.findByToken(hashToken(refreshTokenValue))
                .ifPresentOrElse(
                        token -> {
                            refreshTokenRepository.delete(token);
                            log.info("Refresh token revoked for userId [{}]", token.getUserId());
                        },
                        () -> log.warn("Logout called with unknown refresh token (already expired or deleted)")
                );

        // #77: kill the access token now too. Parse-only (no denylist check) — an
        // already-expired token throws and there is nothing left to revoke.
        String raw = jwtService.extractRawToken(accessTokenHeader);
        if (raw != null && !raw.isBlank()) {
            try {
                Claims c = jwtService.parseToken(raw);
                Long userId = com.booksy.platform.security.TokenIdentity.internalId(
                        c.get("userId"), com.booksy.platform.ids.api.PublicIdKind.USER, publicIds);
                accessTokenDenylist.revoke(c.getId(), userId,
                        c.getExpiration() != null ? c.getExpiration().toInstant() : null);
            } catch (Exception e) {
                log.debug("Logout: access token not revocable ({})", e.getMessage());
            }
        }
    }

    /**
     * Returns the authenticated user's own profile (by email = JWT subject).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getProfile(String email) {
        return getProfile(email, null);
    }

    /** MULTI-ROLE: {@code app} = the app of the calling token; the legacy role and approval follow that context. */
    @Transactional(readOnly = true)
    public Map<String, Object> getProfile(String email, String app) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        return profileMap(user, app);
    }

    /**
     * Updates the authenticated user's editable profile fields (name, phone).
     * Email and role are immutable here. Blank name fields are ignored so a
     * partial update never wipes an existing name; a blank phone clears it.
     */
    @Transactional
    public Map<String, Object> updateProfile(
            String email, String firstName, String lastName, String phone, String preferredLocale) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        // UI2-WEBB-018: columns are VARCHAR(100)/(50); too long is a 400, not a DB conflict (409)
        if ((firstName != null && firstName.trim().length() > 100)
                || (lastName != null && lastName.trim().length() > 100)
                || (phone != null && phone.trim().length() > 50)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Name or phone is too long");
        }
        if (firstName != null && !firstName.isBlank()) user.setFirstName(firstName.trim());
        if (lastName != null && !lastName.isBlank()) user.setLastName(lastName.trim());
        if (phone != null) {
            String normalized = com.booksy.platform.identity.IdentityNormalizer.phone(phone);
            if (normalized != null && userRepository.existsByPhoneAndIdNot(normalized, user.getId())) {
                throw com.booksy.platform.identity.IdentityNormalizer.phoneTaken();
            }
            user.setPhone(normalized);
        }
        if (preferredLocale != null) {
            user.setPreferredLocale(preferredLocale.isBlank()
                    ? null
                    : com.booksy.util.LocaleSupport.normalize(preferredLocale));
        }
        try {
            user = userRepository.saveAndFlush(user);
        } catch (org.springframework.dao.DataIntegrityViolationException race) {
            throw com.booksy.platform.identity.IdentityNormalizer.phoneTaken();
        }
        log.info("Profile updated for user [{}]", user.getId());
        return profileMap(user);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** First + last name; the email's local part when the account has no name yet (UX-5). */
    static String displayName(User user) {
        String first = user.getFirstName() == null ? "" : user.getFirstName().trim();
        String last = user.getLastName() == null ? "" : user.getLastName().trim();
        String full = (first + " " + last).trim();
        if (!full.isEmpty()) return full;
        String email = user.getEmail() == null ? "" : user.getEmail();
        int at = email.indexOf('@');
        String local = at > 0 ? email.substring(0, at) : email;
        return local.isBlank() ? "Customer" : local;
    }

    private Map<String, Object> profileMap(User user) {
        return profileMap(user, null);
    }

    private Map<String, Object> profileMap(User user, String app) {
        String role = user.getRole();
        if (contexts != null && app != null) role = contexts.tokenContext(user, app).legacyRole();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", user.getId());
        m.put("email", user.getEmail());
        m.put("firstName", user.getFirstName());
        m.put("lastName", user.getLastName());
        m.put("fullName", displayName(user));
        m.put("phone", user.getPhone());
        m.put("role", role);
        if (contexts != null) m.put("contexts", contexts.summary(user));
        m.put("preferredLocale", user.getPreferredLocale());
        m.put("photoUrl", user.getPhotoUrl());
        if (!"CUSTOMER".equals(role)) {
            var approval = salonApproval(user.getId());
            m.put("approvalStatus", approval.status());
            m.put("approvalRejectedReason", approval.rejectedReason());
        }
        return m;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    /** @param app the context being signed in to (web | hub | admin); null = the account's own app */
    private AuthResponse buildAuthResponse(User user, String app) {
        // #113: businessId is stored on the user (their primary owned business); MULTI-ROLE: the legacy role and
        // salon hint are per context (see AccountContextService#tokenContext).
        String effectiveApp = app != null ? app : AppAudience.forRole(user.getRole());
        String legacyRole = user.getRole();
        Long businessId = user.getBusinessId();
        ContextsResponse.Summary summary = null;
        if (contexts != null) {
            var ctx = contexts.tokenContext(user, effectiveApp);
            effectiveApp = ctx.app();
            legacyRole = ctx.legacyRole();
            businessId = ctx.businessId();
            summary = contexts.summary(user);
        }
        String accessToken = jwtService.generateAccessToken(
                user.getEmail(), effectiveApp, legacyRole, user.getId(), businessId);
        String refreshTokenValue = issueRefreshToken(user.getId(), effectiveApp);
        String fullName = displayName(user);

        return new AuthResponse(
                accessToken,
                refreshTokenValue,
                user.getId(),
                fullName,
                user.getEmail(),
                legacyRole,
                businessId,
                "CUSTOMER".equals(legacyRole) ? null : salonApproval(user.getId()).status(),
                effectiveApp,
                summary
        );
    }

    /**
     * POST /api/auth/switch: a new session for another context of the same account, no password (the caller is
     * already signed in as it). Only for an app the account is eligible for.
     */
    @Transactional
    public AuthResponse switchContext(String email, String app) {
        User user = activeUser(email);
        String requested = parseApp(app);
        if (requested == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "app is required");
        String granted = resolveApp(user, requested, false);
        if (AppAudience.HUB.equals(granted)) onHubSignIn(user.getId());
        return buildAuthResponse(user, granted);
    }

    /** GET /api/auth/contexts */
    @Transactional(readOnly = true)
    public ContextsResponse contexts(String email, String app) {
        User user = activeUser(email);
        if (contexts == null) {
            return new ContextsResponse(!"ADMIN".equalsIgnoreCase(user.getRole()), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), false, app);
        }
        return contexts.contexts(user, app);
    }

    /**
     * POST /api/auth/me/salon: an existing account (a customer, or a team member) opens a salon of its own with the
     * same sign-in. Consent is logged, the sign-up gate applies, the new salon waits for booqi's approval like any
     * new salon, and the answer is a hub session for it.
     */
    @Transactional
    public AuthResponse openOwnSalon(String email, String businessName, RegisterRequest.Consent consent) {
        User user = activeUser(email);
        if ("ADMIN".equalsIgnoreCase(user.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "booqi administrator accounts cannot open a salon");
        }
        if (contexts != null && contexts.ownsSalon(user)) {
            throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                    "This account already owns a salon", "ALREADY_OWNS_SALON");
        }
        if (businessName == null || businessName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Salon name is required");
        }
        if (signupGate != null) signupGate.requireOpen("BUSINESS_OWNER");
        long businessId = businessProvisioning.provisionForOwner(user.getId(), businessName);
        if (user.getBusinessId() == null) user.setBusinessId(businessId);
        if (consentLog != null && consent != null) {
            String source = consent.source() != null ? consent.source() : "me_salon";
            if (Boolean.TRUE.equals(consent.acceptTerms())) {
                consentLog.recordTermsAcceptance(user.getId(), user.getEmail(), businessId, consent.termsVersion(), source, true);
            }
            if (consent.marketingOptIn() != null) {
                consentLog.record(user.getId(), user.getEmail(), businessId, "owner_tips",
                        consent.marketingOptIn(), consent.termsVersion(), source);
            }
        }
        log.info("User [{}] opened own salon {}", user.getId(), businessId);
        return buildAuthResponse(user, AppAudience.HUB);
    }

    /** POST /api/auth/invites/{id}/accept: take a team seat while signed in; answers a hub session. */
    @Transactional
    public AuthResponse acceptInvite(String email, long inviteId) {
        User user = activeUser(email);
        if (contexts == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not available");
        contexts.acceptInvite(user, inviteId);
        onHubSignIn(user.getId());
        return buildAuthResponse(user, AppAudience.HUB);
    }

    /** The signed-in account (by the token's email), or 401. */
    private User activeUser(String email) {
        User user = email == null ? null : userRepository.findByEmail(email).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getIsActive()) || user.getDeletedAt() != null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid account");
        }
        return user;
    }

    private String issueRefreshToken(Long userId, String app) {
        String tokenValue = jwtService.generateRefreshTokenValue();
        long expiryMs = jwtService.getRefreshExpirationMs();
        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(expiryMs / 1000);

        RefreshToken refreshToken = RefreshToken.builder()
                .userId(userId)
                .app(app)
                .token(hashToken(tokenValue))  // store only the SHA-256 hash, never the raw value
                .expiresAt(expiresAt)
                .build();

        refreshTokenRepository.save(refreshToken);
        log.info("Issued new refresh token for userId [{}], expires at [{}]", userId, expiresAt);
        return tokenValue;  // return the raw token to the client
    }

    /**
     * Returns the SHA-256 hex digest of the given token string.
     * Used to avoid storing raw refresh tokens in the database.
     */
    /** a***@example.com — enough to correlate logs, not enough to be PII. */
    private static String maskEmail(String e) {
        if (e == null || e.isBlank()) return "?";
        int at = e.indexOf('@');
        if (at <= 0) return e.charAt(0) + "***";
        return e.charAt(0) + "***" + e.substring(at);
    }

    private String hashToken(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException("Failed to hash token", e);
        }
    }

    /**
     * The account's referral code, derived from its id.
     *
     * Deterministic rather than random so it matches the V86 backfill exactly and cannot
     * collide: multiplying by an odd constant modulo 2^32 is a bijection over the id space.
     */
    static String referralCode(long userId) {
        return "BQ" + String.format("%08X", (userId * 2654435761L) % 4294967296L);
    }
}
