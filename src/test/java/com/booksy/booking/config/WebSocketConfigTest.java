package com.booksy.booking.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;

/**
 * #44 — the STOMP SUBSCRIBE authorizer must tenant-scope the real publish destinations.
 * The server publishes to {@code /topic/appointments/{businessId}/staff/{staffId}}
 * (see BookingController / CustomerBookingController); the old regexes matched neither
 * that nor anything 4-segment, so {@code businessIdForDestination} returned null and the
 * subscription was allowed — any client could stream another tenant's live appointments.
 */
class WebSocketConfigTest {

    private static final java.util.UUID BIZ_UUID = java.util.UUID.fromString("0b6f3c1e-2a4d-4e5f-9a8b-7c6d5e4f3a2b");
    private static final java.util.UUID STAFF_UUID = java.util.UUID.fromString("5d1e8f20-3b4c-4d5e-8f60-718293a4b5c6");

    private JdbcTemplate jdbc;
    private WebSocketConfig config;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        config = new WebSocketConfig(jdbc, null);
        // businesses.owner_id lookup: business 10 is owned by user 1, everything else unowned
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), any()))
                .thenAnswer(inv -> {
                    Object[] args = inv.getArguments();
                    Object last = args[args.length - 1];
                    // public_id → id lookups: only BIZ_UUID (business 10) and STAFF_UUID (staff 9) exist
                    if (last instanceof java.util.UUID u) {
                        if (u.equals(BIZ_UUID)) return 10L;
                        if (u.equals(STAFF_UUID)) return 9L;
                        return null;
                    }
                    long id = ((Number) last).longValue();
                    return id == 10L ? 1L : null;
                });
    }

    private StompHeaderAccessor subscribe(String dest, Long userId, String role) {
        StompHeaderAccessor acc = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        acc.setDestination(dest);
        Map<String, Object> attrs = new HashMap<>();
        if (userId != null) attrs.put("userId", userId);
        if (role != null) attrs.put("role", role);
        String app = com.booksy.platform.security.AppAudience.forRole(role);
        if (app == null && role != null) app = com.booksy.platform.security.AppAudience.HUB;   // "OWNER" in these tests
        if (app != null) attrs.put("app", app);
        acc.setSessionAttributes(attrs);
        return acc;
    }

    @Test
    @DisplayName("businessId is extracted from the real 4-segment per-staff destination")
    void resolvesBusinessIdFromPerStaffDestination() {
        assertThatCode(() -> config.businessIdForDestination("/topic/appointments/10/staff/9"))
                .doesNotThrowAnyException();
        org.assertj.core.api.Assertions
                .assertThat(config.businessIdForDestination("/topic/appointments/10/staff/9"))
                .isEqualTo(10L);
        org.assertj.core.api.Assertions
                .assertThat(config.businessIdForDestination("/topic/appointments/10"))
                .isEqualTo(10L);
    }

    @Test
    @DisplayName("owner may subscribe to their own per-staff topic")
    void ownerAllowedOnPerStaffTopic() {
        assertThatCode(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/10/staff/9", 1L, "OWNER")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("non-owner is denied on another tenant's per-staff topic (was leaking before #44)")
    void nonOwnerDeniedOnPerStaffTopic() {
        assertThatThrownBy(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/10/staff/9", 2L, "OWNER")))
                .isInstanceOf(MessagingException.class);
    }

    @Test
    @DisplayName("unauthenticated session is denied on a per-staff topic")
    void anonymousDeniedOnPerStaffTopic() {
        assertThatThrownBy(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/10/staff/9", null, null)))
                .isInstanceOf(MessagingException.class);
    }

    @Test
    @DisplayName("a tenant-family destination that can't be resolved fails closed")
    void unresolvedTenantFamilyDestinationDenied() {
        assertThatThrownBy(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/staff/9", 1L, "OWNER")))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> config.authorizeSubscription(
                subscribe("/topic/appointments", 1L, "OWNER")))
                .isInstanceOf(MessagingException.class);
    }

    @Test
    @DisplayName("ISO-03: an admin token no longer streams a salon's topics (impersonation does)")
    void adminTokenRefusedOnTenantTopic() {
        assertThatThrownBy(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/10/staff/9", 999L, "ADMIN")))
                .isInstanceOf(org.springframework.messaging.MessagingException.class);
    }

    @Test
    @DisplayName("ISO: a customer (web) token cannot subscribe to a salon topic, even its own salon's")
    void customerTokenRefusedOnTenantTopic() {
        StompHeaderAccessor acc = subscribe("/topic/appointments/10", 1L, "CUSTOMER");
        assertThatThrownBy(() -> config.authorizeSubscription(acc))
                .isInstanceOf(org.springframework.messaging.MessagingException.class);
    }

    @Test
    @DisplayName("a non-tenant topic is still allowed")
    void nonTenantTopicAllowed() {
        assertThatCode(() -> config.authorizeSubscription(
                subscribe("/topic/system/announcements", null, null)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("UUID topics: the salon's owner may subscribe; anyone else, or an unknown UUID, is denied")
    void uuidTopics() {
        assertThatCode(() -> config.authorizeSubscription(subscribe("/topic/appointments/" + BIZ_UUID, 1L, "OWNER")))
                .doesNotThrowAnyException();
        assertThatCode(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/" + BIZ_UUID + "/staff/" + STAFF_UUID, 1L, "OWNER")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> config.authorizeSubscription(subscribe("/topic/appointments/" + BIZ_UUID, 2L, "OWNER")))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> config.authorizeSubscription(
                subscribe("/topic/sales/" + java.util.UUID.randomUUID(), 1L, "OWNER")))
                .isInstanceOf(MessagingException.class);
    }

    @Test
    @DisplayName("garbage ids in a tenant topic are denied, not skipped (plan risk #3)")
    void garbageTopicIdsDenied() {
        for (String dest : new String[] {"/topic/appointments/0x0A", "/topic/appointments/10abc", "/topic/sales/+10",
            "/topic/appointments/10/staff/abc", "/topic/time-off/1-2-3-4-5"}) {
            assertThatThrownBy(() -> config.authorizeSubscription(subscribe(dest, 1L, "OWNER")))
                    .as(dest).isInstanceOf(MessagingException.class);
        }
    }

    @Test
    @DisplayName("broker patterns and non-canonical destinations cannot fan out across tenants")
    void patternDestinationsDenied() {
        for (String dest : new String[] {"/topic/**", "/topic/*/10", "/topic/appointments/*", "/topic//appointments/10",
            "/topic/appointments/10/", "/topic/./appointments/10", "/topic/{x}"}) {
            assertThatThrownBy(() -> config.authorizeSubscription(subscribe(dest, 1L, "OWNER")))
                    .as(dest).isInstanceOf(MessagingException.class);
        }
    }

    // ----- FG-W4-04 messaging: salon topic and per-user queue -----

    @Test
    @DisplayName("messaging: a customer cannot subscribe to a salon's message topic or another user's queue")
    void customerCannotReachSalonMessagesOrOtherQueues() {
        for (String dest : new String[] {
                "/topic/messages/10", "/topic/messages/" + BIZ_UUID, "/topic/messages",
                "/user/42/queue/messages", "/user/queue/other", "/queue/messages",
                "/queue/messages-user42", "/user/**", "/user//queue/messages", "/queue/**"}) {
            assertThatThrownBy(() -> config.authorizeSubscription(subscribe(dest, 1L, "CUSTOMER")))
                    .as(dest).isInstanceOf(MessagingException.class);
        }
    }

    @Test
    @DisplayName("messaging: a customer may subscribe only to their own /user/queue/messages")
    void customerMayUseOwnQueue() {
        assertThatCode(() -> config.authorizeSubscription(subscribe("/user/queue/messages", 1L, "CUSTOMER")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("messaging: hub, admin and anonymous sessions get no customer queue")
    void nonCustomersRefusedOnUserQueue() {
        assertThatThrownBy(() -> config.authorizeSubscription(subscribe("/user/queue/messages", 1L, "OWNER")))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> config.authorizeSubscription(subscribe("/user/queue/messages", 9L, "ADMIN")))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> config.authorizeSubscription(subscribe("/user/queue/messages", null, null)))
                .isInstanceOf(MessagingException.class);
    }

    @Test
    @DisplayName("messaging: a hub token reaches only its own salon's message topic")
    void hubMessagesTopicIsOwnSalonOnly() {
        assertThatCode(() -> config.authorizeSubscription(subscribe("/topic/messages/10", 1L, "OWNER")))
                .doesNotThrowAnyException();
        assertThatCode(() -> config.authorizeSubscription(subscribe("/topic/messages/" + BIZ_UUID, 1L, "OWNER")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> config.authorizeSubscription(subscribe("/topic/messages/10", 2L, "OWNER")))
                .isInstanceOf(MessagingException.class);
        assertThatThrownBy(() -> config.authorizeSubscription(subscribe("/topic/messages/10", null, null)))
                .isInstanceOf(MessagingException.class);
    }
}
