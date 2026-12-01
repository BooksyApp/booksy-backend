package com.booksy.platform.approval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriUtils;

import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.security.AppAudience;
import com.booksy.platform.security.EdgeAuthenticationFilter;

/**
 * Founder rule 2026-12-02: until booqi approves a new salon,
 * <ul>
 *   <li>its owner (a salon-panel token) may only sign in, read their own status and salon record, talk to
 *       support and sign out; every other call is a 403 problem+json with code
 *       {@code BUSINESS_PENDING_APPROVAL} or {@code BUSINESS_REJECTED} and an Azerbaijani {@code detail}
 *       that old app versions show as they are;</li>
 *   <li>customers never reach its public pages: {@code /api/public/(studios|salons|businesses)/{id}/..}
 *       is a 404 (the directory queries hide it too).</li>
 * </ul>
 * Runs after the edge filter (+20) so it reads verified identity headers, and after the slug filter, so a
 * slug has already become an id.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 35)
public class BusinessApprovalGate extends OncePerRequestFilter {

    public static final String CODE_PENDING = "BUSINESS_PENDING_APPROVAL";
    public static final String CODE_REJECTED = "BUSINESS_REJECTED";

    static final Map<String, String> PENDING_TEXT = Map.of(
            "az", "Müraciətiniz yoxlanılır — tezliklə sizinlə əlaqə saxlayacağıq",
            "en", "Your application is being reviewed — we will contact you soon",
            "ru", "Ваша заявка на рассмотрении — мы скоро с вами свяжемся");
    static final Map<String, String> REJECTED_TEXT = Map.of(
            "az", "Müraciətiniz təsdiqlənmədi — ətraflı məlumat üçün bizimlə əlaqə saxlayın",
            "en", "Your application was not approved — please contact us for details",
            "ru", "Ваша заявка не одобрена — свяжитесь с нами для подробностей");

    private static final Pattern PUBLIC_SALON = Pattern.compile("^/api/public/(?:studios|salons|businesses)/([^/]+)(?:/.*)?$");
    private static final Pattern OWN_BUSINESS_READ = Pattern.compile("^/api/businesses(?:/[^/]+(?:/support)?)?/?$");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final SalonApprovalState state;

    public BusinessApprovalGate(SalonApprovalState state) {
        this.state = state;
    }

    /** What a not-yet-approved salon owner may still call. Pure rule, tested on its own. */
    public static boolean allowedWhileNotApproved(String method, String path) {
        if (!path.startsWith("/api/")) return true;   // websocket handshakes, actuator, static
        if (path.startsWith("/api/auth/") || path.startsWith("/api/public/") || path.startsWith("/api/support/")
                || path.startsWith("/api/notifications/device-tokens")) {
            return true;
        }
        boolean read = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method);
        return read && OWN_BUSINESS_READ.matcher(path).matches();
    }

    /** True when the caller is a salon-panel user (hub token, or a pre-audience token of an owner/staff role). */
    static boolean hubCaller(String app, String role) {
        if (app != null && !app.isBlank()) return AppAudience.HUB.equalsIgnoreCase(app.trim());
        if (role == null) return false;
        String r = role.trim().toUpperCase(Locale.ROOT);
        return r.equals("BUSINESS_OWNER") || r.equals("STAFF");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = normalize(request.getRequestURI());

        Matcher m = PUBLIC_SALON.matcher(path);
        if (m.matches()) {
            IdRef ref = IdRef.parse(m.group(1));
            if (ref != null) {
                String s = ref.isUuid() ? state.forBusiness(null, ref.uuid()) : state.forBusiness(ref.numeric(), null);
                if (s != null && !SalonApprovalState.APPROVED.equals(s)) {
                    response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                    response.setContentType("application/problem+json;charset=UTF-8");
                    response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404,\"detail\":\"Salon not found\"}");
                    return;
                }
            }
            chain.doFilter(request, response);
            return;
        }

        String userId = request.getHeader(EdgeAuthenticationFilter.USER_ID_HEADER);
        if (userId == null || userId.isBlank()
                || !hubCaller(request.getHeader(EdgeAuthenticationFilter.USER_APP_HEADER),
                        request.getHeader(EdgeAuthenticationFilter.USER_ROLE_HEADER))
                || allowedWhileNotApproved(request.getMethod(), path)) {
            chain.doFilter(request, response);
            return;
        }
        long uid;
        try {
            uid = Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            chain.doFilter(request, response);   // the tenant filter refuses a bad identity
            return;
        }
        SalonApprovalState.UserStatus st = state.forUser(uid);
        if (!st.blocked()) {
            chain.doFilter(request, response);
            return;
        }
        writeBlocked(response, st);
    }

    static Map<String, Object> problem(SalonApprovalState.UserStatus st) {
        boolean rejected = SalonApprovalState.REJECTED.equals(st.status());
        Map<String, String> text = rejected ? REJECTED_TEXT : PENDING_TEXT;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", "Forbidden");
        body.put("status", 403);
        body.put("detail", text.get("az"));
        body.put("code", rejected ? CODE_REJECTED : CODE_PENDING);
        body.put("approvalStatus", st.status());
        body.put("rejectedReason", rejected ? st.rejectedReason() : null);
        body.put("messages", text);
        return body;
    }

    private static void writeBlocked(HttpServletResponse response, SalonApprovalState.UserStatus st) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/problem+json;charset=UTF-8");
        response.getWriter().write(JSON.writeValueAsString(problem(st)));
    }

    /** The path Spring routes: ";params" dropped and each segment %-decoded. */
    static String normalize(String uri) {
        if (uri == null) return "";
        StringBuilder out = new StringBuilder();
        for (String seg : uri.split("/", -1)) {
            int semi = seg.indexOf(';');
            String s = semi >= 0 ? seg.substring(0, semi) : seg;
            try {
                s = UriUtils.decode(s, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                // keep it as sent
            }
            if (out.length() > 0 || !s.isEmpty()) out.append('/').append(s);
        }
        String p = out.toString().replaceAll("/{2,}", "/");
        return p.isEmpty() ? "/" : p;
    }
}
