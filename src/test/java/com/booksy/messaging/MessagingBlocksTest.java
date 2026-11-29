package com.booksy.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.BookingEligibilityApi;
import com.booksy.messaging.repository.MessagingRepository;
import com.booksy.messaging.repository.MessagingRepository.Thread;
import com.booksy.messaging.service.MessageEvents;
import com.booksy.messaging.service.MessagingService;
import com.booksy.moderation.api.CustomerBlocksApi;
import com.booksy.moderation.api.CustomerBlocksApi.Blocks;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.notification.api.SalonPushApi;

/** Guideline 1.2: a salon the customer blocked leaves their inbox and can no longer message them. */
class MessagingBlocksTest {

    private static final UUID THREAD = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final MessagingRepository repo = mock(MessagingRepository.class);
    private final BookingEligibilityApi eligibility = mock(BookingEligibilityApi.class);
    private final CustomerBlocksApi blocks = mock(CustomerBlocksApi.class);
    private final MessagingService service = new MessagingService(repo, eligibility, mock(PlatformMessageApi.class),
            mock(SalonPushApi.class), mock(MessageEvents.class), blocks);

    private void customer(long id) {
        when(repo.user(id)).thenReturn(Optional.of(Map.of("id", id, "email", "c@x.az", "role", "CUSTOMER",
                "first_name", "A", "last_name", "B")));
    }

    private static HttpStatus statusOf(Runnable r) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, r::run);
        return HttpStatus.valueOf(e.getStatusCode().value());
    }

    @Test
    void blockedSalonCannotMessageTheCustomer() {
        when(repo.salonThread(5L, THREAD)).thenReturn(Optional.of(new Thread(7L, THREAD, 5L, 11L, 0, 0, LocalDateTime.now())));
        when(blocks.salonBlocked(11L, 5L)).thenReturn(true);
        assertEquals(HttpStatus.FORBIDDEN, statusOf(() -> service.salonSend(5L, 99L, THREAD, "hello")));
        verify(repo, never()).insertMessage(anyLong(), anyLong(), anyString(), anyLong(), anyString());
    }

    @Test
    void customerCannotWriteToASalonTheyBlocked() {
        customer(11L);
        when(repo.customerThread(11L, THREAD)).thenReturn(Optional.of(new Thread(7L, THREAD, 5L, 11L, 0, 0, LocalDateTime.now())));
        when(blocks.salonBlocked(11L, 5L)).thenReturn(true);
        assertEquals(HttpStatus.FORBIDDEN, statusOf(() -> service.customerSend(11L, THREAD, "hello")));
        verify(repo, never()).insertMessage(anyLong(), anyLong(), anyString(), anyLong(), anyString());
    }

    @Test
    void blockedSalonsLeaveTheInboxAndTheUnreadCount() {
        customer(11L);
        when(blocks.forUser(11L)).thenReturn(new Blocks(Set.of(5L), Set.of()));
        when(repo.customerConversations(11L)).thenReturn(List.of(
                Map.of("public_id", THREAD, "business_id", 5L, "unread", 3, "salon_name", "Blocked"),
                Map.of("public_id", UUID.randomUUID(), "business_id", 6L, "unread", 2, "salon_name", "Kept")));
        var list = service.customerList(11L);
        assertEquals(1, list.size());
        assertEquals("Kept", list.get(0).salonName());
        assertEquals(2, service.customerUnread(11L));
    }

    @Test
    void threadSaysItIsBlockedAndCannotSend() {
        customer(11L);
        when(repo.customerThread(11L, THREAD)).thenReturn(Optional.of(new Thread(7L, THREAD, 5L, 11L, 0, 0, LocalDateTime.now())));
        UUID salonPid = UUID.randomUUID();
        when(repo.business(5L)).thenReturn(Optional.of(Map.of("id", 5L, "public_id", salonPid, "name", "S")));
        when(repo.messages(anyLong())).thenReturn(List.of());
        when(blocks.salonBlocked(11L, 5L)).thenReturn(true);
        var th = service.customerGet(11L, THREAD);
        assertTrue(th.blockedByMe());
        assertFalse(th.canSend());
        assertEquals(salonPid, th.salonId());
    }

    @Test
    void unblockedSalonStillWrites() {
        when(repo.salonThread(5L, THREAD)).thenReturn(Optional.of(new Thread(7L, THREAD, 5L, 11L, 0, 0, LocalDateTime.now())));
        when(blocks.salonBlocked(11L, 5L)).thenReturn(false);
        when(repo.messagesSentSince(anyLong(), anyInt())).thenReturn(0L);
        try {
            service.salonSend(5L, 99L, THREAD, "hello");
        } catch (RuntimeException ignored) {
            // Mocks return null rows past the insert; reaching it is what this test pins.
        }
        verify(repo).insertMessage(7L, 5L, MessagingRepository.SIDE_SALON, 99L, "hello");
    }
}
