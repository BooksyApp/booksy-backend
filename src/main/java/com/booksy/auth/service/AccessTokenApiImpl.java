package com.booksy.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.auth.api.AccessTokenApi;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.UserRepository;
import com.booksy.platform.security.AppAudience;

/**
 * Wires {@link AccessTokenApi} to the same token factory a real sign-in uses.
 *
 * Deliberately identical to signing in: an impersonated session that behaved differently
 * from a real one would be useless for reproducing what a user is actually seeing, which
 * is the only reason support ever needs one. MULTI-ROLE: the app is explicit (an account can be a customer
 * and salon staff), and the role and salon in the token are that context's, exactly as at sign-in.
 */
@Service
@RequiredArgsConstructor
public class AccessTokenApiImpl implements AccessTokenApi {

    private final JwtService jwtService;
    private final UserRepository users;
    private final AccountContextService contexts;

    @Override
    @Transactional(readOnly = true)
    public IssuedToken issueFor(String email, String app) {
        return issueFor(email, app, null);
    }

    @Override
    @Transactional(readOnly = true)
    public IssuedToken issueFor(String email, String app, Long businessId) {
        if (email == null) return null;
        User user = users.findByEmail(email.trim().toLowerCase()).orElse(null);
        if (user == null) return null;
        String wanted;
        try {
            wanted = AppAudience.parse(app);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (wanted == null) wanted = AccountContextService.nativeApp(user);
        var ctx = businessId == null ? contexts.tokenContext(user, wanted) : contexts.tokenContext(user, wanted, businessId);
        if (ctx == null) return null;
        return new IssuedToken(
                jwtService.generateAccessToken(user.getEmail(), ctx.app(), ctx.legacyRole(), user.getId(), ctx.businessId()),
                user.getEmail(), ctx.legacyRole(), user.getId(), ctx.businessId(), ctx.app());
    }
}
