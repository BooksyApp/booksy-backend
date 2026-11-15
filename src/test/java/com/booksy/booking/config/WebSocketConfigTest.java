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
                    long id = ((Number) args[args.length - 1]).longValue();
                    return id == 10L ? 1L : null;
                });
    }

    private StompHeaderAccessor subscribe(String dest, Long userId, String role) {
        StompHeaderAccessor acc = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        acc.setDestination(dest);
        Map<String, Object> attrs = new HashMap<>();
        if (userId != null) attrs.put("userId", userId);
        if (role != null) attrs.put("role", role);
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
    @DisplayName("ADMIN bypasses ownership on any tenant topic")
    void adminBypass() {
        assertThatCode(() -> config.authorizeSubscription(
                subscribe("/topic/appointments/10/staff/9", 999L, "ADMIN")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a non-tenant topic is still allowed")
    void nonTenantTopicAllowed() {
        assertThatCode(() -> config.authorizeSubscription(
                subscribe("/topic/system/announcements", null, null)))
                .doesNotThrowAnyException();
    }
}
