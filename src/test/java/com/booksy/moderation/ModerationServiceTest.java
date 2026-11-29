package com.booksy.moderation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.api.LookReportApi;
import com.booksy.moderation.api.CustomerBlocksApi.Blocks;
import com.booksy.moderation.repository.ModerationRepository;
import com.booksy.moderation.service.ModerationService;
import com.booksy.notification.api.PlatformMessageApi;

/** Guideline 1.2: reports are validated and reach ops; blocks are the caller's own and feed the filters. */
class ModerationServiceTest {

    private static final UUID TARGET = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final ModerationRepository repo = mock(ModerationRepository.class);
    private final LookReportApi looks = mock(LookReportApi.class);
    private final PlatformMessageApi mail = mock(PlatformMessageApi.class);
    private final ModerationService service = new ModerationService(repo, looks, mail, "ops@booqi.az");

    private static Map<String, Object> block(String type, long id) {
        return Map.of("target_type", type, "target_id", id);
    }

    private static HttpStatus statusOf(Runnable r) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, r::run);
        return HttpStatus.valueOf(e.getStatusCode().value());
    }

    @Test
    void blocksSplitIntoSalonsAndUsers() {
        when(repo.blockTargets(7L)).thenReturn(List.of(block("SALON", 3L), block("USER", 9L), block("SALON", 4L)));
        Blocks b = service.forUser(7L);
        assertTrue(b.salon(3L) && b.salon(4L));
        assertTrue(b.user(9L));
        assertFalse(b.salon(9L));
        assertFalse(b.user(3L));
        assertFalse(b.user(null));
    }

    @Test
    void noBlocksIsTheSharedEmptyValue() {
        when(repo.blockTargets(7L)).thenReturn(List.of());
        assertSame(Blocks.NONE, service.forUser(7L));
    }

    @Test
    void anonymousOrUnknownPrincipalHasNoBlocks() {
        assertSame(Blocks.NONE, service.forPrincipal(null));
        assertSame(Blocks.NONE, service.forPrincipal("anonymousUser"));
        when(repo.userIdByEmail("ghost@x.az")).thenReturn(Optional.empty());
        assertSame(Blocks.NONE, service.forPrincipal("ghost@x.az"));
    }

    @Test
    void blockingASalonStoresItsInternalId() {
        when(repo.businessByPublicId(TARGET)).thenReturn(Optional.of(42L));
        when(repo.insertBlock(7L, "SALON", 42L)).thenReturn(UUID.randomUUID());
        when(repo.businessName(42L)).thenReturn(Optional.of("Studio"));
        var v = service.block(7L, "salon", TARGET.toString());
        assertEquals("SALON", v.targetType());
        assertEquals(TARGET.toString(), v.salonId());
        verify(repo).insertBlock(7L, "SALON", 42L);
    }

    @Test
    void hidingAReviewAuthorBlocksTheAuthorNotTheReview() {
        Map<String, Object> review = new HashMap<>();
        review.put("business_id", 42L);
        review.put("user_id", 99L);
        when(repo.review(TARGET)).thenReturn(Optional.of(review));
        when(repo.insertBlock(7L, "USER", 99L)).thenReturn(UUID.randomUUID());
        var v = service.block(7L, "USER", TARGET.toString());
        assertEquals("USER", v.targetType());
        assertNull(v.salonId());
        verify(repo).insertBlock(7L, "USER", 99L);
    }

    @Test
    void aCustomerCannotHideThemself() {
        Map<String, Object> review = new HashMap<>();
        review.put("business_id", 42L);
        review.put("user_id", 7L);
        when(repo.review(TARGET)).thenReturn(Optional.of(review));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> service.block(7L, "USER", TARGET.toString())));
        verify(repo, never()).insertBlock(anyLong(), anyString(), anyLong());
    }

    @Test
    void unblockingSomeoneElsesBlockIsNotFound() {
        when(repo.deleteBlock(7L, TARGET)).thenReturn(0);
        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.unblock(7L, TARGET.toString())));
    }

    @Test
    void reportOnALookIsSavedMirroredAndMailedToOps() {
        when(repo.lookBusiness(TARGET)).thenReturn(Optional.of(42L));
        when(repo.businessName(42L)).thenReturn(Optional.of("Studio"));
        when(repo.upsertReport(eq(7L), eq("LOOK"), eq(TARGET.toString()), eq(42L), eq(null), eq("ABUSE"), eq("rude")))
                .thenReturn(UUID.randomUUID());
        service.report(7L, "LOOK", TARGET.toString(), "offensive", "  rude ");
        verify(looks).report(eq(7L), eq(TARGET), anyString());
        verify(mail).broadcastEmail(eq(List.of("ops@booqi.az")), anyString(), anyString());
    }

    @Test
    void reportOnAnotherCustomersConversationIsNotFound() {
        when(repo.threadBusiness(7L, TARGET)).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.report(7L, "CONVERSATION", TARGET.toString(), "SPAM", null)));
        verify(repo, never()).upsertReport(anyLong(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void reviewReportRecordsTheAuthor() {
        Map<String, Object> review = new HashMap<>();
        review.put("business_id", 42L);
        review.put("user_id", 99L);
        when(repo.review(TARGET)).thenReturn(Optional.of(review));
        when(repo.upsertReport(anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());
        service.report(7L, "REVIEW", TARGET.toString(), "FAKE", null);
        verify(repo).upsertReport(7L, "REVIEW", TARGET.toString(), 42L, 99L, "FAKE", null);
        verify(looks, never()).report(anyLong(), any(), any());
    }

    @Test
    void badInputIsRejected() {
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> service.report(7L, "COMMENT", TARGET.toString(), "SPAM", null)));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> service.report(7L, "LOOK", TARGET.toString(), "boring", null)));
        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.report(7L, "LOOK", "not-a-uuid", "SPAM", null)));
    }

    @Test
    void reportsAreRateLimited() {
        when(repo.reportsSince(eq(7L), anyInt())).thenReturn(20);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, statusOf(() -> service.report(7L, "LOOK", TARGET.toString(), "SPAM", null)));
    }
}
