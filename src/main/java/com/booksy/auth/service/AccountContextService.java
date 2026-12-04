package com.booksy.auth.service;

import java.util.List;
import java.util.Locale;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.auth.dto.ContextsResponse;
import com.booksy.auth.model.User;
import com.booksy.platform.security.AppAudience;
import com.booksy.staff.api.MembershipApi;

/**
 * MULTI-ROLE (2026-12): one account, several contexts. Salon access is read from the same two facts the tenant
 * filter trusts (owned salon, active staff row) through {@link MembershipApi}; {@code users.role} is only the legacy
 * label and ADMIN marker. Everything a sign-in needs about "which app, which legacy role, which salon" is decided
 * here so login, refresh, switch and impersonation cannot drift apart.
 */
@Service
@RequiredArgsConstructor
public class AccountContextService {

    private final MembershipApi memberships;

    // Optional: a bare instance (tests) treats sign-ups as open.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.settings.SignupGate signupGate;

    /** What a token for one context carries: its app, the legacy role claim, the active salon hint. */
    public record TokenContext(String app, String legacyRole, Long businessId) {}

    /** The account's own app, from its legacy role (what a client that sends no app gets, as before). */
    public static String nativeApp(User user) {
        return AppAudience.forRole(user.getRole());
    }

    /** Owns a salon, is on a team, or has an open invitation: the Business app has something to show. */
    @Transactional(readOnly = true)
    public boolean salonAccess(User user) {
        return memberships.hasSalonAccess(user.getId()) || !memberships.pendingInvites(user.getEmail()).isEmpty();
    }

    /** May this account sign in to {@code app}? {@code multiContext}: the client sent the capability. */
    @Transactional(readOnly = true)
    public boolean eligible(User user, String app, boolean multiContext) {
        // Only the hub rule needs the memberships; avoid the queries for the other apps.
        boolean access = AppAudience.HUB.equals(app) && !multiContext && !isNativeSalonRole(user) && salonAccess(user);
        return AppAudience.eligible(user.getRole(), access, multiContext, app);
    }

    private static boolean isNativeSalonRole(User user) {
        String r = user.getRole() == null ? "" : user.getRole().toUpperCase(Locale.ROOT);
        return "BUSINESS_OWNER".equals(r) || "STAFF".equals(r) || "ADMIN".equals(r);
    }

    /**
     * The legacy {@code role} and active salon for a token of this context, so installed builds (Business app
     * 0.7.23/0.7.24, hub, customer 2.0.15) read the same shape they always did: web is CUSTOMER; hub is
     * BUSINESS_OWNER when the account owns a salon (or is natively one), else STAFF; admin is ADMIN.
     */
    @Transactional(readOnly = true)
    public TokenContext tokenContext(User user, String app) {
        String nativeRole = user.getRole() == null ? "CUSTOMER" : user.getRole().toUpperCase(Locale.ROOT);
        if ("ADMIN".equals(nativeRole)) return new TokenContext(AppAudience.ADMIN, "ADMIN", user.getBusinessId());
        if (AppAudience.WEB.equals(app)) return new TokenContext(AppAudience.WEB, "CUSTOMER", null);
        if (!AppAudience.HUB.equals(app)) {
            // No known app (very old caller): the account's own, unchanged.
            return new TokenContext(nativeApp(user), user.getRole(), user.getBusinessId());
        }
        boolean owns = memberships.ownsSalon(user.getId());
        String role = owns || "BUSINESS_OWNER".equals(nativeRole) ? "BUSINESS_OWNER" : "STAFF";
        Long businessId = user.getBusinessId();
        if (businessId == null) {
            List<MembershipApi.Salon> salons = memberships.salons(user.getId());
            if (!salons.isEmpty()) businessId = salons.get(0).businessId();
        }
        return new TokenContext(AppAudience.HUB, role, businessId);
    }

    /**
     * As {@link #tokenContext(User, String)} for one named salon of a hub token: the role is that salon's (owner or
     * team). Null when the account is not part of the salon (or the app is not the hub, where a salon means nothing).
     */
    @Transactional(readOnly = true)
    public TokenContext tokenContext(User user, String app, long businessId) {
        if (!AppAudience.HUB.equals(app) || "ADMIN".equalsIgnoreCase(user.getRole())) return tokenContext(user, app);
        return memberships.salons(user.getId()).stream().filter(s -> s.businessId() == businessId).findFirst()
                .map(s -> new TokenContext(AppAudience.HUB, "OWNER".equalsIgnoreCase(s.relation()) ? "BUSINESS_OWNER" : "STAFF", businessId))
                .orElse(null);
    }

    /** Take a team seat for this account (the invitation must be addressed to its own email). */
    @Transactional
    public void acceptInvite(User user, long inviteId) {
        memberships.acceptInvite(inviteId, user.getId(), user.getEmail());
    }

    /** Owns at least one salon. */
    @Transactional(readOnly = true)
    public boolean ownsSalon(User user) {
        return memberships.ownsSalon(user.getId());
    }

    /** True when the account may open a salon of its own from here (no salon yet, not an admin, sign-ups open). */
    @Transactional(readOnly = true)
    public boolean canOpenSalon(User user) {
        if ("ADMIN".equalsIgnoreCase(user.getRole())) return false;
        if (memberships.ownsSalon(user.getId())) return false;
        return signupGate == null || signupGate.isOpen("BUSINESS_OWNER");
    }

    @Transactional(readOnly = true)
    public ContextsResponse contexts(User user, String app) {
        boolean admin = "ADMIN".equalsIgnoreCase(user.getRole());
        List<ContextsResponse.Salon> salons = admin ? List.of() : memberships.salons(user.getId()).stream()
                .map(s -> new ContextsResponse.Salon(s.businessId(), s.name(), s.relation(), s.roleName(), s.permissions()))
                .toList();
        List<ContextsResponse.PendingInvite> invites = admin ? List.of() : memberships.pendingInvites(user.getEmail()).stream()
                .map(i -> new ContextsResponse.PendingInvite(i.inviteId(), i.businessId(), i.salonName()))
                .toList();
        return new ContextsResponse(!admin, salons, List.of(), invites, canOpenSalon(user), app);
    }

    @Transactional(readOnly = true)
    public ContextsResponse.Summary summary(User user) {
        ContextsResponse c = contexts(user, null);
        return new ContextsResponse.Summary(c.customer(), c.salons().size(), c.pendingInvites().size(), c.canOpenSalon());
    }
}
