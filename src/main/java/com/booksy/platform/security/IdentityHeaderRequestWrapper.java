package com.booksy.platform.security;

import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

/**
 * Makes the X-User-* identity headers readable ONLY as this wrapper was told to set them.
 *
 * This is the anti-spoofing mechanism the whole authorization model rests on. Downstream,
 * {@link TenantAuthorizationFilter} trusts X-User-Id and X-User-Role blindly, and treats
 * role ADMIN as a full bypass of tenant ownership. A servlet request's headers cannot be
 * mutated in place, so instead every read of an identity header is intercepted here:
 * whatever the client sent is invisible, and only values injected by
 * {@link EdgeAuthenticationFilter} from verified JWT claims are returned.
 *
 * Every other header passes through to the real request untouched.
 */
public class IdentityHeaderRequestWrapper extends HttpServletRequestWrapper {

    private final Map<String, String> identity = new LinkedHashMap<>();

    public IdentityHeaderRequestWrapper(HttpServletRequest request) {
        super(request);
    }

    /** Set a verified identity header. A null value means "absent" (and stays absent). */
    public void putIdentity(String name, String value) {
        if (value != null) identity.put(name.toLowerCase(), value);
    }

    private static boolean isIdentityHeader(String name) {
        if (name == null) return false;
        String n = name.toLowerCase();
        return n.equals(EdgeAuthenticationFilter.USER_ID_HEADER.toLowerCase())
                || n.equals(EdgeAuthenticationFilter.USER_ROLE_HEADER.toLowerCase())
                || n.equals(EdgeAuthenticationFilter.USER_EMAIL_HEADER.toLowerCase())
                || n.equals(EdgeAuthenticationFilter.USER_APP_HEADER.toLowerCase());
    }

    @Override
    public String getHeader(String name) {
        if (isIdentityHeader(name)) return identity.get(name.toLowerCase());
        return super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        if (isIdentityHeader(name)) {
            String v = identity.get(name.toLowerCase());
            return Collections.enumeration(v == null ? Set.of() : Set.of(v));
        }
        return super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        Set<String> names = new LinkedHashSet<>();
        Enumeration<String> original = super.getHeaderNames();
        while (original != null && original.hasMoreElements()) {
            String n = original.nextElement();
            // Drop the client's copies; ours are added below.
            if (!isIdentityHeader(n)) names.add(n);
        }
        if (identity.containsKey(EdgeAuthenticationFilter.USER_ID_HEADER.toLowerCase()))
            names.add(EdgeAuthenticationFilter.USER_ID_HEADER);
        if (identity.containsKey(EdgeAuthenticationFilter.USER_ROLE_HEADER.toLowerCase()))
            names.add(EdgeAuthenticationFilter.USER_ROLE_HEADER);
        if (identity.containsKey(EdgeAuthenticationFilter.USER_EMAIL_HEADER.toLowerCase()))
            names.add(EdgeAuthenticationFilter.USER_EMAIL_HEADER);
        if (identity.containsKey(EdgeAuthenticationFilter.USER_APP_HEADER.toLowerCase()))
            names.add(EdgeAuthenticationFilter.USER_APP_HEADER);
        return Collections.enumeration(names);
    }
}
