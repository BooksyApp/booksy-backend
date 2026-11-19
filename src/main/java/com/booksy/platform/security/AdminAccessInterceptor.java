package com.booksy.platform.security;

import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * The second half of the access levels: after Spring Security has said "this is an admin", look up
 * which level and refuse what that level may not do. A level change reaches the next request within
 * a few seconds (short cache); a failed lookup is treated as the most restricted level.
 */
@Component
public class AdminAccessInterceptor implements HandlerInterceptor {

    private static final long TTL_MS = 5_000;

    private record Cached(String level, long at) {}

    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();

    public AdminAccessInterceptor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The signed-in admin's level (FULL / OPERATOR / SUPPORT); OPERATOR when it cannot be read. */
    public String levelOf(String email) {
        if (email == null) return AdminAccess.OPERATOR;
        long now = System.currentTimeMillis();
        Cached c = cache.get(email.toLowerCase());
        if (c != null && now - c.at() < TTL_MS) return c.level();
        String level;
        try {
            var rows = jdbc.queryForList("SELECT admin_level FROM users WHERE LOWER(email) = LOWER(?)", String.class, email);
            level = rows.isEmpty() ? AdminAccess.OPERATOR : AdminAccess.normalise(rows.get(0));
            if (level == null) level = AdminAccess.OPERATOR;
        } catch (Exception ex) {
            level = AdminAccess.OPERATOR;
        }
        if (cache.size() > 500) cache.clear();
        cache.put(email.toLowerCase(), new Cached(level, now));
        return level;
    }

    public void evict() {
        cache.clear();
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) return true; // Security answers 401/403
        String level = levelOf(auth.getName());
        if (AdminAccess.allowed(level, req.getMethod(), req.getRequestURI())) return true;
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"code\":\"ADMIN_LEVEL\",\"message\":\"Your access level does not allow this action.\"}");
        return false;
    }
}
