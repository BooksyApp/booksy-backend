package com.booksy.platform.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriUtils;

import com.booksy.platform.ids.api.IdRef;

/**
 * Enforces tenant (business) ownership on every incoming request, using the
 * trusted identity headers injected by the gateway (X-User-Id / X-User-Role).
 *
 * The gateway is the only ingress and has already authenticated the caller; this
 * filter answers the second question — "may THIS user touch THIS business's data?"
 * It resolves the businessId a request targets (from the path, query, a resource-id
 * lookup, or the JSON body) and rejects with 403 when it does not belong to the
 * caller. Platform ADMINs bypass. Requests with no identity header (internal
 * service-to-service calls, or public routes the gateway let through) pass.
 *
 * All business-scoped services share one database, so ownership is a single cheap
 * query against the businesses table — no cross-service call needed.
 */
@Component
// Must run AFTER EdgeAuthenticationFilter (+20): it reads the X-User-* headers that
// filter verifies and injects. Running it earlier would read the client's own values.
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class TenantAuthorizationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantAuthorizationFilter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Any segment after /business/ or /owner/ is captured; one that is not a recognised id
    // format is refused (see IdRef), never skipped.
    private static final Pattern BUSINESS_IN_PATH = Pattern.compile("/business/([^/]+)");
    private static final int MAX_BODY_BYTES = 1_048_576; // 1 MiB — see #98
    // #96: the only table names the resolver may query — never anything outside this set.
    private static final java.util.Set<String> ALLOWED_TABLES = java.util.Set.of(
            "appointments", "categories", "commission_rules", "commissions", "business_hours",
            "staff", "time_off", "shifts", "invitations", "services", "clients", "addons", "sales",
            "marketing_campaigns", "commission_payments", "referral_usages", "consent_forms");
    private static final String UUID_RE = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final Pattern OWNER_IN_PATH = Pattern.compile("/owner/([^/]+)");
    /** A literal route word ("business", "me", "bulk-update"): never an id. */
    static final Pattern LITERAL_SEGMENT = Pattern.compile("[A-Za-z][A-Za-z_-]*");
    static final Pattern NUMERIC = Pattern.compile("\\d+");

    private final JdbcTemplate jdbc;

    /**
     * Comma-separated "pathPrefix:table" pairs. For a request to
     * {pathPrefix}/{numericId} the businessId is resolved via
     * SELECT business_id FROM {table} WHERE id = ?. The special table "@self"
     * means the path id IS the businessId (business-service).
     * Example: "/api/staff:staff" or "/api/businesses:@self,/api/salons:@self".
     */
    @Value("${tenant.mappings:}")
    private String mappingsRaw;

    /**
     * Comma-separated path prefixes that are customer-scoped rather than tenant-owned
     * (e.g. "/api/customer"). Requests to these are authorized by the controller using
     * the caller's own identity — a customer legitimately books at a business they do
     * NOT own, so the businessId in the request must not be treated as a tenant they
     * must own. Ownership checks are skipped for these prefixes.
     */
    @Value("${tenant.exempt-prefixes:}")
    private String exemptRaw;

    private final List<String[]> mappings = new ArrayList<>();

    /**
     * #113: business ownership almost never changes within a session, but the old
     * `SELECT owner_id` ran on every tenant-scoped request. A short-lived cache
     * (keyed on userId:businessId) removes the repeat round-trips; the 30s TTL
     * bounds how long a just-changed ownership can be stale — and this codebase has
     * no ownership-transfer path anyway.
     */
    private final Cache<String, Access> ownershipCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(30))
            .maximumSize(10_000)
            .build();

    /** businesses.public_id → id. The pair never changes; misses are not cached. */
    private final Cache<java.util.UUID, Long> businessByPublicId = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(10))
            .maximumSize(10_000)
            .build();

    public TenantAuthorizationFilter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private boolean isExempt(String path) {
        if (exemptRaw == null || exemptRaw.isBlank()) return false;
        for (String prefix : exemptRaw.split(",")) {
            String p = prefix.trim();
            if (!p.isEmpty() && path.startsWith(p)) return true;
        }
        return false;
    }

    private List<String[]> mappings() {
        if (mappings.isEmpty() && mappingsRaw != null && !mappingsRaw.isBlank()) {
            for (String pair : mappingsRaw.split(",")) {
                String[] kv = pair.trim().split(":", 2);
                if (kv.length == 2) mappings.add(new String[]{kv[0].trim(), kv[1].trim()});
            }
        }
        return mappings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        // FG-W5-11: the open API is scoped to the API key's own salon by ApiKeyAuthFilter, which
        // sets it from the stored key. It has no user identity here: the edge filter hid any
        // client X-User-* header, and a JWT is refused on this path.
        String rawPath = request.getRequestURI();
        if (rawPath.equals("/api/v1/ext") || rawPath.startsWith("/api/v1/ext/")) {
            chain.doFilter(request, response);
            return;
        }

        String userIdHeader = request.getHeader("X-User-Id");
        String role = request.getHeader("X-User-Role");

        // No identity → gateway let it through as public, or an internal call. Not ours to gate.
        if (userIdHeader == null || userIdHeader.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        // Every check below runs on the path Spring will route: ";params" stripped and
        // %-escapes decoded per segment. Matching the raw URI let "/api/staff;x/5" and
        // "/api/%73taff/5" reach /api/staff/{id} without an ownership check.
        String path;
        try {
            path = normalizePath(request.getRequestURI());
        } catch (Deny d) {
            deny(response, d);
            return;
        }
        // Customer-scoped endpoints authorize by the caller's own identity in the
        // controller (a customer books at a business they do not own), so tenant
        // ownership does not apply here.
        if (isExempt(path)) {
            chain.doFilter(request, response);
            return;
        }
        // ISO-03: only a token issued for the back office skips tenant checks. An admin reaches a
        // salon's own data through audited impersonation, which mints that owner's hub token.
        if ("ADMIN".equalsIgnoreCase(role)
                && AppAudience.ADMIN.equals(request.getHeader(EdgeAuthenticationFilter.USER_APP_HEADER))) {
            chain.doFilter(request, response);
            return;
        }

        long userId;
        try {
            userId = Long.parseLong(userIdHeader.trim());
        } catch (NumberFormatException e) {
            forbid(response, "Bad user identity");
            return;
        }

        // We may need to read the JSON body; wrap so the controller can re-read it.
        HttpServletRequest req = request;
        byte[] body = null;
        String method = request.getMethod();
        String ct = request.getContentType();
        boolean bodyMethod = "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method);
        if (bodyMethod && ct != null && ct.toLowerCase().contains("json")) {
            body = StreamUtils.copyToByteArray(request.getInputStream());
            if (body.length > MAX_BODY_BYTES) {            // #98: don't buffer an unbounded body
                forbid(response, "Request body too large");
                return;
            }
            req = new CachedBodyHttpServletRequest(request, body);
        }
        JsonNode json = body == null ? null : parseJson(body);

        Resolution res = new Resolution();
        try {
            // 1. /owner/{ownerId}: the caller must be that owner.
            Matcher om = OWNER_IN_PATH.matcher(path);
            while (om.find()) {
                // FG-W5-09: /api/analytics/owner/<report> names a report, not an owner id; the
                // controller scopes it to the verified X-User-Id.
                if (path.startsWith("/api/analytics/owner/")) break;
                long ownerId = refId(om.group(1), "users", res);
                if (ownerId != userId) { forbid(response, "Not your account"); return; }
            }

            // 2. Body ownerId (e.g. creating a business): must be the caller.
            Long bodyOwner = jsonRef(json, "ownerId", "users", res);
            if (bodyOwner != null && bodyOwner != userId) { forbid(response, "ownerId mismatch"); return; }

            // SEC-2026-11-15-01: every businessId the request names (path, query, the resource
            // it addresses, body) must be one the caller may act on. Checking only the first one
            // found let `?businessId=<own salon>` vouch for a resource of another salon.
            java.util.Set<Long> businessIds = resolveBusinessIds(request, path, json, res);
            String idPath = res.idPath(path);
            Access primary = null;
            boolean override = true;
            for (Long businessId : businessIds) {
                Access access = accessTo(userId, businessId);
                if (access.level() == Level.NONE) {
                    if (res.viaUuid.contains(businessId)) {
                        // Addressed by public id: "not yours" and "not there" look the same.
                        deny(response, new Deny(HttpServletResponse.SC_NOT_FOUND, "foreign public id"));
                    } else {
                        forbid(response, "Business " + businessId + " does not belong to user " + userId);
                    }
                    return;
                }
                // Founder rule 2026-12-04: client edit / delete / erase / import / export is for a
                // platform ADMIN alone (it skipped this filter above), owner and team alike.
                TeamPermissions.Denial denied = TeamPermissions.adminOnlyDenial(method, Resolution.shapePath(idPath),
                        request.getParameter("entityId") != null && !request.getParameter("entityId").isBlank());
                if (denied == null && access.level() == Level.TEAM) {
                    denied = TeamPermissions.denial(access.permissions(), method, Resolution.shapePath(idPath));
                    if (denied == null) {
                        denied = ownBookingDenial(access, method, idPath, json, res);
                    }
                }
                if (denied != null) {
                    // A role limit, not a foreign tenant: saying which key is missing is safe and useful.
                    log.debug("403 team role — {} ({})", denied.message(), denied.missingPermission());
                    writeRoleDenial(response, denied);
                    return;
                }
                override &= access.level() == Level.OWNER
                        || access.has(TeamPermission.BOOKING_CONFLICT_OVERRIDE);
                if (primary == null) primary = access;
            }
            if (primary != null) {
                // Whether this caller may confirm a booking override (BookingController reads it).
                req.setAttribute(BOOKING_OVERRIDE_ATTR, override);
                if (primary.level() == Level.TEAM && !primary.has(TeamPermission.CALENDAR_VIEW_ALL)) {
                    // The booking list narrows itself to this team member's own column.
                    req.setAttribute(STAFF_SCOPE_ATTR, primary.staffId());
                }
            }
        } catch (Deny d) {
            // UUID plan risk #2: an id this filter cannot parse or resolve is DENIED. It used to
            // be skipped ("let the controller 400"), which fails open the moment a controller
            // binds a format the filter does not understand (UUIDs, 0x2A, a quoted number).
            deny(response, d);
            return;
        }

        chain.doFilter(req, response);
    }

    /**
     * Every businessId the request names, in the order path, query, addressed resource,
     * body. All of them are checked — a request must not be able to pick which one is.
     */
    private java.util.Set<Long> resolveBusinessIds(HttpServletRequest request, String path,
            @Nullable JsonNode json, Resolution res) {
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();

        Matcher bm = BUSINESS_IN_PATH.matcher(path);
        while (bm.find()) ids.add(businessRef(bm.group(1), res));

        String[] qs = request.getParameterValues("businessId");
        if (qs != null) {
            for (String q : qs) {
                if (q != null && !q.isBlank()) ids.add(businessRef(q.trim(), res));
            }
        }

        Long resource = resourceBusinessId(path, res);
        if (resource != null) ids.add(resource);

        Long fromBody = jsonRef(json, "businessId", "businesses", res);
        if (fromBody != null) ids.add(fromBody);
        return ids;
    }

    /** The business that owns the resource a mapped path addresses ({prefix}/{id}), if any. */
    @Nullable private Long resourceBusinessId(String path, Resolution res) {
        for (String[] m : mappings()) {
            String prefix = m[0], table = m[1];
            if (!path.startsWith(prefix + "/")) continue;
            String rest = path.substring(prefix.length() + 1);
            int slash = rest.indexOf('/');
            String seg = slash < 0 ? rest : rest.substring(0, slash);
            // A word ("business", "staff", "me") is a literal sub-route, not an id: another
            // mapping may still address it (/api/bookings/staff/{id}).
            if (LITERAL_SEGMENT.matcher(seg).matches()) continue;
            IdRef ref = IdRef.parse(seg);
            if (ref == null) throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Unrecognised id under " + prefix);
            if ("@self".equals(table)) return businessRef(seg, res);
            if (!ALLOWED_TABLES.contains(table)) {          // #96
                log.warn("tenant.mappings references a non-allowlisted table: {}", table);
                return null;
            }
            if (!ref.isUuid()) {
                return jdbc.query(
                        "SELECT business_id FROM " + table + " WHERE id = ?",
                        rs -> rs.next() ? rs.getLong(1) : null, ref.numeric());
            }
            long[] row = jdbc.query(
                    "SELECT id, business_id FROM " + table + " WHERE public_id = ?",
                    rs -> rs.next() ? new long[]{rs.getLong(1), rs.getLong(2)} : null, ref.uuid());
            if (row == null) throw new Deny(HttpServletResponse.SC_NOT_FOUND, "unknown public id");
            res.resolved(seg, row[0]);
            res.viaUuid.add(row[1]);
            return row[1];
        }
        return null;
    }

    /** A salon reference: plain number, or a public UUID (unknown → 404). Anything else → 403. */
    private long businessRef(String raw, Resolution res) {
        IdRef ref = IdRef.parse(raw);
        if (ref == null) throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Unrecognised business id");
        if (!ref.isUuid()) return ref.numeric();
        Long id = businessByPublicId.get(ref.uuid(), u -> jdbc.query(
                "SELECT id FROM businesses WHERE public_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, u));
        if (id == null) throw new Deny(HttpServletResponse.SC_NOT_FOUND, "unknown business public id");
        res.resolved(raw, id);
        res.viaUuid.add(id);
        return id;
    }

    /** A reference to a row of {@code table} (users, staff): number or public UUID. */
    private long refId(String raw, String table, Resolution res) {
        if ("businesses".equals(table)) return businessRef(raw, res);
        IdRef ref = IdRef.parse(raw);
        if (ref == null) throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Unrecognised id");
        if (!ref.isUuid()) return ref.numeric();
        Long id = jdbc.query("SELECT id FROM " + table + " WHERE public_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, ref.uuid());
        if (id == null) throw new Deny(HttpServletResponse.SC_NOT_FOUND, "unknown public id");
        res.resolved(raw, id);
        return id;
    }

    /**
     * A body field holding an id. Absent/null → null. A JSON number, or a string Jackson would
     * coerce into the DTO's Long ("42"), or a public UUID string, resolves. Anything else is a
     * deny: ignoring a quoted id here while the controller binds it was a bypass.
     */
    @Nullable private Long jsonRef(@Nullable JsonNode json, String field, String table, Resolution res) {
        if (json == null || !json.isObject()) return null;
        JsonNode v = json.get(field);
        if (v == null || v.isNull()) return null;
        if (v.isNumber()) {
            if (!v.canConvertToLong()) throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Unrecognised " + field);
            return v.asLong();
        }
        if (v.isTextual()) {
            String t = v.asText().trim();
            if (t.isEmpty()) return null;
            return refId(t, table, res);
        }
        throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Unrecognised " + field);
    }

    @Nullable private static JsonNode parseJson(byte[] body) {
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            return null; // not JSON — the controller answers 400
        }
    }

    /**
     * The path as Spring routes it: empty segments dropped, ";matrix" params stripped,
     * %-escapes decoded. A malformed escape or an encoded "/" is refused outright.
     */
    static String normalizePath(String raw) {
        StringBuilder sb = new StringBuilder();
        for (String seg : raw.split("/")) {
            int semi = seg.indexOf(';');
            if (semi >= 0) seg = seg.substring(0, semi);
            if (seg.isEmpty()) continue;
            String dec;
            try {
                dec = UriUtils.decode(seg, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Malformed path");
            }
            if (dec.indexOf('/') >= 0 || dec.indexOf(';') >= 0) {
                throw new Deny(HttpServletResponse.SC_FORBIDDEN, "Encoded separator in path");
            }
            sb.append('/').append(dec);
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    /** Public ids this request named, and the internal ids they stand for. */
    static final class Resolution {
        private final java.util.Map<String, Long> segments = new java.util.HashMap<>();
        /** Salons reached through a public id: a foreign one answers 404, not 403. */
        final java.util.Set<Long> viaUuid = new java.util.HashSet<>();

        void resolved(String raw, long id) {
            segments.put(raw.toLowerCase(java.util.Locale.ROOT), id);
        }

        /** The path with every resolved public id replaced by its internal id. */
        String idPath(String path) {
            if (segments.isEmpty()) return path;
            StringBuilder sb = new StringBuilder();
            for (String seg : path.split("/")) {
                if (seg.isEmpty()) continue;
                Long id = segments.get(seg.toLowerCase(java.util.Locale.ROOT));
                sb.append('/').append(id != null ? id.toString() : seg);
            }
            return sb.length() == 0 ? "/" : sb.toString();
        }

        /**
         * The path's shape for the role rules in {@link TeamPermissions}: words and numbers
         * kept, every other segment (an unresolved UUID, "0x5") becomes "0". The rules are
         * written with \d+, so an id they do not recognise must still match them — a rule
         * that does not fire is a role limit that does not apply.
         */
        static String shapePath(String path) {
            StringBuilder sb = new StringBuilder();
            for (String seg : path.split("/")) {
                if (seg.isEmpty()) continue;
                boolean keep = LITERAL_SEGMENT.matcher(seg).matches() || NUMERIC.matcher(seg).matches();
                sb.append('/').append(keep ? seg : "0");
            }
            return sb.length() == 0 ? "/" : sb.toString();
        }
    }

    /** A refusal decided while resolving ids; carries the status to answer with. */
    static final class Deny extends RuntimeException {
        final int status;

        Deny(int status, String reason) {
            super(reason, null, false, false);
            this.status = status;
        }
    }

    private void deny(HttpServletResponse response, Deny d) throws IOException {
        if (d.status == HttpServletResponse.SC_NOT_FOUND) {
            log.debug("404 tenant authorization — {}", d.getMessage());
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":404,\"error\":\"Not Found\",\"message\":\"Not found\"}");
            return;
        }
        forbid(response, d.getMessage());
    }

    /** Request attribute carrying the caller's staff id when their role shows only their own calendar. */
    public static final String STAFF_SCOPE_ATTR = "booqi.staffScope";

    /** Request attribute (Boolean): the caller may save a booking despite conflicts. Absent = no. */
    public static final String BOOKING_OVERRIDE_ATTR = "booqi.bookingOverride";

    enum Level { OWNER, TEAM, NONE }

    /** {@code permissions} are granular keys (old coarse keys already expanded). */
    record Access(Level level, Long staffId, java.util.Set<String> permissions) {
        boolean has(TeamPermission p) {
            return permissions.contains(p.key());
        }
    }

    private static final Access NO_ACCESS = new Access(Level.NONE, null, java.util.Set.of());

    /**
     * The salon's owner (everything), or a team member whose sign-in an accepted invitation
     * tied to an active staff record, with that record's role's permissions. A team member
     * on the built-in Owner role is treated as the owner. Anyone else gets NONE.
     */
    private Access accessTo(long userId, long businessId) {
        return ownershipCache.get(userId + ":" + businessId, k -> {
            Long owner = jdbc.query(
                    "SELECT owner_id FROM businesses WHERE id = ?",
                    rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null, businessId);
            // #97: fail closed — an unknown or ownerless business is not owned by the caller.
            if (owner != null && owner.longValue() == userId) return new Access(Level.OWNER, null, java.util.Set.of());
            Access team = jdbc.query(
                    "SELECT s.id, r.is_owner, r.permissions FROM staff s "
                            + "LEFT JOIN business_roles r ON r.id = s.role_id "
                            + "WHERE s.business_id = ? AND s.user_id = ? AND s.is_active = TRUE",
                    rs -> {
                        if (!rs.next()) return NO_ACCESS;
                        long staffId = rs.getLong("id");
                        if (rs.getBoolean("is_owner")) return new Access(Level.OWNER, staffId, java.util.Set.of());
                        java.sql.Array arr = rs.getArray("permissions");
                        java.util.Set<String> perms = new java.util.HashSet<>();
                        if (arr != null) {
                            for (Object o : (Object[]) arr.getArray()) perms.add(String.valueOf(o));
                        }
                        // PERMS-2026-12: a role an older app saved with the coarse keys reads as their bundles.
                        return new Access(Level.TEAM, staffId, java.util.Set.copyOf(LegacyPermissions.expand(perms)));
                    },
                    businessId, userId);
            return team != null ? team : NO_ACCESS;
        });
    }

    /**
     * The column limits: without calendar.view_all a member sees their own column; without
     * booking.manage_all they act on their own appointments; others' time off needs
     * timeoff.manage, anyone's calendar link calendar.sync_all, a till discount sale.discount.
     */
    @Nullable private TeamPermissions.Denial ownBookingDenial(Access access, String method, String path,
            @Nullable JsonNode json, Resolution res) {
        Long staffId = access.staffId();
        if ("GET".equalsIgnoreCase(method)) {
            // SEC-16: the calendar-feed token is the same column, readable by anyone holding the URL.
            Matcher col = Pattern.compile("^/api/(?:bookings/staff/([^/]+)|calendar/staff/([^/]+)/token)$").matcher(path);
            if (col.matches() && !access.has(TeamPermission.CALENDAR_VIEW_ALL)) {
                // FG-STAFF-ICS: calendar.sync_all opens any team member's calendar link.
                if (col.group(2) != null && access.has(TeamPermission.CALENDAR_SYNC_ALL)) return null;
                long target = refId(col.group(1) != null ? col.group(1) : col.group(2), "staff", res);
                if (!Long.valueOf(target).equals(staffId)) return columnDenial(TeamPermission.CALENDAR_VIEW_ALL,
                        "You can see your own calendar only");
            }
            // ROLES-2026-12: one appointment opened by id is the same column limit.
            if (!access.has(TeamPermission.CALENDAR_VIEW_ALL)) {
                Long owner = appointmentStaff(path);
                if (owner != null && !owner.equals(staffId)) return columnDenial(TeamPermission.CALENDAR_VIEW_ALL,
                        "You can see your own calendar only");
            }
            return null;
        }
        // FG-STAFF-ICS: resetting a calendar link is for its own team member, or calendar.sync_all.
        Matcher regen = Pattern.compile("^/api/calendar/staff/([^/]+)/token/regenerate$").matcher(path);
        if (regen.matches()) {
            if (access.has(TeamPermission.CALENDAR_SYNC_ALL)) return null;
            long target = refId(regen.group(1), "staff", res);
            if (!Long.valueOf(target).equals(staffId)) return columnDenial(TeamPermission.CALENDAR_SYNC_ALL,
                    "You can reset your own calendar link only");
            return null;
        }
        if (!access.has(TeamPermission.BOOKING_MANAGE_ALL)) {
            Long owner = appointmentStaff(path);
            if (owner != null && !owner.equals(staffId)) return columnDenial(TeamPermission.BOOKING_MANAGE_ALL,
                    "This appointment belongs to another team member");
            if (path.equals("/api/bookings")) {
                Long bodyStaff = jsonRef(json, "staffId", "staff", res);
                if (bodyStaff != null && !bodyStaff.equals(staffId)) return columnDenial(TeamPermission.BOOKING_MANAGE_ALL,
                        "You can only book for yourself");
            }
        }
        // ROLES-2026-12: a discount at the till is its own permission.
        if (path.equals("/api/sales") && json != null && !access.has(TeamPermission.SALE_DISCOUNT)
                && (json.path("discountAmount").asDouble(0) > 0 || json.path("discountPercent").asDouble(0) > 0)) {
            return TeamPermissions.missing(TeamPermission.SALE_DISCOUNT);
        }
        if (path.equals("/api/time-off") && !access.has(TeamPermission.TIMEOFF_MANAGE)) {
            Long bodyStaff = jsonRef(json, "staffId", "staff", res);
            if (bodyStaff != null && !bodyStaff.equals(staffId)) return columnDenial(TeamPermission.TIMEOFF_MANAGE,
                    "You can only request your own time off");
        }
        return null;
    }

    private static TeamPermissions.Denial columnDenial(TeamPermission key, String message) {
        return new TeamPermissions.Denial(key.key(), message);
    }

    /**
     * 403 as application/problem+json (RFC 9457) naming the missing permission key, so the apps
     * can say which one the owner has to add. "error" and "message" stay for older clients.
     */
    private static void writeRoleDenial(HttpServletResponse response, TeamPermissions.Denial denied) throws IOException {
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("type", "https://booqi.az/problems/missing-permission");
        body.put("title", "Forbidden");
        body.put("status", 403);
        body.put("detail", denied.message());
        body.put("missingPermission", denied.missingPermission());
        TeamPermission p = TeamPermission.ofKey(denied.missingPermission());
        if (p != null) {
            body.put("permissionLabel", p.label());
            body.put("permissionLabelAz", p.labelAz());
            body.put("permissionLabelRu", p.labelRu());
            body.put("ownerOnly", p.ownerOnly());
            body.put("adminOnly", p.adminOnly());
        }
        body.put("error", "Forbidden");
        body.put("message", denied.message());
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(MAPPER.writeValueAsString(body));
    }

    /** The team member an appointment addressed as /api/bookings/{id}[/...] belongs to, if the path is one. */
    @Nullable private Long appointmentStaff(String path) {
        Matcher m = Pattern.compile("^/api/bookings/(\\d+|" + UUID_RE + ")(/.*)?$").matcher(path);
        if (!m.matches()) return null;
        boolean byPublicId = m.group(1).indexOf('-') >= 0;
        return jdbc.query(
                byPublicId ? "SELECT staff_id FROM appointments WHERE public_id = ?"
                           : "SELECT staff_id FROM appointments WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null,
                byPublicId ? (Object) java.util.UUID.fromString(m.group(1)) : (Object) Long.parseLong(m.group(1)));
    }

    private void forbid(HttpServletResponse response, String reason) throws IOException {
        log.debug("403 tenant authorization — {}", reason);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":403,\"error\":\"Forbidden\",\"message\":\"Access to this resource is not allowed\"}");
    }
}
