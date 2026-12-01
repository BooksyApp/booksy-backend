package com.booksy.booking.config;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.SecretKey;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * Realtime broker for calendar/sales/time-off updates.
 *
 * The SockJS HTTP handshake at {@code /ws} is public (the gateway lets it through),
 * but that only opens a pipe — it carries no identity. Authentication and per-tenant
 * authorization happen at the STOMP layer via {@link #configureClientInboundChannel}:
 *
 *   - CONNECT: the client sends {@code Authorization: Bearer <jwt>}; we verify it with
 *     the shared secret and stash the caller's userId/role on the WS session.
 *   - SUBSCRIBE: appointment/sales/time-off topics are keyed by businessId (or staffId,
 *     which resolves to a business). We only let a caller subscribe to a business they
 *     own — otherwise any anonymous client could stream every tenant's live
 *     appointments (client name/email/phone/price). Only hub tokens (ISO-03).
 *
 * Ownership is a single cheap query against the shared database.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WebSocketConfig.class);

    // Tenant-scoped topic families. Every real destination the app publishes to is
    // /topic/{family}/{businessId}[/staff/{staffId}] — see BookingController /
    // CustomerBookingController. A SUBSCRIBE whose destination is in one of these
    // families but from which no businessId can be extracted is denied, not allowed.
    private static final Pattern TENANT_FAMILY =
            Pattern.compile("^/topic/(?:appointments|sales|time-off|messages|waitlist)(?:/.*)?$");
    // /topic/{appointments|sales|time-off}/{businessId}. The id segment is captured whatever it
    // is and then parsed strictly (IdRef: plain number or canonical UUID); an id that does not
    // parse or resolve leaves the destination unresolved, which is denied below — never skipped.
    private static final Pattern BIZ_TOPIC =
            Pattern.compile("^/topic/(?:appointments|sales|time-off|messages|waitlist)/([^/]+)$");
    // /topic/appointments/{businessId}/staff/{staffId} — the businessId is right there
    // in the destination; that is the tenant whose data the subscriber would receive.
    private static final Pattern BIZ_STAFF_TOPIC =
            Pattern.compile("^/topic/(?:appointments|sales|time-off|messages|waitlist)/([^/]+)/staff/([^/]+)$");

    private static final Pattern CANONICAL_DEST = Pattern.compile("^(?:/[A-Za-z0-9_.-]+)+$");

    private final JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.ids.api.PublicIds publicIds;

    @Value("${jwt.secret:local-dev-only-secret-change-in-prod!!}")
    private String jwtSecret;

    // #449: this used to be a hardcoded literal list (an old Vercel domain + an old VPS
    // IP), which silently went stale the moment the deploy target changed and broke every
    // WebSocket handshake in production. Reuse the same cors.allowed-origins the rest of
    // the app is already configured with via CORS_ALLOWED_ORIGINS, so there is exactly one
    // place that knows this app's real origins.
    @Value("${cors.allowed-origins}")
    private String allowedOrigins;

    @Value("${jwt.issuer:booksy}")
    private String jwtIssuer = "booksy";

    @Value("${jwt.audience:booksy-api}")
    private String jwtAudience = "booksy-api";

    private SecretKey key;

    private final com.booksy.platform.security.AccessTokenDenylist denylist;

    public WebSocketConfig(JdbcTemplate jdbc, com.booksy.platform.security.AccessTokenDenylist denylist) {
        this.jdbc = jdbc;
        this.denylist = denylist;
    }

    private SecretKey signingKey() {
        if (key == null) {
            key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        }
        return key;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setUserDestinationPrefix("/user");
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(
                    Arrays.stream(allowedOrigins.split(","))
                            .map(String::trim)
                            .filter(s -> !s.isEmpty())
                            .toArray(String[]::new)
                )
                .withSockJS();
    }

    @Value("${booqi.ids.leak-guard:off}")
    private String leakGuard = "off";

    private static final com.fasterxml.jackson.databind.ObjectMapper LEAK_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** The application's ObjectMapper (with the @IdOf → public UUID module); null in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    /**
     * STOMP payloads go through the SAME ObjectMapper as REST. The broker's default converter
     * builds its own mapper, so a pushed Appointment carried numeric ids that REST no longer
     * returns (UUID phase 2).
     */
    @Override
    public boolean configureMessageConverters(List<org.springframework.messaging.converter.MessageConverter> converters) {
        if (objectMapper == null) return true;
        converters.add(new org.springframework.messaging.converter.StringMessageConverter());
        converters.add(new org.springframework.messaging.converter.ByteArrayMessageConverter());
        org.springframework.messaging.converter.MappingJackson2MessageConverter json =
                new org.springframework.messaging.converter.MappingJackson2MessageConverter();
        json.setObjectMapper(objectMapper);
        converters.add(json);
        return false;
    }

    /** UUID phase 2 gate: the same numeric-id check as REST responses, on every outgoing frame. */
    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                if ("off".equalsIgnoreCase(leakGuard) || !(message.getPayload() instanceof byte[] bytes)
                        || bytes.length == 0) {
                    return message;
                }
                try {
                    List<String> leaks = com.booksy.platform.ids.web.NumericIdScanner.leaks(
                            LEAK_MAPPER.readTree(bytes), java.util.Set.of());
                    if (!leaks.isEmpty()) {
                        log.warn("ID-LEAK {} numeric id(s) in WS frame to {} — {}", leaks.size(),
                                StompHeaderAccessor.wrap(message).getDestination(),
                                leaks.subList(0, Math.min(5, leaks.size())));
                    }
                } catch (Exception ignored) {
                    // not JSON (CONNECTED/heartbeat frames) — nothing to check
                }
                return message;
            }
        });
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor acc = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (acc == null) acc = StompHeaderAccessor.wrap(message);
                StompCommand cmd = acc.getCommand();
                if (StompCommand.CONNECT.equals(cmd)) {
                    authenticate(acc);
                } else if (StompCommand.SUBSCRIBE.equals(cmd)) {
                    authorizeSubscription(acc);
                }
                return message;
            }
        });
    }

    /** Validate the JWT on CONNECT and stash identity on the session for later frames. */
    private void authenticate(StompHeaderAccessor acc) {
        Map<String, Object> attrs = acc.getSessionAttributes();
        if (attrs == null) return;
        String auth = acc.getFirstNativeHeader("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) return; // stays unauthenticated
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey())
                    .requireIssuer(jwtIssuer)
                    .build()
                    .parseSignedClaims(auth.substring(7))
                    .getPayload();
            // SEC-15: same rules as the HTTP edge — right audience, not signed out.
            if (!com.booksy.platform.security.JwtAudience.accepts(claims, jwtAudience)
                    || (denylist != null && denylist.isRevoked(claims.getId()))) {
                log.debug("WS CONNECT refused: wrong audience or revoked token");
                return;
            }
            Object userId = claims.get("userId");
            String role = claims.get("role", String.class);
            Long internal = com.booksy.platform.security.TokenIdentity.internalId(
                    userId, com.booksy.platform.ids.api.PublicIdKind.USER, publicIds);
            if (internal != null) {
                attrs.put("userId", internal);
                // The user-destination resolver routes /user/queue/* to the session whose
                // principal name matches; this is what makes a user queue private to its owner.
                final String name = String.valueOf(internal);
                acc.setUser(() -> name);
            }
            if (role != null) attrs.put("role", role);
            // ISO: which app the token was issued for; salon topics need a hub token.
            String app = com.booksy.platform.security.AppAudience.of(claims);
            if (app != null) attrs.put("app", app);
        } catch (Exception e) {
            // Leave the session unauthenticated — SUBSCRIBE to tenant topics will be denied.
            log.debug("WS CONNECT with invalid token: {}", e.getMessage());
        }
    }

    /** Only allow subscribing to a business topic the caller owns, with a salon-panel (hub) token. */
    void authorizeSubscription(StompHeaderAccessor acc) {
        String dest = acc.getDestination();
        if (dest == null) return;
        // The simple broker treats a subscription destination as an Ant pattern and ignores
        // empty segments, so "/topic/**", "/topic/*/10" or "/topic//appointments/10" would
        // receive tenant topics while dodging every regex below. Only plain, canonical
        // destinations may be subscribed to.
        if (!CANONICAL_DEST.matcher(dest).matches() || dest.contains("/./") || dest.contains("/../")
                || dest.endsWith("/.") || dest.endsWith("/..")) {
            log.debug("WS SUBSCRIBE denied: non-canonical destination {}", dest);
            throw new MessagingException("Not authorized to subscribe to " + dest);
        }
        if (dest.startsWith("/user/") || dest.startsWith("/queue/") || dest.equals("/user") || dest.equals("/queue")) {
            authorizeUserQueue(acc, dest);
            return;
        }
        Long businessId = businessIdForDestination(dest);
        if (businessId == null) {
            // A destination inside a tenant-scoped family that we could not resolve to a
            // businessId must fail closed — otherwise a malformed/unexpected shape (e.g.
            // the 4-segment /topic/appointments/{businessId}/staff/{staffId} this used to
            // miss) would stream another tenant's live PII to anyone. #44
            if (TENANT_FAMILY.matcher(dest).matches()) {
                log.debug("WS SUBSCRIBE denied: unresolved tenant-scoped destination {}", dest);
                throw new MessagingException("Not authorized to subscribe to " + dest);
            }
            return; // genuinely non-tenant topic — allow
        }

        Map<String, Object> attrs = acc.getSessionAttributes();
        Object app = attrs == null ? null : attrs.get("app");
        // ISO-03: a customer (web) or back-office (admin) token never streams a salon's topics;
        // ops see a salon live only through audited impersonation, which mints a hub token.
        if (!com.booksy.platform.security.AppAudience.HUB.equals(app)) {
            log.debug("WS SUBSCRIBE denied: app {} is not the salon panel for {}", app, dest);
            throw new MessagingException("Not authorized to subscribe to " + dest);
        }

        Object uid = attrs == null ? null : attrs.get("userId");
        if (!(uid instanceof Long) || !maySubscribe((Long) uid, businessId, dest)) {
            log.debug("WS SUBSCRIBE denied: user={} has no access to {}", uid, dest);
            throw new MessagingException("Not authorized to subscribe to " + dest);
        }
    }

    /**
     * The only client-subscribable queue is the caller's own {@code /user/queue/messages}, and only
     * with a customer (web) token: the broker resolves it to this very session, so it can never
     * carry another user's messages. Everything else under /user or /queue (another user's name in
     * the path, or a resolved internal /queue/... address) is refused.
     */
    private void authorizeUserQueue(StompHeaderAccessor acc, String dest) {
        Map<String, Object> attrs = acc.getSessionAttributes();
        Object app = attrs == null ? null : attrs.get("app");
        Object uid = attrs == null ? null : attrs.get("userId");
        if (!"/user/queue/messages".equals(dest) || !com.booksy.platform.security.AppAudience.WEB.equals(app)
                || !(uid instanceof Long)) {
            log.debug("WS SUBSCRIBE denied: {} for app {}", dest, app);
            throw new MessagingException("Not authorized to subscribe to " + dest);
        }
    }

    /**
     * The owner, or a team member by their role. Owner-only, this refused every invited
     * team member, so their calendar never updated live. A member who sees only their own
     * calendar gets only their own column's topic; the till's sales topic needs the till.
     */
    private boolean maySubscribe(long userId, long businessId, String dest) {
        if (ownsBusiness(userId, businessId)) return true;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, r.is_owner, r.permissions FROM staff s LEFT JOIN business_roles r ON r.id = s.role_id "
                + "WHERE s.business_id = ? AND s.user_id = ? AND s.is_active = TRUE", businessId, userId);
        if (rows.isEmpty()) return false;
        Map<String, Object> row = rows.get(0);
        if (Boolean.TRUE.equals(row.get("is_owner"))) return true;
        java.util.Set<String> stored = new java.util.HashSet<>();
        try {
            if (row.get("permissions") instanceof java.sql.Array a) {
                for (Object o : (Object[]) a.getArray()) stored.add(String.valueOf(o));
            }
        } catch (java.sql.SQLException e) {
            return false;
        }
        // PERMS-2026-12: granular keys (a role saved with the old coarse keys reads as their bundles).
        java.util.Set<String> perms = com.booksy.platform.security.LegacyPermissions.expand(stored);
        long staffId = ((Number) row.get("id")).longValue();
        Matcher own = BIZ_STAFF_TOPIC.matcher(dest);
        if (own.matches()) {
            Long topicStaff = refId(own.group(2), "staff");
            if (topicStaff != null && topicStaff == staffId) return true;
        }
        if (dest.startsWith("/topic/sales/")) return perms.contains("sale.create") || perms.contains("sale.view");
        // Time off already shows on everyone's calendar as blocked time. Refusing it was
        // worse than useless: a refused SUBSCRIBE makes STOMP drop the whole connection,
        // so the member's own updates were lost in a reconnect loop.
        if (dest.startsWith("/topic/time-off/")) return true;
        // Waitlist pings carry no personal data (just "something changed"): the calendar shows
        // every waiter anyway, and a refused SUBSCRIBE would drop the whole connection.
        if (dest.startsWith("/topic/waitlist/")) return true;
        if (dest.startsWith("/topic/messages/")) return perms.contains("message.read");
        return perms.contains("calendar.view_all");
    }

    Long businessIdForDestination(String dest) {
        Matcher bsm = BIZ_STAFF_TOPIC.matcher(dest);
        if (bsm.matches()) {
            // The staff segment must be a valid id too, or the whole destination is unresolved.
            if (com.booksy.platform.ids.api.IdRef.parse(bsm.group(2)) == null) return null;
            return refId(bsm.group(1), "businesses");
        }

        Matcher bm = BIZ_TOPIC.matcher(dest);
        if (bm.matches()) return refId(bm.group(1), "businesses");
        return null;
    }

    /**
     * A topic id segment: a plain number, or a public UUID of {@code table} (UUID migration,
     * phase 1). Null when it is neither or the UUID is unknown — the caller then denies.
     */
    private Long refId(String raw, String table) {
        com.booksy.platform.ids.api.IdRef ref = com.booksy.platform.ids.api.IdRef.parse(raw);
        if (ref == null) return null;
        if (!ref.isUuid()) return ref.numeric();
        // table is one of two literals above, never input.
        return jdbc.query("SELECT id FROM " + table + " WHERE public_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, ref.uuid());
    }

    /** Fails closed: an unknown or ownerless business is not owned by anyone over WS. */
    private boolean ownsBusiness(long userId, long businessId) {
        Long owner = jdbc.query("SELECT owner_id FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null, businessId);
        return owner != null && owner == userId;
    }
}
