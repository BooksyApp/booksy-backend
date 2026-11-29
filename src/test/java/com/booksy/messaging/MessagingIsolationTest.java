package com.booksy.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.BookingEligibilityApi;
import com.booksy.messaging.repository.MessagingRepository;
import com.booksy.messaging.repository.MessagingRepository.Thread;
import com.booksy.messaging.service.MessagingService;
import com.booksy.notification.api.PlatformMessageApi;

/**
 * FG-W4-04 isolation: a customer reaches only their own threads, a salon only its own, the
 * sender is always the verified caller, and the hourly and length limits hold.
 * The SQL predicates (customer_user_id / business_id next to public_id) are in
 * {@link MessagingRepository}; these tests pin the arguments the service passes them.
 */
class MessagingIsolationTest {

    private static final UUID THREAD = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final MessagingRepository repo = mock(MessagingRepository.class);
    private final BookingEligibilityApi eligibility = mock(BookingEligibilityApi.class);
    private final PlatformMessageApi notifications = mock(PlatformMessageApi.class);
    private final MessagingService service = new MessagingService(repo, eligibility, notifications,
            mock(com.booksy.notification.api.SalonPushApi.class),
            mock(com.booksy.messaging.service.MessageEvents.class),
            com.booksy.moderation.api.CustomerBlocksApi.none());

    private static Thread thread(long businessId, long customerUserId) {
        return new Thread(7L, THREAD, businessId, customerUserId, 0, 0, LocalDateTime.now());
    }

    private static Map<String, Object> user(long id, String email) {
        return Map.of("id", id, "email", email, "role", "CUSTOMER", "first_name", "A", "last_name", "B");
    }

    private static HttpStatus statusOf(Runnable r) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, r::run);
        return HttpStatus.valueOf(e.getStatusCode().value());
    }

    @Test
    void customerCannotReadAnotherCustomersThread() {
        // Customer 22 asks for a thread that belongs to customer 11: the lookup is keyed by 22.
        when(repo.user(22L)).thenReturn(Optional.of(user(22L, "b@example.test")));
        when(repo.customerThread(eq(22L), eq(THREAD))).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.customerGet(22L, THREAD)));
        verify(repo, never()).markRead(anyLong(), any());
    }

    @Test
    void salonCannotReadAnotherSalonsThread() {
        // The path names salon 5; the thread is salon 9's. The lookup is keyed by the path's salon.
        when(repo.salonThread(eq(5L), eq(THREAD))).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.salonGet(5L, THREAD)));
        verify(repo).salonThread(5L, THREAD);
        verify(repo, never()).markRead(anyLong(), any());
    }

    @Test
    void customerReplyIsRefusedForAThreadTheyDoNotOwn() {
        when(repo.customerThread(eq(22L), eq(THREAD))).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.customerSend(22L, THREAD, "hi")));
        verify(repo, never()).insertMessage(anyLong(), anyLong(), any(), anyLong(), any());
    }

    @Test
    void customerMessageIsRecordedAgainstTheVerifiedCaller() {
        Thread t = thread(5L, 11L);
        when(repo.user(11L)).thenReturn(Optional.of(user(11L, "a@example.test")));
        when(repo.customerThread(eq(11L), eq(THREAD))).thenReturn(Optional.of(t));
        when(repo.business(5L)).thenReturn(Optional.of(Map.of("id", 5L, "name", "Salon", "owner_email", "")));
        when(repo.insertMessage(anyLong(), anyLong(), any(), anyLong(), any())).thenReturn(
                new MessagingRepository.MessageRow(UUID.randomUUID(), "CUSTOMER", "hi", LocalDateTime.now()));

        service.customerSend(11L, THREAD, "  hi  ");

        verify(repo).insertMessage(7L, 5L, "CUSTOMER", 11L, "hi");
    }

    @Test
    void blockedCustomerCannotSend() {
        when(repo.user(11L)).thenReturn(Optional.of(user(11L, "a@example.test")));
        when(repo.customerThread(eq(11L), eq(THREAD))).thenReturn(Optional.of(thread(5L, 11L)));
        when(eligibility.clientBlocked(5L, "a@example.test")).thenReturn(true);

        assertEquals(HttpStatus.FORBIDDEN, statusOf(() -> service.customerSend(11L, THREAD, "hi")));
        verify(repo, never()).insertMessage(anyLong(), anyLong(), any(), anyLong(), any());
    }

    @Test
    void hourlyLimitStopsTheThirtyFirstMessage() {
        when(repo.salonThread(eq(5L), eq(THREAD))).thenReturn(Optional.of(thread(5L, 11L)));
        when(repo.messagesSentSince(33L, 1)).thenReturn(30L);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, statusOf(() -> service.salonSend(5L, 33L, THREAD, "hi")));
        verify(repo, never()).insertMessage(anyLong(), anyLong(), any(), anyLong(), any());
    }

    @Test
    void bodyIsPlainTextAtMostAThousandCharacters() {
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> MessagingService.body("x".repeat(1001))));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> MessagingService.body("   ")));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> MessagingService.body(null)));
        assertEquals(1000, MessagingService.body("x".repeat(1000)).length());
        assertEquals("ab\ncd", MessagingService.body("a\u0000b\ncd"));
    }

    @Test
    void emailAlertIsClaimedOncePerWindow() {
        Thread t = thread(5L, 11L);
        when(repo.salonThread(eq(5L), eq(THREAD))).thenReturn(Optional.of(t));
        when(repo.user(11L)).thenReturn(Optional.of(user(11L, "a@example.test")));
        when(repo.business(5L)).thenReturn(Optional.of(Map.of("id", 5L, "name", "Salon", "owner_email", "o@example.test")));
        when(repo.insertMessage(anyLong(), anyLong(), any(), anyLong(), any())).thenReturn(
                new MessagingRepository.MessageRow(UUID.randomUUID(), "SALON", "hi", LocalDateTime.now()));
        when(repo.claimAlert(7L, "CUSTOMER")).thenReturn(false);

        service.salonSend(5L, 33L, THREAD, "hi");

        verify(notifications, never()).sendNewMessage(any(), anyLong(), any(), anyBool(), any());
    }

    private static boolean anyBool() {
        return org.mockito.ArgumentMatchers.anyBoolean();
    }
}
